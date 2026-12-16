package com.howmuch.app.domain.engine

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class CycleRange(
    val startMs: Long,
    val endMs: Long,
    val label: String
)

object BudgetCycleCalculator {

    fun currentCycle(
        cycleStartDay: Int,
        nowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): CycleRange = cycleForOffset(cycleStartDay, 0, nowMs, zoneId)

    fun cycleForOffset(
        cycleStartDay: Int,
        monthOffset: Int,
        referenceNowMs: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): CycleRange {
        val safeDay = cycleStartDay.coerceIn(1, 31)
        val today = Instant.ofEpochMilli(referenceNowMs).atZone(zoneId).toLocalDate()
        val thisMonthStartDay = clampedDay(YearMonth.from(today), safeDay)

        val currentStartMonth = if (today.dayOfMonth >= thisMonthStartDay) {
            YearMonth.from(today)
        } else {
            YearMonth.from(today).minusMonths(1)
        }

        val targetStartMonth = currentStartMonth.plusMonths(monthOffset.toLong())
        val targetEndMonth = targetStartMonth.plusMonths(1)

        val startDate = LocalDate.of(
            targetStartMonth.year,
            targetStartMonth.month,
            clampedDay(targetStartMonth, safeDay)
        )
        val nextStartDate = LocalDate.of(
            targetEndMonth.year,
            targetEndMonth.month,
            clampedDay(targetEndMonth, safeDay)
        )
        val displayEndDate = nextStartDate.minusDays(1)

        val startMs = startDate.atStartOfDay(zoneId).toInstant().toEpochMilli()
        val endMs = nextStartDate.atStartOfDay(zoneId).toInstant().toEpochMilli() - 1L

        val fmt = DateTimeFormatter.ofPattern("MM/dd")
        val label = if (safeDay == 1) {
            "${targetStartMonth.year}年${targetStartMonth.monthValue}月"
        } else {
            "${startDate.format(fmt)} - ${displayEndDate.format(fmt)}"
        }
        return CycleRange(startMs = startMs, endMs = endMs, label = label)
    }

    private fun clampedDay(ym: YearMonth, desiredDay: Int): Int =
        desiredDay.coerceAtMost(ym.lengthOfMonth())
}
