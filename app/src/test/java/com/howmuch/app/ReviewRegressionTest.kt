package com.howmuch.app

import com.howmuch.app.data.local.SeedData as D
import com.howmuch.app.data.local.entity.*
import com.howmuch.app.domain.engine.*
import com.howmuch.app.domain.interfaces.AccountingStore
import com.howmuch.app.domain.model.*
import com.howmuch.app.domain.model.TransactionType.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

// Reproductions of the v1 synthetic probes. No claim about genuine payment messages.
class ReviewRegressionTest {
    private val t = 1700000000000L
    private val store = InMemoryAccountingStore()
    private val engine = AccountingEngine(store)
    private val fusion = DeduplicationFusionEngine(store,engine)
    private val bills = BillImportReconciler(store,engine)
    private val local = LocalRuleCategoryClassifier(store)
    private val bill = ImportedBillRow("微信账单",t+60000,EXPENSE,2000,"商店乙","商品","零钱","order2")
    private val tx = TransactionEntity(id="a",type=EXPENSE,title="商家甲",merchant="商家甲",accountId=D.ACC_WECHAT,
        occurredAt=t,originalAmountCents=2000,baseAmountCents=2000,externalOrderNo="order1",mergedSources="WECHAT_NOTIFY")
    private val event = ParsedEvent(DataSource.WECHAT_NOTIFY,"synthetic",EXPENSE,originalAmountCents=2000,
        merchant="商户甲",occurredAt=t,confidence=95,rawTitle="test",rawContent="test",fingerprint="A")
    private suspend fun post(row: TransactionEntity) {
        store.upsertTransaction(row)
        engine.applyBalanceEffect(row)
    }
    private suspend fun independent(type: TransactionType) {
        fusion.ingestParsedEvent(event,local,8000)
        fusion.ingestParsedEvent(event.copy(source=DataSource.ALIPAY_NOTIFY,occurredAt=t+5000,direction=type,merchant="对象乙",fingerprint="B"),local,8000)
        assertEquals(2,store.getAllTransactions().size)
        assertTrue(store.getAllTransactions().all { it.type != TRANSFER && it.status == TransactionStatus.PENDING_REVIEW })
        assertTrue(store.postings.isEmpty())
    }

    @Test fun case01Opposite() = runTest { independent(INCOME) }
    @Test fun case02SameDirection() = runTest { independent(EXPENSE) }
    @Test fun case03Placeholder() = runTest {
        val placeholder = tx.copy(type=INCOME, status=TransactionStatus.PENDING_REVIEW,merchant="甲",
            title="待补金额 · 甲 (微信红包)",baseAmountCents=0,originalAmountCents=0,externalOrderNo=null)
        store.upsertTransaction(placeholder)
        bills.applyReconciliation(bills.preview(listOf(bill)), local)
        assertEquals(placeholder,store.getTransactionById("a"))
        assertEquals(2,store.getAllTransactions().size)
    }
    @Test fun case04DifferentOrders() = runTest {
        post(tx)
        val p = bills.preview(listOf(bill))
        assertTrue(p.matched.isEmpty())
        bills.applyReconciliation(p,local)
        assertEquals(-4000L,store.accounts[D.ACC_WECHAT]!!.balanceCents)
        assertEquals(setOf("order1","order2"),store.getAllTransactions().map { it.externalOrderNo }.toSet())
    }
    @Test fun case05And13ReplayConcurrentAndRestart() = runTest {
        val p = bills.preview(listOf(bill))
        (1..2).map { async { bills.applyReconciliation(p,local) } }.awaitAll()
        assertEquals(0 to 0,bills.applyReconciliation(p,local))
        val reopened = BillImportReconciler(store,engine)
        assertEquals(0 to 0,reopened.applyReconciliation(reopened.preview(listOf(bill)),local))
        assertEquals(1,store.getAllTransactions().size)
        assertEquals(-2000L,store.accounts[D.ACC_WECHAT]!!.balanceCents)
    }
    private suspend fun repayment(row: ImportedBillRow) {
        val card = D.ACC_CMB_CREDIT
        val payer = D.ACC_CMB_DEBIT
        store.upsertAccount(store.accounts.getValue(card).copy(cardLast4=row.cardLast4,creditUsedCents=10000))
        store.upsertAccount(store.accounts.getValue(payer).copy(balanceCents=10000))
        bills.applyReconciliation(bills.preview(listOf(row)),local)
        val pending = store.getAllTransactions().single()
        assertEquals(TransactionStatus.PENDING_REVIEW,pending.status)
        assertEquals(10000L,store.accounts[card]!!.creditUsedCents)
        engine.confirmIndependent(pending.id,payer,card)
        assertEquals(8000L,store.accounts[card]!!.creditUsedCents)
        assertEquals(8000L,store.accounts[payer]!!.balanceCents)
        assertEquals(2,store.entries(pending.id).size)
        assertEquals(0L,engine.computeCycleStats(CycleRange(0,Long.MAX_VALUE,"all")).netExpenseCents)
        engine.softDeleteTransaction(pending.id)
        assertEquals(10000L,store.accounts[card]!!.creditUsedCents)
        assertEquals(10000L,store.accounts[payer]!!.balanceCents)
    }
    @Test fun case06Repayment() = runTest {
        repayment(bill.copy(sourceLabel="招商银行信用卡账单",type=TRANSFER,merchant="还款",paymentMethod="招商银行信用卡",externalOrderNo=null))
    }
    @Test fun case07CreditOverpayment() = runTest {
        val card = D.ACC_CMB_CREDIT
        store.upsertAccount(store.accounts.getValue(card).copy(creditUsedCents=1000))
        val refund = tx.copy(accountId=card,type=REFUND)
        post(refund)
        assertEquals(-1000L,store.accounts[card]!!.creditUsedCents)
        engine.applyBalanceEffect(refund,true)
        assertEquals(1000L,store.accounts[card]!!.creditUsedCents)
    }
    private suspend fun refunds(secondOrder: String) {
        post(tx.copy(originalAmountCents=10000,baseAmountCents=10000))
        post(tx.copy(id="b",originalAmountCents=5000,baseAmountCents=5000,merchant="商户乙",occurredAt=t+1,externalOrderNo=secondOrder))
        for (i in 1..2) {
            val refund = tx.copy(id="r$i",type=REFUND,originalAmountCents=6000,baseAmountCents=6000,occurredAt=t+i*100,externalOrderNo=null)
            post(refund)
            engine.findAndLinkRefundTarget(refund)
        }
        val stats = engine.computeCycleStats(CycleRange(t,t+500,"test"))
        assertEquals(10000L,stats.refundOffsetCents)
        assertEquals(5000L,stats.netExpenseCents)
        assertEquals(12000L,stats.cashRefundCents)
        assertEquals(2000L,stats.unallocatedRefundCents)
    }
    @Test fun case08SharedNumber() = runTest { refunds("order1") }
    @Test fun case08SeparateNumber() = runTest { refunds("order2") }
    @Test fun case09StaleBaseline() = runTest {
        engine.calibrateBalance(D.ACC_CMB_DEBIT,9000,DataSource.CMB_SMS,null,t+60000)
        engine.calibrateBalance(D.ACC_CMB_DEBIT,10000,DataSource.CMB_SMS,null,t)
        assertEquals(9000L,store.accounts[D.ACC_CMB_DEBIT]!!.balanceCents)
    }
    @Test fun case10SyntheticCSV() = runTest {
        val csv="交易日,记账日,交易摘要,人民币金额,卡号末四位\n2026-01-20,2026-01-20,还款,-20.00,4321\n"
        repayment(CsvBillParser.parseCsvWithDiagnostics(csv.toByteArray()).rows.single())
    }
    @Test fun case11InjectedFailure() = runTest {
        val failing = object : AccountingStore by store {
            override suspend fun upsertAccount(account: AccountEntity) = error("simulated write failure")
        }
        val testEngine = DeduplicationFusionEngine(failing,AccountingEngine(failing))
        val failed = runCatching { testEngine.ingestParsedEvent(event.copy(accountHint="微信零钱"),local) }
        assertEquals("simulated write failure",failed.exceptionOrNull()?.message)
        assertTrue(store.getAllTransactions().isEmpty() && store.postings.isEmpty() && store.rawEvents.isEmpty())
        assertEquals(0L,store.accounts[D.ACC_WECHAT]!!.balanceCents)
    }
    @Test fun case12WeakPair() {
        val other = tx.copy(id="b",mergedSources="ALIPAY_NOTIFY",merchant="商家乙",accountId=D.ACC_ALIPAY,
            externalOrderNo="order2",occurredAt=t+90*60000)
        assertTrue(DuplicateDetector.detectSuspects(listOf(tx,other)).none { it.highConfidence })
    }
    private suspend fun history(covered: Boolean?) {
        val account = D.ACC_CMB_DEBIT
        val log = engine.calibrateBalance(account,9000,DataSource.CMB_SMS,null,t+60000)!!
        val row = bill.copy(sourceLabel="招商银行储蓄卡流水",paymentMethod="招商银行储蓄卡",occurredAt=t,hasTimeOfDay=false)
        val preview = bills.preview(listOf(row))
        bills.applyReconciliation(preview,local,covered=covered?.let { mapOf(log.id to it) }.orEmpty())
        assertEquals(if (covered == false) 7000L else 9000L,store.accounts[account]!!.balanceCents)
        assertEquals(covered == null,store.getAllTransactions().single().status == TransactionStatus.PENDING_REVIEW)
    }
    @Test fun case14Covered() = runTest { history(true) }
    @Test fun case14NotCovered() = runTest { history(false) }
    @Test fun case14Uncertain() = runTest { history(null) }

    @Test fun case12DecisionSurvivesEncryptedRestore() = runTest {
        val other = tx.copy(id="b",mergedSources="ALIPAY_NOTIFY",merchant="商家乙",accountId=D.ACC_ALIPAY,
            externalOrderNo="order2",occurredAt=t+90*60000)
        post(tx)
        post(other)
        assertEquals(1,DuplicateDetector.detectSuspects(store.getAllTransactions()).size)
        store.upsertTransaction(DuplicateDetector.keepBoth(tx,other))
        val json = kotlinx.serialization.json.Json { encodeDefaults = true }
        val encrypted = LocalEncryptedBackupProvider(store,json).exportSnapshot("synthetic")
        val restored = InMemoryAccountingStore(false)
        assertTrue(LocalEncryptedBackupProvider(restored,json).importSnapshot(encrypted,"synthetic").success)
        assertTrue(DuplicateDetector.detectSuspects(restored.getAllTransactions()).isEmpty())
        assertEquals(2,restored.getAllTransactions().size)
        restored.upsertTransaction(other.copy(merchant="新证据"))
        assertEquals(1,DuplicateDetector.detectSuspects(restored.getAllTransactions()).size)
    }
}
