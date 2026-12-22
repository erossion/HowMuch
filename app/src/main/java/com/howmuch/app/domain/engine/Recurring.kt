package com.howmuch.app.domain.engine

import com.howmuch.app.data.local.Schedule
import com.howmuch.app.data.local.ScheduleSeries
import com.howmuch.app.data.local.entity.TransactionEntity
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

// Always count from the original anchor so February never shifts March.
fun ScheduleSeries.dateAt(period:Int):Long {
    require(period in 0..100000)
    val base=BookTime(anchor).local
    return when(frequency) {
        "MONTH" -> base.plusMonths(period.toLong())
        "WEEK" -> base.plusWeeks(period.toLong())
        else -> error("未知周期")
    }.toInstant().toEpochMilli()
}

fun ScheduleSeries.instance(period:Int):Schedule {
    val due=dateAt(period)
    val tx=Json.decodeFromString<TransactionEntity>(draft).copy(
        id=UUID.randomUUID().toString(),syncId=UUID.randomUUID().toString(),occurredAt=due)
    return Schedule(tx.id,due,Json.encodeToString(tx),tags,seriesId=id,periodIndex=period)
}

fun ScheduleSeries.dueDates(plan:Schedule,now:Long=System.currentTimeMillis()):List<Long> {
    require(plan.seriesId==id && !plan.closed)
    val first=requireNotNull(plan.periodIndex)
    val time=plan.template().bookTime()
    // Limit each preview and command to 120 skipped instances.
    return buildList {
        for(i in first..first+120) {
            val date=if(i==first) plan.due else dateAt(i)
            if(time.copy(ms=date).future(now)) break
            add(date)
        }
    }
}

fun Schedule.adjust(time:BookTime):Schedule {
    val tx=template().copy(occurredAt=time.ms,dateOnly=time.dayOnly)
    return copy(due=time.ms,draft=Json.encodeToString(tx),rejected="",reminded=false)
}

fun ScheduleSeries.adjustAmount(cents:Long):ScheduleSeries {
    val tx=Json.decodeFromString<TransactionEntity>(draft)
    require(tx.originalCurrency=="CNY" && tx.exchangeRate==1.0 && cents>0)
    return copy(draft=Json.encodeToString(tx.copy(baseAmountCents=cents,originalAmountCents=cents)),revision=revision+1)
}
