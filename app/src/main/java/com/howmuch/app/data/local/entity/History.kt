package com.howmuch.app.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

@Entity(tableName = "undo_parts")
data class UndoPart(@PrimaryKey val rowKey: String, val token: String, val payload: String)

@Entity(tableName = "notification_queue")
data class QueuedNotice(@PrimaryKey val transactionId: String, val version: Long, val fresh: Boolean)

@Serializable
data class PreviousValues(
    val id: String,
    val transaction: TransactionEntity? = null,
    val tags: List<String> = emptyList(),
    val account: AccountEntity? = null,
    val calibration: BalanceCalibrationLogEntity? = null,
    val rule: MerchantCategoryRuleEntity? = null,
    val rawOwner: String? = null,
    val rawExisted: Boolean = false,
    val rawMerged: Boolean? = null,
    val rawUpdated: Long? = null,
    val plan: com.howmuch.app.data.local.Schedule? = null,
    val series: com.howmuch.app.data.local.ScheduleSeries? = null,
    val planAware: Boolean = false
)

@Entity(tableName = "repair_parts")
data class RepairPart(@PrimaryKey val rowKey: String, val token: String, val payload: String, val afterHash: String)
