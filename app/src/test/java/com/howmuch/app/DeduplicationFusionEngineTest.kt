package com.howmuch.app

import com.howmuch.app.data.local.SeedData
import com.howmuch.app.domain.engine.AccountingEngine
import com.howmuch.app.domain.engine.DeduplicationFusionEngine
import com.howmuch.app.domain.engine.IngestionOutcome
import com.howmuch.app.domain.engine.LocalRuleCategoryClassifier
import com.howmuch.app.domain.engine.RuleParserEngine
import com.howmuch.app.domain.model.DataSource
import com.howmuch.app.domain.model.RawEventInput
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.domain.model.TransferSubType
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeduplicationFusionEngineTest {

    @Test
    fun mergesWeChatCmbAppAndDelayedCmbSmsWithoutDoubleDeductionAndPreservesUserNote() = runTest {
        val store = InMemoryAccountingStore()
        // Set initial CMB debit balance to 12,363.67 (so after 18.00 expense it becomes 12,345.67)
        val cmbDebit = store.getAccountById(SeedData.ACC_CMB_DEBIT)!!.copy(
            cardLast4 = "8888",
            balanceCents = 1236367L
        )
        store.upsertAccount(cmbDebit)

        val accounting = AccountingEngine(store)
        val classifier = LocalRuleCategoryClassifier(store)
        val fusion = DeduplicationFusionEngine(store, accounting)
        val parser = RuleParserEngine()
        val t0 = 1_700_000_000_000L

        // 1. WeChat A11Y arrives first at t0
        val wx = parser.parse(
            RawEventInput(
                source = DataSource.WECHAT_A11Y,
                packageName = "com.tencent.mm",
                rawTitle = "微信支付",
                rawContent = "支付成功 向瑞幸咖啡付款18.00元 付款方式：招商银行储蓄卡(8888)",
                occurredAt = t0
            )
        )!!
        val res1 = fusion.ingestParsedEvent(wx, classifier)
        assertTrue(res1 is IngestionOutcome.Created)
        val txId = (res1 as IngestionOutcome.Created).transaction.id

        // User writes custom note immediately
        val currentTx = store.getTransactionById(txId)!!
        store.upsertTransaction(currentTx.copy(userNote = "给同事带一杯"))

        // 2. CMB App notification arrives 4 seconds later
        val cmbApp = parser.parse(
            RawEventInput(
                source = DataSource.CMB_APP,
                packageName = "com.cmbchina.pb",
                rawTitle = "招商银行",
                rawContent = "您账户8888消费人民币18.00元，商户：财付通-瑞幸咖啡",
                occurredAt = t0 + 4_000L
            )
        )!!
        val res2 = fusion.ingestParsedEvent(cmbApp, classifier)
        assertTrue(res2 is IngestionOutcome.Merged)
        assertEquals(false, (res2 as IngestionOutcome.Merged).isDelayedBackfill)

        // 3. CMB SMS arrives 2 minutes later (delayed backfill) with authoritative balance
        val cmbSms = parser.parse(
            RawEventInput(
                source = DataSource.CMB_SMS,
                packageName = "sms",
                rawTitle = "95555",
                rawContent = "您账户8888于12月16日消费人民币18.00元（财付通），当前余额12345.67元。",
                occurredAt = t0 + 120_000L
            )
        )!!
        val res3 = fusion.ingestParsedEvent(cmbSms, classifier)
        // v2: the SMS lacks a specific merchant and an order. Require explicit review.
        assertTrue(res3 is IngestionOutcome.Created)
        val pending = (res3 as IngestionOutcome.Created).transaction
        assertEquals(com.howmuch.app.domain.model.TransactionStatus.PENDING_REVIEW, pending.status)
        assertEquals(1234567L, store.getAccountById(SeedData.ACC_CMB_DEBIT)!!.balanceCents)
        fusion.mergeTransactionsManually(txId, pending.id)
        val finalTx = store.getAllTransactions().single()
        assertEquals("瑞幸咖啡", finalTx.title)
        assertEquals(3, finalTx.sourceCount)
        assertEquals("给同事带一杯", finalTx.userNote)
        assertTrue(finalTx.autoNote.contains("微信界面"))
        assertTrue(finalTx.evidence.any { it.source == DataSource.CMB_SMS.name })
        assertEquals(1234567L, store.getAccountById(SeedData.ACC_CMB_DEBIT)!!.balanceCents)
    }

    @Test
    fun sameSourceConsecutiveTransactionsNeverMerge() = runTest {
        val store = InMemoryAccountingStore()
        val cmbDebit = store.getAccountById(SeedData.ACC_CMB_DEBIT)!!.copy(cardLast4 = "8888", balanceCents = 10000L)
        store.upsertAccount(cmbDebit)

        val accounting = AccountingEngine(store)
        val classifier = LocalRuleCategoryClassifier(store)
        val fusion = DeduplicationFusionEngine(store, accounting)
        val parser = RuleParserEngine()
        val t0 = 1_700_000_000_000L

        val firstCoffee = parser.parse(
            RawEventInput(
                source = DataSource.WECHAT_A11Y,
                packageName = "com.tencent.mm",
                rawTitle = "微信支付",
                rawContent = "支付成功 向瑞幸咖啡付款9.90元 付款方式：招商银行储蓄卡(8888)",
                occurredAt = t0
            )
        )!!
        val secondCoffee = parser.parse(
            RawEventInput(
                source = DataSource.WECHAT_A11Y,
                packageName = "com.tencent.mm",
                rawTitle = "微信支付",
                rawContent = "支付成功 向瑞幸咖啡付款9.90元 付款方式：招商银行储蓄卡(8888)",
                occurredAt = t0 + 35_000L // beyond 30s exact duplicate window, within backfill window
            )
        )!!

        fusion.ingestParsedEvent(firstCoffee, classifier)
        fusion.ingestParsedEvent(secondCoffee, classifier)

        val all = store.getAllTransactions()
        assertEquals(2, all.size)
        val pending = all.single { it.status == com.howmuch.app.domain.model.TransactionStatus.PENDING_REVIEW }
        assertEquals(9010L, store.getAccountById(SeedData.ACC_CMB_DEBIT)!!.balanceCents)
        accounting.confirmIndependent(pending.id, SeedData.ACC_CMB_DEBIT)
        assertEquals(10000L - 990L * 2, store.getAccountById(SeedData.ACC_CMB_DEBIT)!!.balanceCents)
    }

    @Test
    fun pairsWeChatWithdrawalAndCmbInflowWithFeeSplit() = runTest {
        val store = InMemoryAccountingStore()
        store.upsertAccount(store.getAccountById(SeedData.ACC_WECHAT)!!.copy(balanceCents = 200_000L))
        store.upsertAccount(store.getAccountById(SeedData.ACC_CMB_DEBIT)!!.copy(cardLast4 = "8888", balanceCents = 50_000L))

        val accounting = AccountingEngine(store)
        val classifier = LocalRuleCategoryClassifier(store)
        val fusion = DeduplicationFusionEngine(store, accounting)
        val parser = RuleParserEngine()
        val t0 = 1_700_000_000_000L

        val wxWithdraw = parser.parse(
            RawEventInput(
                source = DataSource.WECHAT_NOTIFY,
                packageName = "com.tencent.mm",
                rawTitle = "微信支付",
                rawContent = "零钱提现：提现金额1000.00元，手续费1.00元，提现至招商银行(8888)",
                occurredAt = t0
            )
        )!!
        val r1 = fusion.ingestParsedEvent(wxWithdraw, classifier) as IngestionOutcome.Created
        assertNotNull(r1.linkedFeeTransaction)

        // Bank inflow of 999.00 arrives 1 minute later
        val cmbIn = parser.parse(
            RawEventInput(
                source = DataSource.CMB_APP,
                packageName = "com.cmbchina.pb",
                rawTitle = "招商银行",
                rawContent = "您账户8888收到他行转入人民币999.00元，附言：财付通提现",
                occurredAt = t0 + 60_000L
            )
        )!!
        val r2 = fusion.ingestParsedEvent(cmbIn, classifier)
        assertTrue(r2 is IngestionOutcome.Merged)

        val txs = store.getAllTransactions()
        assertEquals(2, txs.size) // 1 Transfer + 1 Fee Expense
        val transfer = txs.first { it.type == TransactionType.TRANSFER }
        val fee = txs.first { it.type == TransactionType.EXPENSE }
        assertEquals(TransferSubType.WECHAT_WITHDRAW, transfer.transferSubType)
        assertEquals(99_900L, transfer.baseAmountCents)
        assertEquals(100L, fee.baseAmountCents)
        assertEquals(SeedData.CAT_EXPENSE_FEE, fee.categoryId)
        assertEquals(100_000L, store.getAccountById(SeedData.ACC_WECHAT)!!.balanceCents)
        assertEquals(149_900L, store.getAccountById(SeedData.ACC_CMB_DEBIT)!!.balanceCents)
    }

    @Test
    fun pairsIcbcOutflowAndCmbCreditRepaymentIntoSingleTransfer() = runTest {
        val store = InMemoryAccountingStore()
        store.upsertAccount(store.getAccountById(SeedData.ACC_ICBC_DEBIT)!!.copy(cardLast4 = "1234", balanceCents = 500_000L))
        store.upsertAccount(store.getAccountById(SeedData.ACC_CMB_CREDIT)!!.copy(cardLast4 = "5678", creditUsedCents = 400_000L))

        val accounting = AccountingEngine(store)
        val classifier = LocalRuleCategoryClassifier(store)
        val fusion = DeduplicationFusionEngine(store, accounting)
        val parser = RuleParserEngine()
        val t0 = 1_700_000_000_000L

        val icbcOut = parser.parse(
            RawEventInput(
                source = DataSource.ICBC_APP,
                packageName = "com.icbc",
                rawTitle = "工商银行",
                rawContent = "您尾号1234卡转出3000.00元（还信用卡）",
                occurredAt = t0
            )
        )!!
        fusion.ingestParsedEvent(icbcOut, classifier)

        val cmbRepay = parser.parse(
            RawEventInput(
                source = DataSource.CMB_APP,
                packageName = "com.cmbchina.pb",
                rawTitle = "招商银行",
                rawContent = "您尾号5678招商银行信用卡已收到还款人民币3,000.00元",
                occurredAt = t0 + 10_000L
            )
        )!!
        val r2 = fusion.ingestParsedEvent(cmbRepay, classifier)
        assertTrue(r2 is IngestionOutcome.Merged)

        val txs = store.getAllTransactions()
        assertEquals(1, txs.size)
        assertEquals(TransactionType.TRANSFER, txs.first().type)
        assertEquals(TransferSubType.CREDIT_CARD_REPAY, txs.first().transferSubType)
        assertEquals(200_000L, store.getAccountById(SeedData.ACC_ICBC_DEBIT)!!.balanceCents)
        assertEquals(100_000L, store.getAccountById(SeedData.ACC_CMB_CREDIT)!!.creditUsedCents)
    }

    @Test
    fun concurrentMultiAppIngestionSerializesViaMutexWithoutDoubleDeduction() = runTest {
        val store = InMemoryAccountingStore()
        store.upsertAccount(
            store.getAccountById(SeedData.ACC_CMB_DEBIT)!!.copy(
                cardLast4 = "8888",
                balanceCents = 100_000L
            )
        )
        val accounting = AccountingEngine(store)
        val classifier = LocalRuleCategoryClassifier(store)
        val fusion = DeduplicationFusionEngine(store, accounting)
        val parser = RuleParserEngine()
        val t0 = 1_700_000_000_000L

        val alipay = parser.parse(
            RawEventInput(
                source = DataSource.ALIPAY_NOTIFY,
                packageName = "com.eg.android.AlipayGphone",
                rawTitle = "支付宝成功付款35.00元",
                rawContent = "支付宝向瑞幸咖啡付款35.00元，付款方式：招商银行储蓄卡(8888)",
                occurredAt = t0
            )
        )!!
        val cmb = parser.parse(
            RawEventInput(
                source = DataSource.CMB_APP,
                packageName = "cmb.pb",
                rawTitle = "招商银行",
                rawContent = "您账户8888于12月16日消费人民币35.00元，商户：支付宝-瑞幸咖啡，当前余额965.00元。",
                occurredAt = t0 + 1_000L
            )
        )!!

        val (r1, r2) = coroutineScope {
            val d1 = async { fusion.ingestParsedEvent(alipay, classifier) }
            val d2 = async { fusion.ingestParsedEvent(cmb, classifier) }
            d1.await() to d2.await()
        }

        assertTrue(
            (r1 is IngestionOutcome.Created && r2 is IngestionOutcome.Merged) ||
                (r2 is IngestionOutcome.Created && r1 is IngestionOutcome.Merged)
        )
        val txs = store.getAllTransactions()
        assertEquals(1, txs.size)
        assertEquals(2, txs.first().sourceCount)
        assertEquals(96_500L, store.getAccountById(SeedData.ACC_CMB_DEBIT)!!.balanceCents)
    }

    @Test
    fun mergesSameSourceRapidRefreshWithin10sAndSeparatesBeyond60s() = runTest {
        val store = InMemoryAccountingStore()
        store.upsertAccount(
            store.getAccountById(SeedData.ACC_CMB_DEBIT)!!.copy(
                cardLast4 = "8888",
                balanceCents = 100_000L
            )
        )
        val accounting = AccountingEngine(store)
        val classifier = LocalRuleCategoryClassifier(store)
        val fusion = DeduplicationFusionEngine(store, accounting)
        val parser = RuleParserEngine()
        val t0 = 1_700_000_000_000L

        val first = parser.parse(
            RawEventInput(
                source = DataSource.CMB_APP,
                packageName = "cmb.pb",
                rawTitle = "招商银行",
                rawContent = "您账户8888消费人民币12.00元（美团），当前余额988.00元。",
                occurredAt = t0
            )
        )!!
        val rapidRefresh = parser.parse(
            RawEventInput(
                source = DataSource.CMB_APP,
                packageName = "cmb.pb",
                rawTitle = "招商银行",
                rawContent = "您账户8888快捷支付扣款12.00元，商户：美团点评，当前余额988.00元。",
                occurredAt = t0 + 5_000L
            )
        )!!
        val laterPurchase = parser.parse(
            RawEventInput(
                source = DataSource.CMB_APP,
                packageName = "cmb.pb",
                rawTitle = "招商银行",
                rawContent = "您账户8888消费人民币12.00元（美团二单），当前余额976.00元。",
                occurredAt = t0 + 90_000L
            )
        )!!

        val out1 = fusion.ingestParsedEvent(first, classifier)
        val out2 = fusion.ingestParsedEvent(rapidRefresh, classifier)
        val out3 = fusion.ingestParsedEvent(laterPurchase, classifier)

        assertTrue(out1 is IngestionOutcome.Created)
        assertTrue(out2 is IngestionOutcome.Merged)
        assertTrue(out3 is IngestionOutcome.Created)
        assertEquals(2, store.getAllTransactions().size)
    }
}
