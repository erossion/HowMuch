package com.howmuch.app

import com.howmuch.app.data.local.*
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.engine.*
import com.howmuch.app.domain.model.TransactionType
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class RecurringTest {
    private fun ms(day:String)=LocalDate.parse(day).atTime(9,15).atZone(ledgerZone).toInstant().toEpochMilli()
    private fun series(day:String,frequency:String="MONTH"):ScheduleSeries {
        val tx=TransactionEntity(type=TransactionType.EXPENSE,title="测试",accountId="A",occurredAt=ms(day),
            originalAmountCents=1500,baseAmountCents=1500)
        return ScheduleSeries("repeat",tx.occurredAt,frequency,Json.encodeToString(tx),"[]")
    }

    @Test fun leapAndMonthEnd() {
        for(y in 2023..2024) for(d in 29..31) {
            val s=series("$y-01-$d")
            assertEquals(ms("$y-02-"+if(y==2023) "28" else "29"),s.dateAt(1))
            assertEquals(ms("$y-03-$d"),s.dateAt(2))
            val a=s.instance(1)
            val b=s.instance(2)
            assertNotEquals(a.id,b.id)
            assertNotEquals(a.template().syncId,b.template().syncId)
            assertEquals(a.id,a.template().id)
        }
    }

    @Test fun weeklyAndReschedule() {
        val s=series("2024-12-28","WEEK")
        val plan=s.instance(0).adjust(BookTime(ms("2024-12-30"),true))
        assertEquals(ms("2024-12-30"),plan.due)
        assertEquals(plan.due,plan.template().occurredAt)
        assertEquals(ms("2025-01-04"),s.dateAt(1))
        assertEquals(1, s.dueDates(plan,plan.due-1).size)
        assertTrue(runCatching { s.dateAt(-1) }.isFailure)
        assertTrue(runCatching { s.copy(frequency="BAD").dateAt(1) }.isFailure)
    }

    @Test fun missedAndAmount() {
        val s=series("2026-10-31")
        val plan=s.instance(0)
        assertEquals(listOf(ms("2026-10-31"),ms("2026-11-30"),ms("2026-12-31")),s.dueDates(plan,ms("2026-12-31")))
        assertTrue(s.dueDates(plan,plan.due-1).isEmpty())
        val revised=s.adjustAmount(1521)
        assertEquals(1521L,revised.instance(1).template().baseAmountCents)
        assertEquals(1500L,plan.template().originalAmountCents)
        assertTrue(runCatching { s.adjustAmount(0) }.isFailure)
    }

    @Test fun merchantBackfillExcludesConflictsGenericNamesAndOtherDirections() {
        val row=MerchantRow("1",TransactionType.EXPENSE,"模拟咖啡店","测试",100,1)
        val rule=com.howmuch.app.data.local.entity.MerchantCategoryRuleEntity(
            merchantKeyword="咖啡",transactionType=TransactionType.EXPENSE,categoryId="food")
        val rows=listOf(row,row.copy(id="2",type=TransactionType.INCOME),row.copy(id="3",type=TransactionType.REFUND),
            row.copy(id="4",merchant="微信支付"),row.copy(id="5",merchant=null,title="模拟咖啡店"))
        fun matches(vararg rules:com.howmuch.app.data.local.entity.MerchantCategoryRuleEntity)=
            com.howmuch.app.ui.backfill(rows,rules.toList()).map { it.row.id }
        assertEquals(listOf("1"),matches(rule,rule.copy(merchantKeyword="微信支付")))
        assertTrue(matches(rule,rule.copy(categoryId="other")).isEmpty())
        assertTrue(matches(rule.copy(deletedAt=1L)).isEmpty())
    }
}
