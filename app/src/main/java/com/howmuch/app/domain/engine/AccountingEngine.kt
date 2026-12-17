package com.howmuch.app.domain.engine

import com.howmuch.app.data.local.SeedData
import com.howmuch.app.data.local.entity.AccountEntity
import com.howmuch.app.data.local.entity.BalanceCalibrationLogEntity
import com.howmuch.app.data.local.entity.BudgetEntity
import com.howmuch.app.data.local.entity.CategoryEntity
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.interfaces.AccountingStore
import com.howmuch.app.domain.model.AccountType
import com.howmuch.app.domain.model.AmountFormatter
import com.howmuch.app.domain.model.DataSource
import com.howmuch.app.domain.model.ParsedEvent
import com.howmuch.app.domain.model.ReadableNoteFormatter
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

data class CategoryBreakdownItem(
    val category: CategoryEntity,
    val grossCents: Long,
    val refundOffsetCents: Long,
    val netCents: Long,
    val count: Int
)

data class CycleStats(
    val cycle: CycleRange,
    val grossExpenseCents: Long,
    val refundOffsetCents: Long,
    val netExpenseCents: Long,
    val incomeCents: Long,
    val transferCents: Long,
    val netSavingsCents: Long,
    val expenseByCategory: List<CategoryBreakdownItem>,
    val incomeByCategory: List<CategoryBreakdownItem>,
    val investmentGainCents: Long = 0L,
    val investmentLossCents: Long = 0L,
    val dailyNetExpenseCents: Long = netExpenseCents,
    val cashRefundCents: Long = 0,
    val unallocatedRefundCents: Long = 0
)

data class BudgetProgress(
    val budget: BudgetEntity,
    val spentCents: Long,
    val percent: Int,
    val remainingCents: Long
)

@Singleton
class AccountingEngine @Inject constructor(
    private val store: AccountingStore
) {

    suspend fun resolveAccount(event: ParsedEvent): AccountEntity {
        val accounts = store.getAccounts()

        // 0. WeChat withdrawal always originates from WeChat wallet (cardLast4 is the destination bank card)
        if (event.transferSubType == com.howmuch.app.domain.model.TransferSubType.WECHAT_WITHDRAW) {
            accounts.firstOrNull { it.id == SeedData.ACC_WECHAT || it.type == AccountType.WECHAT }
                ?.let { return it }
        }

        // 0b. Futures/wealth redemption or withdrawal originates from INVESTMENT account
        if (event.transferSubType == com.howmuch.app.domain.model.TransferSubType.INVESTMENT_TRANSFER &&
            event.accountHint == "投资理财"
        ) {
            accounts.firstOrNull { it.type == AccountType.INVESTMENT }?.let { return it }
        }

        return verifiedAccount(event) ?: accounts.firstOrNull { it.id == SeedData.ACC_CASH } ?: accounts.first()
    }

    suspend fun verifiedAccount(event: ParsedEvent): AccountEntity? {
        val accounts = store.getAccounts().filterNot { it.isArchived }
        val hint = event.accountHint.orEmpty()
        if (event.transferSubType == com.howmuch.app.domain.model.TransferSubType.WECHAT_WITHDRAW)
            return accounts.singleOrNull { it.type == AccountType.WECHAT }
        if (hint == "投资理财") return accounts.singleOrNull { it.type == AccountType.INVESTMENT }
        if (!event.cardLast4.isNullOrBlank()) {
            val bank = when {
                event.source.channelGroup == "CMB" || event.institution.orEmpty().contains("招商") -> "招商"
                event.source.channelGroup == "ICBC" || event.institution.orEmpty().contains("工商") -> "工商"
                else -> null
            }
            return accounts.singleOrNull { it.cardLast4 == event.cardLast4 &&
                (bank == null || it.institution.contains(bank)) &&
                (!hint.contains("信用卡") || it.type == AccountType.CREDIT_CARD) &&
                (!hint.contains("储蓄卡") || it.type == AccountType.DEBIT_CARD) }
        }
        return when {
            hint.contains("花呗") -> accounts.singleOrNull { it.id == SeedData.ACC_HUABEI }
            hint.contains("零钱") -> accounts.singleOrNull { it.type == AccountType.WECHAT }
            hint.contains("支付宝余额") || (event.source.channelGroup == "ALIPAY" && hint == "余额") ->
                accounts.singleOrNull { it.type == AccountType.ALIPAY }
            else -> null
        }
    }

    suspend fun resolveTargetAccount(hint: String?, cardLast4: String?): AccountEntity? {
        val accounts = store.getAccounts()
        if (!cardLast4.isNullOrBlank()) {
            accounts.firstOrNull { it.cardLast4 == cardLast4 }?.let { return it }
        }
        if (hint.isNullOrBlank()) return null
        if (hint.contains("投资") || hint.contains("期货") || hint.contains("理财") || hint.contains("基金") || hint.contains("证券")) {
            accounts.firstOrNull { it.type == AccountType.INVESTMENT }?.let { return it }
        }
        if (hint.contains("信用卡")) {
            accounts.firstOrNull {
                it.type == AccountType.CREDIT_CARD &&
                    (hint.contains("招") && it.institution.contains("招") ||
                        hint.contains("工") && it.institution.contains("工") ||
                        !hint.contains("招") && !hint.contains("工"))
            }?.let { return it }
        }
        if (hint.contains("招商") || hint.contains("招行")) {
            return accounts.firstOrNull { it.id == SeedData.ACC_CMB_DEBIT || it.institution.contains("招商") }
        }
        if (hint.contains("工商") || hint.contains("工行")) {
            return accounts.firstOrNull { it.id == SeedData.ACC_ICBC_DEBIT || it.institution.contains("工商") }
        }
        if (hint.contains("微信")) {
            return accounts.firstOrNull { it.id == SeedData.ACC_WECHAT || it.type == AccountType.WECHAT }
        }
        if (hint.contains("余额宝") || hint.contains("支付宝")) {
            return accounts.firstOrNull { it.id == SeedData.ACC_ALIPAY || it.type == AccountType.ALIPAY }
        }
        return accounts.firstOrNull { it.name.contains(hint) || it.institution.contains(hint) }
    }

    suspend fun applyBalanceEffect(tx: TransactionEntity, reverse: Boolean = false) = store.atomic {
        if (tx.status != TransactionStatus.BOOKED || tx.deletedAt != null) return@atomic
        val recorded = store.entries(tx.id)
        if (reverse && recorded.isEmpty()) return@atomic
        if (!reverse && recorded.isNotEmpty()) {
            check(recorded.toSet() == tx.postings().toSet()) { "旧变动尚未撤销" }
            return@atomic
        }
        val effects = if (reverse) recorded else tx.postings()
        if (!reverse) {
            require(tx.baseAmountCents > 0 && (tx.type != TransactionType.TRANSFER || effects.size == 2)) { "转账需要两个不同的账户及有效金额" }
            if (tx.transferSubType == com.howmuch.app.domain.model.TransferSubType.CREDIT_CARD_REPAY) {
                require(store.getAccountById(tx.targetAccountId.orEmpty())?.type == AccountType.CREDIT_CARD)
            }
        }
        for (entry in effects) {
            val account = requireNotNull(store.getAccountById(entry.accountId))
            val delta = if (reverse) Math.negateExact(entry.deltaCents) else entry.deltaCents
            val log = store.getCalibrationLogs().filter { it.accountId == account.id &&
                (it.occurredAt >= entry.occurredAt || tx.coverage == "BEFORE:" + it.id) }.minByOrNull { it.occurredAt }
            val afterCutoff = tx.coverage == "AFTER:" + log?.id
            if (log != null && !afterCutoff) {
                val gap = Math.subtractExact(log.unexplainedCents ?: log.deltaCents, delta)
                store.upsertCalibrationLog(log.copy(unexplainedCents = gap, resolved = gap == 0L,
                    updatedAt = System.currentTimeMillis(), syncVersion = log.syncVersion + 1))
                continue
            }
            val updated = if (account.type == AccountType.CREDIT_CARD) {
                account.copy(creditUsedCents = Math.subtractExact(account.creditUsedCents, delta))
            } else account.copy(balanceCents = Math.addExact(account.balanceCents, delta))
            store.upsertAccount(updated.copy(updatedAt = System.currentTimeMillis(), syncVersion = account.syncVersion + 1))
        }
        store.replaceEntries(tx.id, if (reverse) emptyList() else effects)
    }

    suspend fun calibrateBalance(
        accountId: String,
        reportedBalanceCents: Long,
        source: DataSource,
        transactionId: String?,
        occurredAt: Long
    ): BalanceCalibrationLogEntity? = store.atomic {
        val account = store.getAccountById(accountId) ?: return@atomic null
        if (account.type == AccountType.CREDIT_CARD) return@atomic null
        if (store.getCalibrationLogs().any { it.accountId == accountId && it.occurredAt >= occurredAt }) return@atomic null
        val later = store.entriesAfter(accountId, occurredAt).sumOf { it.deltaCents }
        val expected = Math.subtractExact(account.balanceCents, later)
        val delta = Math.subtractExact(reportedBalanceCents, expected)

        val now = System.currentTimeMillis()
        store.upsertAccount(
            account.copy(
                balanceCents = Math.addExact(reportedBalanceCents, later),
                updatedAt = now,
                syncVersion = account.syncVersion + 1
            )
        )
        val log = BalanceCalibrationLogEntity(
            id = UUID.randomUUID().toString(),
            accountId = accountId,
            transactionId = transactionId,
            expectedBalanceCents = expected,
            reportedBalanceCents = reportedBalanceCents,
            deltaCents = delta,
            resolved = delta == 0L,
            unexplainedCents = delta,
            source = source,
            note = "账面余额 ${AmountFormatter.formatCentsPlain(expected)} 与${source.displayName}汇报余额 ${AmountFormatter.formatCentsPlain(reportedBalanceCents)} 差异 ${if (delta > 0) "+" else "-"}${AmountFormatter.formatCentsPlain(kotlin.math.abs(delta))}，已自动校准",
            occurredAt = occurredAt,
            createdAt = now,
            updatedAt = now
        )
        store.upsertCalibrationLog(log)
        return@atomic log
    }

    suspend fun findAndLinkRefundTarget(refundTx: TransactionEntity): TransactionEntity? {
        if (refundTx.type != TransactionType.REFUND) return null
        val thirtyDaysMs = 30L * 24 * 60 * 60 * 1000L
        val candidates = store.getTransactionsInRange(
            refundTx.occurredAt - thirtyDaysMs,
            refundTx.occurredAt
        ).filter {
            it.type == TransactionType.EXPENSE &&
                it.status == TransactionStatus.BOOKED &&
                it.accountId == refundTx.accountId && it.originalCurrency == refundTx.originalCurrency &&
                !refundTx.merchant.isNullOrBlank() && it.merchant?.trim() == refundTx.merchant.trim()
        }
        val best = candidates.singleOrNull() ?: return null
        val already = store.getRelatedTransactions(best.id).filter {
            it.id != refundTx.id && it.type == TransactionType.REFUND && it.status == TransactionStatus.BOOKED
        }.sumOf { it.baseAmountCents }
        if (already >= best.baseAmountCents) return null
        val offsetNote = ReadableNoteFormatter.buildRefundOffsetNote(
            originalTitle = best.title,
            originalOccurredAt = best.occurredAt,
            originalAmountCents = best.baseAmountCents,
            refundAmountCents = refundTx.baseAmountCents
        )
        val updatedRefund = refundTx.copy(
            relatedTransactionId = best.id,
            categoryId = best.categoryId,
            autoNote = if (refundTx.autoNote.isBlank()) offsetNote else "${refundTx.autoNote} | $offsetNote",
            updatedAt = System.currentTimeMillis(),
            syncVersion = refundTx.syncVersion + 1
        )
        store.upsertTransaction(updatedRefund)
        return updatedRefund
    }

    suspend fun computeCycleStats(cycle: CycleRange): CycleStats {
        val allCats = store.getCategories().associateBy { it.id }
        val txsInCycle = store.getTransactionsInRange(cycle.startMs, cycle.endMs)
            .filter { it.status == TransactionStatus.BOOKED }

        val expenses = txsInCycle.filter { it.type == TransactionType.EXPENSE }
        val incomes = txsInCycle.filter { it.type == TransactionType.INCOME }
        val transfers = txsInCycle.filter { it.type == TransactionType.TRANSFER }
        val refundsInCycle = txsInCycle.filter { it.type == TransactionType.REFUND }

        // Also check refunds linked to expenses inside this cycle even if the refund posted shortly after cycle boundary
        val allTxs = store.getAllTransactions().filter { it.status == TransactionStatus.BOOKED }
        val allocation = refundAllocations(allTxs)
        val refundOffsetByCategory = expenses.groupBy { it.categoryId ?: SeedData.CAT_EXPENSE_UNCATEGORIZED }
            .mapValues { (_, rows) -> rows.sumOf { allocation[it.id] ?: 0L } }
        val totalRefundOffset = refundOffsetByCategory.values.sum()

        val grossExpense = expenses.sumOf { it.baseAmountCents }
        val netExpense = (grossExpense - totalRefundOffset).coerceAtLeast(0L)
        val totalIncome = incomes.sumOf { it.baseAmountCents }
        val totalTransfer = transfers.sumOf { it.baseAmountCents }
        val investGain = incomes.filter { it.categoryId == SeedData.CAT_INCOME_INVEST }.sumOf { it.baseAmountCents }
        val investLoss = expenses.filter { it.categoryId == SeedData.CAT_EXPENSE_INVEST_LOSS }.sumOf { it.baseAmountCents }
        val dailyNetExpense = (netExpense - investLoss).coerceAtLeast(0L)

        val expBreakdown = expenses
            .groupBy { it.categoryId ?: SeedData.CAT_EXPENSE_UNCATEGORIZED }
            .mapNotNull { (catId, list) ->
                val cat = allCats[catId] ?: allCats[SeedData.CAT_EXPENSE_UNCATEGORIZED] ?: return@mapNotNull null
                val gross = list.sumOf { it.baseAmountCents }
                val offset = refundOffsetByCategory[catId] ?: 0L
                CategoryBreakdownItem(
                    category = cat,
                    grossCents = gross,
                    refundOffsetCents = offset,
                    netCents = (gross - offset).coerceAtLeast(0L),
                    count = list.size
                )
            }
            .sortedByDescending { it.netCents }

        val incBreakdown = incomes
            .groupBy { it.categoryId ?: SeedData.CAT_INCOME_UNCATEGORIZED }
            .mapNotNull { (catId, list) ->
                val cat = allCats[catId] ?: allCats[SeedData.CAT_INCOME_UNCATEGORIZED] ?: return@mapNotNull null
                val gross = list.sumOf { it.baseAmountCents }
                CategoryBreakdownItem(
                    category = cat,
                    grossCents = gross,
                    refundOffsetCents = 0L,
                    netCents = gross,
                    count = list.size
                )
            }
            .sortedByDescending { it.netCents }

        return CycleStats(
            cycle = cycle,
            grossExpenseCents = grossExpense,
            refundOffsetCents = totalRefundOffset,
            netExpenseCents = netExpense,
            incomeCents = totalIncome,
            transferCents = totalTransfer,
            netSavingsCents = totalIncome - netExpense,
            expenseByCategory = expBreakdown,
            incomeByCategory = incBreakdown,
            investmentGainCents = investGain,
            investmentLossCents = investLoss,
            dailyNetExpenseCents = dailyNetExpense,
            cashRefundCents = refundsInCycle.sumOf { it.baseAmountCents },
            unallocatedRefundCents = refundsInCycle.sumOf { it.baseAmountCents - (allocation[it.id] ?: 0L) }
        )
    }

    suspend fun computeBudgetProgress(cycle: CycleRange): List<BudgetProgress> {
        val budgets = store.getBudgets().filter { it.enabled && it.limitCents > 0L }
        if (budgets.isEmpty()) return emptyList()
        val stats = computeCycleStats(cycle)
        val categoryNetMap = stats.expenseByCategory.associate { it.category.id to it.netCents }
        return budgets.map { budget ->
            val spent = if (budget.categoryId == null) {
                stats.dailyNetExpenseCents
            } else {
                categoryNetMap[budget.categoryId] ?: 0L
            }
            val pct = ((spent * 100.0) / budget.limitCents.toDouble()).toInt().coerceAtLeast(0)
            BudgetProgress(
                budget = budget,
                spentCents = spent,
                percent = pct,
                remainingCents = budget.limitCents - spent
            )
        }
    }

    suspend fun calibrateInvestmentEquity(
        accountId: String,
        newEquityCents: Long,
        userNote: String = ""
    ): TransactionEntity? = store.atomic {
        val account = store.getAccountById(accountId) ?: return@atomic null
        if (account.type != AccountType.INVESTMENT) return@atomic null
        val oldEquity = account.balanceCents
        val delta = newEquityCents - oldEquity
        if (delta == 0L) return@atomic null

        val now = System.currentTimeMillis()
        val isProfit = delta > 0L
        val absDelta = kotlin.math.abs(delta)
        val type = if (isProfit) TransactionType.INCOME else TransactionType.EXPENSE
        val catId = if (isProfit) SeedData.CAT_INCOME_INVEST else SeedData.CAT_EXPENSE_INVEST_LOSS
        val title = "${account.name} · ${if (isProfit) "投资盈利" else "投资亏损"}"
        val note = "权益市值校准：由 ${AmountFormatter.formatCentsPlain(oldEquity)} 更新为 ${AmountFormatter.formatCentsPlain(newEquityCents)}（${if (isProfit) "+" else "-"}${AmountFormatter.formatCentsPlain(absDelta)}，投资亏损已与日常消费预算隔离）"

        val tx = TransactionEntity(
            id = UUID.randomUUID().toString(),
            type = type,
            status = TransactionStatus.BOOKED,
            title = title,
            originalAmountCents = absDelta,
            baseAmountCents = absDelta,
            accountId = account.id,
            categoryId = catId,
            merchant = account.institution.ifBlank { account.name },
            userNote = userNote.trim(),
            autoNote = note,
            confidence = 100,
            occurredAt = now,
            mergedSources = DataSource.MANUAL.name,
            createdAt = now,
            updatedAt = now
        )
        store.upsertTransaction(tx)
        applyBalanceEffect(tx, reverse = false)
        return@atomic tx
    }

    suspend fun confirmIndependent(id: String, accountId: String, targetId: String? = null) = store.atomic {
        val old = store.getTransactionById(id) ?: return@atomic
        require(old.status == TransactionStatus.PENDING_REVIEW && old.baseAmountCents > 0)
        val tx = old.copy(accountId = accountId, targetAccountId = targetId, status = TransactionStatus.BOOKED,
            reviewReason = null, candidateId = null, syncVersion = old.syncVersion + 1)
        store.upsertTransaction(tx)
        applyBalanceEffect(tx)
        if (tx.type == TransactionType.REFUND) findAndLinkRefundTarget(tx)
    }

    suspend fun changeTransactionStatus(txId: String, newStatus: TransactionStatus) = store.atomic {
        val existing = store.getTransactionById(txId)?.takeIf { it.deletedAt == null } ?: return@atomic
        if (existing.status == newStatus) return@atomic
        if (newStatus == TransactionStatus.BOOKED && (existing.reviewReason != null ||
            existing.baseAmountCents <= 0 || (existing.type == TransactionType.TRANSFER &&
            (existing.targetAccountId == null || existing.targetAccountId == existing.accountId)))) return@atomic
        if (existing.status == TransactionStatus.BOOKED) {
            applyBalanceEffect(existing, reverse = true)
        }
        val updated = existing.copy(
            status = newStatus,
            updatedAt = System.currentTimeMillis(),
            syncVersion = existing.syncVersion + 1
        )
        store.upsertTransaction(updated)
        if (newStatus == TransactionStatus.BOOKED) {
            applyBalanceEffect(updated, reverse = false)
        }
    }

    suspend fun softDeleteTransaction(txId: String) = store.atomic {
        val existing = store.getTransactionById(txId)?.takeIf { it.deletedAt == null } ?: return@atomic
        if (existing.status == TransactionStatus.BOOKED) {
            applyBalanceEffect(existing, reverse = true)
        }
        val now = System.currentTimeMillis()
        store.upsertTransaction(
            existing.copy(
                deletedAt = now,
                updatedAt = now,
                syncVersion = existing.syncVersion + 1
            )
        )
    }
}


// Both the original expense and each refund are indexed for drill-down and cash-flow reporting.
fun refundAllocations(rows: List<TransactionEntity>): Map<String, Long> {
    val booked = rows.filter { it.status == TransactionStatus.BOOKED && it.deletedAt == null }
    val expenses = booked.filter { it.type == TransactionType.EXPENSE }.associateBy { it.id }
    val allocated = mutableMapOf<String, Long>()
    booked.filter { it.type == TransactionType.REFUND }
        .sortedWith(compareBy<TransactionEntity> { it.occurredAt }.thenBy { it.id }).forEach { refund ->
            val original = expenses[refund.relatedTransactionId] ?: return@forEach
            if (original.originalCurrency != refund.originalCurrency || original.occurredAt > refund.occurredAt) return@forEach
            val previous = allocated[original.id] ?: 0L
            val applied = minOf(refund.baseAmountCents, original.baseAmountCents - previous)
            allocated[refund.id] = applied
            allocated[original.id] = previous + applied
        }
    return allocated
}
