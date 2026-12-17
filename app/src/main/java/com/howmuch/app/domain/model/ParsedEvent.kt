package com.howmuch.app.domain.model

import kotlinx.serialization.Serializable

@Serializable
data class ParsedEvent(
    val source: DataSource,
    val packageName: String,
    val direction: TransactionType,
    val transferSubType: TransferSubType? = null,
    val originalAmountCents: Long,
    val originalCurrency: String = "CNY",
    val exchangeRate: Double = 1.0,
    val baseAmountCents: Long = originalAmountCents,
    val feeCents: Long = 0L,
    val merchant: String? = null,
    val cardLast4: String? = null,
    val institution: String? = null,
    val accountHint: String? = null,
    val targetAccountHint: String? = null,
    val channelLinkHint: String? = null,
    val reportedBalanceCents: Long? = null,
    val occurredAt: Long,
    val confidence: Int,
    val rawTitle: String,
    val rawContent: String,
    val fingerprint: String,
    val trustedBalanceTime: Boolean = false,
    val externalOrderNo: String? = null
)

data class RawEventInput(
    val source: DataSource,
    val packageName: String,
    val rawTitle: String,
    val rawContent: String,
    val occurredAt: Long = System.currentTimeMillis()
)
