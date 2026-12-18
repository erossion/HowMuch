@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package com.howmuch.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.howmuch.app.domain.model.AccountType
import com.howmuch.app.domain.model.DataSource
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.domain.model.TransferSubType
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Serializable
import java.util.UUID

// Portable backups may omit static defaults. Never recompute IDs or timestamps on import.
@Serializable
@Entity(tableName = "accounts")
data class AccountEntity(
    @PrimaryKey @EncodeDefault val id: String = UUID.randomUUID().toString(),
    val name: String,
    val type: AccountType,
    val institution: String = "",
    val cardLast4: String? = null,
    val balanceCents: Long = 0L,
    val creditLimitCents: Long = 0L,
    val creditUsedCents: Long = 0L,
    val billingDay: Int? = null,
    val repaymentDay: Int? = null,
    val currency: String = "CNY",
    val isArchived: Boolean = false,
    @EncodeDefault val syncId: String = UUID.randomUUID().toString(),
    @EncodeDefault val createdAt: Long = System.currentTimeMillis(),
    @EncodeDefault val updatedAt: Long = System.currentTimeMillis(),
    val deletedAt: Long? = null,
    val syncVersion: Long = 1L
)

@Serializable
@Entity(tableName = "categories")
data class CategoryEntity(
    @PrimaryKey @EncodeDefault val id: String = UUID.randomUUID().toString(),
    val name: String,
    val type: TransactionType,
    val iconKey: String = "category",
    val colorHex: String = "#4CAF50",
    val sortOrder: Int = 0,
    val isSystem: Boolean = false,
    val isUncategorized: Boolean = false,
    @EncodeDefault val syncId: String = UUID.randomUUID().toString(),
    @EncodeDefault val createdAt: Long = System.currentTimeMillis(),
    @EncodeDefault val updatedAt: Long = System.currentTimeMillis(),
    val deletedAt: Long? = null,
    val syncVersion: Long = 1L
)

@Serializable
@Entity(tableName = "tags")
data class TagEntity(
    @PrimaryKey @EncodeDefault val id: String = UUID.randomUUID().toString(),
    val name: String,
    val colorHex: String = "#2196F3",
    @EncodeDefault val syncId: String = UUID.randomUUID().toString(),
    @EncodeDefault val createdAt: Long = System.currentTimeMillis(),
    @EncodeDefault val updatedAt: Long = System.currentTimeMillis(),
    val deletedAt: Long? = null,
    val syncVersion: Long = 1L
)

@Serializable
@Entity(
    tableName = "transaction_tags",
    primaryKeys = ["transactionId", "tagId"],
    indices = [Index("tagId")]
)
data class TransactionTagCrossRef(
    val transactionId: String,
    val tagId: String
)

@Serializable
@Entity(
    tableName = "transactions",
    indices = [
        Index("occurredAt"),
        Index("accountId"),
        Index("categoryId"),
        Index("status"), Index(value=["baseAmountCents","occurredAt"],name="hm_amount_time"), Index("sourceAt"), Index("fundsAt"),
        Index("relatedTransactionId"),
        Index("externalOrderNo"),
        Index("accountId","baseAmountCents","occurredAt")
    ]
)
data class TransactionEntity(
    @PrimaryKey @EncodeDefault val id: String = UUID.randomUUID().toString(),
    val ledgerId: String = "default",
    val sourceAt: Long? = null,
    val fundsAt: Long? = null,
    val sourceDateOnly: Boolean? = null,
    val channel: String? = null,
    val reviewReason: String? = null,
    val candidateId: String? = null,
    @androidx.room.ColumnInfo(defaultValue = "0") val userConfirmed: Boolean = false,
    val separateDecisions: String? = null,
    val coverage: String? = null,
    @androidx.room.ColumnInfo(defaultValue = "0") val dateOnly: Boolean = false,
    @androidx.room.ColumnInfo(defaultValue = "'[]'") val evidence: List<SourceEvidence> = emptyList(),
    val type: TransactionType,
    val transferSubType: TransferSubType? = null,
    val status: TransactionStatus = TransactionStatus.BOOKED,
    val title: String,
    val originalAmountCents: Long,
    val originalCurrency: String = "CNY",
    val exchangeRate: Double = 1.0,
    val baseAmountCents: Long,
    val accountId: String,
    val targetAccountId: String? = null,
    val categoryId: String? = null,
    val relatedTransactionId: String? = null,
    val merchant: String? = null,
    val userNote: String = "",
    val autoNote: String = "",
    val confidence: Int = 100,
    val occurredAt: Long,
    val externalOrderNo: String? = null,
    val reconciled: Boolean = false,
    val sourceCount: Int = 1,
    val mergedSources: String = "",
    @EncodeDefault val syncId: String = UUID.randomUUID().toString(),
    @EncodeDefault val createdAt: Long = System.currentTimeMillis(),
    @EncodeDefault val updatedAt: Long = System.currentTimeMillis(),
    val deletedAt: Long? = null,
    val syncVersion: Long = 1L
) {
    fun postings(): List<LedgerEntry> {
        if (deletedAt != null || status != TransactionStatus.BOOKED) return emptyList()
        val outgoing = type == TransactionType.EXPENSE || type == TransactionType.TRANSFER
        val amount = if (outgoing) -baseAmountCents else baseAmountCents
        return buildList {
            add(LedgerEntry(id, accountId, amount, fundsAt ?: occurredAt))
            if (type == TransactionType.TRANSFER && targetAccountId != null && targetAccountId != accountId) {
                add(LedgerEntry(id, targetAccountId, baseAmountCents, fundsAt ?: occurredAt))
            }
        }
    }
}

@Serializable
@Entity(
    tableName = "raw_events",
    indices = [Index("transactionId"), Index("fingerprint"), Index("occurredAt")]
)
data class RawEventEntity(
    @PrimaryKey @EncodeDefault val id: String = UUID.randomUUID().toString(),
    val transactionId: String? = null,
    val source: DataSource,
    val packageName: String,
    val rawTitle: String,
    val rawContent: String,
    val parsedDirection: TransactionType? = null,
    val parsedAmountCents: Long? = null,
    val parsedMerchant: String? = null,
    val parsedCardLast4: String? = null,
    val parsedBalanceCents: Long? = null,
    val confidence: Int = 0,
    val fingerprint: String,
    val occurredAt: Long,
    val isMerged: Boolean = false,
    val ignoreReason: String? = null,
    @EncodeDefault val syncId: String = UUID.randomUUID().toString(),
    @EncodeDefault val createdAt: Long = System.currentTimeMillis(),
    @EncodeDefault val updatedAt: Long = System.currentTimeMillis(),
    val deletedAt: Long? = null,
    val syncVersion: Long = 1L
)

@Serializable
@Entity(tableName = "budgets")
data class BudgetEntity(
    @PrimaryKey @EncodeDefault val id: String = UUID.randomUUID().toString(),
    val name: String,
    val categoryId: String? = null,
    val limitCents: Long,
    val alertPercent1: Int = 80,
    val alertPercent2: Int = 100,
    val enabled: Boolean = true,
    @EncodeDefault val syncId: String = UUID.randomUUID().toString(),
    @EncodeDefault val createdAt: Long = System.currentTimeMillis(),
    @EncodeDefault val updatedAt: Long = System.currentTimeMillis(),
    val deletedAt: Long? = null,
    val syncVersion: Long = 1L
)

@Serializable
@Entity(tableName = "parse_rules")
data class ParseRuleEntity(
    @PrimaryKey @EncodeDefault val id: String = UUID.randomUUID().toString(),
    val name: String,
    val packageName: String,
    val source: DataSource,
    val direction: TransactionType,
    val transferSubType: TransferSubType? = null,
    val institution: String = "",
    val titleRegex: String = "",
    val contentRegex: String,
    val amountGroup: Int = 1,
    val merchantGroup: Int = 0,
    val cardLast4Group: Int = 0,
    val balanceGroup: Int = 0,
    val priority: Int = 100,
    val isBuiltIn: Boolean = false,
    val enabled: Boolean = true,
    @EncodeDefault val syncId: String = UUID.randomUUID().toString(),
    @EncodeDefault val createdAt: Long = System.currentTimeMillis(),
    @EncodeDefault val updatedAt: Long = System.currentTimeMillis(),
    val deletedAt: Long? = null,
    val syncVersion: Long = 1L
)

@Serializable
@Entity(
    tableName = "merchant_category_rules",
    indices = [Index(value = ["merchantKeyword", "transactionType"], unique = true)]
)
data class MerchantCategoryRuleEntity(
    @PrimaryKey @EncodeDefault val id: String = UUID.randomUUID().toString(),
    val merchantKeyword: String,
    val transactionType: TransactionType,
    val categoryId: String,
    val hitCount: Int = 1,
    @EncodeDefault val syncId: String = UUID.randomUUID().toString(),
    @EncodeDefault val createdAt: Long = System.currentTimeMillis(),
    @EncodeDefault val updatedAt: Long = System.currentTimeMillis(),
    val deletedAt: Long? = null,
    val syncVersion: Long = 1L
)

@Serializable
@Entity(
    tableName = "balance_calibration_logs",
    indices = [Index("accountId"), Index("occurredAt")]
)
data class BalanceCalibrationLogEntity(
    @PrimaryKey @EncodeDefault val id: String = UUID.randomUUID().toString(),
    val accountId: String,
    val transactionId: String? = null,
    val expectedBalanceCents: Long,
    val reportedBalanceCents: Long,
    val deltaCents: Long,
    val unexplainedCents: Long? = null,
    val source: DataSource,
    val note: String,
    val occurredAt: Long,
    val resolved: Boolean = false,
    @EncodeDefault val syncId: String = UUID.randomUUID().toString(),
    @EncodeDefault val createdAt: Long = System.currentTimeMillis(),
    @EncodeDefault val updatedAt: Long = System.currentTimeMillis(),
    val deletedAt: Long? = null,
    val syncVersion: Long = 1L
)
