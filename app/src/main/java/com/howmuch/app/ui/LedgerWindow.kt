package com.howmuch.app.ui

import com.howmuch.app.data.local.*
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.engine.*
import com.howmuch.app.domain.model.*
import java.time.LocalDate
import kotlinx.coroutines.*

data class LedgerWindow(val ids:List<String>,val uncategorized:List<String>,val uncatSum:Long,
    val totals:LedgerTotals,val excluded:Int,val range:CycleRange)

private data class Hit(val id:String,val stamp:Long,val amount:Long)

suspend fun TimelineDao.ordered(ids:List<String>) = ids.chunked(400).flatMap { chunk ->
    val byId=load(chunk).associateBy { it.id }
    chunk.mapNotNull { byId[it] }
}

suspend fun TimelineDao.window(query:LedgerQuery,state:MainUiState,today:LocalDate,day:Int):LedgerWindow = withContext(Dispatchers.Default) {
    val all = query.text.isNotBlank() && query.searchAll
    val range = (if(all) LedgerQuery(LedgerPeriod.ALL) else query).range(today,day)
    val suspects=state.duplicateSuspects.flatMap { listOf(it.primary.id,it.duplicate.id) }.toSet()
    val hits=ArrayList<Hit>()
    val uncategorized=ArrayList<String>()
    var sum=0L
    var excluded=0
    var totals=LedgerTotals(0,0,0,0,0,0)
    var after=0L
    val radius = if(!all && query.period==LedgerPeriod.CUSTOM) 86400000L else 0L
    var start=range.startMs-radius
    val lookups = SearchLookups(state.accounts,state.categories,state.tags)
    while(true) {
        ensureActive()
        val page = if(query.cashDates) cashPage(start,range.endMs+radius,after)
            else windowPage(start,range.endMs+radius,after)
        val rows = page.map { if(query.cashDates) it.tx.displayDate(true) else it.tx }
        if(rows.isEmpty()) break
        val result=LedgerIndex(rows,state.accounts,state.categories,state.tags,state.txTagMap,suspects,state.refunds,lookups)
            .search(query,today,day)
        excluded+=result.excluded
        val part=ledgerTotals(result.rows,state.refunds)
        totals=LedgerTotals(totals.income+part.income,totals.expense+part.expense,totals.refunds+part.refunds,
            totals.transfers+part.transfers,totals.netExpense+part.netExpense,totals.pending+part.pending)
        for(tx in result.rows) {
            hits+=Hit(tx.id,tx.occurredAt,tx.baseAmountCents)
            if(tx.status==TransactionStatus.BOOKED && tx.type==TransactionType.EXPENSE &&
                tx.categoryId==SeedData.CAT_EXPENSE_UNCATEGORIZED) {
                uncategorized+=tx.id
                sum+=tx.baseAmountCents
            }
        }
        if(rows.size<400) break
        start=page.last().effectiveAt
        after=page.last().cursorRowId
    }
    val sort=when(query.sort) {
        LedgerSort.NEW -> compareByDescending<Hit>{it.stamp}
        LedgerSort.OLD -> compareBy<Hit>{it.stamp}
        LedgerSort.LARGE -> compareByDescending<Hit>{it.amount}
        LedgerSort.SMALL -> compareBy<Hit>{it.amount}
    }
    hits.sortWith(sort.thenBy { it.id })
    LedgerWindow(hits.map { it.id },uncategorized,sum,totals,excluded,range)
}
