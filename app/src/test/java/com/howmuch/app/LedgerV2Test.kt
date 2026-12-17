package com.howmuch.app

import com.howmuch.app.data.local.SeedData
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.engine.*
import com.howmuch.app.domain.model.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.time.ZoneId
import java.time.LocalDateTime

class LedgerV2Test {
    private val store = InMemoryAccountingStore()
    private val engine = AccountingEngine(store)
    private val fusion = DeduplicationFusionEngine(store, engine)
    private val classifier = LocalRuleCategoryClassifier(store)
    private val d = SeedData.ACC_CMB_DEBIT
    private val w = SeedData.ACC_ALIPAY
    private val time = LocalDateTime.of(2026,1,20,10,0).atZone(ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli()
    private val a = ParsedEvent(DataSource.ALIPAY_NOTIFY, "test", TransactionType.EXPENSE,
        originalAmountCents = 2000, merchant = "商户甲", cardLast4 = "4321", occurredAt = time,
        confidence = 100, rawTitle = "", rawContent = "", fingerprint = "A", externalOrderNo = "A1")
    private val b = a.copy(source = DataSource.CMB_APP, channelLinkHint = "支付宝", occurredAt = time + 2000,
        fingerprint = "B", externalOrderNo = "B1")
    private val sms = b.copy(source = DataSource.CMB_SMS, fingerprint = "S")

    private suspend fun start() {
        store.upsertAccount(store.accounts.getValue(d).copy(cardLast4 = "4321", balanceCents = 100000))
        store.upsertAccount(store.accounts.getValue(w).copy(balanceCents = 10000))
    }
    private suspend fun send(event: ParsedEvent) = fusion.ingestParsedEvent(event, classifier)
    private suspend fun verify(count: Int, sources: Int) {
        val rows = store.getAllTransactions()
        assertEquals(count, rows.size)
        assertEquals(100000L - 2000L * count, store.accounts[d]!!.balanceCents)
        assertEquals(10000L, store.accounts[w]!!.balanceCents)
        assertTrue(rows.all { it.accountId == d && it.channel == "支付宝" && it.status == TransactionStatus.BOOKED })
        assertEquals(sources, rows.sumOf { it.evidence.size })
        assertEquals(count, store.entriesAfter(d,0).size)
        val index = LedgerIndex(rows,store.getAccounts(),store.getCategories(),emptyList(),emptyMap(),emptySet())
        val result = index.search(LedgerQuery(LedgerPeriod.TODAY).toggle("渠道","支付宝").toggle("账户",d), time.ledgerDate(),1)
        assertEquals(count,result.rows.size)
        assertEquals(count * 2000L, ledgerTotals(result.rows,index.allocation).expense)
    }

    @Test fun n1PaymentBankSmsReplay() = runTest {
        start()
        send(a); send(b); send(sms)
        assertEquals(IngestionOutcome.DuplicateIgnored, send(sms))
        verify(1,3)
    }
    @Test fun n2BankFirstPreservesNote() = runTest {
        start()
        send(b); send(sms)
        store.upsertTransaction(store.getAllTransactions().single().copy(userNote = "保留"))
        assertTrue(send(a) is IngestionOutcome.Merged)
        verify(1,3)
        assertEquals("保留", store.getAllTransactions().single().userNote)
    }
    @Test fun n3TwoDifferentPaymentNumbers() = runTest {
        start()
        send(a); send(a.copy(externalOrderNo = "A2", occurredAt = time + 5000))
        verify(2,2)
    }
    @Test fun n4UnknownFundingNeedsDecision() = runTest {
        start()
        send(b); send(a.copy(cardLast4 = null, merchant = null))
        val pending = store.getAllTransactions().single { it.status == TransactionStatus.PENDING_REVIEW }
        assertEquals(98000L,store.accounts[d]!!.balanceCents)
        assertEquals(10000L,store.accounts[w]!!.balanceCents)
        fusion.mergeTransactionsManually(pending.candidateId!!,pending.id)
        verify(1,2)
    }

    @Test fun cutoffsAndExplanations() = runTest {
        start()
        store.upsertAccount(store.accounts.getValue(d).copy(balanceCents = 98000))
        engine.calibrateBalance(d,100000,DataSource.CMB_APP,null,time)
        assertEquals(2000L,store.getCalibrationLogs().single().unexplainedCents)
        assertNull(engine.calibrateBalance(d,110000,DataSource.CMB_APP,null,time - 1))
        val income = TransactionEntity(id="past", type=TransactionType.INCOME,title="补录",accountId=d,
            occurredAt=time-1000,baseAmountCents=2000,originalAmountCents=2000)
        store.upsertTransaction(income)
        engine.applyBalanceEffect(income)
        assertEquals(100000L,store.accounts[d]!!.balanceCents)
        assertTrue(store.getCalibrationLogs().single().resolved)
        engine.softDeleteTransaction(income.id)
        assertEquals(2000L,store.getCalibrationLogs().single().unexplainedCents)
        engine.applyBalanceEffect(income.copy(id="later",occurredAt=time+1000))
        assertEquals(102000L,store.accounts[d]!!.balanceCents)
        assertEquals(2000L,store.getCalibrationLogs().single().unexplainedCents)
    }
}
