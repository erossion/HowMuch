package com.howmuch.app.domain.engine

import com.howmuch.app.data.local.Schedule
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.model.TransactionStatus
import kotlinx.serialization.json.Json
import java.time.temporal.ChronoUnit

fun Schedule.template() = Json.decodeFromString<TransactionEntity>(draft)
fun TransactionEntity.sameOriginalPayment(other: TransactionEntity): Boolean =
    ledgerId == other.ledgerId &&
        originalAmountCents == other.originalAmountCents &&
        originalCurrency.equals(other.originalCurrency, ignoreCase = true) &&
        type == other.type &&
        accountId == other.accountId &&
        targetAccountId == other.targetAccountId &&
        other.deletedAt == null &&
        other.status != TransactionStatus.IGNORED

fun TransactionEntity.samePayment(other: TransactionEntity): Boolean =
    sameOriginalPayment(other) && baseAmountCents == other.baseAmountCents

fun TransactionEntity.isFxBaseMismatchWith(other: TransactionEntity): Boolean =
    sameOriginalPayment(other) && baseAmountCents != other.baseAmountCents

fun Schedule.acceptsLinkedTransaction(tx: TransactionEntity): Boolean {
    val tpl = template()
    return tx.deletedAt == null &&
        tx.status == TransactionStatus.BOOKED &&
        tpl.sameOriginalPayment(tx) &&
        (!tpl.originalCurrency.equals("CNY", ignoreCase = true) || tx.baseAmountCents == tpl.baseAmountCents)
}

fun Schedule.candidates(rows: List<TransactionEntity>): List<TransactionEntity> {
    if (closed) return emptyList()
    val original = template()
    val skip = rejected.split(",").toSet()
    return rows.filter { tx ->
        tx.id !in skip && original.sameOriginalPayment(tx) &&
            ChronoUnit.DAYS.between(due.ledgerDate(), (tx.sourceAt ?: tx.occurredAt).ledgerDate()) in -2L..2L
    }.sortedByDescending { it.merchant == original.merchant || it.title == original.title }
}
