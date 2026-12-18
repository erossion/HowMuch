package com.howmuch.app.domain.engine

import com.howmuch.app.domain.model.TransactionType
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

object PdfStatementParser {

    fun parsePdfText(fullText: String): BillParseReport {
        val lines = fullText
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .lines()
            .map { it.trim().replace(Regex("[ \\t\\u00A0]+"), " ") }
            .filter { it.isNotBlank() }

        val sampleLines = lines.take(6)
        val joinedHead = lines.take(40).joinToString(" ")
        val yearMonthMatch = Regex("(\\d{4})\\s*年\\s*(\\d{1,2})\\s*月").find(joinedHead)
        val stmtYear = yearMonthMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai")).get(Calendar.YEAR)
        val stmtMonth = yearMonthMatch?.groupValues?.getOrNull(2)?.toIntOrNull()
            ?: (Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai")).get(Calendar.MONTH) + 1)

        val preambleLast4 = Regex("(?:卡号|账号|尾号)[^\\d\\n]{0,12}(?:\\d{4}[*Xx\\s]{2,12}|[*Xx]+)?(\\d{4})")
            .find(joinedHead)?.groupValues?.getOrNull(1)

        val isCmbCredit = joinedHead.contains("招商银行") &&
            (joinedHead.contains("信用卡") || joinedHead.contains("卡号末四位") || joinedHead.contains("人民币金额"))
        val isCmbDebit = joinedHead.contains("招商银行") && !isCmbCredit
        val isIcbcCredit = (joinedHead.contains("工商银行") || joinedHead.contains("中国工商银行")) &&
            (joinedHead.contains("信用卡") || joinedHead.contains("牡丹卡"))
        val isIcbcDebit = (joinedHead.contains("工商银行") || joinedHead.contains("中国工商银行")) && !isIcbcCredit

        return when {
            isCmbCredit -> parseCmbCreditPdf(lines, stmtYear, stmtMonth, preambleLast4, sampleLines)
            isCmbDebit -> parseCmbDebitPdf(lines, preambleLast4, sampleLines)
            isIcbcCredit || isIcbcDebit -> parseIcbcPdf(lines, isIcbcCredit, preambleLast4, sampleLines)
            else -> parseGenericBankPdf(lines, preambleLast4, sampleLines)
        }
    }

    private fun parseCmbDebitPdf(
        lines: List<String>,
        preambleLast4: String?,
        sampleLines: List<String>
    ): BillParseReport {
        val dateStartRegex = Regex("^(\\d{4}[-/]\\d{2}[-/]\\d{2})\\s+(?:CNY|人民币|USD|HKD|EUR)?\\s*([+-]?[0-9,]+\\.\\d{2})\\s+([+-]?[0-9,]+\\.\\d{2})(?:\\s+(.*))?$")
        val dateOnlyStartRegex = Regex("^(\\d{4}[-/]\\d{2}[-/]\\d{2})\\b")
        val twoAmountsRegex = Regex("([+-]?[0-9,]+\\.\\d{2})\\s+([+-]?[0-9,]+\\.\\d{2})")
        val out = mutableListOf<ImportedBillRow>()
        val skipped = linkedMapOf<String, Int>()

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val m = dateStartRegex.find(line)
            if (m != null) {
                val dateStr = m.groupValues[1]
                val amtStr = m.groupValues[2]
                var rest = m.groupValues[4].trim()
                if (i + 1 < lines.size && !dateOnlyStartRegex.containsMatchIn(lines[i + 1]) && !isPageHeaderOrFooter(lines[i + 1])) {
                    rest = "$rest ${lines[i + 1]}".trim()
                    i++
                }
                buildBankRow(
                    sourceLabel = "招商银行储蓄卡流水 (PDF)",
                    dateStr = dateStr,
                    signedAmtStr = amtStr,
                    restText = rest,
                    cardLast4 = preambleLast4,
                    isCreditCard = false
                )?.let { out += it.copy(statementBalance = CsvBillParser.parseSignedCents(m.groupValues[3])) } ?: run {
                    skipped["金额或日期无效"] = (skipped["金额或日期无效"] ?: 0) + 1
                }
            } else if (dateOnlyStartRegex.containsMatchIn(line)) {
                var merged = line
                if (i + 1 < lines.size && !dateOnlyStartRegex.containsMatchIn(lines[i + 1]) && !isPageHeaderOrFooter(lines[i + 1])) {
                    merged = "$merged ${lines[i + 1]}"
                    i++
                }
                val dateStr = dateOnlyStartRegex.find(merged)!!.groupValues[1]
                val amounts = twoAmountsRegex.find(merged.removePrefix(dateStr))
                if (amounts != null) {
                    val rest = merged.removePrefix(dateStr).replace(amounts.value, "").trim()
                    buildBankRow(
                        sourceLabel = "招商银行储蓄卡流水 (PDF)",
                        dateStr = dateStr,
                        signedAmtStr = amounts.groupValues[1],
                        restText = rest,
                        cardLast4 = preambleLast4,
                        isCreditCard = false
                    )?.let { out += it.copy(statementBalance = CsvBillParser.parseSignedCents(amounts.groupValues[2])) }
                }
            }
            i++
        }

        return BillParseReport(
            rows = out,
            detectedFormat = "招商银行储蓄卡流水 (PDF)",
            detectedEncodingOrSheet = "PDFTextStripper",
            headerRowIndex = lines.indexOfFirst { it.contains("记账日期") }.takeIf { it >= 0 } ?: 0,
            totalRawRows = lines.size,
            skippedReasons = skipped,
            sampleLines = sampleLines
        )
    }

    private fun parseCmbCreditPdf(
        lines: List<String>,
        stmtYear: Int,
        stmtMonth: Int,
        preambleLast4: String?,
        sampleLines: List<String>
    ): BillParseReport {
        val creditRowRegex = Regex("^(?:(\\d{2}/\\d{2})\\s+)?(\\d{2}/\\d{2})\\s+(.+?)\\s+([+-]?[0-9,]+\\.\\d{2})(?:\\s+(\\d{4}))?(?:\\s+.*)?$")
        val out = mutableListOf<ImportedBillRow>()
        val skipped = linkedMapOf<String, Int>()

        for (line in lines) {
            if (isPageHeaderOrFooter(line)) continue
            val m = creditRowRegex.find(line) ?: continue
            val soldOrPosted = m.groupValues[1].ifBlank { m.groupValues[2] }
            val desc = m.groupValues[3].trim()
            val signedAmt = m.groupValues[4]
            val card4 = m.groupValues[5].ifBlank { preambleLast4.orEmpty() }.ifBlank { null }

            val centsSigned = CsvBillParser.parseSignedCents(signedAmt) ?: continue
            if (centsSigned == 0L) continue
            val epoch = CsvBillParser.parseTimestamp(soldOrPosted, stmtYear, stmtMonth) ?: continue

            val type = when {
                centsSigned < 0L && (desc.contains("还款") || desc.contains("银联转账")) -> TransactionType.TRANSFER
                centsSigned < 0L -> TransactionType.REFUND
                else -> TransactionType.EXPENSE
            }
            out += ImportedBillRow(
                sourceLabel = "招商银行信用卡账单 (PDF)",
                occurredAt = epoch,
                type = type,
                amountCents = abs(centsSigned),
                merchant = desc.ifBlank { "招商信用卡消费" },
                description = "卡号末四位: ${card4 ?: "-"}",
                paymentMethod = if (card4 != null) "招商银行信用卡($card4)" else "招商银行信用卡",
                externalOrderNo = null,
                cardLast4 = card4,
                hasTimeOfDay = false
            )
        }

        return BillParseReport(
            rows = out,
            detectedFormat = "招商银行信用卡账单 (PDF)",
            detectedEncodingOrSheet = "PDFTextStripper",
            headerRowIndex = lines.indexOfFirst { it.contains("交易摘要") || it.contains("人民币金额") }.takeIf { it >= 0 } ?: 0,
            totalRawRows = lines.size,
            skippedReasons = skipped,
            sampleLines = sampleLines
        )
    }

    private fun parseIcbcPdf(
        lines: List<String>,
        isCredit: Boolean,
        preambleLast4: String?,
        sampleLines: List<String>
    ): BillParseReport {
        val dateStartRegex = Regex("^(\\d{4}[-/]\\d{2}[-/]\\d{2}(?:\\s+\\d{2}:\\d{2}:\\d{2})?|\\d{4}[-/]\\d{2}[-/]\\d{2}\\d{2}:\\d{2}:\\d{2})")
        val signedAmtRegex = Regex("([+-][0-9,]+\\.\\d{2})")
        val decimalRegex = Regex("([+-]?[0-9,]+\\.\\d{2})")
        val out = mutableListOf<ImportedBillRow>()
        val skipped = linkedMapOf<String, Int>()
        val sourceLabel = if (isCredit) "工商银行信用卡账单 (PDF)" else "工商银行借记卡流水 (PDF)"

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val dm = dateStartRegex.find(line)
            if (dm != null) {
                val dateStr = dm.groupValues[1]
                var recordText = line.substring(dm.range.last + 1).trim()
                while (i + 1 < lines.size &&
                    !dateStartRegex.containsMatchIn(lines[i + 1]) &&
                    !isPageHeaderOrFooter(lines[i + 1]) &&
                    recordText.length < 220
                ) {
                    recordText = "$recordText ${lines[i + 1]}".trim()
                    i++
                    if (signedAmtRegex.containsMatchIn(recordText)) break
                }

                val signedMatch = signedAmtRegex.find(recordText)
                val amtStr = if (signedMatch != null) {
                    signedMatch.groupValues[1]
                } else {
                    val allDecs = decimalRegex.findAll(recordText).map { it.groupValues[1] }.toList()
                    allDecs.firstOrNull()
                }
                if (amtStr != null) {
                    val cleanedDesc = recordText.replace(decimalRegex, " ").replace(Regex("\\s+"), " ").trim()
                    buildBankRow(
                        sourceLabel = sourceLabel,
                        dateStr = dateStr,
                        signedAmtStr = amtStr,
                        restText = cleanedDesc,
                        cardLast4 = preambleLast4,
                        isCreditCard = isCredit
                    )?.let { out += it } ?: run {
                        skipped["记录解析跳过"] = (skipped["记录解析跳过"] ?: 0) + 1
                    }
                } else {
                    skipped["未提取到金额"] = (skipped["未提取到金额"] ?: 0) + 1
                }
            }
            i++
        }

        return BillParseReport(
            rows = out,
            detectedFormat = sourceLabel,
            detectedEncodingOrSheet = "PDFTextStripper",
            headerRowIndex = lines.indexOfFirst { it.contains("交易日期") || it.contains("摘要") }.takeIf { it >= 0 } ?: 0,
            totalRawRows = lines.size,
            skippedReasons = skipped,
            sampleLines = sampleLines
        )
    }

    private fun parseGenericBankPdf(
        lines: List<String>,
        preambleLast4: String?,
        sampleLines: List<String>
    ): BillParseReport {
        val dateRegex = Regex("^(\\d{4}[-/.]\\d{1,2}[-/.]\\d{1,2}(?:\\s+\\d{2}:\\d{2}(?::\\d{2})?)?)\\s+(.+)$")
        val amtRegex = Regex("([+-]?[0-9,]+\\.\\d{2})")
        val out = mutableListOf<ImportedBillRow>()
        val skipped = linkedMapOf<String, Int>()

        for (line in lines) {
            if (isPageHeaderOrFooter(line)) continue
            val m = dateRegex.find(line) ?: continue
            val dateStr = m.groupValues[1]
            val rest = m.groupValues[2]
            val amts = amtRegex.findAll(rest).map { it.groupValues[1] }.toList()
            if (amts.isEmpty()) continue
            val amtStr = amts.firstOrNull { it.startsWith("+") || it.startsWith("-") } ?: amts.first()
            val desc = rest.replace(amtRegex, " ").replace(Regex("\\s+"), " ").trim()
            buildBankRow(
                sourceLabel = "银行流水 (PDF)",
                dateStr = dateStr,
                signedAmtStr = amtStr,
                restText = desc,
                cardLast4 = preambleLast4,
                isCreditCard = false
            )?.let { out += it } ?: run {
                skipped["无效行"] = (skipped["无效行"] ?: 0) + 1
            }
        }

        return BillParseReport(
            rows = out,
            detectedFormat = "银行流水 (PDF)",
            detectedEncodingOrSheet = "PDFTextStripper",
            headerRowIndex = 0,
            totalRawRows = lines.size,
            skippedReasons = skipped,
            sampleLines = sampleLines
        )
    }

    private fun buildBankRow(
        sourceLabel: String,
        dateStr: String,
        signedAmtStr: String,
        restText: String,
        cardLast4: String?,
        isCreditCard: Boolean
    ): ImportedBillRow? {
        val epoch = CsvBillParser.parseTimestamp(dateStr) ?: return null
        val signedCents = CsvBillParser.parseSignedCents(signedAmtStr) ?: return null
        if (signedCents == 0L) return null

        val type = if (isCreditCard) {
            when {
                signedCents < 0L && (restText.contains("还款") || restText.contains("自动还款")) -> TransactionType.TRANSFER
                signedCents < 0L -> TransactionType.REFUND
                else -> TransactionType.EXPENSE
            }
        } else {
            when {
                signedCents < 0L -> TransactionType.EXPENSE
                restText.contains("退款") || restText.contains("退货") -> TransactionType.REFUND
                else -> TransactionType.INCOME
            }
        }

        val tokens = restText
            .replace("人民币", "")
            .replace("CNY", "")
            .replace("RMB", "")
            .replace("钞", "")
            .replace("汇", "")
            .trim()
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() && it != "/" && it != "-" && it != "（空）" && !it.matches(Regex("\\d{4}\\*+\\d{4}")) }

        val summary = tokens.firstOrNull().orEmpty()
        val merchant = tokens.drop(1).firstOrNull()?.takeIf { it.length >= 2 } ?: summary.ifBlank { sourceLabel }
        val bankHint = when {
            sourceLabel.contains("工商") -> if (isCreditCard) "工商银行信用卡" else "工商银行储蓄卡"
            sourceLabel.contains("招商") -> if (isCreditCard) "招商银行信用卡" else "招商银行储蓄卡"
            else -> "银行卡"
        }
        val payMethod = if (cardLast4 != null) "$bankHint($cardLast4)" else bankHint

        return ImportedBillRow(
            sourceLabel = sourceLabel,
            occurredAt = epoch,
            type = type,
            amountCents = abs(signedCents),
            merchant = merchant.take(40),
            description = tokens.joinToString(" ").take(80),
            paymentMethod = payMethod,
            externalOrderNo = null,
            cardLast4 = cardLast4,
            hasTimeOfDay = dateStr.contains(":")
        )
    }

    private fun isPageHeaderOrFooter(line: String): Boolean {
        val markers = listOf(
            "第", "共", "页", "校验码", "打印日期", "打印时间",
            "记账日期", "交易日期", "交易时间", "交易摘要", "人民币金额",
            "联机余额", "Customer Type", "Transaction", "Page ", "合计", "期初余额", "期末余额"
        )
        if (line.matches(Regex("^第\\s*\\d+\\s*页.*"))) return true
        return markers.count { line.contains(it) } >= 2
    }
}
