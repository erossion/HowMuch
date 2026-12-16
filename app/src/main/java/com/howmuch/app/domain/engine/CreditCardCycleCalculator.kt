package com.howmuch.app.domain.engine

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit

data class CreditCardStatementInfo(
    val billedStartMs: Long,
    val billedEndMs: Long,
    val unbilledStartMs: Long,
    val nextBillingDate: LocalDate,
    val nextRepaymentDate: LocalDate,
    val daysUntilRepayment: Long
)

object CreditCardCycleCalculator {

    fun calculate(
        billingDay: Int,
        repaymentDay: Int,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): CreditCardStatementInfo {
        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        val safeBill = billingDay.coerceIn(1, 31)
        val safeRepay = repaymentDay.coerceIn(1, 31)

        val thisYm = YearMonth.from(today)
        val lastYm = thisYm.minusMonths(1)
        val prev2Ym = thisYm.minusMonths(2)
        val nextYm = thisYm.plusMonths(1)

        val thisBillDate = LocalDate.of(thisYm.year, thisYm.month, safeBill.coerceAtMost(thisYm.lengthOfMonth()))
        val latestBillDate = if (!today.isBefore(thisBillDate)) {
            thisBillDate
        } else {
            LocalDate.of(lastYm.year, lastYm.month, safeBill.coerceAtMost(lastYm.lengthOfMonth()))
        }
        val prevBillDate = if (!today.isBefore(thisBillDate)) {
            LocalDate.of(lastYm.year, lastYm.month, safeBill.coerceAtMost(lastYm.lengthOfMonth()))
        } else {
            LocalDate.of(prev2Ym.year, prev2Ym.month, safeBill.coerceAtMost(prev2Ym.lengthOfMonth()))
        }

        val nextBillDate = if (today.isBefore(thisBillDate)) {
            thisBillDate
        } else {
            LocalDate.of(nextYm.year, nextYm.month, safeBill.coerceAtMost(nextYm.lengthOfMonth()))
        }

        // Unbilled starts the day after latestBillDate (or inclusive of latestBillDate+1)
        val unbilledStartDate = latestBillDate.plusDays(1)
        val billedStartDate = prevBillDate.plusDays(1)
        val billedEndDate = latestBillDate

        val thisRepayDate = LocalDate.of(thisYm.year, thisYm.month, safeRepay.coerceAtMost(thisYm.lengthOfMonth()))
        val nextRepayDate = if (!thisRepayDate.isBefore(today)) {
            thisRepayDate
        } else {
            LocalDate.of(nextYm.year, nextYm.month, safeRepay.coerceAtMost(nextYm.lengthOfMonth()))
        }
        val daysUntil = ChronoUnit.DAYS.between(today, nextRepayDate).coerceAtLeast(0L)

        return CreditCardStatementInfo(
            billedStartMs = billedStartDate.atStartOfDay(zoneId).toInstant().toEpochMilli(),
            billedEndMs = billedEndDate.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli() - 1L,
            unbilledStartMs = unbilledStartDate.atStartOfDay(zoneId).toInstant().toEpochMilli(),
            nextBillingDate = nextBillDate,
            nextRepaymentDate = nextRepayDate,
            daysUntilRepayment = daysUntil
        )
    }
}
