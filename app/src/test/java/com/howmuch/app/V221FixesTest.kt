package com.howmuch.app

import com.howmuch.app.data.local.SeedData
import com.howmuch.app.domain.engine.AccountingEngine
import com.howmuch.app.domain.engine.DeduplicationFusionEngine
import com.howmuch.app.domain.engine.IngestionOutcome
import com.howmuch.app.domain.engine.LocalRuleCategoryClassifier
import com.howmuch.app.domain.engine.RuleParserEngine
import com.howmuch.app.domain.model.DataSource
import com.howmuch.app.domain.model.RawEventInput
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V221FixesTest {

    @Test
    fun sameSourceRapidRefreshCoalescesProofWithoutInflatingSourceCount() = runTest {
        val store = InMemoryAccountingStore()
        store.upsertAccount(
            store.getAccountById(SeedData.ACC_CMB_DEBIT)!!.copy(
                cardLast4 = "8888",
                balanceCents = 100_000L
            )
        )
        val accounting = AccountingEngine(store)
        val classifier = LocalRuleCategoryClassifier(store)
        val fusion = DeduplicationFusionEngine(store, accounting)
        val parser = RuleParserEngine()
        val t0 = 1_766_000_000_000L

        val first = parser.parse(
            RawEventInput(
                source = DataSource.CMB_APP,
                packageName = "cmb.pb",
                rawTitle = "招商银行",
                rawContent = "您账户8888消费人民币12.00元，商户：支付宝-瑞幸咖啡，当前余额988.00元。",
                occurredAt = t0
            )
        )!!
        val refresh1 = parser.parse(
            RawEventInput(
                source = DataSource.CMB_APP,
                packageName = "cmb.pb",
                rawTitle = "招商银行",
                rawContent = "您账户8888快捷支付扣款12.00元，商户：支付宝-瑞幸咖啡，当前余额988.00元。",
                occurredAt = t0 + 3_000L
            )
        )!!
        val refresh2 = parser.parse(
            RawEventInput(
                source = DataSource.CMB_APP,
                packageName = "cmb.pb",
                rawTitle = "招商银行",
                rawContent = "您账户8888快捷支付扣款12.00元，商户：支付宝-瑞幸咖啡，当前余额988.00元。",
                occurredAt = t0 + 6_000L
            )
        )!!
        val crossSource = parser.parse(
            RawEventInput(
                source = DataSource.ALIPAY_NOTIFY,
                packageName = "com.eg.android.AlipayGphone",
                rawTitle = "支付宝成功付款12.00元",
                rawContent = "支付宝向瑞幸咖啡付款12.00元，付款方式：招商银行储蓄卡(8888)",
                occurredAt = t0 + 8_000L
            )
        )!!

        assertTrue(fusion.ingestParsedEvent(first, classifier) is IngestionOutcome.Created)
        assertTrue(fusion.ingestParsedEvent(refresh1, classifier) is IngestionOutcome.Merged)
        assertTrue(fusion.ingestParsedEvent(refresh2, classifier) is IngestionOutcome.Merged)

        val afterRefreshes = store.getAllTransactions().single()
        assertEquals(1, afterRefreshes.sourceCount)
        assertEquals(1, afterRefreshes.evidence.size)
        assertEquals("支付宝-瑞幸咖啡", afterRefreshes.evidence.single().merchant)
        assertEquals(98_800L, store.getAccountById(SeedData.ACC_CMB_DEBIT)!!.balanceCents)

        // Adding a genuine second source still appends evidence and increments sourceCount to 2.
        assertTrue(fusion.ingestParsedEvent(crossSource, classifier) is IngestionOutcome.Merged)
        val afterCross = store.getAllTransactions().single()
        assertEquals(2, afterCross.sourceCount)
        assertEquals(2, afterCross.evidence.size)
        assertEquals("瑞幸咖啡", afterCross.title)
        assertEquals(98_800L, store.getAccountById(SeedData.ACC_CMB_DEBIT)!!.balanceCents)
    }

    @Test
    fun confirmIndependentBooksPendingRowOnSelectedAccount() = runTest {
        val store = InMemoryAccountingStore()
        val accounting = AccountingEngine(store)
        val card = store.getAccountById(SeedData.ACC_CMB_DEBIT)!!.copy(balanceCents = 50_000L)
        store.upsertAccount(card)

        val pending = com.howmuch.app.data.local.entity.TransactionEntity(
            id = "pending_1",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.PENDING_REVIEW,
            title = "示例餐饮",
            originalAmountCents = 3_500L,
            baseAmountCents = 3_500L,
            accountId = SeedData.ACC_CASH,
            reviewReason = "hmr:v1:NEEDS_ACCOUNT",
            occurredAt = 1_766_000_000_000L
        )
        store.upsertTransaction(pending)

        accounting.confirmIndependent(pending.id, card.id)
        val booked = store.getTransactionById(pending.id)!!
        assertEquals(TransactionStatus.BOOKED, booked.status)
        assertEquals(card.id, booked.accountId)
        assertNull(booked.reviewReason)
        assertEquals(46_500L, store.getAccountById(card.id)!!.balanceCents)
    }
}
