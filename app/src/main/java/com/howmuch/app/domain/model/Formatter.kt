package com.howmuch.app.domain.model

import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object AmountFormatter {
    private val currencySymbols = mapOf(
        "CNY" to "¥",
        "RMB" to "¥",
        "USD" to "$",
        "EUR" to "€",
        "GBP" to "£",
        "JPY" to "¥",
        "HKD" to "HK$"
    )

    fun formatCentsPlain(cents: Long, currency: String = "CNY"): String {
        val absCents = kotlin.math.abs(cents)
        val yuan = absCents / 100.0
        val df = DecimalFormat("#,##0.00")
        val sym = currencySymbols[currency.uppercase(Locale.ROOT)] ?: "$currency "
        return "$sym${df.format(yuan)}"
    }

    fun formatSigned(
        baseCents: Long,
        type: TransactionType,
        originalCents: Long = baseCents,
        originalCurrency: String = "CNY"
    ): String {
        val sign = when (type) {
            TransactionType.EXPENSE -> "-"
            TransactionType.INCOME, TransactionType.REFUND -> "+"
            TransactionType.TRANSFER -> ""
        }
        val main = "$sign${formatCentsPlain(baseCents, "CNY")}"
        return if (!originalCurrency.equals("CNY", ignoreCase = true) && originalCents > 0L) {
            "$main (${formatCentsPlain(originalCents, originalCurrency)})"
        } else {
            main
        }
    }

    fun formatDateTimeShort(epochMs: Long): String {
        val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)
        fmt.timeZone = java.util.TimeZone.getTimeZone("Asia/Shanghai")
        return fmt.format(Date(epochMs))
    }

    fun formatDateHeader(epochMs: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd EEEE", Locale.CHINA)
        fmt.timeZone = java.util.TimeZone.getTimeZone("Asia/Shanghai")
        return fmt.format(Date(epochMs))
    }

    fun formatDateOnly(epochMs: Long): String {
        val fmt = SimpleDateFormat("MM-dd", Locale.CHINA)
        fmt.timeZone = java.util.TimeZone.getTimeZone("Asia/Shanghai")
        return fmt.format(Date(epochMs))
    }
}

object ReadableNoteFormatter {

    fun buildSingleEventNote(
        source: DataSource,
        rawMerchant: String?,
        channelHint: String?,
        reportedBalanceCents: Long?,
        originalCurrency: String,
        originalAmountCents: Long,
        exchangeRate: Double
    ): String {
        val parts = mutableListOf<String>()
        parts += "来源: ${source.displayName}"
        if (!rawMerchant.isNullOrBlank()) {
            parts += "商户/摘要: $rawMerchant"
        }
        if (!channelHint.isNullOrBlank() && channelHint != rawMerchant) {
            parts += "渠道: $channelHint"
        }
        if (!originalCurrency.equals("CNY", ignoreCase = true)) {
            parts += "外币消费: ${AmountFormatter.formatCentsPlain(originalAmountCents, originalCurrency)} (参考汇率 ${String.format(Locale.US, "%.4f", exchangeRate)})"
        }
        if (reportedBalanceCents != null) {
            parts += "交易后余额: ${AmountFormatter.formatCentsPlain(reportedBalanceCents)}"
        }
        return parts.joinToString(" | ")
    }

    fun buildMergedNote(
        sources: List<DataSource>,
        paymentMerchant: String?,
        bankRawMerchant: String?,
        accountDisplay: String?,
        reportedBalanceCents: Long?,
        originalCurrency: String = "CNY",
        originalAmountCents: Long = 0L
    ): String {
        val sourceText = sources.distinct().joinToString(" + ") { it.displayName }
        val parts = mutableListOf<String>()
        parts += "${sourceText}合并"
        if (!bankRawMerchant.isNullOrBlank() && bankRawMerchant != paymentMerchant) {
            parts += "原渠道商户: $bankRawMerchant"
        }
        if (!accountDisplay.isNullOrBlank()) {
            parts += "账户: $accountDisplay"
        }
        if (!originalCurrency.equals("CNY", ignoreCase = true) && originalAmountCents > 0L) {
            parts += "原币种: ${AmountFormatter.formatCentsPlain(originalAmountCents, originalCurrency)}"
        }
        if (reportedBalanceCents != null) {
            parts += "交易后余额: ${AmountFormatter.formatCentsPlain(reportedBalanceCents)}"
        }
        return parts.joinToString(" | ")
    }

    fun buildWithdrawalWithFeeNotes(
        grossOutflowCents: Long,
        netArrivalCents: Long,
        feeCents: Long,
        sourceAccountName: String,
        targetAccountName: String
    ): Pair<String, String> {
        val transferNote =
            "微信提现 ${AmountFormatter.formatCentsPlain(grossOutflowCents)}，" +
                "实际到账 $targetAccountName ${AmountFormatter.formatCentsPlain(netArrivalCents)}，" +
                "手续费 ${AmountFormatter.formatCentsPlain(feeCents)} 已自动拆入“手续费”支出"
        val feeNote =
            "关联提现: $sourceAccountName → $targetAccountName (${AmountFormatter.formatCentsPlain(netArrivalCents)})"
        return transferNote to feeNote
    }

    fun buildCreditCardRepayNote(
        sources: List<DataSource>,
        fromAccountName: String,
        creditCardName: String,
        amountCents: Long
    ): String {
        val sourceText = sources.distinct().joinToString(" + ") { it.displayName }
        return "${sourceText}合并 | $fromAccountName → $creditCardName (${AmountFormatter.formatCentsPlain(amountCents)}) | 已自动冲减信用卡待还"
    }

    fun buildRefundOffsetNote(
        originalTitle: String,
        originalOccurredAt: Long,
        originalAmountCents: Long,
        refundAmountCents: Long
    ): String {
        val dateStr = SimpleDateFormat("MM-dd", Locale.CHINA).format(Date(originalOccurredAt))
        val prefix = if (refundAmountCents < originalAmountCents) "部分退款冲销" else "全额退款冲销"
        return "已关联$prefix $dateStr $originalTitle (-${AmountFormatter.formatCentsPlain(originalAmountCents)})，净支出已自动扣减"
    }
}
