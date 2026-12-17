package com.howmuch.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import kotlinx.serialization.Serializable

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
    val reportedBalance: Long? = null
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
