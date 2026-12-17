package com.howmuch.app.domain.engine

import com.howmuch.app.data.local.SeedData
import com.howmuch.app.data.local.entity.*
import com.howmuch.app.domain.model.*
import kotlinx.serialization.Serializable
import java.time.*
import java.time.temporal.TemporalAdjusters

val ledgerZone: ZoneId = ZoneId.of("Asia/Shanghai")
fun Long.ledgerDate(): LocalDate = Instant.ofEpochMilli(this).atZone(ledgerZone).toLocalDate()
private fun LocalDate.start() = atStartOfDay(ledgerZone).toInstant().toEpochMilli()
fun cents(value: String): Long? = runCatching {
    value.trim().toBigDecimal().movePointRight(2).longValueExact().takeIf { it >= 0 }
}.getOrNull()

enum class LedgerPeriod(val label: String) {
    MONTH("本月"), TODAY("今天"), YESTERDAY("昨天"), WEEK("本周"), LAST_WEEK("上周"),
    SEVEN("近7天"), THIRTY("近30天"), LAST_MONTH("上月"), QUARTER("本季度"),
    LAST_QUARTER("上季度"), YEAR("今年"), LAST_YEAR("去年"), BUDGET("当前预算周期"),
    LAST_BUDGET("上一预算周期"), ALL("全部历史"), CUSTOM("自定义")
}

enum class LedgerSort(val label: String) {
    NEW("最新在前"), OLD("最早在前"), LARGE("金额降序"), SMALL("金额升序")
}

@Serializable
data class LedgerQuery(
    val period: LedgerPeriod = LedgerPeriod.MONTH,
    val from: String = "",
    val to: String = "",
    val text: String = "",
    val searchAll: Boolean = true,
    val includeUndatedTimes: Boolean = false,
    val min: String = "",
    val max: String = "",
    val sort: LedgerSort = LedgerSort.NEW,
    val groups: Map<String, Set<String>> = emptyMap()
) {
    fun toggle(group: String, choice: String): LedgerQuery {
        val before = groups[group].orEmpty()
        val after = if (choice in before) before - choice else before + choice
        return copy(groups = if (after.isEmpty()) groups - group else groups + (group to after))
    }

    fun month(month: YearMonth) = copy(period = LedgerPeriod.CUSTOM, from = month.atDay(1).toString(),
        to = month.atEndOfMonth().toString(), searchAll = false)

    fun range(today: LocalDate, budgetDay: Int): CycleRange {
        fun dates(a: LocalDate, b: LocalDate) = CycleRange(a.start(), b.plusDays(1).start()-1,
            if (a == b) a.toString() else "$a 至 $b")
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val month = today.withDayOfMonth(1)
        val quarter = month.minusMonths((month.monthValue - 1L) % 3)
        val year = today.withDayOfYear(1)
        return when (period) {
            LedgerPeriod.ALL -> CycleRange(Long.MIN_VALUE,Long.MAX_VALUE,period.label)
            LedgerPeriod.MONTH -> dates(month,month.plusMonths(1).minusDays(1))
            LedgerPeriod.LAST_MONTH -> dates(month.minusMonths(1),month.minusDays(1))
            LedgerPeriod.TODAY -> dates(today,today)
            LedgerPeriod.YESTERDAY -> dates(today.minusDays(1),today.minusDays(1))
            LedgerPeriod.SEVEN -> dates(today.minusDays(6),today)
            LedgerPeriod.THIRTY -> dates(today.minusDays(29),today)
            LedgerPeriod.WEEK -> dates(monday,monday.plusDays(6))
            LedgerPeriod.LAST_WEEK -> dates(monday.minusWeeks(1),monday.minusDays(1))
            LedgerPeriod.QUARTER -> dates(quarter,quarter.plusMonths(3).minusDays(1))
            LedgerPeriod.LAST_QUARTER -> dates(quarter.minusMonths(3),quarter.minusDays(1))
            LedgerPeriod.YEAR -> dates(year,year.plusYears(1).minusDays(1))
            LedgerPeriod.LAST_YEAR -> dates(year.minusYears(1),year.minusDays(1))
            LedgerPeriod.BUDGET, LedgerPeriod.LAST_BUDGET -> BudgetCycleCalculator.cycleForOffset(
                budgetDay, if (period == LedgerPeriod.BUDGET) 0 else -1,today.start(),ledgerZone)
            LedgerPeriod.CUSTOM -> {
                fun parse(value: String, end: Boolean): Long {
                    if (value.length == 10) return LocalDate.parse(value).start() + if (end) 86399999 else 0
                    require(value.length == 16)
                    return LocalDateTime.parse(value.replace(' ','T')).atZone(ledgerZone).toInstant().toEpochMilli() +
                        if (end) 59999 else 0
                }
                val first = parse(from,false)
                val last = parse(to,true)
                require(last >= first)
                CycleRange(first,last,if (from == to) from else "$from 至 $to")
            }
        }
    }
}

data class LedgerResult(val rows: List<TransactionEntity>, val excluded: Int, val range: CycleRange)
data class LedgerTotals(val income: Long, val expense: Long, val refunds: Long, val transfers: Long,
    val netExpense: Long, val pending: Int)

fun ledgerTotals(rows: List<TransactionEntity>, allocation: Map<String, Long>): LedgerTotals {
    val booked = rows.filter { it.status == TransactionStatus.BOOKED }.distinctBy { it.id }
    fun sum(type: TransactionType) = booked.filter { it.type == type }.sumOf { it.baseAmountCents }
    val expense = sum(TransactionType.EXPENSE)
    return LedgerTotals(sum(TransactionType.INCOME), expense, sum(TransactionType.REFUND), sum(TransactionType.TRANSFER),
        expense - booked.filter { it.type == TransactionType.EXPENSE }.sumOf { allocation[it.id] ?: 0L },
        rows.count { it.status == TransactionStatus.PENDING_REVIEW })
}

class LedgerIndex(
    private val rows: List<TransactionEntity>,
    accounts: List<AccountEntity>,
    categories: List<CategoryEntity>,
    tags: List<TagEntity>,
    private val refs: Map<String,List<String>>,
    private val suspects: Set<String>
) {
    private val accountMap = accounts.associateBy { it.id }
    private val categoryMap = categories.associateBy { it.id }
    private val tagMap = tags.associateBy { it.id }
    val allocation by lazy { refundAllocations(rows) }
    private val sourceNames = DataSource.entries.associate { it.name to it.displayName }
    private val textById = java.util.concurrent.ConcurrentHashMap<String,String>()

    fun search(query: LedgerQuery, today: LocalDate, budgetDay: Int): LedgerResult {
        val all = query.text.isNotBlank() && query.searchAll
        val range = if (all) LedgerQuery(LedgerPeriod.ALL).range(today,budgetDay) else query.range(today,budgetDay)
        val minute = !all && query.period == LedgerPeriod.CUSTOM && maxOf(query.from.length, query.to.length) > 10
        val tokens = query.text.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        val min = cents(query.min) ?: 0L
        val max = cents(query.max) ?: Long.MAX_VALUE
        var excluded = 0
        val found = rows.filter { tx ->
            if (tx.deletedAt != null || tx.baseAmountCents !in min..max) return@filter false
            val dateException = minute && tx.dateOnly
            if (dateException) {
                if (tx.occurredAt.ledgerDate() !in range.startMs.ledgerDate()..range.endMs.ledgerDate()) return@filter false
            } else if (tx.occurredAt !in range.startMs..range.endMs) return@filter false
            if ("状态" !in query.groups && tx.status == TransactionStatus.IGNORED) return@filter false
            val tags = refs[tx.id].orEmpty()
            val sources = tx.mergedSources.split(",").map { it.trim() }
            val accounts = listOfNotNull(accountMap[tx.accountId], accountMap[tx.targetAccountId])
            if (!query.groups.all { (key, selected) ->
                when (key) {
                    "类型" -> tx.type.name in selected
                    "状态" -> tx.status.name in selected
                    "账户" -> tx.accountId in selected || tx.targetAccountId in selected
                    "渠道" -> tx.channel in selected
                    "分类" -> tx.categoryId in selected
                    "标签" -> tags.any { it in selected }
                    "来源" -> sources.any { it in selected }
                    "对账" -> (if (tx.reconciled) "已对账" else "未对账") in selected
                    "退款关联" -> (if (tx.id in allocation) "已关联" else "未关联") in selected
                    "待分类" -> tx.status == TransactionStatus.BOOKED && tx.categoryId in setOf(SeedData.CAT_EXPENSE_UNCATEGORIZED,SeedData.CAT_INCOME_UNCATEGORIZED)
                    "有备注" -> tx.userNote.isNotBlank()
                    "多来源" -> tx.sourceCount > 1
                    "疑似重复" -> tx.id in suspects
                    else -> false
                }
            }) return@filter false
            if (tokens.isNotEmpty()) {
                val orders = listOfNotNull(tx.externalOrderNo) + tx.evidence.mapNotNull { it.order }
                val cards = accounts.mapNotNull { it.cardLast4 } + tx.evidence.mapNotNull { it.last4 }
                val fields = textById.getOrPut(tx.id) {
                    (listOfNotNull(tx.title, tx.merchant, tx.userNote, tx.autoNote, tx.channel, categoryMap[tx.categoryId]?.name) +
                    accounts.flatMap { listOf(it.name,it.institution) } + tags.mapNotNull { tagMap[it]?.name } + orders + cards +
                    tx.evidence.mapNotNull { it.merchant } + sources.mapNotNull { sourceNames[it] }).joinToString("\u0000")
                }
                if (!tokens.all { token ->
                    when {
                        token.startsWith("金额=") -> cents(token.drop(3)) == tx.baseAmountCents
                        token.startsWith("尾号=") -> token.drop(3) in cards
                        token.startsWith("单号=") -> token.drop(3) in orders
                        else -> fields.contains(token,true)
                    }
                }) return@filter false
            }
            if (dateException) excluded++
            !dateException || query.includeUndatedTimes
        }.distinctBy { it.id }
        val compare = when (query.sort) {
            LedgerSort.NEW -> compareByDescending<TransactionEntity> { it.occurredAt }
            LedgerSort.OLD -> compareBy<TransactionEntity> { it.occurredAt }
            LedgerSort.LARGE -> compareByDescending<TransactionEntity> { it.baseAmountCents }
            LedgerSort.SMALL -> compareBy<TransactionEntity> { it.baseAmountCents }
        }
        return LedgerResult(found.sortedWith(compare.thenBy { it.id }),excluded, range)
    }
}
