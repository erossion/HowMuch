package com.howmuch.app

import com.howmuch.app.data.local.SeedData
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.engine.AccountingEngine
import com.howmuch.app.domain.engine.BudgetCycleCalculator
import com.howmuch.app.domain.engine.LocalRuleCategoryClassifier
import com.howmuch.app.domain.model.AmountFormatter
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ExpenseIncomeDistinctionTest {

    @Test
    fun strictlySeparatesExpenseIncomeAndTransferAcrossFormattingClassificationAndStats() = runTest {
        val store = InMemoryAccountingStore()
        val accounting = AccountingEngine(store)
        val classifier = LocalRuleCategoryClassifier(store)

        // 1. Formatting distinction
        assertEquals("-¥18.00", AmountFormatter.formatSigned(1800L, TransactionType.EXPENSE))
        assertEquals("+¥5,000.00", AmountFormatter.formatSigned(500000L, TransactionType.INCOME))
        assertEquals("¥999.00", AmountFormatter.formatSigned(99900L, TransactionType.TRANSFER))

        // 2. Category separation: Expense categories vs Income categories
        val expClass = classifier.classify("街角小铺XYZ", "支出10元", TransactionType.EXPENSE, 1000L)
        val incClass = classifier.classify("未知汇款人", "收入10元", TransactionType.INCOME, 1000L)
        assertEquals(SeedData.CAT_EXPENSE_UNCATEGORIZED, expClass.categoryId)
        assertEquals(SeedData.CAT_INCOME_UNCATEGORIZED, incClass.categoryId)
        assertEquals("待分类", expClass.categoryName)
        assertEquals("待分类(收入)", incClass.categoryName)

        // 3. Stats & breakdown separation (transfer never pollutes either side)
        val zone = ZoneId.of("Asia/Shanghai")
        val now = LocalDate.of(2026, 12, 16).atStartOfDay(zone).toInstant().toEpochMilli() + 1000L
        val cycle = BudgetCycleCalculator.currentCycle(1, now, zone)

        store.upsertTransaction(
            TransactionEntity(
                id = "e1",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.BOOKED,
                title = "瑞幸咖啡",
                originalAmountCents = 1800L,
                baseAmountCents = 1800L,
                accountId = SeedData.ACC_WECHAT,
                categoryId = "cat_exp_food",
                occurredAt = now
            )
        )
        store.upsertTransaction(
            TransactionEntity(
                id = "i1",
                type = TransactionType.INCOME,
                status = TransactionStatus.BOOKED,
                title = "工资发放",
                originalAmountCents = 1_200_000L,
                baseAmountCents = 1_200_000L,
                accountId = SeedData.ACC_ICBC_DEBIT,
                categoryId = "cat_inc_salary",
                occurredAt = now + 1000L
            )
        )
        store.upsertTransaction(
            TransactionEntity(
                id = "t1",
                type = TransactionType.TRANSFER,
                status = TransactionStatus.BOOKED,
                title = "内部互转",
                originalAmountCents = 300_000L,
                baseAmountCents = 300_000L,
                accountId = SeedData.ACC_ICBC_DEBIT,
                targetAccountId = SeedData.ACC_CMB_DEBIT,
                occurredAt = now + 2000L
            )
        )

        val stats = accounting.computeCycleStats(cycle)
        assertEquals(1800L, stats.netExpenseCents)
        assertEquals(1_200_000L, stats.incomeCents)
        assertEquals(300_000L, stats.transferCents)
        assertEquals(1, stats.expenseByCategory.size)
        assertEquals(1, stats.incomeByCategory.size)
        assertTrue(stats.expenseByCategory.all { it.category.type == TransactionType.EXPENSE })
        assertTrue(stats.incomeByCategory.all { it.category.type == TransactionType.INCOME })
    }
}
