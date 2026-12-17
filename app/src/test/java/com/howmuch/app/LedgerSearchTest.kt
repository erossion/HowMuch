package com.howmuch.app

import com.howmuch.app.data.local.SeedData
import com.howmuch.app.data.local.entity.*
import com.howmuch.app.domain.engine.*
import com.howmuch.app.domain.model.*
import org.junit.Test
import org.junit.Assert.*
import java.time.*

class LedgerSearchTest {
    private val today = LocalDate.of(2026,12,16)
    private fun ms(s: String) = LocalDateTime.parse(s).atZone(ledgerZone).toInstant().toEpochMilli()
    private val card = SeedData.defaultAccounts().single { it.id==SeedData.ACC_CMB_DEBIT }.copy(cardLast4="4321")
    private val a = TransactionEntity(id="A",type=TransactionType.EXPENSE,title="商户甲",merchant="商户甲",
        channel="支付宝",occurredAt=ms("2026-11-30T23:59:59.999"),baseAmountCents=2000,originalAmountCents=2000,
        accountId=card.id,externalOrderNo="A1",userNote="=SUM(1,2)",mergedSources="ALIPAY_NOTIFY,CMB_APP",sourceCount=2)
    private val b = a.copy(id="B",type=TransactionType.REFUND,occurredAt=ms("2026-12-01T00:00:00"),relatedTransactionId="A",
        originalAmountCents=800,baseAmountCents=800,externalOrderNo="R1",userNote="")
    private val c = a.copy(id="C",dateOnly=true,occurredAt=ms("2026-12-01T12:00:00"),externalOrderNo="C1")
    private val pending = a.copy(id="P",status=TransactionStatus.PENDING_REVIEW,occurredAt=ms("2026-12-31T23:59:59.999"))
    private val index = LedgerIndex(listOf(a,b,c,pending,a),listOf(card),emptyList(),listOf(TagEntity("tag","差旅")),
        mapOf("A" to listOf("tag")),emptySet())
    private fun result(q: LedgerQuery) = index.search(q,today,15)
    @Test fun monthAndRefundBasis() {
        val december = result(LedgerQuery()).rows
        assertEquals(listOf("P","C","B"),december.map { it.id })
        assertEquals(LedgerTotals(0,2000,800,0,2000,1),ledgerTotals(december,index.allocation))
        val november = result(LedgerQuery(LedgerPeriod.LAST_MONTH)).rows
        assertEquals(LedgerTotals(0,2000,0,0,1200,0),ledgerTotals(november,index.allocation))
    }
    @Test fun searchAndScope() {
        val query = LedgerQuery(text="商户甲 金额=20.00 尾号=4321 单号=A1 差旅")
            .toggle("账户",card.id).toggle("来源","CMB_APP").toggle("渠道","支付宝").toggle("多来源","多来源")
        assertEquals("A",result(query).rows.single().id)
        assertTrue(result(query.copy(searchAll=false)).rows.isEmpty())
        assertTrue(result(query.copy(max="19.99")).rows.isEmpty())
        assertNull(cents("0.001"))
    }
    @Test fun repeatedSearchKeepsExactIdsAndCaseInsensitiveFreeTextSeparate() {
        val evidence = SourceEvidence("CMB_APP", "CMB", "Bank-7", a.occurredAt, 2000, "Cafe虹", "5678", "支付宝")
        val enriched = a.copy(evidence = listOf(evidence))
        val ledger = LedgerIndex(listOf(enriched,b),listOf(card),emptyList(),emptyList(),emptyMap(),emptySet())
        fun find(text: String) = ledger.search(LedgerQuery(text = text), today, 15).rows.map { it.id }
        repeat(2) {
            assertEquals(listOf("A"),find("支付宝 商户甲 cafe虹 bank-7"))
            assertEquals(listOf("A"),find("单号=Bank-7 尾号=5678 金额=20.00"))
            assertTrue(find("单号=bank-7").isEmpty())
            assertTrue(find("单号=").isEmpty())
            assertTrue(find("尾号=").isEmpty())
            assertTrue(find("金额=0.001").isEmpty())
            assertTrue(find("商户甲商户甲").isEmpty())
        }
    }
    @Test fun minutePrecisionAndCsvSafety() {
        val q=LedgerQuery(LedgerPeriod.CUSTOM,from="2026-12-01 00:00",to="2026-12-01 00:00")
        assertEquals("B",result(q).rows.single().id)
        assertEquals(1,result(q).excluded)
        assertEquals(2,result(q.copy(includeUndatedTimes=true)).rows.size)
        val csv=ledgerCsv(listOf(a,c),listOf(card),emptyList())
        assertTrue(csv.contains("'=SUM(1,2)"))
        assertTrue(csv.contains("2026-12-01\"") && csv.contains("Asia/Shanghai"))
        assertFalse(csv.contains("T12:00"))
    }
    @Test fun leapYearWeekAndBudget() {
        val leap=LocalDate.of(2024,2,29)
        fun range(period:LedgerPeriod)=LedgerQuery(period).range(leap,31)
        assertEquals(ms("2024-02-01T00:00"),range(LedgerPeriod.MONTH).startMs)
        assertEquals(ms("2024-03-01T00:00")-1,range(LedgerPeriod.MONTH).endMs)
        assertEquals(ms("2024-02-26T00:00"),range(LedgerPeriod.WEEK).startMs)
        assertEquals(ms("2024-02-29T00:00"),range(LedgerPeriod.BUDGET).startMs)
        assertEquals(ms("2024-01-31T00:00"),range(LedgerPeriod.LAST_BUDGET).startMs)
    }
}
