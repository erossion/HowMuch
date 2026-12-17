package com.howmuch.app

import com.howmuch.app.data.local.SeedData
import com.howmuch.app.data.local.entity.AccountEntity
import com.howmuch.app.data.local.entity.BudgetEntity
import com.howmuch.app.data.local.entity.RawEventEntity
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.engine.AccountingEngine
import com.howmuch.app.domain.engine.BillImportReconciler
import com.howmuch.app.domain.engine.BudgetCycleCalculator
import com.howmuch.app.domain.engine.CsvBillParser
import com.howmuch.app.domain.engine.DeduplicationFusionEngine
import com.howmuch.app.domain.engine.DuplicateDetector
import com.howmuch.app.domain.engine.ImportedBillRow
import com.howmuch.app.domain.engine.IngestionOutcome
import com.howmuch.app.domain.engine.LocalRuleCategoryClassifier
import com.howmuch.app.domain.engine.RuleParserEngine
import com.howmuch.app.domain.model.AccountType
import com.howmuch.app.domain.model.DataSource
import com.howmuch.app.domain.model.RawEventInput
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.domain.model.TransferSubType
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.time.ZoneId
import java.util.Locale
import java.util.TimeZone

class DuplicateDetectorAndV12Test {

    private fun cnTime(str: String): Long =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).apply {
            timeZone = TimeZone.getTimeZone("Asia/Shanghai")
        }.parse(str)!!.time

    @Test
    fun dateOnlyBankAndTimedWeChatOnSameChinaDayNeedReviewAndKeepTimedPrimary() {
        val tDateOnly = cnTime("2026-12-16 00:00:00")
        val tTimed = cnTime("2026-12-16 21:30:00")

        val dateOnlyBank = TransactionEntity(
            id = "tx_bank_date_only",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.BOOKED,
            title = "招商银行快捷支付",
            originalAmountCents = 4500L,
            baseAmountCents = 4500L,
            accountId = SeedData.ACC_CMB_DEBIT,
            categoryId = "cat_exp_food",
            autoNote = "来源: 招商银行账单补录 | 纯日期流水(无时分秒)",
            occurredAt = tDateOnly,
            sourceCount = 1,
            mergedSources = DataSource.BILL_IMPORT.name,
            createdAt = 1_700_000_000_000L,
            updatedAt = 1_700_000_000_000L
        )
        val timedWeChat = TransactionEntity(
            id = "tx_wx_timed",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.BOOKED,
            title = "喜茶",
            originalAmountCents = 4500L,
            baseAmountCents = 4500L,
            accountId = SeedData.ACC_CMB_DEBIT,
            categoryId = "cat_exp_food",
            merchant = "喜茶",
            autoNote = "来源: 微信通知",
            occurredAt = tTimed,
            sourceCount = 1,
            mergedSources = DataSource.WECHAT_NOTIFY.name,
            createdAt = 1_700_000_010_000L,
            updatedAt = 1_700_000_010_000L
        )

        val suspects = DuplicateDetector.detectSuspects(listOf(dateOnlyBank, timedWeChat))
        assertEquals(1, suspects.size)
        val group = suspects.first()
        assertFalse(group.highConfidence)
        assertTrue(group.reason.contains("同日"))
        assertEquals("tx_wx_timed", group.primary.id)
        assertEquals("tx_bank_date_only", group.duplicate.id)
    }

    @Test
    fun detectsCrossSource2hSameSource10mTPlus1AndExcludesDismissed() {
        val baseTime = cnTime("2026-12-16 14:00:00")

        // Cross-source proximity alone is not a strong match
        val crossA = TransactionEntity(
            id = "cross_a",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.BOOKED,
            title = "肯德基",
            originalAmountCents = 3200L,
            baseAmountCents = 3200L,
            accountId = SeedData.ACC_ALIPAY,
            merchant = "肯德基",
            occurredAt = baseTime,
            mergedSources = DataSource.ALIPAY_NOTIFY.name
        )
        val crossB = crossA.copy(
            id = "cross_b",
            title = "招商银行消费",
            merchant = null,
            occurredAt = baseTime + 90 * 60_000L,
            mergedSources = DataSource.CMB_APP.name
        )

        // Same source within 10m (> 60s -> highConfidence = false)
        val sameA = TransactionEntity(
            id = "same_a",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.BOOKED,
            title = "美团",
            originalAmountCents = 1990L,
            baseAmountCents = 1990L,
            accountId = SeedData.ACC_WECHAT,
            merchant = "美团",
            occurredAt = baseTime,
            mergedSources = DataSource.WECHAT_NOTIFY.name
        )
        val sameB = sameA.copy(
            id = "same_b",
            occurredAt = baseTime + 5 * 60_000L
        )

        // T+1 cross-day bank bill within 36h -> highConfidence = false
        val tPlus1Wx = TransactionEntity(
            id = "t1_wx",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.BOOKED,
            title = "星巴克",
            originalAmountCents = 3800L,
            baseAmountCents = 3800L,
            accountId = SeedData.ACC_CMB_DEBIT,
            merchant = "星巴克",
            occurredAt = cnTime("2026-12-15 23:30:00"),
            mergedSources = DataSource.WECHAT_NOTIFY.name
        )
        val tPlus1Bank = tPlus1Wx.copy(
            id = "t1_bank",
            title = "招行入账",
            merchant = null,
            occurredAt = cnTime("2026-12-16 09:00:00"),
            autoNote = "来源: 招商银行账单补录 | 纯日期流水(无时分秒)",
            mergedSources = DataSource.BILL_IMPORT.name
        )

        val all = listOf(crossA, crossB, sameA, sameB, tPlus1Wx, tPlus1Bank)
        val suspects = DuplicateDetector.detectSuspects(all)
        assertEquals(3, suspects.size)

        val crossGroup = suspects.first { it.pairKey == DuplicateDetector.pairKeyFor("cross_a", "cross_b") }
        assertFalse(crossGroup.highConfidence)

        val sameGroup = suspects.first { it.pairKey == DuplicateDetector.pairKeyFor("same_a", "same_b") }
        assertFalse(sameGroup.highConfidence)
        assertTrue(sameGroup.reason.contains("10分钟"))

        val t1Group = suspects.first { it.pairKey == DuplicateDetector.pairKeyFor("t1_wx", "t1_bank") }
        assertFalse(t1Group.highConfidence)
        assertTrue(t1Group.reason.contains("T+1"))

        val afterDismiss = DuplicateDetector.detectSuspects(all, dismissedPairKeys = setOf(t1Group.pairKey))
        assertEquals(2, afterDismiss.size)
        assertTrue(afterDismiss.none { it.pairKey == t1Group.pairKey })
    }

    @Test
    fun flagsDateOnlyCmbBillAndTimedWeChatInBothDirections() = runTest {
        val timedAt = cnTime("2024-01-23 21:30:00")
        val cmbCsv = """
            记账日期,货币,交易金额,联机余额,交易摘要,对手信息,客户摘要
            2024-01-23,CNY,-10.14,"1,218.24",快捷支付,抖音电商商家888888888,抖音支付-抖音电商商家
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val cmbRows = CsvBillParser.parseRows(cmbCsv, isXlsx = false)
        assertEquals(1, cmbRows.size)
        assertFalse(cmbRows.first().hasTimeOfDay)
        assertEquals(1014L, cmbRows.first().amountCents)

        // Direction A: timed WeChat already booked -> date-only CMB CSV matches 1-to-1
        val storeA = InMemoryAccountingStore()
        storeA.upsertTransaction(
            TransactionEntity(
                id = "tx_wx_2130",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.BOOKED,
                title = "抖音电商商家",
                originalAmountCents = 1014L,
                baseAmountCents = 1014L,
                accountId = SeedData.ACC_CMB_DEBIT,
                categoryId = "cat_exp_shopping",
                merchant = "抖音电商商家",
                occurredAt = timedAt,
                mergedSources = DataSource.WECHAT_NOTIFY.name
            )
        )
        val reconcilerA = BillImportReconciler(storeA, AccountingEngine(storeA))
        val previewA = reconcilerA.preview(cmbRows)
        assertEquals(0, previewA.matched.size)
        assertEquals(1, previewA.missing.size)
        assertNotNull(previewA.lines.single().problem)

        // Direction B: CMB date-only imported first -> timed WeChat bill row upgrades timestamp & removes date-only tag
        val storeB = InMemoryAccountingStore()
        val accountingB = AccountingEngine(storeB)
        val reconcilerB = BillImportReconciler(storeB, accountingB)
        val classifierB = LocalRuleCategoryClassifier(storeB)

        val previewImportCmb = reconcilerB.preview(cmbRows)
        assertEquals(1, previewImportCmb.missing.size)
        val (_, importedB) = reconcilerB.applyReconciliation(previewImportCmb, classifierB)
        assertEquals(1, importedB)
        val initialCmbTx = storeB.getAllTransactions().single()
        assertTrue(initialCmbTx.autoNote.contains("纯日期流水(无时分秒)"))

        val weChatTimedRow = ImportedBillRow(
            sourceLabel = "微信支付账单",
            occurredAt = timedAt,
            hasTimeOfDay = true,
            type = TransactionType.EXPENSE,
            amountCents = 1014L,
            merchant = "抖音官方旗舰店",
            description = "订单消费",
            paymentMethod = "招商银行储蓄卡",
            externalOrderNo = "WX_20240123_001"
        )
        val previewUpgrade = reconcilerB.preview(listOf(weChatTimedRow))
        assertEquals(0, previewUpgrade.matched.size)
        assertEquals(1, previewUpgrade.missing.size)
        reconcilerB.applyReconciliation(previewUpgrade, classifierB)
        val after = storeB.getAllTransactions()
        assertEquals(2, after.size)
        assertTrue(after.single { it.id == initialCmbTx.id }.dateOnly)
        val pending = after.single { it.status == TransactionStatus.PENDING_REVIEW }
        assertEquals(timedAt, pending.occurredAt)
        assertEquals("WX_20240123_001", pending.externalOrderNo)
    }

    @Test
    fun detectsWeChatNoAmountNoticeAndBackfillsPlaceholderOnBillImport() = runTest {
        val parser = RuleParserEngine()
        val t0 = cnTime("2026-12-16 12:00:00")

        val redPacket = parser.detectWeChatNoAmountEvent(
            RawEventInput(
                source = DataSource.WECHAT_NOTIFY,
                packageName = "com.tencent.mm",
                rawTitle = "微信",
                rawContent = "张三: [微信红包] 恭喜发财",
                occurredAt = t0
            )
        )
        assertNotNull(redPacket)
        assertTrue(redPacket!!.isRedPacket)
        assertEquals("张三", redPacket.counterparty)

        val transferNotice = parser.detectWeChatNoAmountEvent(
            RawEventInput(
                source = DataSource.WECHAT_NOTIFY,
                packageName = "com.tencent.mm",
                rawTitle = "李四",
                rawContent = "[转账] 请收款",
                occurredAt = t0
            )
        )
        assertNotNull(transferNotice)
        assertFalse(transferNotice!!.isRedPacket)
        assertEquals("李四", transferNotice.counterparty)

        val normalChat = parser.detectWeChatNoAmountEvent(
            RawEventInput(
                source = DataSource.WECHAT_NOTIFY,
                packageName = "com.tencent.mm",
                rawTitle = "张三",
                rawContent = "中午一起吃饭吗",
                occurredAt = t0
            )
        )
        assertNull(normalChat)

        val alreadyHasAmount = parser.detectWeChatNoAmountEvent(
            RawEventInput(
                source = DataSource.WECHAT_NOTIFY,
                packageName = "com.tencent.mm",
                rawTitle = "微信支付",
                rawContent = "微信收款88.00元 [转账]",
                occurredAt = t0
            )
        )
        assertNull(alreadyHasAmount)

        // Placeholder backfill via BillImportReconciler
        val store = InMemoryAccountingStore()
        store.upsertAccount(store.getAccountById(SeedData.ACC_WECHAT)!!.copy(balanceCents = 10_000L))
        val accounting = AccountingEngine(store)
        val classifier = LocalRuleCategoryClassifier(store)
        val reconciler = BillImportReconciler(store, accounting)

        store.upsertTransaction(
            TransactionEntity(
                id = "tx_wx_zero",
                type = TransactionType.INCOME,
                status = TransactionStatus.PENDING_REVIEW,
                title = "待补金额 · 张三 (微信红包)",
                originalAmountCents = 0L,
                baseAmountCents = 0L,
                accountId = SeedData.ACC_WECHAT,
                categoryId = "cat_inc_redpacket",
                merchant = "张三",
                occurredAt = t0,
                mergedSources = DataSource.WECHAT_NOTIFY.name
            )
        )

        val wxRow = ImportedBillRow(
            sourceLabel = "微信支付账单",
            occurredAt = t0 + 120_000L,
            hasTimeOfDay = true,
            type = TransactionType.INCOME,
            amountCents = 8800L,
            merchant = "张三",
            description = "微信红包",
            paymentMethod = "零钱",
            externalOrderNo = "WX_RP_001"
        )

        val preview = reconciler.preview(listOf(wxRow))
        assertEquals(1, preview.matched.size)
        assertEquals("tx_wx_zero", preview.matched.first().existingTransactionId)
        val (reconciled, imported) = reconciler.applyReconciliation(preview, classifier)
        assertEquals(1, reconciled)
        assertEquals(0, imported)

        val filled = store.getTransactionById("tx_wx_zero")!!
        assertEquals(TransactionStatus.BOOKED, filled.status)
        assertEquals(8800L, filled.baseAmountCents)
        assertEquals(18_800L, store.getAccountById(SeedData.ACC_WECHAT)!!.balanceCents)
    }

    @Test
    fun investmentTransfersEquityCalibrationAndDailyBudgetIsolation() = runTest {
        val store = InMemoryAccountingStore()
        store.upsertAccount(
            store.getAccountById(SeedData.ACC_CMB_DEBIT)!!.copy(
                cardLast4 = "8888",
                balanceCents = 10_000_000L
            )
        )
        val investAcc = AccountEntity(
            id = "acc_futures",
            name = "期货保证金",
            type = AccountType.INVESTMENT,
            institution = "中信期货",
            balanceCents = 0L
        )
        store.upsertAccount(investAcc)

        val accounting = AccountingEngine(store)
        val classifier = LocalRuleCategoryClassifier(store)
        val fusion = DeduplicationFusionEngine(store, accounting)
        val parser = RuleParserEngine()
        val now = cnTime("2026-12-16 10:00:00")

        // 1. Deposit bank -> investment (银期转入/期货入金)
        val depositEvent = parser.parse(
            RawEventInput(
                source = DataSource.CMB_APP,
                packageName = "cmb.pb",
                rawTitle = "招商银行",
                rawContent = "您账户8888发生银期转账转出人民币10,000.00元（期货入金），当前余额90,000.00元。",
                occurredAt = now
            )
        )!!
        assertEquals(TransactionType.TRANSFER, depositEvent.direction)
        assertEquals(TransferSubType.INVESTMENT_TRANSFER, depositEvent.transferSubType)
        val depRes = fusion.ingestParsedEvent(depositEvent, classifier)
        assertTrue(depRes is IngestionOutcome.Created)
        assertEquals(9_000_000L, store.getAccountById(SeedData.ACC_CMB_DEBIT)!!.balanceCents)
        assertEquals(1_000_000L, store.getAccountById("acc_futures")!!.balanceCents)

        // 2. Redemption investment -> bank (期货出金/理财赎回)
        val redeemEvent = parser.parse(
            RawEventInput(
                source = DataSource.CMB_APP,
                packageName = "cmb.pb",
                rawTitle = "招商银行",
                rawContent = "您账户8888收到期货出金转入人民币3,000.00元（银期转出），当前余额93,000.00元。",
                occurredAt = now + 120_000L
            )
        )!!
        assertEquals(TransactionType.TRANSFER, redeemEvent.direction)
        assertEquals(TransferSubType.INVESTMENT_TRANSFER, redeemEvent.transferSubType)
        val redRes = fusion.ingestParsedEvent(redeemEvent, classifier)
        assertTrue(redRes is IngestionOutcome.Created)
        assertEquals(9_300_000L, store.getAccountById(SeedData.ACC_CMB_DEBIT)!!.balanceCents)
        assertEquals(700_000L, store.getAccountById("acc_futures")!!.balanceCents)

        // 3. Equity calibration: profit +1,500.00 then loss -2,000.00
        val profitTx = accounting.calibrateInvestmentEquity("acc_futures", 850_000L, "螺纹钢止盈")
        assertNotNull(profitTx)
        assertEquals(TransactionType.INCOME, profitTx!!.type)
        assertEquals(SeedData.CAT_INCOME_INVEST, profitTx.categoryId)
        assertEquals(150_000L, profitTx.baseAmountCents)
        assertEquals(850_000L, store.getAccountById("acc_futures")!!.balanceCents)

        val lossTx = accounting.calibrateInvestmentEquity("acc_futures", 650_000L, "夜盘回撤")
        assertNotNull(lossTx)
        assertEquals(TransactionType.EXPENSE, lossTx!!.type)
        assertEquals(SeedData.CAT_EXPENSE_INVEST_LOSS, lossTx.categoryId)
        assertEquals(200_000L, lossTx.baseAmountCents)
        assertEquals(650_000L, store.getAccountById("acc_futures")!!.balanceCents)

        // 4. Overall budget isolation: add daily meal expense 50.00, check overall budget ignores 2,000.00 loss
        val meal = TransactionEntity(
            id = "tx_meal_50",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.BOOKED,
            title = "午餐",
            originalAmountCents = 5_000L,
            baseAmountCents = 5_000L,
            accountId = SeedData.ACC_WECHAT,
            categoryId = "cat_exp_food",
            occurredAt = System.currentTimeMillis()
        )
        store.upsertTransaction(meal)
        accounting.applyBalanceEffect(meal)

        store.upsertBudget(
            BudgetEntity(
                id = "b_overall_daily",
                name = "日常总预算",
                categoryId = null,
                limitCents = 50_000L
            )
        )

        val cycle = BudgetCycleCalculator.currentCycle(1, System.currentTimeMillis(), ZoneId.of("Asia/Shanghai"))
        val stats = accounting.computeCycleStats(cycle)
        assertEquals(150_000L, stats.investmentGainCents)
        assertEquals(200_000L, stats.investmentLossCents)
        assertEquals(5_000L, stats.dailyNetExpenseCents)
        assertEquals(205_000L, stats.netExpenseCents)

        val progress = accounting.computeBudgetProgress(cycle)
        assertEquals(1, progress.size)
        assertEquals(5_000L, progress.first().spentCents)
        assertEquals(10, progress.first().percent)
    }

    @Test
    fun separatedRawEventCleanupAndRetentionPreservesLinkedSnapshots() = runTest {
        val store = InMemoryAccountingStore()
        val now = System.currentTimeMillis()
        val sixteenDaysAgo = now - 16L * 24 * 60 * 60 * 1000L

        // Linked snapshots (should survive trim & unlinked cleanup)
        (1..3).forEach { i ->
            store.upsertRawEvent(
                RawEventEntity(
                    id = "linked_$i",
                    transactionId = "tx_$i",
                    source = DataSource.CMB_APP,
                    packageName = "cmb.pb",
                    rawTitle = "招行动账",
                    rawContent = "消费10元",
                    fingerprint = "fp_l_$i",
                    occurredAt = now - i * 1_000L,
                    createdAt = sixteenDaysAgo,
                    updatedAt = sixteenDaysAgo
                )
            )
        }
        // Expired unlinked noise
        store.upsertRawEvent(
            RawEventEntity(
                id = "unlinked_old",
                transactionId = null,
                source = DataSource.GENERIC_BANK_NOTIFY,
                packageName = "com.demo",
                rawTitle = "系统通知",
                rawContent = "16天前未入账通知",
                fingerprint = "fp_u_old",
                occurredAt = sixteenDaysAgo,
                createdAt = sixteenDaysAgo,
                updatedAt = sixteenDaysAgo
            )
        )
        // Fresh unlinked noise (4 items, trim keepLimit = 2)
        (1..4).forEach { i ->
            store.upsertRawEvent(
                RawEventEntity(
                    id = "unlinked_fresh_$i",
                    transactionId = null,
                    source = DataSource.GENERIC_BANK_NOTIFY,
                    packageName = "com.demo",
                    rawTitle = "噪音$i",
                    rawContent = "内容$i",
                    fingerprint = "fp_u_$i",
                    occurredAt = now - i * 1_000L,
                    createdAt = now - i * 1_000L,
                    updatedAt = now - i * 1_000L
                )
            )
        }

        store.trimOldRawEvents(keepLimit = 2)
        val afterTrimIds = store.rawEvents.keys
        assertFalse("unlinked_old" in afterTrimIds)
        assertTrue(listOf("linked_1", "linked_2", "linked_3").all { it in afterTrimIds })
        assertEquals(2, store.rawEvents.values.count { it.transactionId == null })

        // Single delete
        store.deleteRawEventById("unlinked_fresh_2")
        assertFalse("unlinked_fresh_2" in store.rawEvents.keys)

        // Delete remaining unlinked noise, linked must stay intact
        store.deleteUnlinkedRawEvents()
        assertEquals(0, store.rawEvents.values.count { it.transactionId == null })
        assertEquals(3, store.rawEvents.values.count { it.transactionId != null })

        // Clear all
        store.deleteAllRawEvents()
        assertTrue(store.rawEvents.isEmpty())
    }
}
