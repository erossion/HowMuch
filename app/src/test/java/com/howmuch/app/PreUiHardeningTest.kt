package com.howmuch.app

import com.howmuch.app.data.local.PortableLedger
import com.howmuch.app.data.local.SeedData
import com.howmuch.app.data.local.entity.BalanceCalibrationLogEntity
import com.howmuch.app.data.local.entity.LEGACY_TRANSFER_REVIEW
import com.howmuch.app.data.local.entity.SourceEvidence
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.engine.AccountingEngine
import com.howmuch.app.domain.engine.BillImportReconciler
import com.howmuch.app.domain.engine.BookTime
import com.howmuch.app.domain.engine.bookTime
import com.howmuch.app.domain.engine.DeduplicationFusionEngine
import com.howmuch.app.domain.engine.DuplicateDetector
import com.howmuch.app.domain.engine.FEE_REVIEW
import com.howmuch.app.domain.engine.ImportedBillRow
import com.howmuch.app.domain.engine.LocalRuleCategoryClassifier
import com.howmuch.app.domain.engine.NEEDS_ACCOUNT
import com.howmuch.app.domain.engine.TransactionSaveResult
import com.howmuch.app.domain.engine.executeSafeTransactionSave
import com.howmuch.app.domain.engine.retime
import com.howmuch.app.domain.engine.statementPair
import com.howmuch.app.domain.engine.unknownAccount
import com.howmuch.app.domain.interfaces.AccountingStore
import com.howmuch.app.domain.model.DataSource
import com.howmuch.app.domain.model.ImportProblemKind
import com.howmuch.app.domain.model.ReviewReasonCodec
import com.howmuch.app.domain.model.ReviewReasonKind
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.domain.model.TransferSubType
import com.howmuch.app.domain.model.hasReviewReason
import com.howmuch.app.domain.model.isDuplicateConflictReview
import com.howmuch.app.domain.model.isLegacyTransferReview
import com.howmuch.app.domain.model.isMergeableDuplicateReview
import com.howmuch.app.domain.model.reviewDisplayText
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PreUiHardeningTest {

    // Base synthetic timestamp: 2026-03-15 10:00:00 CST (UTC+8)
    private val baseTimeMs = 1773540000000L
    private val dayMs = 86_400_000L

    @Test
    fun reviewReasonCodecParsesAllLegacyChineseStringsAndV1Codes() {
        val exactLegacy = listOf(
            NEEDS_ACCOUNT to ReviewReasonKind.NEEDS_ACCOUNT,
            "待核对还款双方" to ReviewReasonKind.REPAY_PARTIES,
            "请选择转出和转入账户" to ReviewReasonKind.TRANSFER_ACCOUNTS_MISSING,
            "请核实金额和方向" to ReviewReasonKind.AMOUNT_OR_DIRECTION,
            "请核实实际结算额" to ReviewReasonKind.SETTLEMENT_AMOUNT,
            "可能重复或金额不符，请核对来源" to ReviewReasonKind.POSSIBLE_DUPLICATE_OR_MISMATCH,
            "疑似重复或凭据冲突" to ReviewReasonKind.SUSPECT_DUPLICATE_OR_CONFLICT,
            "拆分来源，请核实是否独立记账" to ReviewReasonKind.SPLIT_SOURCE,
            "请核对合并凭据" to ReviewReasonKind.MERGE_EVIDENCE,
            FEE_REVIEW to ReviewReasonKind.WITHDRAWAL_FEE,
            "当日先后未知" to ReviewReasonKind.SAME_DAY_ORDER_UNKNOWN,
            "金额无效" to ReviewReasonKind.INVALID_AMOUNT,
            LEGACY_TRANSFER_REVIEW to ReviewReasonKind.LEGACY_TRANSFER
        )

        for ((legacy, expectedKind) in exactLegacy) {
            val parsedLegacy = requireNotNull(ReviewReasonCodec.parse(legacy))
            assertEquals(expectedKind, parsedLegacy.kind)
            assertEquals(legacy, ReviewReasonCodec.displayText(legacy))

            val encoded = ReviewReasonCodec.encode(expectedKind)
            assertTrue(encoded.startsWith(ReviewReasonCodec.PREFIX))
            val parsedV1 = requireNotNull(ReviewReasonCodec.parse(encoded))
            assertEquals(expectedKind, parsedV1.kind)
            assertEquals(legacy, ReviewReasonCodec.displayText(encoded))
        }

        // Legacy refund excess variants with currency prefixes, commas, decimals, and 元 suffix
        val refundVariants = listOf(
            "退款超出可抵扣额 ¥1,234.56，请核对原单" to 123456L,
            "退款超出可抵扣额 ￥12.5，请核对原单" to 1250L,
            "退款超出可抵扣额 RMB 88.00元，请核对原单" to 8800L,
            "退款超出可抵扣额 CNY100，请核对原单" to 10000L,
            "退款超出可抵扣额 0.05元，请核对原单" to 5L
        )
        for ((text, expectedCents) in refundVariants) {
            val parsed = requireNotNull(ReviewReasonCodec.parse(text))
            assertEquals(ReviewReasonKind.REFUND_EXCEEDS_DEDUCTIBLE, parsed.kind)
            assertEquals(expectedCents, parsed.excessCents)
        }
        val encodedRefund = ReviewReasonCodec.encode(ReviewReasonKind.REFUND_EXCEEDS_DEDUCTIBLE, 123456L)
        assertEquals("hmr:v1:REFUND_EXCEEDS_DEDUCTIBLE:123456", encodedRefund)
        assertEquals(
            "退款超出可抵扣额 ¥1,234.56，请核对原单",
            ReviewReasonCodec.displayText(encodedRefund)
        )

        // Unknown / invalid / blank handling
        val unknownTx = TransactionEntity(
            type = TransactionType.EXPENSE,
            title = "模拟",
            originalAmountCents = 100,
            baseAmountCents = 100,
            accountId = SeedData.ACC_CMB_DEBIT,
            occurredAt = baseTimeMs,
            reviewReason = "未来的自定义复核提示"
        )
        assertTrue(unknownTx.hasReviewReason)
        assertEquals(ReviewReasonKind.UNKNOWN, ReviewReasonCodec.parse(unknownTx.reviewReason)?.kind)
        assertEquals("未来的自定义复核提示", unknownTx.reviewDisplayText)
        assertEquals(ReviewReasonKind.UNKNOWN, ReviewReasonCodec.parse("hmr:v1:NO_SUCH_KIND")?.kind)
        assertEquals(ReviewReasonKind.UNKNOWN, ReviewReasonCodec.parse("hmr:v1:REFUND_EXCEEDS_DEDUCTIBLE:bad")?.kind)
        assertNull(ReviewReasonCodec.parse(null))
        assertNull(ReviewReasonCodec.parse("   "))
        assertEquals("张三 (微信红包)", ReviewReasonCodec.stripPendingAmountPrefix("待补金额 · 张三 (微信红包)", "默认"))
        assertEquals("默认", ReviewReasonCodec.stripPendingAmountPrefix("待补金额 ·   ", "默认"))
    }

    @Test
    fun statementPairVsManualMergeSemanticSplit() = runBlocking {
        val bankProof = SourceEvidence("BILL_IMPORT", "CMB", null, baseTimeMs, 1000, "模拟商户", "4321", null, dateOnly = true, rowKey = "b1")
        val payProof = SourceEvidence("ALIPAY_NOTIFY", "ALIPAY", "ORD-1", baseTimeMs + 60_000L, 1000, "模拟商户", "4321", "支付宝", dateOnly = false)
        val bank = TransactionEntity(
            id = "bank",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.BOOKED,
            title = "招行消费",
            originalAmountCents = 1000,
            baseAmountCents = 1000,
            accountId = SeedData.ACC_CMB_DEBIT,
            occurredAt = baseTimeMs,
            dateOnly = true,
            evidence = listOf(bankProof)
        )
        val suspectLegacy = TransactionEntity(
            id = "pay-legacy",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.PENDING_REVIEW,
            reviewReason = "疑似重复或凭据冲突",
            title = "模拟商户",
            originalAmountCents = 1000,
            baseAmountCents = 1000,
            accountId = SeedData.ACC_CMB_DEBIT,
            occurredAt = baseTimeMs + 60_000L,
            evidence = listOf(payProof)
        )
        val suspectV1 = suspectLegacy.copy(
            id = "pay-v1",
            reviewReason = ReviewReasonCodec.encode(ReviewReasonKind.SUSPECT_DUPLICATE_OR_CONFLICT)
        )
        val possible = suspectLegacy.copy(
            id = "pay-possible",
            reviewReason = ReviewReasonCodec.encode(ReviewReasonKind.POSSIBLE_DUPLICATE_OR_MISMATCH)
        )

        assertTrue(statementPair(bank, suspectLegacy))
        assertTrue(statementPair(bank, suspectV1))
        assertFalse(statementPair(bank, possible))
        assertTrue(suspectV1.isDuplicateConflictReview)
        assertTrue(suspectV1.isMergeableDuplicateReview)
        assertFalse(possible.isDuplicateConflictReview)
        assertTrue(possible.isMergeableDuplicateReview)

        // Manual merge allows BOTH SUSPECT_DUPLICATE_OR_CONFLICT and POSSIBLE_DUPLICATE_OR_MISMATCH
        val store1 = InMemoryAccountingStore()
        val engine1 = AccountingEngine(store1)
        val fusion1 = DeduplicationFusionEngine(store1, engine1)
        store1.upsertTransaction(bank)
        engine1.applyBalanceEffect(bank)
        store1.upsertTransaction(suspectV1)
        val merged1 = fusion1.mergeTransactionsManually(bank.id, suspectV1.id)
        assertNotNull(merged1)
        assertEquals(TransactionStatus.BOOKED, merged1!!.status)

        val store2 = InMemoryAccountingStore()
        val engine2 = AccountingEngine(store2)
        val fusion2 = DeduplicationFusionEngine(store2, engine2)
        store2.upsertTransaction(bank)
        engine2.applyBalanceEffect(bank)
        store2.upsertTransaction(possible)
        val merged2 = fusion2.mergeTransactionsManually(bank.id, possible.id)
        assertNotNull(merged2)
        assertEquals(TransactionStatus.BOOKED, merged2!!.status)
    }

    @Test
    fun billImportReconcilerSetsExactProblemKinds() = runBlocking {
        val store = InMemoryAccountingStore()
        store.upsertAccount(store.getAccountById(SeedData.ACC_CMB_DEBIT)!!.copy(cardLast4 = "4321"))
        val engine = AccountingEngine(store)
        val reconciler = BillImportReconciler(store, engine)

        // Seed existing booked tx for DUPLICATE_OR_CONFLICT and calibration log for SAME_DAY_ORDER_UNKNOWN
        val dupTx = TransactionEntity(
            id = "existing-dup",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.BOOKED,
            title = "模拟咖啡",
            merchant = "另一商户",
            originalAmountCents = 2500,
            baseAmountCents = 2500,
            accountId = SeedData.ACC_CMB_DEBIT,
            occurredAt = baseTimeMs,
            channel = "微信"
        )
        store.upsertTransaction(dupTx)
        engine.applyBalanceEffect(dupTx)
        store.upsertCalibrationLog(
            BalanceCalibrationLogEntity(
                accountId = SeedData.ACC_CMB_DEBIT,
                expectedBalanceCents = 0L,
                reportedBalanceCents = 0L,
                deltaCents = 0L,
                source = DataSource.MANUAL,
                note = "同日校准",
                occurredAt = baseTimeMs + 2 * dayMs
            )
        )

        val rows = listOf(
            ImportedBillRow("微信账单", baseTimeMs, TransactionType.EXPENSE, 0L, "零额", "", "招商银行储蓄卡(4321)", "O0", "4321"),
            ImportedBillRow("微信账单", baseTimeMs, TransactionType.EXPENSE, 1200L, "未知卡", "", "未知银行储蓄卡(9999)", "O1", "9999"),
            ImportedBillRow("微信账单", baseTimeMs + 60_000L, TransactionType.EXPENSE, 2500L, "模拟咖啡", "", "招商银行储蓄卡(4321)", "O2", "4321"),
            ImportedBillRow("支付宝账单", baseTimeMs, TransactionType.TRANSFER, 3000L, "转账", "", "招商银行储蓄卡(4321)", "O3", "4321"),
            ImportedBillRow("微信账单", baseTimeMs, TransactionType.TRANSFER, 10000L, "零钱提现", "", "招商银行储蓄卡(4321)", "O4", "4321", business = "零钱提现", feeCents = 100L),
            ImportedBillRow("招商银行账单", baseTimeMs + 2 * dayMs, TransactionType.EXPENSE, 4500L, "纯日期消费", "", "招商银行储蓄卡(4321)", null, "4321", hasTimeOfDay = false)
        )
        val preview = reconciler.preview(rows)
        assertEquals(ImportProblemKind.INVALID_AMOUNT, preview.lines[0].problemKind)
        assertEquals(ImportProblemKind.NEEDS_ACCOUNT, preview.lines[1].problemKind)
        assertEquals(ImportProblemKind.DUPLICATE_OR_CONFLICT, preview.lines[2].problemKind)
        assertEquals(ImportProblemKind.TRANSFER_ACCOUNTS_MISSING, preview.lines[3].problemKind)
        assertEquals(ImportProblemKind.WITHDRAWAL_FEE, preview.lines[4].problemKind)
        assertEquals(ImportProblemKind.SAME_DAY_ORDER_UNKNOWN, preview.lines[5].problemKind)
        assertTrue(preview.lines.all { it.problem!!.startsWith(ReviewReasonCodec.PREFIX) })
    }

    @Test
    fun safeTransactionSaveHandlesConflictValidationAndAtomicRollback() = runBlocking {
        val store = InMemoryAccountingStore()
        val cmb = store.getAccountById(SeedData.ACC_CMB_DEBIT)!!.copy(balanceCents = 100_000L)
        val icbc = store.getAccountById(SeedData.ACC_ICBC_DEBIT)!!.copy(balanceCents = 50_000L)
        store.upsertAccount(cmb)
        store.upsertAccount(icbc)
        val engine = AccountingEngine(store)

        val transfer = TransactionEntity(
            id = "tr-1",
            type = TransactionType.TRANSFER,
            status = TransactionStatus.BOOKED,
            title = "模拟转账",
            originalAmountCents = 10_000L,
            baseAmountCents = 10_000L,
            accountId = cmb.id,
            targetAccountId = icbc.id,
            occurredAt = baseTimeMs,
            mergedSources = "MANUAL",
            syncVersion = 2L
        )
        val fee = TransactionEntity(
            id = "fee-1",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.BOOKED,
            title = "模拟手续费",
            originalAmountCents = 100L,
            baseAmountCents = 100L,
            accountId = cmb.id,
            categoryId = SeedData.CAT_EXPENSE_FEE,
            relatedTransactionId = transfer.id,
            occurredAt = baseTimeMs,
            syncVersion = 1L
        )
        store.upsertTransaction(transfer)
        store.upsertTransaction(fee)
        engine.applyBalanceEffect(transfer)
        engine.applyBalanceEffect(fee)
        val cmbBefore = store.getAccountById(cmb.id)!!.balanceCents
        val icbcBefore = store.getAccountById(icbc.id)!!.balanceCents
        val entriesBefore = store.entries(transfer.id)

        // 1. Version conflict leaves balances/entries intact and returns latest
        val conflict = executeSafeTransactionSave(
            store = store,
            accountingEngine = engine,
            txId = transfer.id,
            newType = TransactionType.TRANSFER,
            newTitle = "冲突草稿",
            newCategoryId = null,
            newAccountId = cmb.id,
            newTargetAccountId = icbc.id,
            newUserNote = "unsaved note",
            newTagIds = emptyList(),
            learnMerchant = false,
            expectedVersion = 1L
        )
        assertTrue(conflict is TransactionSaveResult.Conflict)
        assertEquals(2L, (conflict as TransactionSaveResult.Conflict).latest?.syncVersion)
        assertEquals(cmbBefore, store.getAccountById(cmb.id)!!.balanceCents)
        assertEquals(entriesBefore, store.entries(transfer.id))

        // 2. Retiming a linked fee fails validation BEFORE reversing balance
        val feeValidation = executeSafeTransactionSave(
            store = store,
            accountingEngine = engine,
            txId = fee.id,
            newType = TransactionType.EXPENSE,
            newTitle = fee.title,
            newCategoryId = fee.categoryId,
            newAccountId = fee.accountId,
            newTargetAccountId = null,
            newUserNote = "",
            newTagIds = emptyList(),
            learnMerchant = false,
            expectedVersion = fee.syncVersion,
            time = fee.bookTime().shift(-1, 0)
        )
        assertTrue(feeValidation is TransactionSaveResult.ValidationError)
        assertEquals(cmbBefore, store.getAccountById(cmb.id)!!.balanceCents)
        assertEquals(fee.postings(), store.entries(fee.id))

        // 3. Invalid transfer target fails validation BEFORE reversing balance
        val badTransfer = executeSafeTransactionSave(
            store = store,
            accountingEngine = engine,
            txId = transfer.id,
            newType = TransactionType.TRANSFER,
            newTitle = transfer.title,
            newCategoryId = null,
            newAccountId = cmb.id,
            newTargetAccountId = cmb.id,
            newUserNote = "",
            newTagIds = emptyList(),
            learnMerchant = false,
            expectedVersion = transfer.syncVersion
        )
        assertTrue(badTransfer is TransactionSaveResult.ValidationError)
        assertEquals(cmbBefore, store.getAccountById(cmb.id)!!.balanceCents)
        assertEquals(icbcBefore, store.getAccountById(icbc.id)!!.balanceCents)

        // 4. Same-day dateOnly calibration conflict on source account fails validation without reversing
        val calDayMs = baseTimeMs + 5 * dayMs
        store.upsertCalibrationLog(
            BalanceCalibrationLogEntity(
                accountId = cmb.id,
                expectedBalanceCents = cmbBefore,
                reportedBalanceCents = cmbBefore,
                deltaCents = 0L,
                source = DataSource.MANUAL,
                note = "源账户校准",
                occurredAt = calDayMs
            )
        )
        val calValidation = executeSafeTransactionSave(
            store = store,
            accountingEngine = engine,
            txId = transfer.id,
            newType = TransactionType.TRANSFER,
            newTitle = transfer.title,
            newCategoryId = null,
            newAccountId = cmb.id,
            newTargetAccountId = icbc.id,
            newUserNote = "",
            newTagIds = emptyList(),
            learnMerchant = false,
            expectedVersion = transfer.syncVersion,
            time = BookTime(calDayMs, dayOnly = true)
        )
        assertTrue(calValidation is TransactionSaveResult.ValidationError)
        assertEquals(cmbBefore, store.getAccountById(cmb.id)!!.balanceCents)
        assertEquals(entriesBefore, store.entries(transfer.id))

        // 5. Converting TRANSFER to EXPENSE ignores calibration on stale previous target account
        val staleTargetCalDayMs = baseTimeMs + 9 * dayMs
        store.upsertCalibrationLog(
            BalanceCalibrationLogEntity(
                accountId = icbc.id,
                expectedBalanceCents = icbcBefore,
                reportedBalanceCents = icbcBefore,
                deltaCents = 0L,
                source = DataSource.MANUAL,
                note = "旧转入账户校准",
                occurredAt = staleTargetCalDayMs
            )
        )
        val converted = executeSafeTransactionSave(
            store = store,
            accountingEngine = engine,
            txId = transfer.id,
            newType = TransactionType.EXPENSE,
            newTitle = "改为支出",
            newCategoryId = SeedData.CAT_EXPENSE_UNCATEGORIZED,
            newAccountId = cmb.id,
            newTargetAccountId = icbc.id, // stale target passed from UI must be ignored
            newUserNote = "ok",
            newTagIds = emptyList(),
            learnMerchant = false,
            expectedVersion = transfer.syncVersion,
            time = BookTime(staleTargetCalDayMs, dayOnly = true)
        )
        assertTrue(converted is TransactionSaveResult.Success)
        assertNull((converted as TransactionSaveResult.Success).updated.targetAccountId)
        val cmbAfterConvert = store.getAccountById(cmb.id)!!.balanceCents
        val entriesAfterConvert = store.entries(transfer.id)

        // 6. Write failure inside store.atomic rolls back balance, entries, and tx
        val failingStore = object : AccountingStore by store {
            override suspend fun setTransactionTags(txId: String, tagIds: List<String>) {
                error("disk fault")
            }
        }
        val failure = executeSafeTransactionSave(
            store = failingStore,
            accountingEngine = AccountingEngine(failingStore),
            txId = transfer.id,
            newType = TransactionType.EXPENSE,
            newTitle = "会失败的编辑",
            newCategoryId = SeedData.CAT_EXPENSE_UNCATEGORIZED,
            newAccountId = cmb.id,
            newTargetAccountId = null,
            newUserNote = "should rollback",
            newTagIds = listOf("t1"),
            learnMerchant = false,
            expectedVersion = converted.updated.syncVersion
        )
        assertTrue(failure is TransactionSaveResult.Failure)
        assertEquals(cmbAfterConvert, store.getAccountById(cmb.id)!!.balanceCents)
        assertEquals(entriesAfterConvert, store.entries(transfer.id))
        assertEquals("改为支出", store.getTransactionById(transfer.id)!!.title)
    }

    @Test
    fun duplicateDetectorRecallsRetimedPairsWithoutDestinationFalsePositivesAndReimportIsIdempotent() = runBlocking {
        val originTime = baseTimeMs
        val proofA = SourceEvidence("ALIPAY_NOTIFY", "ALIPAY", null, originTime, 8800, "模拟商超", "4321", "支付宝")
        val proofB = SourceEvidence("BILL_IMPORT", "CMB", null, originTime + 120_000L, 8800, "模拟商超", "4321", null, dateOnly = true, rowKey = "cmb-1")

        val baseA = TransactionEntity(
            id = "a",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.BOOKED,
            title = "模拟商超",
            merchant = "模拟商超",
            originalAmountCents = 8800,
            baseAmountCents = 8800,
            accountId = SeedData.ACC_CMB_DEBIT,
            occurredAt = originTime,
            mergedSources = "ALIPAY_NOTIFY",
            evidence = listOf(proofA)
        )
        val baseB = TransactionEntity(
            id = "b",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.PENDING_REVIEW,
            reviewReason = ReviewReasonCodec.encode(ReviewReasonKind.SUSPECT_DUPLICATE_OR_CONFLICT),
            title = "招行消费",
            merchant = "模拟商超",
            originalAmountCents = 8800,
            baseAmountCents = 8800,
            accountId = SeedData.ACC_CMB_DEBIT,
            occurredAt = originTime + 120_000L,
            dateOnly = true,
            evidence = listOf(proofB)
        )

        // Single-side cross-month retime
        val retimedA = baseA.retime(baseA.bookTime().shift(-65, 0))
        val destUnrelated = TransactionEntity(
            id = "dest-unrelated",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.BOOKED,
            title = "目标月无关支出",
            originalAmountCents = 8800,
            baseAmountCents = 8800,
            accountId = SeedData.ACC_CMB_DEBIT,
            mergedSources = "ALIPAY_NOTIFY",
            occurredAt = retimedA.occurredAt + 20 * 60_000L
        )
        val singleResult = DuplicateDetector.detectSuspects(listOf(retimedA, baseB, destUnrelated))
        assertEquals(1, singleResult.size)
        val singlePair = singleResult.single()
        assertEquals(setOf("a", "b"), setOf(singlePair.primary.id, singlePair.duplicate.id))
        assertFalse(singlePair.highConfidence)
        assertEquals("原来源时间同额，改期后请人工复查", singlePair.reason)
        assertTrue(singlePair.alternatives.isEmpty())

        // Both-side cross-month retime
        val retimedB = baseB.retime(baseB.bookTime().shift(40, 0))
        val bothResult = DuplicateDetector.detectSuspects(listOf(retimedA, retimedB, destUnrelated))
        assertEquals(1, bothResult.size)
        assertEquals(setOf("a", "b"), setOf(bothResult.single().primary.id, bothResult.single().duplicate.id))
        assertFalse(bothResult.single().highConfidence)

        // Respects keepBoth, dismissedPairKeys, and conflicting same-platform order
        val keptA = DuplicateDetector.keepBoth(retimedA, retimedB)
        assertTrue(DuplicateDetector.detectSuspects(listOf(keptA, retimedB)).isEmpty())
        assertTrue(
            DuplicateDetector.detectSuspects(
                listOf(retimedA, retimedB),
                dismissedPairKeys = setOf(DuplicateDetector.pairKeyFor(retimedA.id, retimedB.id))
            ).isEmpty()
        )
        val conflictA = retimedA.copy(evidence = listOf(proofA.copy(order = "ORD-1")))
        val conflictB = retimedB.copy(evidence = listOf(proofA.copy(order = "ORD-2", time = originTime + 120_000L)))
        assertTrue(DuplicateDetector.detectSuspects(listOf(conflictA, conflictB)).isEmpty())

        // Re-importing the same bill row after retiming produces 0 new rows
        val store = InMemoryAccountingStore()
        store.upsertAccount(store.getAccountById(SeedData.ACC_CMB_DEBIT)!!.copy(cardLast4 = "4321"))
        val engine = AccountingEngine(store)
        val reconciler = BillImportReconciler(store, engine)
        val billRow = ImportedBillRow(
            sourceLabel = "支付宝账单",
            occurredAt = originTime,
            type = TransactionType.EXPENSE,
            amountCents = 6600L,
            merchant = "模拟书店",
            description = "",
            paymentMethod = "招商银行储蓄卡(4321)",
            externalOrderNo = "ALI-RETIME-1",
            cardLast4 = "4321"
        )
        val firstPreview = reconciler.preview(listOf(billRow), digest = "digest-retime")
        assertEquals(0 to 1, reconciler.applyReconciliation(firstPreview, LocalRuleCategoryClassifier(store)))
        val imported = store.getAllTransactions().single()
        store.upsertTransaction(imported.retime(imported.bookTime().shift(-60, 0)))
        val secondPreview = reconciler.preview(listOf(billRow), digest = "digest-retime")
        assertTrue(secondPreview.missing.isEmpty())
        assertTrue(secondPreview.lines.single().replay)
        assertEquals(0 to 0, reconciler.applyReconciliation(secondPreview, LocalRuleCategoryClassifier(store)))
    }

    @Test
    fun portableLedgerFrozenSchemasMatchRoomJsonAssets() {
        val json = Json
        for (version in listOf(5, 6, 7)) {
            val file = File("schemas/com.howmuch.app.data.local.HowMuchDatabase/$version.json")
                .takeIf { it.exists() }
                ?: File("app/schemas/com.howmuch.app.data.local.HowMuchDatabase/$version.json")
            assertTrue("Missing schema file for v$version at ${file.path}", file.isFile)
            val root = json.parseToJsonElement(file.readText()).jsonObject
            val entities = root.getValue("database").jsonObject.getValue("entities").jsonArray
            val jsonTables = entities.associate { el ->
                val obj = el.jsonObject
                val table = obj.getValue("tableName").jsonPrimitive.content
                val cols = obj.getValue("fields").jsonArray.map { f ->
                    f.jsonObject.getValue("columnName").jsonPrimitive.content
                }.sorted()
                table to cols
            }
            val frozen = PortableLedger.schemaFor(version)
            for ((table, cols) in frozen) {
                assertEquals("Schema mismatch for v$version.$table", jsonTables[table], cols)
            }
        }
    }
}
