package com.howmuch.app

import com.howmuch.app.domain.engine.*
import com.howmuch.app.data.local.Schedule
import com.howmuch.app.data.local.entity.*
import com.howmuch.app.domain.model.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import java.time.*
import org.junit.Assert.*
import org.junit.Test

class TimelineTest {
    private val ms=LocalDateTime.parse("2024-02-29T23:59").atZone(ledgerZone).toInstant().toEpochMilli()
    private val tx=TransactionEntity(type=TransactionType.EXPENSE,accountId="bank",title="synthetic",
        originalAmountCents=10000,baseAmountCents=10000,occurredAt=ms,mergedSources="MANUAL")

    @Test fun leapAndUnknown() {
        assertEquals("2024-03-01 00:00",tx.bookTime().shift(0,1).display())
        assertEquals("2024-02-28 23:59",tx.bookTime().shift(-1,0).display())
        assertTrue(runCatching { BookTime(ms,true).shift(0,1) }.isFailure)
        assertTrue(runCatching { tx.retime(BookTime(System.currentTimeMillis()+86400000)) }.isFailure)
    }

    @Test fun manualMovesBankStaysAndDecisionSurvives() {
        val whenEdited=tx.bookTime().shift(-90,0)
        assertEquals(whenEdited.ms,tx.retime(whenEdited).postings().single().occurredAt)
        val bank=tx.copy(id="bank-row",mergedSources="BILL_IMPORT",evidence=listOf(
            SourceEvidence("BILL_IMPORT","CMB",null,ms,10000,null,"1234",null)))
        val edited=bank.retime(whenEdited)
        assertEquals(bank.postings(),edited.postings())
        assertEquals(bank.evidence,edited.evidence)
        assertEquals(whenEdited,edited.displayDate(false).bookTime())
        assertEquals(bank.bookTime(),edited.displayDate(true).bookTime())
        val old=DuplicateDetector.keepBoth(bank,tx)
        assertTrue(DuplicateDetector.detectSuspects(listOf(old.retime(whenEdited),tx.retime(whenEdited))).isEmpty())
    }

    @Test fun exactPlanScopeAndRejections() {
        val plan=Schedule("p",ms,Json.encodeToString(tx),"[]")
        val rows=listOf(-3L,-2L,0L,2L,3L).map { tx.copy(id=it.toString(),occurredAt=ms+86400000L*it) }+
            listOf(tx.copy(accountId="other"),tx.copy(originalCurrency="USD"),tx.copy(type=TransactionType.INCOME),
                tx.copy(originalAmountCents=9999),tx.copy(deletedAt=ms))
        assertEquals(setOf("-2","0","2"),plan.candidates(rows).map { it.id }.toSet())
        assertEquals(2,plan.copy(rejected="0").candidates(rows).size)
        assertTrue(plan.copy(closed=true,linked="0").candidates(rows).isEmpty())
    }

    @Test fun crossMonthRefund() {
        val sale=tx.retime(tx.bookTime().date(LocalDate.of(2024,11,30)))
        val refund=tx.copy(id="r",type=TransactionType.REFUND,baseAmountCents=3000,
            relatedTransactionId=sale.id,occurredAt=sale.occurredAt+60000)
        val allocation=refundAllocations(listOf(sale,refund))
        assertEquals(7000L,ledgerTotals(listOf(sale),allocation).netExpense)
        assertEquals(3000L,ledgerTotals(listOf(refund),allocation).refunds)
    }
}
