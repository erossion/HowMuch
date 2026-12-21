package com.howmuch.app.domain.model

import com.howmuch.app.data.local.entity.TransactionEntity
import java.math.BigDecimal
import java.math.RoundingMode

enum class ReviewReasonKind {
    NEEDS_ACCOUNT,
    REPAY_PARTIES,
    TRANSFER_ACCOUNTS_MISSING,
    AMOUNT_OR_DIRECTION,
    SETTLEMENT_AMOUNT,
    POSSIBLE_DUPLICATE_OR_MISMATCH,
    SUSPECT_DUPLICATE_OR_CONFLICT,
    SPLIT_SOURCE,
    MERGE_EVIDENCE,
    WITHDRAWAL_FEE,
    SAME_DAY_ORDER_UNKNOWN,
    INVALID_AMOUNT,
    LEGACY_TRANSFER,
    REFUND_EXCEEDS_DEDUCTIBLE,
    UNKNOWN
}

data class ParsedReviewReason(
    val kind: ReviewReasonKind,
    val raw: String,
    val excessCents: Long? = null
)

enum class ImportProblemKind {
    INVALID_AMOUNT,
    NEEDS_ACCOUNT,
    DUPLICATE_OR_CONFLICT,
    TRANSFER_ACCOUNTS_MISSING,
    WITHDRAWAL_FEE,
    SAME_DAY_ORDER_UNKNOWN
}

object ReviewReasonCodec {
    const val PREFIX = "hmr:v1:"
    private const val PENDING_AMOUNT_PREFIX = "待补金额 · "

    private const val TEXT_NEEDS_ACCOUNT = "资金账户不明确，请选择实际账户"
    private const val TEXT_REPAY_PARTIES = "待核对还款双方"
    private const val TEXT_TRANSFER_ACCOUNTS_MISSING = "请选择转出和转入账户"
    private const val TEXT_AMOUNT_OR_DIRECTION = "请核实金额和方向"
    private const val TEXT_SETTLEMENT_AMOUNT = "请核实实际结算额"
    private const val TEXT_POSSIBLE_DUPLICATE_OR_MISMATCH = "可能重复或金额不符，请核对来源"
    private const val TEXT_SUSPECT_DUPLICATE_OR_CONFLICT = "疑似重复或凭据冲突"
    private const val TEXT_SPLIT_SOURCE = "拆分来源，请核实是否独立记账"
    private const val TEXT_MERGE_EVIDENCE = "请核对合并凭据"
    private const val TEXT_WITHDRAWAL_FEE = "请核实提现手续费口径"
    private const val TEXT_SAME_DAY_ORDER_UNKNOWN = "当日先后未知"
    private const val TEXT_INVALID_AMOUNT = "金额无效"
    private const val TEXT_LEGACY_TRANSFER = "旧版转账缺少转入账户。已保留原账面金额，请核对两端。"

    private val legacyRefundExcessRegex = Regex(
        "^退款超出可抵扣额\\s*(?:¥|￥|RMB|CNY)?\\s*([0-9,]+(?:\\.\\d{1,2})?)\\s*元?，请核对原单$"
    )

    private val legacyExactMap = mapOf(
        TEXT_NEEDS_ACCOUNT to ReviewReasonKind.NEEDS_ACCOUNT,
        TEXT_REPAY_PARTIES to ReviewReasonKind.REPAY_PARTIES,
        TEXT_TRANSFER_ACCOUNTS_MISSING to ReviewReasonKind.TRANSFER_ACCOUNTS_MISSING,
        TEXT_AMOUNT_OR_DIRECTION to ReviewReasonKind.AMOUNT_OR_DIRECTION,
        TEXT_SETTLEMENT_AMOUNT to ReviewReasonKind.SETTLEMENT_AMOUNT,
        TEXT_POSSIBLE_DUPLICATE_OR_MISMATCH to ReviewReasonKind.POSSIBLE_DUPLICATE_OR_MISMATCH,
        TEXT_SUSPECT_DUPLICATE_OR_CONFLICT to ReviewReasonKind.SUSPECT_DUPLICATE_OR_CONFLICT,
        TEXT_SPLIT_SOURCE to ReviewReasonKind.SPLIT_SOURCE,
        TEXT_MERGE_EVIDENCE to ReviewReasonKind.MERGE_EVIDENCE,
        TEXT_WITHDRAWAL_FEE to ReviewReasonKind.WITHDRAWAL_FEE,
        TEXT_SAME_DAY_ORDER_UNKNOWN to ReviewReasonKind.SAME_DAY_ORDER_UNKNOWN,
        TEXT_INVALID_AMOUNT to ReviewReasonKind.INVALID_AMOUNT,
        TEXT_LEGACY_TRANSFER to ReviewReasonKind.LEGACY_TRANSFER
    )

    fun encode(kind: ReviewReasonKind, excessCents: Long? = null): String {
        require(kind != ReviewReasonKind.UNKNOWN) { "不能编码未知复核原因" }
        return if (kind == ReviewReasonKind.REFUND_EXCEEDS_DEDUCTIBLE && excessCents != null) {
            require(excessCents >= 0L) { "超出金额不能为负数" }
            "$PREFIX${kind.name}:$excessCents"
        } else {
            "$PREFIX${kind.name}"
        }
    }

    fun parse(raw: String?): ParsedReviewReason? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim()
        if (trimmed.startsWith(PREFIX)) {
            val parts = trimmed.removePrefix(PREFIX).split(":")
            val kindName = parts.firstOrNull().orEmpty()
            val kind = ReviewReasonKind.entries.firstOrNull {
                it.name == kindName && it != ReviewReasonKind.UNKNOWN
            } ?: return ParsedReviewReason(ReviewReasonKind.UNKNOWN, trimmed)
            return if (kind == ReviewReasonKind.REFUND_EXCEEDS_DEDUCTIBLE) {
                val excess = parts.getOrNull(1)?.toLongOrNull()?.takeIf { it >= 0L }
                if (parts.size > 2 || (parts.size == 2 && excess == null)) {
                    ParsedReviewReason(ReviewReasonKind.UNKNOWN, trimmed)
                } else {
                    ParsedReviewReason(kind, trimmed, excessCents = excess)
                }
            } else if (parts.size == 1) {
                ParsedReviewReason(kind, trimmed)
            } else {
                ParsedReviewReason(ReviewReasonKind.UNKNOWN, trimmed)
            }
        }
        legacyExactMap[trimmed]?.let { return ParsedReviewReason(it, trimmed) }
        legacyRefundExcessRegex.matchEntire(trimmed)?.let { match ->
            val cents = runCatching {
                BigDecimal(match.groupValues[1].replace(",", ""))
                    .multiply(BigDecimal(100))
                    .setScale(0, RoundingMode.HALF_UP)
                    .longValueExact()
            }.getOrNull()?.takeIf { it >= 0L }
            return ParsedReviewReason(ReviewReasonKind.REFUND_EXCEEDS_DEDUCTIBLE, trimmed, excessCents = cents)
        }
        return ParsedReviewReason(ReviewReasonKind.UNKNOWN, trimmed)
    }

    fun displayText(raw: String?): String? {
        val parsed = parse(raw) ?: return null
        return when (parsed.kind) {
            ReviewReasonKind.NEEDS_ACCOUNT -> TEXT_NEEDS_ACCOUNT
            ReviewReasonKind.REPAY_PARTIES -> TEXT_REPAY_PARTIES
            ReviewReasonKind.TRANSFER_ACCOUNTS_MISSING -> TEXT_TRANSFER_ACCOUNTS_MISSING
            ReviewReasonKind.AMOUNT_OR_DIRECTION -> TEXT_AMOUNT_OR_DIRECTION
            ReviewReasonKind.SETTLEMENT_AMOUNT -> TEXT_SETTLEMENT_AMOUNT
            ReviewReasonKind.POSSIBLE_DUPLICATE_OR_MISMATCH -> TEXT_POSSIBLE_DUPLICATE_OR_MISMATCH
            ReviewReasonKind.SUSPECT_DUPLICATE_OR_CONFLICT -> TEXT_SUSPECT_DUPLICATE_OR_CONFLICT
            ReviewReasonKind.SPLIT_SOURCE -> TEXT_SPLIT_SOURCE
            ReviewReasonKind.MERGE_EVIDENCE -> TEXT_MERGE_EVIDENCE
            ReviewReasonKind.WITHDRAWAL_FEE -> TEXT_WITHDRAWAL_FEE
            ReviewReasonKind.SAME_DAY_ORDER_UNKNOWN -> TEXT_SAME_DAY_ORDER_UNKNOWN
            ReviewReasonKind.INVALID_AMOUNT -> TEXT_INVALID_AMOUNT
            ReviewReasonKind.LEGACY_TRANSFER -> TEXT_LEGACY_TRANSFER
            ReviewReasonKind.REFUND_EXCEEDS_DEDUCTIBLE -> parsed.excessCents?.let {
                "退款超出可抵扣额 ${AmountFormatter.formatCentsPlain(it)}，请核对原单"
            } ?: parsed.raw
            ReviewReasonKind.UNKNOWN -> parsed.raw
        }
    }

    fun stripPendingAmountPrefix(title: String, fallback: String): String =
        if (title.startsWith(PENDING_AMOUNT_PREFIX)) {
            title.removePrefix(PENDING_AMOUNT_PREFIX).trim().ifBlank { fallback }
        } else {
            title
        }
}

val TransactionEntity.reviewParsed: ParsedReviewReason?
    get() = ReviewReasonCodec.parse(reviewReason)

val TransactionEntity.hasReviewReason: Boolean
    get() = reviewParsed != null

val TransactionEntity.isDuplicateConflictReview: Boolean
    get() = reviewParsed?.kind == ReviewReasonKind.SUSPECT_DUPLICATE_OR_CONFLICT

val TransactionEntity.isMergeableDuplicateReview: Boolean
    get() = reviewParsed?.kind == ReviewReasonKind.SUSPECT_DUPLICATE_OR_CONFLICT ||
        reviewParsed?.kind == ReviewReasonKind.POSSIBLE_DUPLICATE_OR_MISMATCH

val TransactionEntity.isWithdrawalFeeReview: Boolean
    get() = reviewParsed?.kind == ReviewReasonKind.WITHDRAWAL_FEE

val TransactionEntity.isLegacyTransferReview: Boolean
    get() = reviewParsed?.kind == ReviewReasonKind.LEGACY_TRANSFER

val TransactionEntity.isRepayPartiesReview: Boolean
    get() = reviewParsed?.kind == ReviewReasonKind.REPAY_PARTIES

val TransactionEntity.reviewDisplayText: String?
    get() = ReviewReasonCodec.displayText(reviewReason)
