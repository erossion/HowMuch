package com.howmuch.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import kotlinx.serialization.Serializable

// v1 debited only the source for a transfer with no recipient. Preserve that effect for manual repair.
internal const val LEGACY_TRANSFER_REVIEW = "旧版转账缺少转入账户。已保留原账面金额，请核对两端。"

@Serializable
data class SourceEvidence(
    val source: String,
    val platform: String,
    val order: String?,
    val time: Long,
    val amount: Long,
    val merchant: String?,
    val last4: String?,
    val channel: String?,
    val dateOnly: Boolean = false,
    val rowKey: String? = null,
    val reportedBalance: Long? = null,
    val institution: String? = null,
    val instrument: String? = null,
    val rawDirection: String? = null,
    val business: String? = null,
    val sourceStatus: String? = null,
    val merchantOrder: String? = null,
    val feeCents: Long? = null,
    val eventKey: String? = null
)

@Serializable
@Entity(tableName = "ledger_entries", primaryKeys = ["transactionId", "accountId"],
    indices = [Index("accountId", "occurredAt")])
data class LedgerEntry(
    val transactionId: String,
    val accountId: String,
    val deltaCents: Long,
    val occurredAt: Long,
    val currency: String = "CNY"
)
