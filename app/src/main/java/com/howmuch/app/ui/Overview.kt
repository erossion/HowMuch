package com.howmuch.app.ui

import com.howmuch.app.data.local.HowMuchDatabase
import com.howmuch.app.data.local.statsRevision
import com.howmuch.app.domain.engine.*
import com.howmuch.app.domain.model.AmountFormatter
import com.howmuch.app.domain.model.TransactionType
import java.time.LocalDate
import java.time.temporal.ChronoUnit

internal fun HowMuchDatabase.overviewText(state:MainUiState,cash:Boolean,hide:Boolean,now:Long=System.currentTimeMillis()):String {
    if(hide) return "金额已隐藏"
    val sql=openHelper.readableDatabase
    val today=now.ledgerDate()
    fun cycle(delta:Int)=BudgetCycleCalculator.cycleForOffset(state.settings.budgetCycleStartDay,state.cycleOffset+delta,now)
    val current=cycle(0)
    val start=current.startMs.ledgerDate()
    if(start>today) return "本周期尚未开始"
    val end=minOf(current.endMs.ledgerDate(),today)
    val elapsed=ChronoUnit.DAYS.between(start,end)
    fun money(n:Long)=(if(n<0) "−" else "")+AmountFormatter.formatCentsPlain(n)
    val expenses=state.transactions.filter { it.type==TransactionType.EXPENSE && it.deletedAt==null &&
        it.status==com.howmuch.app.domain.model.TransactionStatus.BOOKED }
    fun totals(from:LocalDate,to:LocalDate):Pair<Long,Long> {
        var income=0L
        var expense=0L
        sql.query("SELECT kind,sum(cents) FROM day_total WHERE day BETWEEN ? AND ? AND cash=? GROUP BY kind",
            arrayOf(from.toString(),to.toString(),if(cash) 1 else 0)).use { c ->
            while(c.moveToNext()) when(c.getString(0)) {
                "EXPENSE" -> expense+=c.getLong(1)
                "INCOME" -> income+=c.getLong(1)
                "REFUND" -> if(cash) income+=c.getLong(1)
            }
        }
        // The snapshot includes all originals with linked refunds, also across years.
        if(!cash) expense-=expenses.sumOf { tx ->
            if(tx.occurredAt.ledgerDate() in from..to) state.refunds[tx.id]?:0L else 0L
        }
        return income to expense
    }
    val (income,expense)=totals(start,end)
    val (yi,ye)=totals(end.withDayOfYear(1),end)
    fun difference(n:Long)=if(n>0) "+"+money(n) else money(n)
    fun compare(delta:Int):String {
        val range=cycle(delta)
        val a=range.startMs.ledgerDate()
        val b=if(today<current.endMs.ledgerDate()) minOf(a.plusDays(elapsed),range.endMs.ledgerDate()) else range.endMs.ledgerDate()
        val (i,e)=totals(a,b)
        return "$a 至 $b\n收入差 "+difference(income-i)+" · 支出差 "+difference(expense-e)
    }
    val top=expenses.filter { it.displayDate(cash).occurredAt.ledgerDate() in start..end && !it.merchant.isNullOrBlank() }
        .groupBy { it.merchant!!.trim() }.mapValues { (_,txs) ->
            txs.sumOf { it.baseAmountCents - if(cash) 0L else state.refunds[it.id]?:0L }
        }.entries.filter { it.value>0 }.sortedByDescending { it.value }.take(5)
    val result=buildString {
        appendLine("$start 至 $end")
        appendLine("本期收入 "+money(income)+" · 支出 "+money(expense))
        appendLine("环比 "+compare(-1))
        appendLine("同比 "+compare(-12))
        appendLine("年初至 $end")
        appendLine("收入 "+money(yi)+" · 支出 "+money(ye)+" · 结余 "+money(yi-ye))
        append(if(cash) "资金流入含退款 · 支出商户前五" else "消费已扣关联退款 · 支出商户前五")
        top.forEach { append("\n"+it.key+"  "+money(it.value)) }
    }
    return if(sql.statsRevision()==state.revision) result else "记录已变化，请重新展开"
}
