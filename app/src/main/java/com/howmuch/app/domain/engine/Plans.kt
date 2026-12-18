package com.howmuch.app.domain.engine

import com.howmuch.app.data.local.Schedule
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.model.TransactionStatus
import kotlinx.serialization.json.Json
import java.time.temporal.ChronoUnit

fun Schedule.template() = Json.decodeFromString<TransactionEntity>(draft)
fun TransactionEntity.samePayment(other:TransactionEntity):Boolean =
    originalAmountCents==other.originalAmountCents && originalCurrency==other.originalCurrency &&
        type==other.type && accountId==other.accountId && targetAccountId==other.targetAccountId &&
        other.deletedAt==null && other.status!=TransactionStatus.IGNORED

fun Schedule.candidates(rows:List<TransactionEntity>):List<TransactionEntity> {
    if(closed) return emptyList()
    val original=template()
    val skip=rejected.split(",").toSet()
    return rows.filter { tx ->
        tx.id !in skip && original.samePayment(tx) &&
            ChronoUnit.DAYS.between(due.ledgerDate(),(tx.sourceAt?:tx.occurredAt).ledgerDate()) in -2L..2L
    }.sortedByDescending { it.merchant==original.merchant || it.title==original.title }
}
