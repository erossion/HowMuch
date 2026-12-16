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
    val dailyNetExpenseCents: Long = netExpenseCents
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

        // 1. Exact cardLast4 match
        if (!event.cardLast4.isNullOrBlank()) {
            accounts.firstOrNull { it.cardLast4 == event.cardLast4 }?.let { return it }
        }

        // 2. Account hint match (e.g., 支付宝花呗, 招商银行信用卡)
        val hint = event.accountHint.orEmpty()
        if (hint.contains("花呗")) {
            accounts.firstOrNull { it.id == SeedData.ACC_HUABEI || it.name.contains("花呗") }?.let { return it }
        }
        if (hint.contains("信用卡")) {
            accounts.firstOrNull {
                it.type == AccountType.CREDIT_CARD &&
                    (event.institution.isNullOrBlank() || it.institution.contains(event.institution))
            }?.let { return it }
        }

        // 3. Institution + debit card match
        val inst = event.institution.orEmpty()
        if (inst.contains("工商")) {
            accounts.firstOrNull { it.id == SeedData.ACC_ICBC_DEBIT || it.institution.contains("工商") }?.let { return it }
        }
        if (inst.contains("招商")) {
            val isCredit = event.rawContent.contains("信用卡") || event.rawContent.contains("可用额度")
            accounts.firstOrNull {
                it.institution.contains("招商") &&
                    (if (isCredit) it.type == AccountType.CREDIT_CARD else it.type == AccountType.DEBIT_CARD)
            }?.let { return it }
        }

        // 4. Source channel default
        return when {
            event.source == DataSource.WECHAT_NOTIFY || event.source == DataSource.WECHAT_A11Y ->
                accounts.firstOrNull { it.id == SeedData.ACC_WECHAT || it.type == AccountType.WECHAT }
            event.source == DataSource.ALIPAY_NOTIFY || event.source == DataSource.ALIPAY_A11Y ->
                accounts.firstOrNull { it.id == SeedData.ACC_ALIPAY || it.type == AccountType.ALIPAY }
            else -> accounts.firstOrNull { it.id == SeedData.ACC_CASH }
        } ?: accounts.first()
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

    suspend fun applyBalanceEffect(tx: TransactionEntity, reverse: Boolean = false) {
        if (tx.status != TransactionStatus.BOOKED) return
        val sign = if (reverse) -1L else 1L
        val amount = tx.baseAmountCents
        val account = store.getAccountById(tx.accountId) ?: return
        val now = System.currentTimeMillis()

        when (tx.type) {
            TransactionType.EXPENSE -> {
                val updated = if (account.type == AccountType.CREDIT_CARD) {
                    account.copy(
                        creditUsedCents = (account.creditUsedCents + sign * amount).coerceAtLeast(0L),
                        updatedAt = now,
                        syncVersion = account.syncVersion + 1
                    )
                } else {
                    account.copy(
                        balanceCents = account.balanceCents - sign * amount,
                        updatedAt = now,
                        syncVersion = account.syncVersion + 1
                    )
                }
                store.upsertAccount(updated)
            }

            TransactionType.INCOME, TransactionType.REFUND -> {
                val updated = if (account.type == AccountType.CREDIT_CARD) {
                    account.copy(
                        creditUsedCents = (account.creditUsedCents - sign * amount).coerceAtLeast(0L),
                        updatedAt = now,
                        syncVersion = account.syncVersion + 1
                    )
                } else {
                    account.copy(
                        balanceCents = account.balanceCents + sign * amount,
                        updatedAt = now,
                        syncVersion = account.syncVersion + 1
                    )
                }
                store.upsertAccount(updated)
            }

            TransactionType.TRANSFER -> {
                val updatedFrom = if (account.type == AccountType.CREDIT_CARD) {
                    account.copy(
                        creditUsedCents = (account.creditUsedCents + sign * amount).coerceAtLeast(0L),
                        updatedAt = now,
                        syncVersion = account.syncVersion + 1
                    )
                } else {
                    account.copy(
                        balanceCents = account.balanceCents - sign * amount,
                        updatedAt = now,
                        syncVersion = account.syncVersion + 1
                    )
                }
                store.upsertAccount(updatedFrom)

                val targetId = tx.targetAccountId
                if (!targetId.isNullOrBlank() && targetId != tx.accountId) {
                    val target = store.getAccountById(targetId)
                    if (target != null) {
                        val updatedTo = if (target.type == AccountType.CREDIT_CARD) {
                            target.copy(
                                creditUsedCents = (target.creditUsedCents - sign * amount).coerceAtLeast(0L),
                                updatedAt = now,
                                syncVersion = target.syncVersion + 1
                            )
                        } else {
                            target.copy(
                                balanceCents = target.balanceCents + sign * amount,
                                updatedAt = now,
                                syncVersion = target.syncVersion + 1
                            )
                        }
                        store.upsertAccount(updatedTo)
                    }
                }
            }
        }
    }

    suspend fun calibrateBalance(
        accountId: String,
        reportedBalanceCents: Long,
        source: DataSource,
        transactionId: String?,
        occurredAt: Long
    ): BalanceCalibrationLogEntity? {
        val account = store.getAccountById(accountId) ?: return null
        if (account.type == AccountType.CREDIT_CARD) return null
        val expected = account.balanceCents
        val delta = reportedBalanceCents - expected
        if (delta == 0L) return null

        val now = System.currentTimeMillis()
        store.upsertAccount(
            account.copy(
                balanceCents = reportedBalanceCents,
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
            source = source,
            note = "账面余额 ${AmountFormatter.formatCentsPlain(expected)} 与${source.displayName}汇报余额 ${AmountFormatter.formatCentsPlain(reportedBalanceCents)} 差异 ${if (delta > 0) "+" else "-"}${AmountFormatter.formatCentsPlain(kotlin.math.abs(delta))}，已自动校准",
            occurredAt = occurredAt,
            createdAt = now,
            updatedAt = now
        )
        store.upsertCalibrationLog(log)
        return log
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
                it.baseAmountCents >= refundTx.baseAmountCents
        }
        if (candidates.isEmpty()) return null

        val refundMerchant = refundTx.merchant.orEmpty()
        val best = candidates.maxByOrNull { exp ->
            var score = 0
            if (exp.baseAmountCents == refundTx.baseAmountCents) score += 50
            if (exp.accountId == refundTx.accountId) score += 20
            val expMerchant = exp.merchant.orEmpty()
            if (refundMerchant.isNotBlank() && expMerchant.isNotBlank() &&
                (expMerchant.contains(refundMerchant, true) || refundMerchant.contains(expMerchant, true))
            ) {
                score += 60
            } else if (refundMerchant.isNotBlank() && exp.title.contains(refundMerchant, true)) {
                score += 55
            }
            score
        } ?: return null

        val linkScore = buildMatchScore(refundTx, best)
        if (linkScore < 40) return null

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

    private fun buildMatchScore(refund: TransactionEntity, expense: TransactionEntity): Int {
        var score = 0
        if (expense.baseAmountCents == refund.baseAmountCents) score += 45
        if (expense.accountId == refund.accountId) score += 15
        val rM = refund.merchant.orEmpty()
        val eM = (expense.merchant ?: expense.title)
        if (rM.isNotBlank() && (eM.contains(rM, true) || rM.contains(eM, true))) {
            score += 50
        }
        return score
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
        val expenseIdsInCycle = expenses.map { it.id }.toSet()
        val linkedRefundsForCycleExpenses = allTxs.filter {
            it.type == TransactionType.REFUND && it.relatedTransactionId in expenseIdsInCycle
        }
        val unlinkedRefundsInCycle = refundsInCycle.filter { it.relatedTransactionId == null }
        val effectiveRefunds = (linkedRefundsForCycleExpenses + unlinkedRefundsInCycle).distinctBy { it.id }

        val refundOffsetByCategory = mutableMapOf<String, Long>()
        var totalRefundOffset = 0L
        val expensesById = expenses.associateBy { it.id }

        for (r in effectiveRefunds) {
            val orig = r.relatedTransactionId?.let { expensesById[it] }
            if (orig != null) {
                val capped = r.baseAmountCents.coerceAtMost(orig.baseAmountCents)
                val catId = orig.categoryId ?: SeedData.CAT_EXPENSE_UNCATEGORIZED
                refundOffsetByCategory[catId] = (refundOffsetByCategory[catId] ?: 0L) + capped
                totalRefundOffset += capped
            } else {
                totalRefundOffset += r.baseAmountCents
            }
        }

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
            dailyNetExpenseCents = dailyNetExpense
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
    ): TransactionEntity? {
        val account = store.getAccountById(accountId) ?: return null
        if (account.type != AccountType.INVESTMENT) return null
        val oldEquity = account.balanceCents
        val delta = newEquityCents - oldEquity
        if (delta == 0L) return null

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
        return tx
    }

    suspend fun changeTransactionStatus(txId: String, newStatus: TransactionStatus) {
        val existing = store.getTransactionById(txId) ?: return
        if (existing.status == newStatus) return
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

    suspend fun softDeleteTransaction(txId: String) {
        val existing = store.getTransactionById(txId) ?: return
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
