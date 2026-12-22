package com.howmuch.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.howmuch.app.data.local.entity.AccountEntity
import com.howmuch.app.data.local.entity.LedgerEntry
import com.howmuch.app.data.local.entity.BalanceCalibrationLogEntity
import com.howmuch.app.data.local.entity.BudgetEntity
import com.howmuch.app.data.local.entity.CategoryEntity
import com.howmuch.app.data.local.entity.MerchantCategoryRuleEntity
import com.howmuch.app.data.local.entity.ParseRuleEntity
import com.howmuch.app.data.local.entity.RawEventEntity
import com.howmuch.app.data.local.entity.TagEntity
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.data.local.entity.TransactionTagCrossRef
import com.howmuch.app.domain.model.TransactionType
import kotlinx.coroutines.flow.Flow

@Dao
interface AccountDao {
    @Query("SELECT * FROM accounts WHERE deletedAt IS NULL AND isArchived = 0 ORDER BY createdAt ASC")
    fun observeActive(): Flow<List<AccountEntity>>

    @Query("SELECT * FROM accounts WHERE deletedAt IS NULL ORDER BY createdAt ASC")
    suspend fun getAllActive(): List<AccountEntity>

    @Query("SELECT * FROM accounts")
    suspend fun getAllRaw(): List<AccountEntity>

    @Query("SELECT * FROM accounts WHERE id = :id AND deletedAt IS NULL LIMIT 1")
    suspend fun getById(id: String): AccountEntity?

    @Query("SELECT * FROM accounts WHERE cardLast4 = :last4 AND deletedAt IS NULL LIMIT 1")
    suspend fun findByLast4(last4: String): AccountEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(account: AccountEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(accounts: List<AccountEntity>)

    @Update
    suspend fun update(account: AccountEntity)
}

@Dao
interface CategoryDao {
    @Query("SELECT * FROM categories WHERE deletedAt IS NULL ORDER BY sortOrder ASC, createdAt ASC")
    fun observeAll(): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories WHERE deletedAt IS NULL ORDER BY sortOrder ASC, createdAt ASC")
    suspend fun getAllActive(): List<CategoryEntity>

    @Query("SELECT * FROM categories")
    suspend fun getAllRaw(): List<CategoryEntity>

    @Query("SELECT * FROM categories WHERE type = :type AND deletedAt IS NULL ORDER BY sortOrder ASC")
    suspend fun getByType(type: TransactionType): List<CategoryEntity>

    @Query("SELECT * FROM categories WHERE id = :id AND deletedAt IS NULL LIMIT 1")
    suspend fun getById(id: String): CategoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(category: CategoryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(categories: List<CategoryEntity>)
}

@Dao
interface TagDao {
    @Query("SELECT * FROM tags WHERE deletedAt IS NULL ORDER BY createdAt ASC")
    fun observeAll(): Flow<List<TagEntity>>

    @Query("SELECT * FROM tags WHERE deletedAt IS NULL ORDER BY createdAt ASC")
    suspend fun getAllActive(): List<TagEntity>

    @Query("SELECT * FROM tags")
    suspend fun getAllRaw(): List<TagEntity>

    @Query("SELECT * FROM transaction_tags")
    fun observeAllCrossRefs(): Flow<List<TransactionTagCrossRef>>

    @Query("SELECT * FROM transaction_tags")
    suspend fun getAllCrossRefs(): List<TransactionTagCrossRef>

    @Query("SELECT tagId FROM transaction_tags WHERE transactionId = :txId")
    suspend fun getTagIdsForTransaction(txId: String): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTag(tag: TagEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAllTags(tags: List<TagEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addTagToTransaction(ref: TransactionTagCrossRef)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun upsertAllCrossRefs(refs: List<TransactionTagCrossRef>)

    @Query("DELETE FROM transaction_tags WHERE transactionId = :txId")
    suspend fun clearTagsForTransaction(txId: String)

    @Query("DELETE FROM transaction_tags WHERE tagId = :tagId")
    suspend fun deleteCrossRefsForTag(tagId: String)
}

@Dao
interface TransactionDao {
    @Query("SELECT * FROM ledger_entries")
    suspend fun allEntries(): List<LedgerEntry>
    @Query("SELECT * FROM ledger_entries WHERE transactionId = :id")
    suspend fun entries(id: String): List<LedgerEntry>
    @Query("SELECT * FROM ledger_entries WHERE accountId = :account AND occurredAt > :after")
    suspend fun entriesAfter(account: String, after: Long): List<LedgerEntry>
    @Query("DELETE FROM ledger_entries WHERE transactionId = :id")
    suspend fun removeEntries(id: String)
    @Query("DELETE FROM ledger_entries")
    suspend fun clearEntries()
    @Insert suspend fun addEntries(entries: List<LedgerEntry>)

    @Query("DELETE FROM transaction_tags") suspend fun clearRefs()
    @Query("DELETE FROM transactions") suspend fun clearTransactions()
    @Query("DELETE FROM accounts") suspend fun clearAccounts()
    @Query("DELETE FROM categories") suspend fun clearCategories()
    @Query("DELETE FROM tags") suspend fun clearTags()
    @Query("DELETE FROM budgets") suspend fun clearBudgets()
    @Query("DELETE FROM parse_rules") suspend fun clearParseRules()
    @Query("DELETE FROM merchant_category_rules") suspend fun clearMerchantRules()
    @Query("DELETE FROM balance_calibration_logs") suspend fun clearCalibrations()

    @Query("SELECT * FROM transactions WHERE deletedAt IS NULL ORDER BY occurredAt DESC")
    fun observeAll(): Flow<List<TransactionEntity>>

    @Query("SELECT * FROM transactions WHERE deletedAt IS NULL ORDER BY occurredAt DESC")
    suspend fun getAllActive(): List<TransactionEntity>

    @Query("SELECT * FROM transactions")
    suspend fun getAllRaw(): List<TransactionEntity>

    @Query("SELECT * FROM transactions WHERE occurredAt BETWEEN :start AND :end OR sourceAt BETWEEN :start AND :end OR id IN (SELECT owner FROM proof_index WHERE stamp BETWEEN :start AND :end)")
    suspend fun importRange(start: Long, end: Long): List<TransactionEntity>

    @Query("SELECT * FROM transactions WHERE externalOrderNo IN (:numbers)")
    suspend fun withNumbers(numbers: List<String>): List<TransactionEntity>

    @Query("SELECT * FROM transactions WHERE id = :id AND deletedAt IS NULL LIMIT 1")
    suspend fun getById(id: String): TransactionEntity?

    @Query("SELECT * FROM transactions WHERE occurredAt BETWEEN :startMs AND :endMs AND deletedAt IS NULL ORDER BY occurredAt DESC")
    suspend fun getInRange(startMs: Long, endMs: Long): List<TransactionEntity>

    @Query("SELECT * FROM transactions WHERE occurredAt BETWEEN :startMs AND :endMs AND deletedAt IS NULL ORDER BY occurredAt DESC")
    fun observeInRange(startMs: Long, endMs: Long): Flow<List<TransactionEntity>>

    @Query("SELECT * FROM transactions WHERE relatedTransactionId = :relatedId AND deletedAt IS NULL")
    suspend fun getByRelatedId(relatedId: String): List<TransactionEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(transaction: TransactionEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(transactions: List<TransactionEntity>)
}

@Dao
interface RawEventDao {
    @Query("SELECT * FROM raw_events WHERE deletedAt IS NULL ORDER BY occurredAt DESC LIMIT :limit")
    fun observeRecent(limit: Int = 200): Flow<List<RawEventEntity>>

    @Query("SELECT * FROM raw_events WHERE transactionId = :txId AND deletedAt IS NULL ORDER BY occurredAt ASC")
    suspend fun getForTransaction(txId: String): List<RawEventEntity>

    @Query("SELECT * FROM raw_events WHERE fingerprint = :fingerprint AND occurredAt >= :sinceMs AND deletedAt IS NULL LIMIT 1")
    suspend fun findRecentByFingerprint(fingerprint: String, sinceMs: Long): RawEventEntity?

    @Query("SELECT * FROM raw_events")
    suspend fun getAllRaw(): List<RawEventEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(event: RawEventEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(events: List<RawEventEntity>)

    @Query("DELETE FROM raw_events WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM raw_events WHERE transactionId IS NULL")
    suspend fun deleteUnlinkedEvents()

    @Query("DELETE FROM raw_events")
    suspend fun deleteAllEvents()

    @Query("DELETE FROM raw_events WHERE transactionId IS NULL AND (occurredAt < :expireBeforeMs OR id NOT IN (SELECT id FROM raw_events WHERE transactionId IS NULL ORDER BY occurredAt DESC LIMIT :keepLimit))")
    suspend fun trimUnlinkedEvents(keepLimit: Int = 200, expireBeforeMs: Long)

    @Query("DELETE FROM raw_events WHERE transactionId IS NOT NULL AND id NOT IN (SELECT id FROM raw_events WHERE transactionId IS NOT NULL ORDER BY occurredAt DESC LIMIT :keepLimit)")
    suspend fun trimLinkedEvents(keepLimit: Int = 500)

    @Query("DELETE FROM raw_events WHERE id NOT IN (SELECT id FROM raw_events ORDER BY occurredAt DESC LIMIT :keepLimit)")
    suspend fun trimOldEvents(keepLimit: Int = 300)
}

@Dao
interface BudgetDao {
    @Query("SELECT * FROM budgets WHERE deletedAt IS NULL ORDER BY categoryId IS NOT NULL, createdAt ASC")
    fun observeAll(): Flow<List<BudgetEntity>>

    @Query("SELECT * FROM budgets WHERE deletedAt IS NULL")
    suspend fun getAllActive(): List<BudgetEntity>

    @Query("SELECT * FROM budgets")
    suspend fun getAllRaw(): List<BudgetEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(budget: BudgetEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(budgets: List<BudgetEntity>)
}

@Dao
interface ParseRuleDao {
    @Query("SELECT * FROM parse_rules WHERE deletedAt IS NULL ORDER BY priority ASC, createdAt ASC")
    fun observeAll(): Flow<List<ParseRuleEntity>>

    @Query("SELECT * FROM parse_rules WHERE deletedAt IS NULL AND enabled = 1 ORDER BY priority ASC")
    suspend fun getEnabledRules(): List<ParseRuleEntity>

    @Query("SELECT * FROM parse_rules")
    suspend fun getAllRaw(): List<ParseRuleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(rule: ParseRuleEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rules: List<ParseRuleEntity>)
}

@Dao
interface MerchantCategoryRuleDao {
    @Query("SELECT * FROM merchant_category_rules ORDER BY hitCount DESC")
    fun watchRules():kotlinx.coroutines.flow.Flow<List<MerchantCategoryRuleEntity>>
    @Query("SELECT * FROM merchant_category_rules WHERE merchantKeyword=:key AND transactionType=:type LIMIT 1")
    suspend fun includingDeleted(key:String,type:TransactionType):MerchantCategoryRuleEntity?

    @Query("SELECT * FROM merchant_category_rules WHERE deletedAt IS NULL ORDER BY hitCount DESC")
    suspend fun getAllActive(): List<MerchantCategoryRuleEntity>

    @Query("SELECT * FROM merchant_category_rules")
    suspend fun getAllRaw(): List<MerchantCategoryRuleEntity>

    @Query("SELECT * FROM merchant_category_rules WHERE merchantKeyword = :keyword AND transactionType = :type AND deletedAt IS NULL LIMIT 1")
    suspend fun find(keyword: String, type: TransactionType): MerchantCategoryRuleEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(rule: MerchantCategoryRuleEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rules: List<MerchantCategoryRuleEntity>)
}

@Dao
interface BalanceCalibrationDao {
    @Query("SELECT * FROM balance_calibration_logs WHERE deletedAt IS NULL ORDER BY occurredAt DESC")
    fun observeAll(): Flow<List<BalanceCalibrationLogEntity>>

    @Query("SELECT * FROM balance_calibration_logs")
    suspend fun getAllRaw(): List<BalanceCalibrationLogEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(log: BalanceCalibrationLogEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(logs: List<BalanceCalibrationLogEntity>)
}
