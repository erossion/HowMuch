package com.howmuch.app

import com.howmuch.app.data.local.SeedData
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.engine.AccountingEngine
import com.howmuch.app.domain.engine.BillImportReconciler
import com.howmuch.app.domain.engine.CsvBillParser
import com.howmuch.app.domain.engine.LocalRuleCategoryClassifier
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BillImportReconcilerTest {

    @Test
    fun parsesAlipayGbkCsvAndReconcilesWithoutDuplicates() = runTest {
        val store = InMemoryAccountingStore()
        val accounting = AccountingEngine(store)
        val classifier = LocalRuleCategoryClassifier(store)
        val reconciler = BillImportReconciler(store, accounting)

        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).apply {
            timeZone = TimeZone.getTimeZone("Asia/Shanghai")
        }
        val existingTime = fmt.parse("2026-12-16 10:05:00")!!.time

        // Pre-book one transaction that already came from auto-notification
        store.upsertTransaction(
            TransactionEntity(
                id = "tx_existing",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.BOOKED,
                title = "瑞幸咖啡",
                originalAmountCents = 1800L,
                baseAmountCents = 1800L,
                accountId = SeedData.ACC_ALIPAY,
                categoryId = "cat_exp_food",
                merchant = "瑞幸咖啡",
                occurredAt = existingTime
            )
        )

        val csvContent = """
            支付宝交易记录明细
            交易时间,交易分类,交易对方,商品说明,收/支,金额,收/付款方式,交易状态,交易订单号
            2026-12-16 10:06:00,餐饮美食,瑞幸咖啡,拿铁,支出,18.00,支付宝余额,交易成功,ALI001
            2026-12-16 12:30:00,交通出行,滴滴出行,快车,支出,28.50,花呗,交易成功,ALI002
        """.trimIndent()

        val gbkBytes = csvContent.toByteArray(Charset.forName("GB18030"))
        val parsedRows = CsvBillParser.parseRows(gbkBytes, isXlsx = false)
        assertEquals(2, parsedRows.size)

        val preview = reconciler.preview(parsedRows)
        assertEquals(1, preview.matched.size)
        assertEquals(1, preview.missing.size)
        assertEquals("滴滴出行", preview.missing.first().merchant)

        val (reconciled, imported) = reconciler.applyReconciliation(preview, classifier)
        assertEquals(1, reconciled)
        assertEquals(1, imported)
        assertEquals(2, store.getAllTransactions().size)
    }

    @Test
    fun parsesMinimalWeChatXlsxWithoutExternalLibraries() {
        val xlsxBytes = createMinimalXlsx(
            listOf(
                listOf("微信支付账单明细"),
                listOf("交易时间", "交易类型", "交易对方", "商品", "收/支", "金额(元)", "支付方式", "当前状态", "交易单号"),
                listOf("2026-12-16 09:00:00", "商户消费", "星巴克", "美式咖啡", "支出", "¥30.00", "零钱", "支付成功", "WX123")
            )
        )
        val rows = CsvBillParser.parseRows(xlsxBytes, isXlsx = true)
        assertEquals(1, rows.size)
        assertEquals("星巴克", rows.first().merchant)
        assertEquals(3000L, rows.first().amountCents)
        assertEquals("WX123", rows.first().externalOrderNo)
    }

    @Test
    fun reconcilesSameAmountTransactionsOneToOne() = runTest {
        val store = InMemoryAccountingStore()
        val accounting = AccountingEngine(store)
        val reconciler = BillImportReconciler(store, accounting)
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).apply {
            timeZone = TimeZone.getTimeZone("Asia/Shanghai")
        }
        val t1005 = fmt.parse("2026-12-16 10:05:00")!!.time
        val t1006 = fmt.parse("2026-12-16 10:06:00")!!.time
        val t1015 = fmt.parse("2026-12-16 10:15:00")!!.time

        store.upsertTransaction(
            TransactionEntity(
                id = "tx_single_18",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.BOOKED,
                title = "瑞幸咖啡",
                originalAmountCents = 1800L,
                baseAmountCents = 1800L,
                accountId = SeedData.ACC_ALIPAY,
                categoryId = "cat_exp_food",
                merchant = "瑞幸咖啡",
                occurredAt = t1005
            )
        )

        val billRows = listOf(
            com.howmuch.app.domain.engine.ImportedBillRow(
                sourceLabel = "支付宝账单",
                occurredAt = t1006,
                type = TransactionType.EXPENSE,
                amountCents = 1800L,
                merchant = "瑞幸咖啡",
                description = "第一杯",
                paymentMethod = "支付宝余额",
                externalOrderNo = "ORD_001"
            ),
            com.howmuch.app.domain.engine.ImportedBillRow(
                sourceLabel = "支付宝账单",
                occurredAt = t1015,
                type = TransactionType.EXPENSE,
                amountCents = 1800L,
                merchant = "瑞幸咖啡",
                description = "第二杯",
                paymentMethod = "支付宝余额",
                externalOrderNo = "ORD_002"
            )
        )

        val preview = reconciler.preview(billRows)
        assertEquals(1, preview.matched.size)
        assertEquals(1, preview.missing.size)
        assertEquals("ORD_002", preview.missing.first().externalOrderNo)
    }

    private fun createMinimalXlsx(rows: List<List<String>>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            val sheetXml = buildString {
                append("""<?xml version="1.0" encoding="UTF-8"?><worksheet><sheetData>""")
                rows.forEachIndexed { rIdx, row ->
                    append("<row r=\"${rIdx + 1}\">")
                    row.forEachIndexed { cIdx, cell ->
                        val colLetter = ('A' + cIdx)
                        val escaped = cell.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                        append("<c r=\"$colLetter${rIdx + 1}\" t=\"inlineStr\"><is><t>$escaped</t></is></c>")
                    }
                    append("</row>")
                }
                append("</sheetData></worksheet>")
            }
            zos.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
            zos.write(sheetXml.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        return baos.toByteArray()
    }
}
