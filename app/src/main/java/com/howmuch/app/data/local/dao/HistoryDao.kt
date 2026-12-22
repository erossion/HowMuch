package com.howmuch.app.data.local.dao

import androidx.room.*
import com.howmuch.app.data.local.entity.*
import kotlinx.coroutines.flow.Flow

@Dao
interface HistoryDao {
    @Query("SELECT token FROM undo_parts LIMIT 1") fun observeToken(): Flow<String?>
    @Query("SELECT * FROM undo_parts WHERE token = :token") suspend fun parts(token: String): List<UndoPart>
    @Query("DELETE FROM undo_parts") suspend fun clearUndo()
    @Insert suspend fun save(parts: List<UndoPart>)
    @Query("SELECT * FROM repair_parts") suspend fun repairParts(): List<RepairPart>
    @Query("SELECT token FROM repair_parts LIMIT 1") suspend fun repairToken(): String?
    @Query("SELECT token FROM undo_parts LIMIT 1") suspend fun latestToken(): String?
    @Query("DELETE FROM repair_parts") suspend fun clearRepair()
    @Insert suspend fun saveRepair(parts: List<RepairPart>)

    @Query("DELETE FROM transactions WHERE id = :id") suspend fun removeTransaction(id: String)
    @Query("DELETE FROM accounts WHERE id = :id") suspend fun removeAccount(id: String)
    @Query("DELETE FROM merchant_category_rules WHERE id = :id") suspend fun removeRule(id: String)
    @Query("DELETE FROM balance_calibration_logs WHERE id = :id") suspend fun removeLog(id: String)
    @Query("SELECT * FROM raw_events WHERE id = :id") suspend fun raw(id: String): RawEventEntity?
    @Query("UPDATE raw_events SET transactionId = :owner WHERE id = :id") suspend fun assign(id: String, owner: String?)

    @Query("UPDATE raw_events SET transactionId=:owner,isMerged=:merged,updatedAt=:stamp WHERE id=:id")
    suspend fun restoreEvent(id:String,owner:String?,merged:Boolean,stamp:Long)

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun enqueue(row: QueuedNotice)
    @Query("SELECT * FROM notification_queue WHERE transactionId = :id") suspend fun pending(id: String): QueuedNotice?
    @Query("SELECT * FROM notification_queue") suspend fun pending(): List<QueuedNotice>
    @Query("DELETE FROM notification_queue WHERE transactionId = :id AND version = :version")
    suspend fun delivered(id: String,version: Long)
    @Query("DELETE FROM notification_queue WHERE transactionId = :id") suspend fun cancel(id: String)
    @Query("DELETE FROM notification_queue") suspend fun clearQueue()
}
