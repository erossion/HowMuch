package com.howmuch.app.domain.engine

import com.howmuch.app.domain.model.TransactionType
import java.nio.charset.Charset
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

data class ImportedBillRow(
    val sourceLabel: String,
    val occurredAt: Long,
    val type: TransactionType,
    val amountCents: Long,
    val merchant: String,
    val description: String,
    val paymentMethod: String,
    val externalOrderNo: String?,
    val cardLast4: String? = null,
    val hasTimeOfDay: Boolean = true,
    val rawDirection: String? = null,
    val business: String? = null,
    val sourceStatus: String? = null,
    val merchantOrder: String? = null,
    val feeCents: Long? = null,
    val statementBalance: Long? = null
)

data class BillParseReport(
    val rows: List<ImportedBillRow>,
    val detectedFormat: String,
    val detectedEncodingOrSheet: String,
    val headerRowIndex: Int,
    val totalRawRows: Int,
    val skippedReasons: Map<String, Int>,
    val sampleLines: List<String>
)

private enum class DetectedBillSchema(val label: String) {
    WECHAT("微信账单"),
    ALIPAY("支付宝账单"),
    ICBC_CSV("工商银行流水"),
    CMB_DEBIT("招商银行储蓄卡流水"),
    CMB_CREDIT("招商银行信用卡账单"),
    GENERIC_TABLE("通用表格账单"),
    UNKNOWN("未识别格式")
}

object CsvBillParser {

    private val chinaTz: TimeZone = TimeZone.getTimeZone("Asia/Shanghai")

    fun parseRows(bytes: ByteArray, isXlsx: Boolean): List<ImportedBillRow> {
        return if (isXlsx) {
            val sheets = XlsxBillReader.readAllSheets(bytes)
            for (sheet in sheets) {
                val report = parseTableWithDiagnostics(sheet.rows, "XLSX:${sheet.name}")
                if (report.rows.isNotEmpty()) return report.rows
            }
            emptyList()
        } else {
            parseCsvWithDiagnostics(bytes).rows
        }
    }

    fun parseCsvWithDiagnostics(bytes: ByteArray): BillParseReport {
        val (text, encoding) = detectSmartCharset(bytes)
        val rawRows = parseCsvRecords(text)
        return parseTableWithDiagnostics(rawRows, encoding)
    }

    fun decodeSmartCharset(bytes: ByteArray): String = detectSmartCharset(bytes).first

    fun detectSmartCharset(bytes: ByteArray): Pair<String, String> {
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE) to "UTF-16LE"
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE) to "UTF-16BE"
        }
        val withoutBom = if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
        ) {
            String(bytes, 3, bytes.size - 3, Charsets.UTF_8) to "UTF-8 (BOM)"
        } else {
            bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF") to "UTF-8"
        }

        val keywords = listOf(
            "交易时间", "交易创建时间", "付款时间", "交易日期", "记账日期", "交易日",
            "金额", "摘要", "余额", "支付宝", "微信", "工商银行", "招商银行"
        )
        val utf8Text = withoutBom.first
        if (!utf8Text.contains('\uFFFD') && keywords.any { utf8Text.contains(it) }) {
            return withoutBom
        }

        val gbkCharset = runCatching { Charset.forName("GB18030") }.getOrElse { Charset.forName("GBK") }
        val gbkText = runCatching { bytes.toString(gbkCharset).removePrefix("\uFEFF") }.getOrNull()
        if (gbkText != null) {
            if (keywords.any { gbkText.contains(it) }) {
                return gbkText to "GB18030"
            }
            val utfRepl = utf8Text.count { it == '\uFFFD' }
            val gbkRepl = gbkText.count { it == '\uFFFD' }
            if (gbkRepl < utfRepl) {
                return gbkText to "GB18030"
            }
        }
        return withoutBom
    }

    fun splitCsvLine(line: String): List<String> =
        parseCsvRecords(line).firstOrNull().orEmpty()

    fun parseCsvRecords(text: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val currentRow = mutableListOf<String>()
        val cell = StringBuilder()
        var inQuotes = false
        var i = 0
        val len = text.length

        while (i < len) {
            val c = text[i]
            when {
                inQuotes -> {
                    if (c == '"') {
                        if (i + 1 < len && text[i + 1] == '"') {
                            cell.append('"')
                            i += 2
                            continue
                        } else {
                            inQuotes = false
                        }
                    } else {
                        cell.append(c)
                    }
                }
                c == '"' -> {
                    if (cell.isEmpty() || cell.all { it == ' ' || it == '\t' }) {
                        cell.clear()
                        inQuotes = true
                    } else {
                        cell.append(c)
                    }
                }
                c == ',' -> {
                    currentRow += cleanCell(cell.toString())
                    cell.clear()
                }
                c == '\r' || c == '\n' -> {
                    if (c == '\r' && i + 1 < len && text[i + 1] == '\n') i++
                    currentRow += cleanCell(cell.toString())
                    cell.clear()
                    if (currentRow.any { it.isNotBlank() }) {
                        rows += currentRow.toList()
                    }
                    currentRow.clear()
                }
                else -> cell.append(c)
            }
            i++
        }
        if (cell.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow += cleanCell(cell.toString())
            if (currentRow.any { it.isNotBlank() }) {
                rows += currentRow.toList()
            }
        }
        return rows
    }

    private fun cleanCell(raw: String): String {
        val trimmed = raw.trim { it <= ' ' || it == '\uFEFF' || it == '\u00A0' }
        return if (trimmed.startsWith('`') && trimmed.length > 1) {
            trimmed.substring(1).trim()
        } else {
            trimmed
        }
    }

    fun parseTableWithDiagnostics(
        rawRows: List<List<String>>,
        encodingOrSheet: String
    ): BillParseReport {
        val rows = rawRows.map { row -> row.map { cleanCell(it) } }
        val sampleLines = rows
            .filter { row -> row.any { it.isNotBlank() } }
            .take(6)
            .map { row -> row.filter { it.isNotBlank() }.joinToString(" | ").take(120) }

        if (rows.isEmpty()) {
            return BillParseReport(emptyList(), DetectedBillSchema.UNKNOWN.label, encodingOrSheet, -1, 0, mapOf("空文件" to 1), sampleLines)
        }

        val scanLimit = minOf(rows.size, 65)
        var headerIdx = -1
        var schema = DetectedBillSchema.UNKNOWN

        for (i in 0 until scanLimit) {
            val h = rows[i]
            val detected = detectHeaderSchema(h)
            if (detected != null) {
                headerIdx = i
                schema = detected
                break
            }
        }

        if (headerIdx < 0) {
            return BillParseReport(
                rows = emptyList(),
                detectedFormat = DetectedBillSchema.UNKNOWN.label,
                detectedEncodingOrSheet = encodingOrSheet,
                headerRowIndex = -1,
                totalRawRows = rows.size,
                skippedReasons = mapOf("未在前65行识别到合法账单表头" to 1),
                sampleLines = sampleLines
            )
        }

        val preambleText = rows.take(headerIdx).flatten().joinToString(" ")
        val preambleLast4 = Regex("(?:卡号|账号|尾号)[^\\d]{0,12}(?:\\d{4}[*Xx]+|[*Xx]+)?(\\d{4})")
            .find(preambleText)?.groupValues?.getOrNull(1)
        val stmtYm = Regex("(\\d{4})\\s*年\\s*(\\d{1,2})\\s*月").find(preambleText)
        val fallbackYear = stmtYm?.groupValues?.getOrNull(1)?.toIntOrNull()
        val fallbackMonth = stmtYm?.groupValues?.getOrNull(2)?.toIntOrNull()

        val headers = rows[headerIdx]
        val skipped = linkedMapOf<String, Int>()
        fun skip(reason: String) {
            skipped[reason] = (skipped[reason] ?: 0) + 1
        }

        val parsed = when (schema) {
            DetectedBillSchema.WECHAT -> parseWeChatOrAlipayRows(
                rows = rows,
                headerIdx = headerIdx,
                headers = headers,
                isWeChat = true,
                skip = ::skip
            )
            DetectedBillSchema.ALIPAY -> parseWeChatOrAlipayRows(
                rows = rows,
                headerIdx = headerIdx,
                headers = headers,
                isWeChat = false,
                skip = ::skip
            )
            DetectedBillSchema.ICBC_CSV -> parseIcbcTableRows(
                rows = rows,
                headerIdx = headerIdx,
                headers = headers,
                preambleLast4 = preambleLast4,
                isCredit = preambleText.contains("信用卡") || headers.any { it.contains("卡号后四位") },
                skip = ::skip
            )
            DetectedBillSchema.CMB_DEBIT -> parseCmbDebitRows(
                rows = rows,
                headerIdx = headerIdx,
                headers = headers,
                preambleLast4 = preambleLast4,
                skip = ::skip
            )
            DetectedBillSchema.CMB_CREDIT -> parseCmbCreditRows(
                rows = rows,
                headerIdx = headerIdx,
                headers = headers,
                preambleLast4 = preambleLast4,
                fallbackYear = fallbackYear,
                fallbackMonth = fallbackMonth,
                skip = ::skip
            )
            DetectedBillSchema.GENERIC_TABLE -> parseGenericTableRows(
                rows = rows,
                headerIdx = headerIdx,
                headers = headers,
                preambleLast4 = preambleLast4,
                fallbackYear = fallbackYear,
                fallbackMonth = fallbackMonth,
                skip = ::skip
            )
            DetectedBillSchema.UNKNOWN -> emptyList()
        }

        return BillParseReport(
            rows = parsed,
            detectedFormat = schema.label,
            detectedEncodingOrSheet = encodingOrSheet,
            headerRowIndex = headerIdx,
            totalRawRows = rows.size,
            skippedReasons = skipped,
            sampleLines = sampleLines
        )
    }

    private fun detectHeaderSchema(h: List<String>): DetectedBillSchema? {
        val nonBlank = h.filter { it.isNotBlank() }
        if (nonBlank.size < 3) return null

        val hasTradeTime = nonBlank.any { it.contains("交易时间") || it.contains("交易创建时间") || it.contains("付款时间") }
        val hasTradeDate = nonBlank.any { it == "交易日期" || it.contains("交易日期") || it == "记账日期" || it.contains("记账日期") }
        val hasAmt = nonBlank.any { it.startsWith("金额") || it == "金额" }

        // 1. WeChat
        if (nonBlank.any { it.contains("交易时间") } &&
            nonBlank.any { it == "交易类型" } &&
            (hasAmt || nonBlank.any { it.contains("金额(元)") })
        ) {
            return DetectedBillSchema.WECHAT
        }

        // 2. Alipay (App CSV or Web CSV)
        if (hasTradeTime &&
            (hasAmt || nonBlank.any { it.contains("金额（元）") || it.contains("金额(元)") }) &&
            nonBlank.any { it.contains("商品说明") || it.contains("商品名称") || it.contains("交易对方") }
        ) {
            return DetectedBillSchema.ALIPAY
        }

        // 3. CMB Credit CSV
        if ((nonBlank.any { it == "交易日" } || nonBlank.any { it == "记账日" }) &&
            nonBlank.any { it.contains("交易摘要") } &&
            nonBlank.any { it.contains("人民币金额") || it.contains("交易地金额") }
        ) {
            return DetectedBillSchema.CMB_CREDIT
        }

        // 4. CMB Debit CSV
        if (nonBlank.any { it.contains("记账日期") } &&
            nonBlank.any { it.contains("交易金额") } &&
            (nonBlank.any { it.contains("联机余额") } || nonBlank.any { it.contains("对手信息") })
        ) {
            return DetectedBillSchema.CMB_DEBIT
        }

        // 5. ICBC Debit/Credit CSV
        if (hasTradeDate &&
            (nonBlank.any { it.contains("摘要") } || nonBlank.any { it.contains("交易类型") }) &&
            nonBlank.any {
                it.contains("记账金额") || it.contains("交易金额(收入)") ||
                    it.contains("交易金额(支出)") || it.contains("收入/支出金额")
            }
        ) {
            return DetectedBillSchema.ICBC_CSV
        }

        // 6. Generic table fallback
        val hasAnyDate = nonBlank.any {
            it.contains("日期") || it.contains("时间") ||
                it.equals("date", ignoreCase = true) || it.equals("time", ignoreCase = true)
        }
        val hasAnyAmount = nonBlank.any {
            it.contains("金额") || it.contains("收入") || it.contains("支出") ||
                it.equals("amount", ignoreCase = true)
        }
        if (hasAnyDate && hasAnyAmount) {
            return DetectedBillSchema.GENERIC_TABLE
        }
        return null
    }

    private fun parseWeChatOrAlipayRows(
        rows: List<List<String>>,
        headerIdx: Int,
        headers: List<String>,
        isWeChat: Boolean,
        skip: (String) -> Unit
    ): List<ImportedBillRow> {
        val timeIdx = headers.indexOfFirst {
            it.contains("交易时间") || it.contains("交易创建时间") || it.contains("付款时间")
        }
        val counterpartyIdx = headers.indexOfFirst { it.contains("交易对方") }
        val itemIdx = headers.indexOfFirst { it.contains("商品") }
        val dirIdx = headers.indexOfFirst { it == "收/支" || it.contains("收/支") }
        val amountIdx = headers.indexOfFirst { it.startsWith("金额") || it == "金额" }
        val payMethodIdx = headers.indexOfFirst { it.contains("支付方式") || it.contains("收/付款方式") }
        val statusIdx = headers.indexOfFirst { it.contains("当前状态") || it.contains("交易状态") }
        val orderNoIdx = headers.indexOfFirst { it.contains("交易单号") || it.contains("交易订单号") }
        val merchantIdx = headers.indexOfFirst { it.contains("商户单号") || it.contains("商家订单号") }
        val txTypeIdx = headers.indexOfFirst { it.contains("交易类型") || it.contains("交易分类") }
        val remarkIdx = headers.indexOfFirst { it == "备注" || it.contains("备注") }

        val sourceLabel = if (isWeChat) "微信账单" else "支付宝账单"
        val out = mutableListOf<ImportedBillRow>()

        for (r in (headerIdx + 1) until rows.size) {
            val cols = rows[r]
            if (cols.all { it.isBlank() }) continue
            if (cols.firstOrNull()?.startsWith("---") == true) continue
            if (cols.size <= maxOf(timeIdx, amountIdx)) {
                skip("列数不足")
                continue
            }

            val timeStr = cols.getOrNull(timeIdx).orEmpty().trim()
            if (timeStr.isBlank()) {
                skip("时间为空")
                continue
            }
            val ts = parseTimestampDetailed(timeStr)
            if (ts == null) {
                skip("时间格式无法解析")
                continue
            }
            val (epoch, hasTimeOfDay) = ts

            val status = cols.getOrNull(statusIdx).orEmpty()
            if (status.contains("交易关闭") || status.contains("已撤销") || status.contains("支付失败")) {
                skip("已关闭/撤销")
                continue
            }

            val rawDir = cols.getOrNull(dirIdx).orEmpty().trim()
            val txCategoryCol = cols.getOrNull(txTypeIdx).orEmpty()
            val type = when {
                rawDir == "支出" -> TransactionType.EXPENSE
                rawDir == "收入" && (status.contains("退款") || txCategoryCol.contains("退款")) -> TransactionType.REFUND
                rawDir == "收入" -> TransactionType.INCOME
                rawDir == "不计收支" || rawDir == "/" ||
                    txCategoryCol.contains("提现") || txCategoryCol.contains("充值") ||
                    txCategoryCol.contains("零钱通") || txCategoryCol.contains("余额宝") ||
                    txCategoryCol.contains("信用卡还款") || txCategoryCol.contains("理财") -> TransactionType.TRANSFER
                else -> TransactionType.EXPENSE
            }

            val amountStr = cols.getOrNull(amountIdx).orEmpty()
            val cents = parseSignedCents(amountStr)?.let { abs(it) }
            if (cents == null || cents <= 0L) {
                skip("金额无效或为零")
                continue
            }

            val rawMerchant = cols.getOrNull(counterpartyIdx).orEmpty().trim()
            val desc = cols.getOrNull(itemIdx).orEmpty().trim()
            val remark = cols.getOrNull(remarkIdx).orEmpty().trim()
            val merchant = when {
                rawMerchant.isNotBlank() && rawMerchant != "/" -> rawMerchant
                txCategoryCol.isNotBlank() && txCategoryCol != "/" -> txCategoryCol
                desc.isNotBlank() && desc != "/" -> desc
                else -> if (isWeChat) "微信交易" else "支付宝交易"
            }

            val combinedDesc = listOf(desc, remark)
                .filter { it.isNotBlank() && it != "/" }
                .distinct()
                .joinToString(" · ")
            val payMethod = cols.getOrNull(payMethodIdx).orEmpty().trim()
            val orderNo = cols.getOrNull(orderNoIdx).orEmpty().trim().takeIf { it.isNotBlank() && it != "/" }
            val last4 = Regex("[（(](\\d{4})[）)]").find(payMethod)?.groupValues?.getOrNull(1)

            out += ImportedBillRow(
                sourceLabel = sourceLabel,
                occurredAt = epoch,
                type = type,
                amountCents = cents,
                merchant = merchant,
                description = combinedDesc,
                paymentMethod = payMethod,
                rawDirection = rawDir, business = txCategoryCol, sourceStatus = status,
                merchantOrder = cols.getOrNull(merchantIdx)?.trim()?.takeUnless { it.isBlank() || it == "/" },
                feeCents = Regex("""服务费[：: ]*[¥￥]?([0-9,.]+)""").find(remark)?.let { parseSignedCents(it.groupValues[1]) },
                externalOrderNo = orderNo,
                cardLast4 = last4,
                hasTimeOfDay = hasTimeOfDay
            )
        }
        return out
    }

    private fun parseIcbcTableRows(
        rows: List<List<String>>,
        headerIdx: Int,
        headers: List<String>,
        preambleLast4: String?,
        isCredit: Boolean,
        skip: (String) -> Unit
    ): List<ImportedBillRow> {
        val dateIdx = headers.indexOfFirst { it.contains("交易日期") || it.contains("记账日期") || it == "交易日" }
        val summaryIdx = headers.indexOfFirst { it.contains("摘要") || it.contains("交易类型") }
        val placeIdx = headers.indexOfFirst { it.contains("交易场所") || it.contains("商户名称") }
        val detailIdx = headers.indexOfFirst { it.contains("交易详情") }
        val peerIdx = headers.indexOfFirst { it.contains("对方户名") }
        val cardIdx = headers.indexOfFirst { it.contains("卡号后四位") }

        val bookInIdx = headers.indexOfFirst { it.contains("记账金额(收入)") || it.contains("记账金额（收入）") }
        val bookOutIdx = headers.indexOfFirst { it.contains("记账金额(支出)") || it.contains("记账金额（支出）") }
        val txInIdx = headers.indexOfFirst { it.contains("交易金额(收入)") || it.contains("交易金额（收入）") }
        val txOutIdx = headers.indexOfFirst { it.contains("交易金额(支出)") || it.contains("交易金额（支出）") }
        val singleAmtIdx = headers.indexOfFirst {
            it.contains("收入/支出金额") || it.contains("记账金额/币种") || it.contains("金额")
        }

        val sourceLabel = if (isCredit) "工商银行信用卡流水" else "工商银行借记卡流水"
        val out = mutableListOf<ImportedBillRow>()

        for (r in (headerIdx + 1) until rows.size) {
            val cols = rows[r]
            if (cols.all { it.isBlank() }) continue
            val dateStr = cols.getOrNull(dateIdx).orEmpty().trim()
            if (dateStr.isBlank() || dateStr.startsWith("合计") || dateStr.startsWith("共")) continue
            val ts = parseTimestampDetailed(dateStr)
            if (ts == null) {
                skip("日期无法解析")
                continue
            }
            val (epoch, hasTimeOfDay) = ts

            var direction: TransactionType? = null
            var cents = 0L

            if (bookInIdx >= 0 || bookOutIdx >= 0 || txInIdx >= 0 || txOutIdx >= 0) {
                val inAmt = listOf(bookInIdx, txInIdx).filter { it >= 0 }
                    .firstNotNullOfOrNull { parseSignedCents(cols.getOrNull(it).orEmpty()) }
                val outAmt = listOf(bookOutIdx, txOutIdx).filter { it >= 0 }
                    .firstNotNullOfOrNull { parseSignedCents(cols.getOrNull(it).orEmpty()) }
                when {
                    outAmt != null && abs(outAmt) > 0L -> {
                        direction = TransactionType.EXPENSE
                        cents = abs(outAmt)
                    }
                    inAmt != null && abs(inAmt) > 0L -> {
                        direction = TransactionType.INCOME
                        cents = abs(inAmt)
                    }
                }
            } else if (singleAmtIdx >= 0) {
                val rawAmt = cols.getOrNull(singleAmtIdx).orEmpty()
                val signed = parseSignedCents(rawAmt)
                if (signed != null && signed != 0L) {
                    cents = abs(signed)
                    direction = if (signed < 0L) TransactionType.EXPENSE else TransactionType.INCOME
                }
            }

            if (direction == null || cents <= 0L) {
                skip("金额为空或无效")
                continue
            }

            val summary = cols.getOrNull(summaryIdx).orEmpty()
            val place = cols.getOrNull(placeIdx).orEmpty().takeIf { it.isNotBlank() && it != "/" && it != "（空）" }
            val detail = cols.getOrNull(detailIdx).orEmpty().takeIf { it.isNotBlank() && it != "/" && it != "（空）" }
            val peer = cols.getOrNull(peerIdx).orEmpty().takeIf { it.isNotBlank() && it != "/" && it != "（空）" }
            val card4 = cols.getOrNull(cardIdx)?.takeIf { it.matches(Regex("\\d{4}")) } ?: preambleLast4

            if (summary.contains("退款") || summary.contains("退货")) {
                direction = TransactionType.REFUND
            } else if (isCredit && summary.contains("还款") && direction == TransactionType.INCOME) {
                direction = TransactionType.TRANSFER
            } else if (summary.contains("自动还款") || summary.contains("还信用卡")) {
                direction = TransactionType.TRANSFER
            }

            val merchant = place ?: peer ?: summary.ifBlank { "工商银行交易" }
            val desc = listOfNotNull(summary.takeIf { it.isNotBlank() }, detail, peer)
                .distinct()
                .joinToString(" · ")
            val payMethod = buildString {
                append(if (isCredit) "工商银行信用卡" else "工商银行储蓄卡")
                if (card4 != null) append("($card4)")
            }

            out += ImportedBillRow(
                sourceLabel = sourceLabel,
                occurredAt = epoch,
                type = direction,
                amountCents = cents,
                merchant = merchant,
                description = desc,
                paymentMethod = payMethod,
                externalOrderNo = null,
                cardLast4 = card4,
                hasTimeOfDay = hasTimeOfDay
            )
        }
        return out
    }

    private fun parseCmbDebitRows(
        rows: List<List<String>>,
        headerIdx: Int,
        headers: List<String>,
        preambleLast4: String?,
        skip: (String) -> Unit
    ): List<ImportedBillRow> {
        val dateIdx = headers.indexOfFirst { it.contains("记账日期") }
        val amtIdx = headers.indexOfFirst { it.contains("交易金额") }
        val summaryIdx = headers.indexOfFirst { it.contains("交易摘要") }
        val peerIdx = headers.indexOfFirst { it.contains("对手信息") }
        val customIdx = headers.indexOfFirst { it.contains("客户摘要") }

        val out = mutableListOf<ImportedBillRow>()
        for (r in (headerIdx + 1) until rows.size) {
            val cols = rows[r]
            if (cols.all { it.isBlank() }) continue
            val dateStr = cols.getOrNull(dateIdx).orEmpty().trim()
            if (dateStr.isBlank()) continue
            val ts = parseTimestampDetailed(dateStr)
            if (ts == null) {
                skip("日期无法解析")
                continue
            }
            val (epoch, hasTimeOfDay) = ts

            val signed = parseSignedCents(cols.getOrNull(amtIdx).orEmpty())
            if (signed == null || signed == 0L) {
                skip("金额无效或为零")
                continue
            }
            val summary = cols.getOrNull(summaryIdx).orEmpty()
            val peer = cols.getOrNull(peerIdx).orEmpty().takeIf { it.isNotBlank() && it != "/" }
            val custom = cols.getOrNull(customIdx).orEmpty().takeIf { it.isNotBlank() && it != "/" }

            val type = when {
                summary.contains("退款") || custom?.contains("退款") == true -> TransactionType.REFUND
                signed < 0L -> TransactionType.EXPENSE
                else -> TransactionType.INCOME
            }
            val merchant = peer ?: custom ?: summary.ifBlank { "招商银行交易" }
            val desc = listOfNotNull(summary.takeIf { it.isNotBlank() }, custom).distinct().joinToString(" · ")
            val payMethod = if (preambleLast4 != null) "招商银行储蓄卡($preambleLast4)" else "招商银行储蓄卡"

            out += ImportedBillRow(
                sourceLabel = "招商银行储蓄卡流水",
                occurredAt = epoch,
                type = type,
                amountCents = abs(signed),
                merchant = merchant,
                description = desc,
                paymentMethod = payMethod,
                externalOrderNo = null,
                cardLast4 = preambleLast4,
                hasTimeOfDay = hasTimeOfDay
            )
        }
        return out
    }

    private fun parseCmbCreditRows(
        rows: List<List<String>>,
        headerIdx: Int,
        headers: List<String>,
        preambleLast4: String?,
        fallbackYear: Int?,
        fallbackMonth: Int?,
        skip: (String) -> Unit
    ): List<ImportedBillRow> {
        val soldIdx = headers.indexOfFirst { it == "交易日" }
        val postIdx = headers.indexOfFirst { it == "记账日" }
        val summaryIdx = headers.indexOfFirst { it.contains("交易摘要") }
        val rmbAmtIdx = headers.indexOfFirst { it.contains("人民币金额") || it.contains("交易地金额") }
        val cardIdx = headers.indexOfFirst { it.contains("卡号末四位") }

        val out = mutableListOf<ImportedBillRow>()
        for (r in (headerIdx + 1) until rows.size) {
            val cols = rows[r]
            if (cols.all { it.isBlank() }) continue
            val soldStr = if (soldIdx >= 0) cols.getOrNull(soldIdx).orEmpty() else ""
            val postStr = if (postIdx >= 0) cols.getOrNull(postIdx).orEmpty() else ""
            val dateStr = soldStr.ifBlank { postStr }
            if (dateStr.isBlank()) {
                skip("日期为空")
                continue
            }
            val ts = parseTimestampDetailed(dateStr, fallbackYear, fallbackMonth)
            if (ts == null) {
                skip("日期无法解析")
                continue
            }
            val (epoch, hasTimeOfDay) = ts

            val signed = parseSignedCents(cols.getOrNull(rmbAmtIdx).orEmpty())
            if (signed == null || signed == 0L) {
                skip("金额无效或为零")
                continue
            }

            val summary = cols.getOrNull(summaryIdx).orEmpty()
            val card4 = cols.getOrNull(cardIdx)?.trim()?.takeIf { it.matches(Regex("\\d{4}")) } ?: preambleLast4
            val type = when {
                signed < 0L && (summary.contains("还款") || summary.contains("转账")) -> TransactionType.TRANSFER
                signed < 0L -> TransactionType.REFUND
                else -> TransactionType.EXPENSE
            }
            val payMethod = if (card4 != null) "招商银行信用卡($card4)" else "招商银行信用卡"

            out += ImportedBillRow(
                sourceLabel = "招商银行信用卡账单",
                occurredAt = epoch,
                type = type,
                amountCents = abs(signed),
                merchant = summary.ifBlank { "招商信用卡交易" },
                description = "卡号末四位: ${card4 ?: "-"}",
                paymentMethod = payMethod,
                externalOrderNo = null,
                cardLast4 = card4,
                hasTimeOfDay = hasTimeOfDay
            )
        }
        return out
    }

    private fun parseGenericTableRows(
        rows: List<List<String>>,
        headerIdx: Int,
        headers: List<String>,
        preambleLast4: String?,
        fallbackYear: Int?,
        fallbackMonth: Int?,
        skip: (String) -> Unit
    ): List<ImportedBillRow> {
        val dateIdx = headers.indexOfFirst {
            it.contains("日期") || it.contains("时间") || it.equals("date", true) || it.equals("time", true)
        }
        val inIdx = headers.indexOfFirst { it.contains("收入") && !it.contains("收/支") }
        val outIdx = headers.indexOfFirst { it.contains("支出") && !it.contains("收/支") }
        val dirIdx = headers.indexOfFirst { it.contains("收/支") || it.contains("方向") || it.contains("类型") }
        val amtIdx = headers.indexOfFirst { it.contains("金额") || it.equals("amount", true) }
        val merchantIdx = headers.indexOfFirst {
            it.contains("商户") || it.contains("对方") || it.contains("摘要") || it.contains("商品") || it.contains("说明")
        }

        val out = mutableListOf<ImportedBillRow>()
        for (r in (headerIdx + 1) until rows.size) {
            val cols = rows[r]
            if (cols.all { it.isBlank() }) continue
            val dateStr = cols.getOrNull(dateIdx).orEmpty()
            val ts = parseTimestampDetailed(dateStr, fallbackYear, fallbackMonth)
            if (ts == null) {
                skip("日期无效")
                continue
            }
            val (epoch, hasTimeOfDay) = ts

            var type: TransactionType? = null
            var cents = 0L
            if (inIdx >= 0 && outIdx >= 0) {
                val inc = parseSignedCents(cols.getOrNull(inIdx).orEmpty())
                val exp = parseSignedCents(cols.getOrNull(outIdx).orEmpty())
                when {
                    exp != null && abs(exp) > 0L -> {
                        type = TransactionType.EXPENSE
                        cents = abs(exp)
                    }
                    inc != null && abs(inc) > 0L -> {
                        type = TransactionType.INCOME
                        cents = abs(inc)
                    }
                }
            } else if (amtIdx >= 0) {
                val signed = parseSignedCents(cols.getOrNull(amtIdx).orEmpty())
                if (signed != null && signed != 0L) {
                    cents = abs(signed)
                    val dirText = cols.getOrNull(dirIdx).orEmpty()
                    type = when {
                        dirText.contains("退款") -> TransactionType.REFUND
                        dirText.contains("收入") || dirText == "贷" -> TransactionType.INCOME
                        dirText.contains("支出") || dirText == "借" -> TransactionType.EXPENSE
                        dirText.contains("转") || dirText.contains("不计") -> TransactionType.TRANSFER
                        signed < 0L -> TransactionType.EXPENSE
                        else -> TransactionType.INCOME
                    }
                }
            }
            if (type == null || cents <= 0L) {
                skip("金额无效")
                continue
            }
            val merchant = cols.getOrNull(merchantIdx).orEmpty().takeIf { it.isNotBlank() && it != "/" } ?: "表格导入交易"
            out += ImportedBillRow(
                sourceLabel = "通用表格账单",
                occurredAt = epoch,
                type = type,
                amountCents = cents,
                merchant = merchant,
                description = cols.filter { it.isNotBlank() && it != "/" }.take(4).joinToString(" · "),
                paymentMethod = if (preambleLast4 != null) "银行卡($preambleLast4)" else "",
                externalOrderNo = null,
                cardLast4 = preambleLast4,
                hasTimeOfDay = hasTimeOfDay
            )
        }
        return out
    }

    fun parseSignedCents(raw: String): Long? {
        var cleaned = raw
            .replace("¥", "")
            .replace("￥", "")
            .replace("CNY", "", ignoreCase = true)
            .replace("RMB", "", ignoreCase = true)
            .replace("元", "")
            .replace(",", "")
            .replace("`", "")
            .replace(Regex("\\([A-Za-z]+\\)"), "")
            .trim { it <= ' ' || it == '\u00A0' || it == '\uFEFF' }
        if (cleaned.isBlank() || cleaned == "-" || cleaned == "/" || cleaned == "--") return null

        val isNeg = cleaned.startsWith("-")
        if (cleaned.startsWith("+") || cleaned.startsWith("-")) {
            cleaned = cleaned.substring(1).trim()
        }
        if (cleaned.isBlank()) return null

        return runCatching {
            val parts = cleaned.split(".")
            val yuan = parts[0].toLong()
            val fen = when {
                parts.size == 1 -> 0L
                parts[1].isBlank() -> 0L
                parts[1].length == 1 -> parts[1].toLong() * 10L
                else -> parts[1].take(2).toLong()
            }
            val absCents = yuan * 100L + fen
            if (isNeg) -absCents else absCents
        }.getOrNull()
    }

    fun parseTimestamp(
        raw: String,
        fallbackYear: Int? = null,
        fallbackMonth: Int? = null
    ): Long? = parseTimestampDetailed(raw, fallbackYear, fallbackMonth)?.first

    fun parseTimestampDetailed(
        raw: String,
        fallbackYear: Int? = null,
        fallbackMonth: Int? = null
    ): Pair<Long, Boolean>? {
        var cleaned = raw.trim { it <= ' ' || it == '\u00A0' || it == '\uFEFF' }
        if (cleaned.isBlank()) return null

        // Handle Excel numeric serial date strings (e.g. 45990.51234)
        cleaned.toDoubleOrNull()?.let { serial ->
            if (serial in 25000.0..90000.0) {
                val hasFrac = kotlin.math.abs(serial - serial.toLong().toDouble()) > 1e-4
                val formatted = XlsxBillReader.excelSerialToDateTime(serial)
                cleaned = if (hasFrac) formatted else formatted.substringBefore(' ')
            }
        }

        // Normalize yyyy-MM-ddHH:mm:ss -> yyyy-MM-dd HH:mm:ss
        cleaned = cleaned
            .replace(Regex("^(\\d{4}[-/]\\d{2}[-/]\\d{2})(\\d{2}:\\d{2}:\\d{2})$"), "$1 $2")
            .replace('/', '-')
            .replace('.', '-')
            .replace("年", "-")
            .replace("月", "-")
            .replace("日", "")
            .replace(Regex("\\s+"), " ")
            .trim()

        // Handle short MM-dd dates (e.g. CMB Credit CSV: 12/29, 01/02 -> date-only)
        val mmDd = Regex("^(\\d{1,2})-(\\d{1,2})$").find(cleaned)
        if (mmDd != null) {
            val m = mmDd.groupValues[1].toIntOrNull()
            val d = mmDd.groupValues[2].toIntOrNull()
            if (m != null && d != null && m in 1..12 && d in 1..31) {
                val nowCal = Calendar.getInstance(chinaTz)
                val baseYear = fallbackYear ?: nowCal.get(Calendar.YEAR)
                val baseMonth = fallbackMonth ?: (nowCal.get(Calendar.MONTH) + 1)
                val resolvedYear = when {
                    m == 12 && baseMonth == 1 -> baseYear - 1
                    m == 1 && baseMonth == 12 -> baseYear + 1
                    else -> baseYear
                }
                val dateOnlyFormatted = String.format(Locale.ROOT, "%04d-%02d-%02d", resolvedYear, m, d)
                val parsed = runCatching {
                    SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).apply {
                        isLenient = false
                        timeZone = chinaTz
                    }.parse(dateOnlyFormatted)?.time
                }.getOrNull()
                if (parsed != null) {
                    return (parsed + 12L * 60 * 60_000L) to false
                }
            }
        }

        val fullPatterns = listOf(
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd HH:mm",
            "yyyy-M-d H:mm:ss",
            "yyyy-M-d H:mm"
        )
        for (p in fullPatterns) {
            val parsed = runCatching {
                SimpleDateFormat(p, Locale.CHINA).apply {
                    isLenient = false
                    timeZone = chinaTz
                }.parse(cleaned)?.time
            }.getOrNull()
            if (parsed != null) return parsed to true
        }

        val dateOnlyPatterns = listOf("yyyy-MM-dd", "yyyy-M-d", "yyyyMMdd")
        for (p in dateOnlyPatterns) {
            val parsed = runCatching {
                SimpleDateFormat(p, Locale.CHINA).apply {
                    isLenient = false
                    timeZone = chinaTz
                }.parse(cleaned)?.time
            }.getOrNull()
            if (parsed != null) {
                // Pin date-only rows to 12:00 Beijing time to avoid timezone midnight drift
                return (parsed + 12L * 60 * 60_000L) to false
            }
        }
        return null
    }
}
