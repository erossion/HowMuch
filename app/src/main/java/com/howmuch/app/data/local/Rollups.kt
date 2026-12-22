package com.howmuch.app.data.local

import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import com.howmuch.app.domain.engine.*
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.model.TransactionType

/** Derived only. Track old and new calendar days, including REPLACE, independently of UI lifecycle. */
internal fun installRollups(db:SupportSQLiteDatabase) {
    db.execSQL("CREATE TABLE IF NOT EXISTS dirty_day (day TEXT PRIMARY KEY)")
    db.execSQL("CREATE TABLE IF NOT EXISTS day_total (day TEXT, cash INTEGER, kind TEXT, cents INTEGER, PRIMARY KEY(day,cash,kind))")
    db.execSQL("CREATE TABLE IF NOT EXISTS month_total (month TEXT, cash INTEGER, kind TEXT, cents INTEGER, PRIMARY KEY(month,cash,kind))")
    for((op,row) in listOf("BEFORE INSERT" to "prev","AFTER INSERT" to "NEW","BEFORE DELETE" to "OLD","BEFORE UPDATE" to "OLD","AFTER UPDATE" to "NEW")) {
        val from = if(row=="prev") " FROM transactions prev WHERE prev.id=NEW.id" else ""
        val marks = listOf("$row.occurredAt","coalesce($row.fundsAt,$row.occurredAt)").joinToString("") {
            "INSERT OR REPLACE INTO dirty_day SELECT date($it/1000,'unixepoch','+8 hours')$from;"
        }
        db.execSQL("CREATE TRIGGER IF NOT EXISTS invalidate_${op.replace(' ','_')} $op ON transactions BEGIN $marks END")
    }
    if(db.number("SELECT count(*) FROM day_total")==0L) {
        for(expr in listOf("occurredAt","coalesce(fundsAt,occurredAt)"))
            db.execSQL("INSERT OR IGNORE INTO dirty_day SELECT date($expr/1000,'unixepoch','+8 hours') FROM transactions")
    }
}

internal suspend fun HowMuchDatabase.trends(day:Int,offset:Int,refunds:List<TransactionEntity>):List<Pair<Triple<String,Long,Long>,Triple<String,Long,Long>>> {
    val sql = openHelper.readableDatabase
    if (sql.number("SELECT EXISTS(SELECT 1 FROM dirty_day)") != 0L) withTransaction {
    if(sql.number("SELECT EXISTS(SELECT 1 FROM dirty_day)")!=0L) {
        sql.execSQL("DELETE FROM day_total WHERE day IN (SELECT day FROM dirty_day)")
        for((cash,expr) in listOf("occurredAt","coalesce(fundsAt,occurredAt)").withIndex()) {
            val date = "date($expr/1000,'unixepoch','+8 hours')"
            sql.execSQL("""INSERT INTO day_total SELECT $date,$cash,type,sum(baseAmountCents) FROM transactions
                WHERE deletedAt IS NULL AND status='BOOKED' AND $date IN (SELECT day FROM dirty_day) GROUP BY $date,type""")
        }
        val dirtyMonths = "SELECT substr(day,1,7) FROM dirty_day"
        sql.execSQL("DELETE FROM month_total WHERE month IN ($dirtyMonths)")
        sql.execSQL("INSERT INTO month_total SELECT substr(day,1,7),cash,kind,sum(cents) FROM day_total WHERE substr(day,1,7) IN ($dirtyMonths) GROUP BY substr(day,1,7),cash,kind")
        sql.execSQL("DELETE FROM dirty_day")
    }
    }
    val allocation=refundAllocations(refunds)
    val cycles=(-5..0).map { BudgetCycleCalculator.cycleForOffset(day,offset+it) }
    val monthly=cycles.all {
        val start=it.startMs.ledgerDate()
        start.dayOfMonth==1 && it.endMs.ledgerDate()==start.plusMonths(1).minusDays(1)
    }
    val key=if(monthly) "month" else "day"
    fun bucket(ms:Long) = ms.ledgerDate().toString().take(if(monthly) 7 else 10)
    val totals=cycles.map { mutableMapOf<Pair<Int,String>,Long>() }
    val ranges=cycles.map { bucket(it.startMs)..bucket(it.endMs) }
    sql.query("SELECT $key,cash,kind,cents FROM ${key}_total WHERE $key BETWEEN ? AND ?",
        arrayOf(ranges.first().start,ranges.last().endInclusive)).use { c ->
        while(c.moveToNext()) {
            val index=ranges.indexOfFirst { c.getString(0) in it }
            if(index<0) continue
            val pair=c.getInt(1) to c.getString(2)
            totals[index][pair]=(totals[index][pair]?:0L)+c.getLong(3)
        }
    }
    return cycles.mapIndexed { index,cycle ->
        fun total(cash:Int,kind:String)=totals[index][cash to kind]?:0L
        val reduction=refunds.filter { it.type==TransactionType.EXPENSE && it.occurredAt in cycle.startMs..cycle.endMs }.sumOf { allocation[it.id]?:0 }
        Triple(cycle.label.takeLast(5),total(0,"EXPENSE")-reduction,total(0,"INCOME")) to
            Triple(cycle.label.takeLast(5),total(1,"EXPENSE"),total(1,"INCOME")+total(1,"REFUND"))
    }
}
