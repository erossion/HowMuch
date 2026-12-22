package com.howmuch.app

import com.howmuch.app.data.local.Schedule
import com.howmuch.app.data.local.SeedData
import com.howmuch.app.data.local.entity.BalanceCalibrationLogEntity
import com.howmuch.app.data.local.entity.SourceEvidence
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.engine.AccountingEngine
import com.howmuch.app.domain.engine.BillImportReconciler
import com.howmuch.app.domain.engine.DeduplicationFusionEngine
import com.howmuch.app.domain.engine.HistoryRepair
import com.howmuch.app.domain.engine.ImportedBillRow
import com.howmuch.app.domain.engine.IngestionOutcome
import com.howmuch.app.domain.engine.LocalRuleCategoryClassifier
import com.howmuch.app.domain.engine.MergeCaseKind
import com.howmuch.app.domain.engine.MergeImpactPreview
import com.howmuch.app.domain.engine.StatusChangeKind
import com.howmuch.app.domain.engine.TransactionSaveResult
import com.howmuch.app.domain.engine.candidates
import com.howmuch.app.domain.engine.executeSafeTransactionSave
import com.howmuch.app.domain.engine.isFxBaseMismatchWith
import com.howmuch.app.domain.engine.sameOriginalPayment
import com.howmuch.app.domain.model.DataSource
import com.howmuch.app.domain.model.ParsedEvent
import com.howmuch.app.domain.model.ReviewReasonCodec
import com.howmuch.app.domain.model.ReviewReasonKind
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.domain.model.TransferSubType
import com.howmuch.app.ui.security.SessionPrivacyState
import com.howmuch.app.ui.theme.maskEmbeddedMoney
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V241HotfixTest {

    private fun newStore(): Triple<InMemoryAccountingStore, AccountingEngine, DeduplicationFusionEngine> {
        val store = InMemoryAccountingStore(seedDefaults = true)
        val accounting = AccountingEngine(store)
        val fusion = DeduplicationFusionEngine(store, accounting)
        return Triple(store, accounting, fusion)
    }

    private fun sampleTx(
        id: String = "tx-1",
        accountId: String = SeedData.ACC_CMB_DEBIT,
        type: TransactionType = TransactionType.EXPENSE,
        status: TransactionStatus = TransactionStatus.BOOKED,
        amountCents: Long = 1000L,
        originalCurrency: String = "CNY",
        baseAmountCents: Long = amountCents,
        occurredAt: Long = 1700000000000L,
        dateOnly: Boolean = false,
        ledgerId: String = "default"
    ) = TransactionEntity(
        id = id,
        ledgerId = ledgerId,
        type = type,
        status = status,
        title = "Coffee",
        merchant = "Coffee",
        accountId = accountId,
        categoryId = if (type == TransactionType.INCOME) "cat_inc_salary" else "cat_exp_food",
        originalAmountCents = amountCents,
        originalCurrency = originalCurrency,
        exchangeRate = if (originalCurrency == "CNY") 1.0 else baseAmountCents.toDouble() / amountCents.toDouble(),
        baseAmountCents = baseAmountCents,
        occurredAt = occurredAt,
        dateOnly = dateOnly,
        mergedSources = DataSource.MANUAL.name
    )

    private fun planFor(tx: TransactionEntity, seriesId: String? = null, planId: String = "plan-${tx.id}") = Schedule(
        id = planId,
        due = tx.occurredAt,
        draft = Json.encodeToString(tx),
        tags = "[]",
        linked = tx.id,
        closed = true,
        seriesId = seriesId,
        periodIndex = if (seriesId != null) 0 else null
    )

    @Test
    fun hotfix01_linkedDeleteSplitAndStatusGuards() = runBlocking {
        val (store, accounting, fusion) = newStore()
        val ev1 = SourceEvidence(
            source = "CMB_APP",
            platform = "CMB",
            order = "O1",
            time = 1700000000000L,
            amount = 1000L,
            merchant = "Coffee",
            last4 = "4321",
            channel = null
        )
        val ev2 = SourceEvidence(
            source = "ALIPAY_NOTIFY",
            platform = "ALIPAY",
            order = "O2",
            time = 1700000010000L,
            amount = 1000L,
            merchant = "Coffee",
            last4 = "4321",
            channel = "支付宝"
        )
        val recurringTx = sampleTx(id = "rec-tx").copy(evidence = listOf(ev1, ev2), sourceCount = 2)
        store.upsertTransaction(recurringTx)
        accounting.applyBalanceEffect(recurringTx)
        store.schedules["p-rec"] = planFor(recurringTx, seriesId = "s-1", planId = "p-rec")

        val beforeBalance = store.getAccountById(SeedData.ACC_CMB_DEBIT)!!.balanceCents
        assertTrue(runCatching { accounting.softDeleteTransaction(recurringTx.id) }.isFailure)
        assertEquals(beforeBalance, store.getAccountById(SeedData.ACC_CMB_DEBIT)!!.balanceCents)
        assertEquals(1, store.entries(recurringTx.id).size)

        assertTrue(runCatching { fusion.splitMergedTransaction(recurringTx.id) }.isFailure)

        val directTx = sampleTx(id = "direct-1").copy(evidence = listOf(ev1, ev2), sourceCount = 2)
        store.upsertTransaction(directTx)
        accounting.applyBalanceEffect(directTx)
        store.schedules[directTx.id] = planFor(directTx, seriesId = null, planId = directTx.id)
        assertTrue(runCatching { fusion.splitMergedTransaction(directTx.id) }.isFailure)

        val blocked = accounting.changeTransactionStatusChecked(recurringTx.id, TransactionStatus.IGNORED)
        assertEquals(StatusChangeKind.BLOCKED_LINKED_PLAN, blocked.kind)
        assertNotNull(store.attachedPlan(recurringTx.id))

        val stale = accounting.changeTransactionStatusChecked(
            recurringTx.id,
            TransactionStatus.IGNORED,
            expectedVersion = recurringTx.syncVersion + 99
        )
        assertEquals(StatusChangeKind.STALE, stale.kind)
    }

    @Test
    fun hotfix02_transactionSaveBlocksLinkedIdentityMutationAndIgnoredRebook() = runBlocking {
        val (store, accounting, _) = newStore()
        val linked = sampleTx(id = "linked-save")
        store.upsertTransaction(linked)
        accounting.applyBalanceEffect(linked)
        store.schedules["p-save"] = planFor(linked, seriesId = "s-save")

        val badAccount = executeSafeTransactionSave(
            store = store,
            accountingEngine = accounting,
            txId = linked.id,
            newType = linked.type,
            newTitle = linked.title,
            newCategoryId = linked.categoryId,
            newAccountId = SeedData.ACC_CASH,
            newTargetAccountId = null,
            newUserNote = "",
            newTagIds = emptyList(),
            learnMerchant = false,
            expectedVersion = linked.syncVersion
        )
        assertTrue(badAccount is TransactionSaveResult.ValidationError)

        val goodNote = executeSafeTransactionSave(
            store = store,
            accountingEngine = accounting,
            txId = linked.id,
            newType = linked.type,
            newTitle = "Morning Coffee",
            newCategoryId = "cat_exp_shopping",
            newAccountId = linked.accountId,
            newTargetAccountId = null,
            newUserNote = "keep link",
            newTagIds = emptyList(),
            learnMerchant = false,
            expectedVersion = linked.syncVersion
        )
        assertTrue(goodNote is TransactionSaveResult.Success)
        assertEquals("linked-save", store.attachedPlan(linked.id)?.linked)

        val ignored = sampleTx(id = "ignored-tx", status = TransactionStatus.IGNORED)
        store.upsertTransaction(ignored)
        val rebookBlocked = executeSafeTransactionSave(
            store = store,
            accountingEngine = accounting,
            txId = ignored.id,
            newType = ignored.type,
            newTitle = ignored.title,
            newCategoryId = ignored.categoryId,
            newAccountId = ignored.accountId,
            newTargetAccountId = null,
            newUserNote = "",
            newTagIds = emptyList(),
            learnMerchant = false,
            expectedVersion = ignored.syncVersion,
            allowRebookIgnored = false
        )
        assertTrue(rebookBlocked is TransactionSaveResult.Conflict)
        assertEquals(TransactionStatus.IGNORED, store.getTransactionById(ignored.id)?.status)
    }

    @Test
    fun hotfix02_billImportAnchorAndHistoryRepairProtectLinkedRows() = runBlocking {
        val (store, accounting, _) = newStore()
        val cardId = SeedData.ACC_CMB_DEBIT
        store.upsertAccount(store.getAccountById(cardId)!!.copy(cardLast4 = "4321"))
        val ts = 1700000000000L
        val proof = SourceEvidence(
            source = "BILL_IMPORT",
            platform = "WECHAT",
            order = "WX-1",
            time = ts,
            amount = 5000L,
            merchant = "StoreA",
            last4 = "4321",
            channel = "微信",
            rawDirection = "支出",
            rowKey = "wx-row-1"
        )
        val linked = sampleTx(id = "wx-linked", accountId = cardId, amountCents = 5000L, occurredAt = ts).copy(
            merchant = "StoreA",
            title = "StoreA",
            mergedSources = "BILL_IMPORT",
            evidence = listOf(proof)
        )
        store.upsertTransaction(linked)
        accounting.applyBalanceEffect(linked)
        store.schedules["p-wx"] = planFor(linked, seriesId = "s-wx")

        val reconciler = BillImportReconciler(store, accounting)
        val bankRow = ImportedBillRow(
            sourceLabel = "招商银行",
            occurredAt = ts,
            type = TransactionType.EXPENSE,
            amountCents = 5000L,
            merchant = "StoreA",
            description = "POS",
            paymentMethod = "招商银行储蓄卡(4321)",
            externalOrderNo = null,
            cardLast4 = "4321",
            hasTimeOfDay = false,
            rawDirection = "支出"
        )
        val preview = reconciler.preview(listOf(bankRow))
        assertTrue(preview.lines.single().superseded.isEmpty())
        reconciler.applyReconciliation(preview, LocalRuleCategoryClassifier(store))
        assertEquals(TransactionStatus.BOOKED, store.getTransactionById(linked.id)?.status)

        val wrongRefundProof = SourceEvidence(
            source = "BILL_IMPORT",
            platform = "WECHAT",
            order = "WX-R1",
            time = ts + 60_000L,
            amount = 1200L,
            merchant = "Cafe",
            last4 = "4321",
            channel = "微信",
            rawDirection = "支出",
            rowKey = "wx-r1"
        )
        val refundLinked = sampleTx(
            id = "repair-linked",
            accountId = cardId,
            type = TransactionType.REFUND,
            amountCents = 1200L,
            occurredAt = ts + 60_000L
        ).copy(
            mergedSources = "BILL_IMPORT",
            evidence = listOf(wrongRefundProof),
            syncVersion = 1L
        )
        store.upsertTransaction(refundLinked)
        accounting.applyBalanceEffect(refundLinked)
        val repair = HistoryRepair(store)
        val planBeforeLink = repair.scan()
        assertEquals(1, planBeforeLink.changes.size)
        store.schedules["p-rep"] = planFor(refundLinked, seriesId = "s-rep")
        val planAfterLink = repair.scan()
        assertTrue(planAfterLink.changes.isEmpty())
        assertTrue(runCatching { repair.apply(planBeforeLink) }.isFailure)
    }

    @Test
    fun hotfix02_fusionGuardsWeChatWithdrawalAndLinkedIdentity() = runBlocking {
        val (store, accounting, fusion) = newStore()
        val cardId = SeedData.ACC_CMB_DEBIT
        val otherCardId = SeedData.ACC_ICBC_DEBIT
        store.upsertAccount(store.getAccountById(cardId)!!.copy(cardLast4 = "1111"))
        store.upsertAccount(store.getAccountById(otherCardId)!!.copy(cardLast4 = "2222"))
        val ts = 1700000000000L
        val classifier = LocalRuleCategoryClassifier(store)

        // Case A: linked WECHAT_WITHDRAW transfer matched with same bank card merges evidence safely without breaking plan link
        val withdraw = TransactionEntity(
            id = "wd-1",
            type = TransactionType.TRANSFER,
            transferSubType = TransferSubType.WECHAT_WITHDRAW,
            status = TransactionStatus.BOOKED,
            title = "微信零钱提现",
            accountId = SeedData.ACC_WECHAT,
            targetAccountId = cardId,
            originalAmountCents = 10000L,
            baseAmountCents = 10000L,
            occurredAt = ts,
            mergedSources = DataSource.WECHAT_NOTIFY.name
        )
        store.upsertTransaction(withdraw)
        accounting.applyBalanceEffect(withdraw)
        store.schedules["p-wd"] = planFor(withdraw, seriesId = "s-wd")

        val bankIn = ParsedEvent(
            source = DataSource.CMB_APP,
            packageName = "cmb.pb",
            fingerprint = "fp-wd-in",
            direction = TransactionType.INCOME,
            originalAmountCents = 10000L,
            merchant = "财付通提现",
            cardLast4 = "1111",
            accountHint = "招商银行",
            occurredAt = ts + 10_000L,
            confidence = 95,
            rawTitle = "到账",
            rawContent = "微信零钱提现到账100元"
        )
        val outA = fusion.ingestParsedEvent(bankIn, classifier)
        assertTrue(outA is IngestionOutcome.Merged)
        assertEquals(cardId, store.getTransactionById(withdraw.id)?.targetAccountId)
        assertNotNull(store.attachedPlan(withdraw.id))

        // Case B: linked bank income must not be converted into WECHAT_WITHDRAW transfer
        val bankInc = sampleTx(
            id = "bank-inc",
            accountId = cardId,
            type = TransactionType.INCOME,
            amountCents = 20000L,
            occurredAt = ts + 100_000L
        ).copy(
            channel = "微信",
            mergedSources = DataSource.CMB_APP.name,
            evidence = listOf(
                SourceEvidence(
                    source = "CMB_APP",
                    platform = "CMB",
                    order = null,
                    time = ts + 100_000L,
                    amount = 20000L,
                    merchant = "财付通提现",
                    last4 = "1111",
                    channel = "微信"
                )
            )
        )
        store.upsertTransaction(bankInc)
        accounting.applyBalanceEffect(bankInc)
        store.schedules["p-bi"] = planFor(bankInc, seriesId = "s-bi")

        val wdEvent = ParsedEvent(
            source = DataSource.WECHAT_NOTIFY,
            packageName = "com.tencent.mm",
            fingerprint = "fp-wd-out",
            direction = TransactionType.TRANSFER,
            transferSubType = TransferSubType.WECHAT_WITHDRAW,
            originalAmountCents = 20000L,
            merchant = "微信零钱提现",
            cardLast4 = "1111",
            targetAccountHint = "招商银行",
            occurredAt = ts + 110_000L,
            confidence = 95,
            rawTitle = "提现",
            rawContent = "零钱提现200元"
        )
        val outB = fusion.ingestParsedEvent(wdEvent, classifier)
        assertTrue(outB is IngestionOutcome.Created)
        assertEquals(TransactionStatus.PENDING_REVIEW, (outB as IngestionOutcome.Created).transaction.status)
        assertEquals(TransactionType.INCOME, store.getTransactionById(bankInc.id)?.type)

        // Generic fusion must not change linked account when matching across accounts
        val linkedExp = sampleTx(id = "linked-exp", accountId = SeedData.ACC_ALIPAY, amountCents = 3000L, occurredAt = ts + 200_000L).copy(
            channel = "支付宝",
            reviewReason = ReviewReasonCodec.encode(ReviewReasonKind.SUSPECT_DUPLICATE_OR_CONFLICT),
            mergedSources = DataSource.ALIPAY_NOTIFY.name,
            evidence = listOf(
                SourceEvidence(
                    source = "ALIPAY_NOTIFY",
                    platform = "ALIPAY",
                    order = "SAME-ORD",
                    time = ts + 200_000L,
                    amount = 3000L,
                    merchant = "Coffee",
                    last4 = null,
                    channel = "支付宝"
                )
            )
        )
        store.upsertTransaction(linkedExp)
        accounting.applyBalanceEffect(linkedExp)
        store.schedules["p-exp"] = planFor(linkedExp, seriesId = "s-exp")

        val bankMatch = ParsedEvent(
            source = DataSource.CMB_APP,
            packageName = "cmb.pb",
            fingerprint = "fp-exp-bank",
            direction = TransactionType.EXPENSE,
            originalAmountCents = 3000L,
            merchant = "Coffee",
            cardLast4 = "1111",
            accountHint = "招商银行",
            externalOrderNo = "SAME-ORD",
            occurredAt = ts + 205_000L,
            confidence = 95,
            rawTitle = "消费",
            rawContent = "支付宝消费30元"
        )
        val outC = fusion.ingestParsedEvent(bankMatch, classifier)
        assertTrue(outC is IngestionOutcome.Created)
        assertEquals(TransactionStatus.PENDING_REVIEW, (outC as IngestionOutcome.Created).transaction.status)
        assertEquals(SeedData.ACC_ALIPAY, store.getTransactionById(linkedExp.id)?.accountId)

        // mergeTransactionsManually must reject changing linked tx identity (different account)
        val otherPending = sampleTx(
            id = "other-pending",
            accountId = cardId,
            status = TransactionStatus.PENDING_REVIEW,
            amountCents = 3000L,
            occurredAt = ts + 210_000L
        ).copy(reviewReason = ReviewReasonCodec.encode(ReviewReasonKind.SUSPECT_DUPLICATE_OR_CONFLICT))
        store.upsertTransaction(otherPending)
        assertNull(fusion.mergeTransactionsManually(linkedExp.id, otherPending.id))
    }

    @Test
    fun next05_crossLedgerFxMismatchAndSameDayCalibrationGuards() = runBlocking {
        val (store, accounting, fusion) = newStore()
        val ts = 1700000000000L

        val usdPlanDraft = sampleTx(
            id = "usd-plan",
            originalCurrency = "USD",
            amountCents = 1000L,
            baseAmountCents = 7200L,
            occurredAt = ts
        )
        val usdSameLedgerDiffBase = sampleTx(
            id = "usd-tx",
            originalCurrency = "USD",
            amountCents = 1000L,
            baseAmountCents = 7350L,
            occurredAt = ts + 3600_000L
        )
        val usdOtherLedger = usdSameLedgerDiffBase.copy(id = "usd-other", ledgerId = "other")
        val plan = Schedule(id = "p-usd", due = ts, draft = Json.encodeToString(usdPlanDraft), tags = "[]")

        assertFalse(usdPlanDraft.sameOriginalPayment(usdOtherLedger))
        assertTrue(usdPlanDraft.isFxBaseMismatchWith(usdSameLedgerDiffBase))
        val cands = plan.candidates(listOf(usdSameLedgerDiffBase, usdOtherLedger))
        assertEquals(listOf("usd-tx"), cands.map { it.id })

        // Same-day calibration guard on dateOnly pending confirmation and merge
        store.upsertCalibrationLog(
            BalanceCalibrationLogEntity(
                id = "cal-1",
                accountId = SeedData.ACC_CMB_DEBIT,
                expectedBalanceCents = 0L,
                reportedBalanceCents = 0L,
                deltaCents = 0L,
                resolved = true,
                source = DataSource.CMB_SMS,
                note = "cal",
                occurredAt = ts
            )
        )
        val dateOnlyPending = sampleTx(
            id = "do-pend",
            status = TransactionStatus.PENDING_REVIEW,
            amountCents = 1500L,
            occurredAt = ts,
            dateOnly = true
        )
        store.upsertTransaction(dateOnlyPending)

        val confirmRes = accounting.changeTransactionStatusChecked(dateOnlyPending.id, TransactionStatus.BOOKED)
        assertEquals(StatusChangeKind.BLOCKED_INVALID, confirmRes.kind)
        assertTrue(runCatching { accounting.confirmIndependent(dateOnlyPending.id, dateOnlyPending.accountId) }.isFailure)

        val dateOnlyMergeA = dateOnlyPending.copy(
            id = "do-merge-a",
            reviewReason = ReviewReasonCodec.encode(ReviewReasonKind.SUSPECT_DUPLICATE_OR_CONFLICT)
        )
        val dateOnlyMergeB = dateOnlyMergeA.copy(id = "do-merge-b")
        store.upsertTransaction(dateOnlyMergeA)
        store.upsertTransaction(dateOnlyMergeB)
        assertNull(fusion.mergeTransactionsManually(dateOnlyMergeA.id, dateOnlyMergeB.id))
    }

    @Test
    fun next06_maskingAndSessionPrivacyState() {
        val masked = maskEmbeddedMoney("支出 ¥12.34，退回 -¥5.00，余额 100.50 元，海外 $19.99，共 2 笔", hideAmounts = true)
        assertFalse(masked.contains("12.34"))
        assertFalse(masked.contains("5.00"))
        assertFalse(masked.contains("100.50"))
        assertFalse(masked.contains("19.99"))
        assertTrue(masked.contains("共 2 笔"))
        assertEquals("原始 ¥12.34", maskEmbeddedMoney("原始 ¥12.34", hideAmounts = false))

        val preview = MergeImpactPreview(
            caseKind = MergeCaseKind.B_BOOK_ONCE,
            primaryButtonLabel = "合并并入账 ¥12.34",
            explanation = "入账 ¥12.34"
        )
        assertEquals("合并并入账", preview.actionLabel(hideAmounts = true))
        assertEquals("合并并入账 ¥12.34", preview.actionLabel(hideAmounts = false))

        val privacy = SessionPrivacyState()
        assertFalse(privacy.hideAmounts.value)
        privacy.toggle()
        assertTrue(privacy.hideAmounts.value)
        privacy.setHidden(false)
        assertFalse(privacy.hideAmounts.value)
    }
}
