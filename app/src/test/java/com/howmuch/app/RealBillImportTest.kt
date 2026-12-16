package com.howmuch.app

import com.howmuch.app.domain.engine.BillDecodeResult
import com.howmuch.app.domain.engine.BillFileDecoder
import com.howmuch.app.domain.engine.CsvBillParser
import com.howmuch.app.domain.engine.PdfExtractResult
import com.howmuch.app.domain.engine.PdfStatementParser
import com.howmuch.app.domain.engine.XlsxBillReader
import com.howmuch.app.domain.model.TransactionType
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.nio.file.Files
import java.util.Calendar
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RealBillImportTest {

    private fun loadFixture(name: String): ByteArray {
        val stream = requireNotNull(
            javaClass.classLoader?.getResourceAsStream("real_bills/$name")
        ) { "Missing test fixture real_bills/$name" }
        return stream.use { it.readBytes() }
    }

    private fun noPdfExtractor(@Suppress("UNUSED_PARAMETER") bytes: ByteArray, @Suppress("UNUSED_PARAMETER") pwd: String?): PdfExtractResult {
        return PdfExtractResult.Error("PDF extractor not expected")
    }

    private fun createEncryptedZip(innerName: String, innerBytes: ByteArray, password: String): ByteArray {
        val dir = Files.createTempDirectory("howmuch-zip-test").toFile()
        val innerFile = java.io.File(dir, innerName).apply { writeBytes(innerBytes) }
        val zipOutFile = java.io.File(dir, "encrypted.zip")
        return try {
            val zip = ZipFile(zipOutFile, password.toCharArray())
            val params = ZipParameters().apply {
                isEncryptFiles = true
                encryptionMethod = EncryptionMethod.AES
            }
            zip.addFile(innerFile, params)
            zipOutFile.readBytes()
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun buildSyntheticXlsx(entries: Map<String, String>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            entries.forEach { (name, content) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    @Test
    fun parsesRealWeChatXlsxAndCsvFixtures() {
        val xlsxBytes = loadFixture("example-wechat-records.xlsx")
        val csvBytes = loadFixture("example-wechat-records.csv")

        val xlsxResult = BillFileDecoder.decodeBillFile(xlsxBytes, "微信支付账单.xlsx", null, ::noPdfExtractor)
        assertTrue("Expected Success for WeChat XLSX, got $xlsxResult", xlsxResult is BillDecodeResult.Success)
        val xlsxReport = (xlsxResult as BillDecodeResult.Success).report
        assertTrue("WeChat XLSX rows should be non-empty", xlsxReport.rows.isNotEmpty())
        assertTrue(
            xlsxReport.rows.any { it.merchant.contains("云膳过桥米线") && it.amountCents == 2816L && it.type == TransactionType.EXPENSE }
        )

        val csvResult = BillFileDecoder.decodeBillFile(csvBytes, "微信支付账单.csv", null, ::noPdfExtractor)
        assertTrue("Expected Success for WeChat CSV, got $csvResult", csvResult is BillDecodeResult.Success)
        val csvReport = (csvResult as BillDecodeResult.Success).report
        assertEquals(xlsxReport.rows.size, csvReport.rows.size)
        assertTrue(
            csvReport.rows.any { it.merchant.contains("同性好友") && it.amountCents == 35L && it.type == TransactionType.INCOME }
        )
    }

    @Test
    fun parsesRealAlipayCsvFixture() {
        val bytes = loadFixture("example-alipay-records.csv")
        val result = BillFileDecoder.decodeBillFile(bytes, "alipay_record_2023.csv", null, ::noPdfExtractor)
        assertTrue("Expected Success for Alipay CSV, got $result", result is BillDecodeResult.Success)
        val report = (result as BillDecodeResult.Success).report
        assertTrue("Alipay CSV rows should be non-empty", report.rows.isNotEmpty())
        assertTrue(
            report.rows.any { it.amountCents == 990L && it.type == TransactionType.EXPENSE }
        )
        assertTrue(
            report.rows.any { it.amountCents == 22222850L && it.type == TransactionType.INCOME }
        )
        // 交易关闭 rows must be skipped
        assertTrue(report.rows.none { it.description.contains("交易关闭") })
    }

    @Test
    fun parsesRealIcbcDebitV1V2AndCreditCsvFixtures() {
        val v1Result = BillFileDecoder.decodeBillFile(
            loadFixture("example-icbc-debit-v1-records.csv"),
            "icbc_debit_v1.csv",
            null,
            ::noPdfExtractor
        )
        assertTrue(v1Result is BillDecodeResult.Success)
        val v1Report = (v1Result as BillDecodeResult.Success).report
        assertEquals(11, v1Report.rows.size)
        assertTrue(v1Report.rows.all { it.cardLast4 == "9876" })
        assertTrue(v1Report.rows.any { it.amountCents == 1340L && it.type == TransactionType.EXPENSE })
        assertTrue(v1Report.rows.any { it.amountCents == 123456L && it.type == TransactionType.INCOME })

        val v2Result = BillFileDecoder.decodeBillFile(
            loadFixture("example-icbc-debit-v2-records.csv"),
            "icbc_debit_v2.csv",
            null,
            ::noPdfExtractor
        )
        assertTrue(v2Result is BillDecodeResult.Success)
        val v2Report = (v2Result as BillDecodeResult.Success).report
        assertEquals(11, v2Report.rows.size)
        assertTrue(v2Report.rows.all { it.cardLast4 == "9876" })

        val creditResult = BillFileDecoder.decodeBillFile(
            loadFixture("example-icbc-credit-records.csv"),
            "icbc_credit.csv",
            null,
            ::noPdfExtractor
        )
        assertTrue(creditResult is BillDecodeResult.Success)
        val creditReport = (creditResult as BillDecodeResult.Success).report
        assertTrue(creditReport.rows.isNotEmpty())
        assertTrue(creditReport.rows.all { it.cardLast4 == "5678" })
        assertTrue(creditReport.rows.any { it.amountCents == 1800L && it.type == TransactionType.EXPENSE })
    }

    @Test
    fun parsesRealCmbDebitAndCreditCsvFixtures() {
        val debitResult = BillFileDecoder.decodeBillFile(
            loadFixture("example-cmb-debit-records.csv"),
            "cmb_debit.csv",
            null,
            ::noPdfExtractor
        )
        assertTrue(debitResult is BillDecodeResult.Success)
        val debitReport = (debitResult as BillDecodeResult.Success).report
        assertEquals(5, debitReport.rows.size)
        assertTrue(debitReport.rows.any { it.amountCents == 123400L && it.type == TransactionType.INCOME })
        assertTrue(debitReport.rows.any { it.amountCents == 1014L && it.type == TransactionType.EXPENSE })

        val creditResult = BillFileDecoder.decodeBillFile(
            loadFixture("example-cmb-credit-records.csv"),
            "cmb_credit.csv",
            null,
            ::noPdfExtractor
        )
        assertTrue(creditResult is BillDecodeResult.Success)
        val creditReport = (creditResult as BillDecodeResult.Success).report
        assertEquals(6, creditReport.rows.size)
        assertTrue(creditReport.rows.all { it.cardLast4 == "1234" })
        assertTrue(creditReport.rows.any { it.merchant.contains("中国移动") && it.amountCents == 800000L && it.type == TransactionType.EXPENSE })
        assertTrue(creditReport.rows.any { it.merchant.contains("掌上生活影票") && it.amountCents == 5678L && it.type == TransactionType.EXPENSE })
        assertTrue(creditReport.rows.any { it.merchant.contains("掌上生活还款") && it.amountCents == 123L && it.type == TransactionType.TRANSFER })
        assertTrue(creditReport.rows.any { it.merchant.contains("手机银行饭票") && it.amountCents == 390L && it.type == TransactionType.REFUND })

        // Statement month is 2024年01月, so 12/29 must roll back to 2023-12-29
        val dec29Row = creditReport.rows.first { it.merchant.contains("掌上生活还款") }
        val cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai")).apply {
            timeInMillis = dec29Row.occurredAt
        }
        assertEquals(2023, cal.get(Calendar.YEAR))
        assertEquals(Calendar.DECEMBER, cal.get(Calendar.MONTH))
        assertEquals(29, cal.get(Calendar.DAY_OF_MONTH))
    }

    @Test
    fun decryptsPasswordProtectedZipContainingRealWeChatAndAlipayBills() {
        val wechatXlsx = loadFixture("example-wechat-records.xlsx")
        val directWechat = (BillFileDecoder.decodeBillFile(wechatXlsx, "wechat.xlsx", null, ::noPdfExtractor) as BillDecodeResult.Success).report
        val encryptedWechatZip = createEncryptedZip("微信支付账单(20190801-20190930).xlsx", wechatXlsx, "654321")

        val needPwd = BillFileDecoder.decodeBillFile(encryptedWechatZip, "wechat.zip", null, ::noPdfExtractor)
        assertTrue(needPwd is BillDecodeResult.PasswordRequired)
        assertEquals(false, (needPwd as BillDecodeResult.PasswordRequired).isWrongPassword)

        val wrongPwd = BillFileDecoder.decodeBillFile(encryptedWechatZip, "wechat.zip", "000000", ::noPdfExtractor)
        assertTrue(wrongPwd is BillDecodeResult.PasswordRequired)
        assertEquals(true, (wrongPwd as BillDecodeResult.PasswordRequired).isWrongPassword)

        val unlockedWechat = BillFileDecoder.decodeBillFile(encryptedWechatZip, "wechat.zip", "654321", ::noPdfExtractor)
        assertTrue(unlockedWechat is BillDecodeResult.Success)
        assertEquals(directWechat.rows.size, (unlockedWechat as BillDecodeResult.Success).report.rows.size)

        val alipayCsv = loadFixture("example-alipay-records.csv")
        val directAlipay = (BillFileDecoder.decodeBillFile(alipayCsv, "alipay.csv", null, ::noPdfExtractor) as BillDecodeResult.Success).report
        val encryptedAlipayZip = createEncryptedZip("alipay_record.csv", alipayCsv, "888999")
        val unlockedAlipay = BillFileDecoder.decodeBillFile(encryptedAlipayZip, "alipay.zip", "888999", ::noPdfExtractor)
        assertTrue(unlockedAlipay is BillDecodeResult.Success)
        assertEquals(directAlipay.rows.size, (unlockedAlipay as BillDecodeResult.Success).report.rows.size)
    }

    @Test
    fun parsesSyntheticXlsxWithNamespacesUppercaseSheetAndExcelSerialDates() {
        val xlsx = buildSyntheticXlsx(
            mapOf(
                "[Content_Types].xml" to """<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"/>""",
                "xl/workbook.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <x:workbook xmlns:x="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                                xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                      <x:sheets>
                        <x:sheet name="账单明细" sheetId="1" r:id="rId1"/>
                      </x:sheets>
                    </x:workbook>
                """.trimIndent(),
                "xl/_rels/workbook.xml.rels" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rId1" Target="worksheets/Sheet1.xml"/>
                    </Relationships>
                """.trimIndent(),
                "xl/styles.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <x:styleSheet xmlns:x="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                      <x:cellXfs count="2">
                        <x:xf numFmtId="0" fontId="0" fillId="0" borderId="0"/>
                        <x:xf numFmtId="22" fontId="0" fillId="0" borderId="0"/>
                      </x:cellXfs>
                    </x:styleSheet>
                """.trimIndent(),
                "xl/worksheets/Sheet1.xml" to """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <x:worksheet xmlns:x="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                      <x:sheetData>
                        <x:row r="1">
                          <x:c r="A1" t="inlineStr"><x:is><x:t>交易时间</x:t></x:is></x:c>
                          <x:c r="B1" t="inlineStr"><x:is><x:t>交易类型</x:t></x:is></x:c>
                          <x:c r="C1" t="inlineStr"><x:is><x:t>交易对方</x:t></x:is></x:c>
                          <x:c r="D1" t="inlineStr"><x:is><x:t>商品</x:t></x:is></x:c>
                          <x:c r="E1" t="inlineStr"><x:is><x:t>收/支</x:t></x:is></x:c>
                          <x:c r="F1" t="inlineStr"><x:is><x:t>金额(元)</x:t></x:is></x:c>
                          <x:c r="G1" t="inlineStr"><x:is><x:t>支付方式</x:t></x:is></x:c>
                          <x:c r="H1" t="inlineStr"><x:is><x:t>当前状态</x:t></x:is></x:c>
                        </x:row>
                        <x:row r="2">
                          <x:c r="A2" s="1"><x:v>45990.5</x:v></x:c>
                          <x:c r="B2" t="inlineStr"><x:is><x:t>商户消费</x:t></x:is></x:c>
                          <x:c r="C2" t="inlineStr"><x:is><x:t>瑞幸</x:t><x:t>咖啡</x:t></x:is></x:c>
                          <x:c r="D2" t="inlineStr"><x:is><x:t>拿铁</x:t></x:is></x:c>
                          <x:c r="E2" t="inlineStr"><x:is><x:t>支出</x:t></x:is></x:c>
                          <x:c r="F2"><x:v>19.9</x:v></x:c>
                          <x:c r="G2" t="inlineStr"><x:is><x:t>招商银行(8888)</x:t></x:is></x:c>
                          <x:c r="H2" t="inlineStr"><x:is><x:t>支付成功</x:t></x:is></x:c>
                        </x:row>
                      </x:sheetData>
                    </x:worksheet>
                """.trimIndent()
            )
        )

        val sheets = XlsxBillReader.readAllSheets(xlsx)
        assertEquals(1, sheets.size)
        assertEquals("账单明细", sheets[0].name)
        assertEquals("2025-11-29 12:00:00", sheets[0].rows[1][0])
        assertEquals("瑞幸咖啡", sheets[0].rows[1][2])

        val decoded = BillFileDecoder.decodeBillFile(xlsx, "synthetic.xlsx", null, ::noPdfExtractor)
        assertTrue(decoded is BillDecodeResult.Success)
        val rows = (decoded as BillDecodeResult.Success).report.rows
        assertEquals(1, rows.size)
        assertEquals(1990L, rows[0].amountCents)
        assertEquals("瑞幸咖啡", rows[0].merchant)
        assertEquals("8888", rows[0].cardLast4)
    }

    @Test
    fun parsesSyntheticAlipayWebGb18030AndUtf16LeCsv() {
        val gbText = """
            ---------------------------------
            支付宝交易记录明细查询
            交易号,商家订单号,交易创建时间,付款时间,最近修改时间,交易来源地,类型,交易对方,商品名称,金额（元）,收/支,交易状态,服务费（元）,成功退款（元）,备注,资金状态
            202505010001,ORD001,2025-05-01 08:30:00,2025-05-01 08:30:05,2025-05-01 08:30:05,手机,即时到账,美团外卖,早餐订单,24.50,支出,交易成功,0.00,0.00,,已支出
        """.trimIndent()
        val gbBytes = gbText.toByteArray(Charset.forName("GB18030"))
        val gbReport = CsvBillParser.parseCsvWithDiagnostics(gbBytes)
        assertEquals(1, gbReport.rows.size)
        assertEquals("美团外卖", gbReport.rows[0].merchant)
        assertEquals(2450L, gbReport.rows[0].amountCents)
        assertEquals(TransactionType.EXPENSE, gbReport.rows[0].type)

        val utf16Header = "\uFEFF记账日期,货币,交易金额,联机余额,交易摘要,对手信息,客户摘要\n2025-05-02,CNY,-88.00,1000.00,快捷支付,滴滴出行,网约车"
        val utf16Bytes = utf16Header.toByteArray(Charsets.UTF_16LE)
        val utf16Report = CsvBillParser.parseCsvWithDiagnostics(utf16Bytes)
        assertEquals(1, utf16Report.rows.size)
        assertEquals(8800L, utf16Report.rows[0].amountCents)
        assertEquals(TransactionType.EXPENSE, utf16Report.rows[0].type)
    }

    @Test
    fun parsesSyntheticBankPdfTextStatementsAndPasswordFlow() {
        val cmbDebitPdfText = """
            招商银行户口对账单
            户名：测试用户 卡号：6225****8888 币种：CNY
            2025-05-01 CNY -35.50 1,234.56 快捷支付 瑞幸咖啡(北京店)
            2025-05-02 CNY 5,000.00 6,234.56 工资 某科技有限公司
        """.trimIndent()
        val debitReport = PdfStatementParser.parsePdfText(cmbDebitPdfText)
        assertEquals(2, debitReport.rows.size)
        assertEquals(3550L, debitReport.rows[0].amountCents)
        assertEquals(TransactionType.EXPENSE, debitReport.rows[0].type)
        assertEquals(500000L, debitReport.rows[1].amountCents)
        assertEquals(TransactionType.INCOME, debitReport.rows[1].type)

        val icbcPdfText = """
            中国工商银行借记卡账户历史明细
            卡号：6222****1234
            2025-05-03 消费 支付宝-星巴克 -42.00 9,958.00
            2025-05-04 工资 某公司 10,000.00 19,958.00
        """.trimIndent()
        val icbcReport = PdfStatementParser.parsePdfText(icbcPdfText)
        assertEquals(2, icbcReport.rows.size)
        assertEquals(4200L, icbcReport.rows[0].amountCents)
        assertEquals(1000000L, icbcReport.rows[1].amountCents)

        val fakePdfBytes = "%PDF-1.4\n1 0 obj\n<<>>\nendobj\n".toByteArray()
        val lockedResult = BillFileDecoder.decodeBillFile(
            bytes = fakePdfBytes,
            fileName = "招商银行流水.pdf",
            password = null,
            pdfExtractor = { _, pwd ->
                if (pwd == null) PdfExtractResult.PasswordRequired(isWrongPassword = false)
                else if (pwd != "123456") PdfExtractResult.PasswordRequired(isWrongPassword = true)
                else PdfExtractResult.Text(cmbDebitPdfText, 1)
            }
        )
        assertTrue(lockedResult is BillDecodeResult.PasswordRequired)
        assertEquals(true, (lockedResult as BillDecodeResult.PasswordRequired).isPdf)

        val unlockedResult = BillFileDecoder.decodeBillFile(
            bytes = fakePdfBytes,
            fileName = "招商银行流水.pdf",
            password = "123456",
            pdfExtractor = { _, _ ->
                PdfExtractResult.Text(cmbDebitPdfText, 1)
            }
        )
        assertTrue(unlockedResult is BillDecodeResult.Success)
        assertEquals(2, (unlockedResult as BillDecodeResult.Success).report.rows.size)
    }

    @Test
    fun decryptsStandardZipCryptoWithGbkChineseFilenameAndCustomCacheDir() {
        val wechatCsv = loadFixture("example-wechat-records.csv")
        val directReport = (BillFileDecoder.decodeBillFile(
            bytes = wechatCsv,
            fileName = "wechat.csv",
            password = null,
            pdfExtractor = ::noPdfExtractor
        ) as BillDecodeResult.Success).report

        val workDir = Files.createTempDirectory("howmuch-gbk-zip-test").toFile()
        val cacheDir = java.io.File(workDir, "app_cache").apply { mkdirs() }
        try {
            val gbk = Charset.forName("GB18030")
            val innerFile = java.io.File(workDir, "微信支付账单.csv").apply { writeBytes(wechatCsv) }
            val zipOut = java.io.File(workDir, "wechat_gbk.zip")
            val zip = ZipFile(zipOut, "112233".toCharArray()).apply {
                charset = gbk
            }
            val params = ZipParameters().apply {
                isEncryptFiles = true
                encryptionMethod = EncryptionMethod.ZIP_STANDARD
            }
            zip.addFile(innerFile, params)
            val zipBytes = zipOut.readBytes()

            val needPwd = BillFileDecoder.decodeBillFile(
                bytes = zipBytes,
                fileName = "微信账单.zip",
                password = null,
                pdfExtractor = ::noPdfExtractor,
                cacheDir = cacheDir
            )
            assertTrue(needPwd is BillDecodeResult.PasswordRequired)
            assertEquals(false, (needPwd as BillDecodeResult.PasswordRequired).isWrongPassword)

            val wrongPwd = BillFileDecoder.decodeBillFile(
                bytes = zipBytes,
                fileName = "微信账单.zip",
                password = "999999",
                pdfExtractor = ::noPdfExtractor,
                cacheDir = cacheDir
            )
            assertTrue("Expected PasswordRequired for wrong ZipCrypto pwd, got $wrongPwd", wrongPwd is BillDecodeResult.PasswordRequired)
            assertEquals(true, (wrongPwd as BillDecodeResult.PasswordRequired).isWrongPassword)

            val unlocked = BillFileDecoder.decodeBillFile(
                bytes = zipBytes,
                fileName = "微信账单.zip",
                password = "112233",
                pdfExtractor = ::noPdfExtractor,
                cacheDir = cacheDir
            )
            assertTrue("Expected Success for valid ZipCrypto pwd, got $unlocked", unlocked is BillDecodeResult.Success)
            assertEquals(directReport.rows.size, (unlocked as BillDecodeResult.Success).report.rows.size)
        } finally {
            workDir.deleteRecursively()
        }
    }
}
