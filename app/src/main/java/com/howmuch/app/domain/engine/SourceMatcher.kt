package com.howmuch.app.domain.engine

import com.howmuch.app.data.local.entity.SourceEvidence
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.domain.model.*
import kotlin.math.abs

internal fun paymentChannel(text: String?): String? = when {
    text == null -> null
    "支付宝" in text || text == "ALIPAY" -> "支付宝"
    "财付通" in text || "微信" in text || text == "WECHAT" -> "微信"
    "银联" in text || "云闪付" in text || text == "UNIONPAY" -> "云闪付"
    else -> null
}

internal fun ParsedEvent.proof() = SourceEvidence(
    source.name, source.channelGroup, externalOrderNo?.trim()?.takeIf { it.isNotEmpty() },
    occurredAt, baseAmountCents, merchant, cardLast4, paymentChannel(source.channelGroup)
        ?: paymentChannel(channelLinkHint) ?: paymentChannel(merchant),
    reportedBalance = reportedBalanceCents, institution = institution,
    instrument = if (transferSubType == TransferSubType.WECHAT_WITHDRAW) targetAccountHint else accountHint,
    feeCents = feeCents.takeIf { it > 0 }
)

internal fun String?.merchantKey(): String? = this?.trim()
    ?.replace(Regex("^(支付宝|财付通|微信支付|微信|银联|云闪付)[-－—·:： ]*"), "")
    ?.takeUnless { it.isBlank() || it in setOf("/", "消费", "付款", "快捷支付", "支出", "收入", "未知商户") }

internal data class Match(val confirmed: TransactionEntity? = null, val possible: List<TransactionEntity> = emptyList())

internal fun matchSource(incoming: ParsedEvent, accountId: String?, rows: List<TransactionEntity>): Match {
    val p = incoming.proof()
    val candidates = rows.filter {
        it.type == incoming.direction && it.baseAmountCents > 0 &&
            it.originalCurrency == incoming.originalCurrency && !it.dateOnly &&
            (accountId == null || accountId == it.accountId || it.reviewReason != null)
    }
    val sameNumber = candidates.filter { t -> p.order != null && t.evidence.any { it.platform == p.platform && it.order == p.order } }
    if (sameNumber.isNotEmpty()) {
        val single = sameNumber.singleOrNull()?.takeIf { it.accountId == accountId &&
            it.baseAmountCents == p.amount && it.status == TransactionStatus.BOOKED &&
            (p.merchant.merchantKey() == null || it.merchant.merchantKey() == null ||
                p.merchant.merchantKey() == it.merchant.merchantKey()) }
        return Match(single, sameNumber)
    }
    val possible = candidates.filter { t ->
        val same = t.evidence.filter { it.platform == p.platform }
        if (p.order != null && same.any { it.order != null && it.order != p.order }) return@filter false
        if (t.channel != null && p.channel != null && t.channel != p.channel && accountId != null) return@filter false
        val sameMerchant = p.merchant.merchantKey()?.let { it == t.merchant.merchantKey() } == true
        val repeated = same.any { it.source == p.source }
        if (repeated && p.reportedBalance != null && same.any { it.reportedBalance != null && it.reportedBalance != p.reportedBalance }) return@filter false
        (t.baseAmountCents == p.amount && (!repeated || sameMerchant || abs(t.occurredAt - p.time) <= 10_000L)) ||
            (!repeated && p.channel != null && t.channel == p.channel && sameMerchant)
    }
    val best = possible.singleOrNull()?.takeIf { tx ->
        val alreadySeen = tx.evidence.any { it.source == p.source }
        val sameBalance = p.reportedBalance != null && tx.evidence.any { it.reportedBalance == p.reportedBalance }
        val sameMerchant = p.merchant.merchantKey()?.let { it == tx.merchant.merchantKey() } == true
        val cross = !alreadySeen && p.channel != null && p.channel == tx.channel && sameMerchant
        val refresh = alreadySeen && sameBalance && abs(tx.occurredAt - p.time) <= 10_000L
        tx.type != TransactionType.TRANSFER && tx.accountId == accountId &&
            tx.status == TransactionStatus.BOOKED && tx.baseAmountCents == p.amount && (cross || refresh)
    }
    return Match(best, possible)
}
