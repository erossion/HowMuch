package com.howmuch.app

import com.howmuch.app.data.local.SeedData
import com.howmuch.app.data.local.entity.AccountEntity
import com.howmuch.app.data.local.entity.BalanceCalibrationLogEntity
import com.howmuch.app.data.local.entity.SourceEvidence
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.engine.AccountingEngine
import com.howmuch.app.domain.engine.ImportedBillRow
import com.howmuch.app.domain.engine.MergeCaseKind
import com.howmuch.app.domain.engine.NEEDS_ACCOUNT
import com.howmuch.app.domain.engine.PdfStatementParser
import com.howmuch.app.domain.engine.computeMergePreview
import com.howmuch.app.domain.engine.instrumentAccount
import com.howmuch.app.domain.model.AccountType
import com.howmuch.app.domain.model.DataSource
import com.howmuch.app.domain.model.ReviewReasonCodec
import com.howmuch.app.domain.model.ReviewReasonKind
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V220ReleaseAndEngineTest {

    @Test
    fun cmbPdfHandlesWrappedCounterpartiesPageMarkersDividersAndRemittanceWords() {
        val syntheticPdf = """
            招商银行交易流水
            户名：示例甲 卡号：6225****4321
            记账日期 货币 交易金额 联机余额 交易摘要 对手信息
            2026-12-01 CNY -12.00 988.00 快捷支付 便利店A
            示例科技股份
            2026-12-02 CNY 100.00 1,088.00 汇入汇款
            有限公司
            2026-12-03 CNY -50.00 1,038.00 转账汇款 APPLE STORE INC.
            ————————————————————————————
            1/7
            招商银行交易流水
            记账日期 货币 交易金额 联机余额 交易摘要 对手信息
            2026-12-04 CNY -8.00 1,030.00 快捷支付 地铁出行
            2/7
        """.trimIndent()

        val report = PdfStatementParser.parsePdfText(syntheticPdf)
        assertEquals(4, report.rows.size)

        // Row 1 keeps its own single-line counterparty and is not polluted by row 2's wrapped top line.
        assertEquals("便利店A", report.rows[0].merchant)
        assertFalse(report.rows[0].description.contains("示例科技"))

        // Row 2 gets both wrapped lines joined and keeps "汇入汇款" intact without stripping "汇".
        assertEquals("示例科技股份有限公司", report.rows[1].merchant)
        assertTrue(report.rows[1].description.startsWith("汇入汇款"))

        // Row 3 preserves "转账汇款" and full multi-word English counterparty.
        assertEquals("APPLE STORE INC.", report.rows[2].merchant)
        assertTrue(report.rows[2].description.startsWith("转账汇款"))

        // Row 4 is clean of footer divider lines, page markers, and repeated headers.
        assertEquals("地铁出行", report.rows[3].merchant)
        assertFalse(report.rows[3].description.contains("2/7"))
        assertFalse(report.rows[3].description.contains("—"))
    }

    @Test
    fun wechatIncomeMatchesWalletOnlyForExplicitWalletStatuses() {
        val accounts = listOf(
            AccountEntity(id = SeedData.ACC_WECHAT, name = "微信零钱", type = AccountType.WECHAT),
            AccountEntity(id = SeedData.ACC_ALIPAY, name = "支付宝", type = AccountType.ALIPAY)
        )
        listOf("已存入零钱", "已收钱").forEach { status ->
            val rowBlank = ImportedBillRow(
                sourceLabel = "微信支付账单 (XLSX)",
                occurredAt = 1_765_000_000_000L,
                type = TransactionType.INCOME,
                amountCents = 8800L,
                merchant = "示例红包",
                description = "红包",
                paymentMethod = "/",
                externalOrderNo = "WX-ORD-$status",
                rawDirection = "收入",
                sourceStatus = status
            )
            assertEquals("Status $status should match WeChat wallet", SeedData.ACC_WECHAT, rowBlank.instrumentAccount(accounts)?.id)
        }
        val ambiguousArrived = ImportedBillRow(
            sourceLabel = "微信支付账单 (XLSX)",
            occurredAt = 1_765_000_000_000L,
            type = TransactionType.INCOME,
            amountCents = 8800L,
            merchant = "示例收入",
            description = "其他",
            paymentMethod = "/",
            externalOrderNo = "WX-ORD-已到账",
            rawDirection = "收入",
            sourceStatus = "已到账"
        )
        assertNull("Ambiguous 已到账 with '/' must stay unassigned", ambiguousArrived.instrumentAccount(accounts))
    }

    @Test
    fun refundAutoLinkSkipsAlreadyRefundedAndNonRefundedWeChatRowsBeforeSingleOrNull() = runTest {
        val store = InMemoryAccountingStore()
        val accounting = AccountingEngine(store)
        val baseTime = 1_765_000_000_000L
        val day = 86_400_000L

        val oldExp = TransactionEntity(
            id = "exp_old",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.BOOKED,
            title = "示例商家",
            merchant = "示例商家",
            originalAmountCents = 5000L,
            baseAmountCents = 5000L,
            accountId = SeedData.ACC_WECHAT,
            categoryId = "cat_exp_shopping",
            occurredAt = baseTime,
            evidence = listOf(
                SourceEvidence(
                    source = "BILL_IMPORT", platform = "WECHAT", order = "w1",
                    time = baseTime, amount = 5000L, merchant = "示例商家",
                    last4 = null, channel = "微信", rowKey = "w1", sourceStatus = "已全额退款"
                )
            )
        )
        val oldRefund = TransactionEntity(
            id = "ref_old",
            type = TransactionType.REFUND,
            status = TransactionStatus.BOOKED,
            title = "示例商家退款",
            merchant = "示例商家",
            originalAmountCents = 5000L,
            baseAmountCents = 5000L,
            accountId = SeedData.ACC_WECHAT,
            relatedTransactionId = "exp_old",
            occurredAt = baseTime + day
        )
        val newExp = oldExp.copy(
            id = "exp_new",
            occurredAt = baseTime + 2 * day,
            evidence = listOf(
                SourceEvidence(
                    source = "BILL_IMPORT", platform = "WECHAT", order = "w2",
                    time = baseTime + 2 * day, amount = 5000L, merchant = "示例商家",
                    last4 = null, channel = "微信", rowKey = "w2", sourceStatus = "已全额退款"
                )
            )
        )
        val nonRefundExp = oldExp.copy(
            id = "exp_keep",
            occurredAt = baseTime + 2 * day + 1000L,
            evidence = listOf(
                SourceEvidence(
                    source = "BILL_IMPORT", platform = "WECHAT", order = "w3",
                    time = baseTime + 2 * day + 1000L, amount = 5000L, merchant = "示例商家",
                    last4 = null, channel = "微信", rowKey = "w3", sourceStatus = "支付成功"
                )
            )
        )
        val newRefund = TransactionEntity(
            id = "ref_new",
            type = TransactionType.REFUND,
            status = TransactionStatus.BOOKED,
            title = "示例商家退款",
            merchant = "示例商家",
            originalAmountCents = 5000L,
            baseAmountCents = 5000L,
            accountId = SeedData.ACC_WECHAT,
            occurredAt = baseTime + 3 * day,
            evidence = listOf(
                SourceEvidence(
                    source = "BILL_IMPORT", platform = "WECHAT", order = "wr2",
                    time = baseTime + 3 * day, amount = 5000L, merchant = "示例商家",
                    last4 = null, channel = "微信", rowKey = "wr2", sourceStatus = "已退款"
                )
            )
        )

        listOf(oldExp, oldRefund, newExp, nonRefundExp, newRefund).forEach { store.upsertTransaction(it) }
        val linked = accounting.findAndLinkRefundTarget(newRefund)
        assertNotNull(linked)
        assertEquals("exp_new", linked?.relatedTransactionId)
    }

    @Test
    fun mergePreviewCoversCasesAThroughFAndCalibrationUncertainty() {
        val cardA = AccountEntity(
            id = "acc_card_a",
            name = "储蓄卡甲",
            type = AccountType.DEBIT_CARD,
            institution = "招商银行",
            cardLast4 = "4321",
            balanceCents = 10000L
        )
        val cardB = AccountEntity(
            id = "acc_card_b",
            name = "储蓄卡乙",
            type = AccountType.DEBIT_CARD,
            institution = "工商银行",
            cardLast4 = "9876",
            balanceCents = 20000L
        )
        val t = 1_766_030_880_000L

        fun tx(
            id: String,
            accountId: String,
            status: TransactionStatus,
            unknown: Boolean = false,
            order: String? = null,
            platform: String = "ALIPAY",
            bank: String? = null
        ) = TransactionEntity(
            id = id,
            type = TransactionType.EXPENSE,
            status = status,
            title = "小巷面馆",
            merchant = "小巷面馆",
            originalAmountCents = 1200L,
            baseAmountCents = 1200L,
            accountId = accountId,
            reviewReason = if (unknown) ReviewReasonCodec.encode(ReviewReasonKind.NEEDS_ACCOUNT) else null,
            occurredAt = t,
            evidence = listOf(
                SourceEvidence(
                    source = "SMS",
                    platform = platform,
                    institution = bank,
                    last4 = if (unknown) null else accountId.takeIf { it == cardA.id }?.let { "4321" } ?: "9876",
                    order = order,
                    time = t,
                    amount = 1200L,
                    merchant = "小巷面馆",
                    channel = platform
                )
            )
        )

        // Case A: Both lack account, both unbooked.
        val a = computeMergePreview(
            tx("a1", SeedData.ACC_CASH, TransactionStatus.PENDING_REVIEW, unknown = true),
            tx("a2", SeedData.ACC_CASH, TransactionStatus.PENDING_REVIEW, unknown = true, platform = "CMB"),
            chosen = true, accounts = listOf(cardA)
        )
        assertEquals(MergeCaseKind.A_NEEDS_ACCOUNT, a.caseKind)
        assertEquals("仅合并凭据", a.primaryButtonLabel)
        assertNull(a.balanceBeforeCents)

        // Case B: Bank specifies Card A, both unbooked -> 100 -> 88.
        val b = computeMergePreview(
            tx("b1", cardA.id, TransactionStatus.PENDING_REVIEW, platform = "CMB", bank = "招商银行"),
            tx("b2", SeedData.ACC_CASH, TransactionStatus.PENDING_REVIEW, unknown = true),
            chosen = true, accounts = listOf(cardA)
        )
        assertEquals(MergeCaseKind.B_BOOK_ONCE, b.caseKind)
        assertEquals(10000L, b.balanceBeforeCents)
        assertEquals(8800L, b.balanceAfterCents)
        assertFalse(b.requiresSecondConfirm)

        // Case C: Bank already booked at 88 -> supplement only, stays 88.
        val cardA88 = cardA.copy(balanceCents = 8800L)
        val c = computeMergePreview(
            tx("c1", cardA88.id, TransactionStatus.BOOKED, platform = "CMB", bank = "招商银行"),
            tx("c2", SeedData.ACC_CASH, TransactionStatus.PENDING_REVIEW, unknown = true),
            chosen = true, accounts = listOf(cardA88)
        )
        assertEquals(MergeCaseKind.C_SUPPLEMENT_ONLY, c.caseKind)
        assertEquals(8800L, c.balanceBeforeCents)
        assertEquals(8800L, c.balanceAfterCents)

        // Case D: Both booked at 76 -> reversal 76 -> 88 with second confirm.
        val cardA76 = cardA.copy(balanceCents = 7600L)
        val d = computeMergePreview(
            tx("d1", cardA76.id, TransactionStatus.BOOKED, platform = "ALIPAY", bank = "招商银行"),
            tx("d2", cardA76.id, TransactionStatus.BOOKED, platform = "CMB", bank = "招商银行"),
            chosen = true, accounts = listOf(cardA76)
        )
        assertEquals(MergeCaseKind.D_REVERSAL_DUPLICATE, d.caseKind)
        assertEquals(7600L, d.balanceBeforeCents)
        assertEquals(8800L, d.balanceAfterCents)
        assertTrue(d.requiresSecondConfirm)
        assertTrue(d.explanation.contains("不会向银行发起退款"))

        // Case E: Multi-candidate unselected.
        val e = computeMergePreview(
            tx("e1", cardA76.id, TransactionStatus.BOOKED, platform = "CMB", bank = "招商银行"),
            tx("e2", SeedData.ACC_CASH, TransactionStatus.PENDING_REVIEW, unknown = true),
            chosen = false, accounts = listOf(cardA76)
        )
        assertEquals(MergeCaseKind.NEEDS_CHOICE, e.caseKind)

        // Case F: Same platform conflicting order numbers blocked.
        val f = computeMergePreview(
            tx("f1", cardA76.id, TransactionStatus.BOOKED, order = "A01"),
            tx("f2", cardA76.id, TransactionStatus.BOOKED, order = "B02"),
            chosen = true, accounts = listOf(cardA76)
        )
        assertEquals(MergeCaseKind.BLOCKED, f.caseKind)

        // Different bank/card blocked.
        val diffBank = computeMergePreview(
            tx("g1", cardA.id, TransactionStatus.BOOKED, platform = "CMB", bank = "招商银行"),
            tx("g2", cardB.id, TransactionStatus.BOOKED, platform = "ICBC", bank = "工商银行"),
            chosen = true, accounts = listOf(cardA, cardB)
        )
        assertEquals(MergeCaseKind.BLOCKED, diffBank.caseKind)

        // Calibration overlap suppresses balance prediction instead of guessing.
        val calLog = BalanceCalibrationLogEntity(
            id = "cal_1", accountId = cardA.id, expectedBalanceCents = 10000L,
            reportedBalanceCents = 9900L, deltaCents = -100L,
            source = DataSource.CMB_SMS, note = "test",
            occurredAt = t + 10_000L, createdAt = t + 10_000L, updatedAt = t + 10_000L
        )
        val uncertain = computeMergePreview(
            tx("u1", cardA.id, TransactionStatus.PENDING_REVIEW, platform = "CMB", bank = "招商银行"),
            tx("u2", SeedData.ACC_CASH, TransactionStatus.PENDING_REVIEW, unknown = true),
            chosen = true, accounts = listOf(cardA), calibrationLogs = listOf(calLog)
        )
        assertNull(uncertain.balanceBeforeCents)
        assertNotNull(uncertain.uncertaintyNote)
    }
}
