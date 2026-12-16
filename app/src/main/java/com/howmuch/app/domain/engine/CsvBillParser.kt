package com.howmuch.app.domain.engine

import com.howmuch.app.domain.model.TransactionType
import java.nio.charset.Charset
import java.text.SimpleDateFormat
import java.util.Locale

data class ImportedBillRow(
    val sourceLabel: String,
    val occurredAt: Long,
    val type: TransactionType,
    val amountCents: Long,
    val merchant: String,
    val description: String,
    val paymentMethod: String,
    val externalOrderNo: String?
)

object CsvBillParser {

    fun parseRows(bytes: ByteArray, isXlsx: Boolean): List<ImportedBillRow> {
        val rawRows = if (isXlsx) {
            XlsxBillReader.readRows(bytes.inputStream())
        } else {
            val text = decodeSmartCharset(bytes)
            text.lines().map { splitCsvLine(it) }
        }
        return interpretTable(rawRows)
    }

    fun decodeSmartCharset(bytes: ByteArray): String {
        val utf8 = bytes.toString(Charsets.UTF_8)
        // Check if UTF-8 decoded without replacement char and contains expected Chinese headers
        if (!utf8.contains('\uFFFD') && (
                utf8.contains("交易时间") || utf8.contains("交易对方") || utf8.contains("金额")
                )
        ) {
            return utf8.removePrefix("\uFEFF")
        }
        val gbk = runCatching { bytes.toString(Charset.forName("GB18030")) }.getOrNull()
        if (gbk != null && (gbk.contains("交易时间") || gbk.contains("交易对方") || gbk.contains("金额"))) {
            return gbk
        }
        return utf8.removePrefix("\uFEFF")
    }

    fun splitCsvLine(line: String): List<String> {
        val result = mutableListOf<String>()
        val cur = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                c == '"' -> {
                    if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                        cur.append('"')
                        i++
                    } else {
                        inQuotes = !inQuotes
                    }
                }
                c == ',' && !inQuotes -> {
                    result += cur.toString().trim()
                    cur.clear()
                }
                else -> cur.append(c)
            }
            i++
        }
        result += cur.toString().trim()
        return result
    }

    private fun interpretTable(rows: List<List<String>>): List<ImportedBillRow> {
        val headerIdx = rows.indexOfFirst { row ->
            row.any { it.contains("交易时间") } &&
                row.any { it.contains("金额") } &&
                (row.any { it.contains("交易对方") } || row.any { it.contains("商品") })
        }
        if (headerIdx < 0) return emptyList()

        val headers = rows[headerIdx].map { it.trim() }
        val timeIdx = headers.indexOfFirst { it.contains("交易时间") }
        val counterpartyIdx = headers.indexOfFirst { it.contains("交易对方") }
        val itemIdx = headers.indexOfFirst { it.contains("商品") }
        val dirIdx = headers.indexOfFirst { it == "收/支" || it.contains("收/支") }
        val amountIdx = headers.indexOfFirst { it.startsWith("金额") || it == "金额(元)" }
        val payMethodIdx = headers.indexOfFirst { it.contains("支付方式") || it.contains("收/付款方式") }
        val statusIdx = headers.indexOfFirst { it.contains("当前状态") || it.contains("交易状态") }
        val orderNoIdx = headers.indexOfFirst { it.contains("交易单号") || it.contains("交易订单号") }
        val txTypeIdx = headers.indexOfFirst { it.contains("交易类型") || it.contains("交易分类") }

        val isWeChat = headers.any { it.contains("微信") } ||
            headers.any { it == "支付方式" } ||
            rows.take(headerIdx).flatten().any { it.contains("微信支付") }
        val sourceLabel = if (isWeChat) "微信账单" else "支付宝账单"

        val out = mutableListOf<ImportedBillRow>()
        for (r in (headerIdx + 1) until rows.size) {
            val cols = rows[r]
            if (cols.size <= maxOf(timeIdx, amountIdx)) continue
            val timeStr = cols.getOrNull(timeIdx).orEmpty().trim()
            if (timeStr.isBlank()) continue

            val status = cols.getOrNull(statusIdx).orEmpty()
            if (status.contains("交易关闭") || status.contains("已撤销")) continue

            val rawDir = cols.getOrNull(dirIdx).orEmpty().trim()
            val txCategoryCol = cols.getOrNull(txTypeIdx).orEmpty()
            val type = when {
                status.contains("退款") || txCategoryCol.contains("退款") -> TransactionType.REFUND
                rawDir == "支出" -> TransactionType.EXPENSE
                rawDir == "收入" -> TransactionType.INCOME
                rawDir == "不计收支" || rawDir == "/" || txCategoryCol.contains("提现") ||
                    txCategoryCol.contains("充值") || txCategoryCol.contains("余额宝") -> TransactionType.TRANSFER
                else -> TransactionType.EXPENSE
            }

            val amountStr = cols.getOrNull(amountIdx).orEmpty()
                .replace("¥", "")
                .replace("￥", "")
                .replace(",", "")
                .trim()
            val cents = parseCents(amountStr) ?: continue
            if (cents <= 0L) continue

            val merchant = cols.getOrNull(counterpartyIdx).orEmpty().trim().ifBlank { "未知商户" }
            val desc = cols.getOrNull(itemIdx).orEmpty().trim()
            val payMethod = cols.getOrNull(payMethodIdx).orEmpty().trim()
            val orderNo = cols.getOrNull(orderNoIdx).orEmpty().trim().takeIf { it.isNotBlank() && it != "/" }
            val epoch = parseTimestamp(timeStr) ?: continue

            out += ImportedBillRow(
                sourceLabel = sourceLabel,
                occurredAt = epoch,
                type = type,
                amountCents = cents,
                merchant = merchant,
                description = desc,
                paymentMethod = payMethod,
                externalOrderNo = orderNo
            )
        }
        return out
    }

    private fun parseCents(raw: String): Long? {
        return runCatching {
            val parts = raw.split(".")
            val yuan = parts[0].toLong()
            val fen = when {
                parts.size == 1 -> 0L
                parts[1].length == 1 -> parts[1].toLong() * 10L
                else -> parts[1].take(2).toLong()
            }
            kotlin.math.abs(yuan) * 100L + fen
        }.getOrNull()
    }

    private fun parseTimestamp(raw: String): Long? {
        val cleaned = raw.trim().replace('/', '-')
        val patterns = listOf("yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm")
        for (p in patterns) {
            val parsed = runCatching {
                SimpleDateFormat(p, Locale.CHINA).apply { isLenient = false }.parse(cleaned)?.time
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return null
    }
}
