package com.howmuch.app

import com.howmuch.app.data.local.SeedData
import com.howmuch.app.data.local.entity.BudgetEntity
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.engine.AccountingEngine
import com.howmuch.app.domain.engine.BudgetCycleCalculator
import com.howmuch.app.domain.engine.CreditCardCycleCalculator
import com.howmuch.app.domain.model.DataSource
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class AccountingAndRefundTest {

    @Test
    fun refundOffsetsExpenseInStatsAndCategoryBudget() = runTest {
        val store = InMemoryAccountingStore()
        val accounting = AccountingEngine(store)
        val zone = ZoneId.of("Asia/Shanghai")
        val now = LocalDate.of(2026, 12, 16).atStartOfDay(zone).toInstant().toEpochMilli() + 10_000L
        val cycle = BudgetCycleCalculator.currentCycle(1, now, zone)

        val exp1 = TransactionEntity(
            id = "exp_1",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.BOOKED,
            title = "美团外卖",
            originalAmountCents = 5000L,
            baseAmountCents = 5000L,
            accountId = SeedData.ACC_WECHAT,
            categoryId = "cat_exp_food",
            merchant = "美团外卖",
            occurredAt = now
        )
        val inc1 = TransactionEntity(
            id = "inc_1",
            type = TransactionType.INCOME,
            status = TransactionStatus.BOOKED,
            title = "月度工资",
            originalAmountCents = 100000L,
            baseAmountCents = 100000L,
            accountId = SeedData.ACC_ICBC_DEBIT,
            categoryId = "cat_inc_salary",
            occurredAt = now
        )
        val refund = TransactionEntity(
            id = "ref_1",
            type = TransactionType.REFUND,
            status = TransactionStatus.BOOKED,
            title = "退款 · 美团外卖",
            originalAmountCents = 2000L,
            baseAmountCents = 2000L,
            accountId = SeedData.ACC_WECHAT,
            merchant = "美团外卖",
            occurredAt = now + 3600_000L
        )

        store.upsertTransaction(exp1)
        accounting.applyBalanceEffect(exp1)
        store.upsertTransaction(inc1)
        accounting.applyBalanceEffect(inc1)
        store.upsertTransaction(refund)
        accounting.applyBalanceEffect(refund)
        val linked = accounting.findAndLinkRefundTarget(refund)
        assertNotNull(linked)
        assertEquals("exp_1", linked!!.relatedTransactionId)

        store.upsertBudget(
            BudgetEntity(
                id = "b_total",
                name = "月度总预算",
                categoryId = null,
                limitCents = 10000L
            )
        )

        val stats = accounting.computeCycleStats(cycle)
        assertEquals(5000L, stats.grossExpenseCents)
        assertEquals(2000L, stats.refundOffsetCents)
        assertEquals(3000L, stats.netExpenseCents)
        assertEquals(100000L, stats.incomeCents)
        assertEquals(97000L, stats.netSavingsCents)

        val budgets = accounting.computeBudgetProgress(cycle)
        assertEquals(3000L, budgets.first().spentCents)
        assertEquals(30, budgets.first().percent)
    }

    @Test
    fun calibratesBalanceAndLogsDiscrepancy() = runTest {
        val store = InMemoryAccountingStore()
        store.upsertAccount(store.getAccountById(SeedData.ACC_ICBC_DEBIT)!!.copy(balanceCents = 100_000L))
        val accounting = AccountingEngine(store)
        val log = accounting.calibrateBalance(
            accountId = SeedData.ACC_ICBC_DEBIT,
            reportedBalanceCents = 98_500L,
            source = DataSource.ICBC_APP,
            transactionId = null,
            occurredAt = System.currentTimeMillis()
        )
        assertNotNull(log)
        assertEquals(-1500L, log!!.deltaCents)
        assertEquals(98_500L, store.getAccountById(SeedData.ACC_ICBC_DEBIT)!!.balanceCents)
    }

    @Test
    fun budgetCycleClampsDay31InFebruary() {
        val zone = ZoneId.of("Asia/Shanghai")
        val febMid = LocalDate.of(2026, 2, 15).atStartOfDay(zone).toInstant().toEpochMilli() + 1000L
        val cycle = BudgetCycleCalculator.currentCycle(31, febMid, zone)
        assertTrue(cycle.label.contains("01/31"))
        assertTrue(cycle.label.contains("02/27"))
    }

    @Test
    fun creditCardCycleComputesRepaymentCountdown() {
        val zone = ZoneId.of("Asia/Shanghai")
        val dec16 = LocalDate.of(2026, 12, 16).atStartOfDay(zone).toInstant().toEpochMilli()
        val info = CreditCardCycleCalculator.calculate(billingDay = 10, repaymentDay = 28, nowMs = dec16, zoneId = zone)
        assertEquals(12L, info.daysUntilRepayment)
        assertEquals(LocalDate.of(2026, 12, 28), info.nextRepaymentDate)
    }
}
