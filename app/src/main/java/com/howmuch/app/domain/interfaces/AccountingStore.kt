package com.howmuch.app.domain.interfaces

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

interface AccountingStore {
    suspend fun attachedPlan(id:String): com.howmuch.app.data.local.Schedule? = null
    suspend fun linkedTransactionIds(ids: List<String>): Set<String> = ids.filter { attachedPlan(it) != null }.toSet()
    suspend fun protectedTransactionIds(ids: List<String>): Set<String> =
        ids.filter { attachedPlan(it) != null || getRelatedTransactions(it).isNotEmpty() }.toSet()
    suspend fun relink(id:String,target:String?) {}
    suspend fun bookedPlans(): List<TransactionEntity> = emptyList()
    suspend fun entries(id: String): List<LedgerEntry>
    suspend fun entriesAfter(account: String, after: Long): List<LedgerEntry>
    suspend fun replaceEntries(id: String, entries: List<LedgerEntry>)

    suspend fun <T> atomic(block: suspend () -> T): T
    suspend fun getAccounts(): List<AccountEntity>
    suspend fun getAccountById(id: String): AccountEntity?
    suspend fun findAccountByLast4(last4: String): AccountEntity?
    suspend fun upsertAccount(account: AccountEntity)

    suspend fun getCategories(): List<CategoryEntity>
    suspend fun getCategoriesByType(type: TransactionType): List<CategoryEntity>
    suspend fun getCategoryById(id: String): CategoryEntity?
    suspend fun upsertCategory(category: CategoryEntity)

    suspend fun getTags(): List<TagEntity>
    suspend fun upsertTag(tag: TagEntity)
    suspend fun getTagIdsForTransaction(txId: String): List<String>
    suspend fun addTagToTransaction(txId: String, tagId: String)
    suspend fun setTransactionTags(txId: String, tagIds: List<String>)
    suspend fun getAllTagCrossRefs(): List<TransactionTagCrossRef>

    suspend fun importCandidates(rows: List<com.howmuch.app.domain.engine.ImportedBillRow>): List<TransactionEntity> = getAllTransactions()
    suspend fun getAllTransactions(): List<TransactionEntity>
    suspend fun getTransactionById(id: String): TransactionEntity?
    suspend fun byProof(start: Long,end: Long) = getTransactionsInRange(start,end)
    suspend fun getTransactionsInRange(startMs: Long, endMs: Long): List<TransactionEntity>
    suspend fun expenseWindow(refund:TransactionEntity,start:Long) = getTransactionsInRange(start,refund.occurredAt)
    suspend fun relatedRows(ids:List<String>) = ids.flatMap { getRelatedTransactions(it) }
    suspend fun getRelatedTransactions(relatedId: String): List<TransactionEntity>
    suspend fun upsertTransaction(transaction: TransactionEntity)

    suspend fun findRecentRawEventByFingerprint(fingerprint: String, sinceMs: Long): RawEventEntity?
    suspend fun getRawEventsForTransaction(txId: String): List<RawEventEntity>
    suspend fun upsertRawEvent(event: RawEventEntity)
    suspend fun deleteRawEventById(id: String)
    suspend fun deleteUnlinkedRawEvents()
    suspend fun deleteAllRawEvents()
    suspend fun trimOldRawEvents(keepLimit: Int = 200)

    suspend fun getMerchantRules(): List<MerchantCategoryRuleEntity>
    suspend fun findMerchantRule(keyword: String, type: TransactionType): MerchantCategoryRuleEntity?
    suspend fun historicalMerchantRule(keyword:String,type:TransactionType) = findMerchantRule(keyword,type)
    suspend fun upsertMerchantRule(rule: MerchantCategoryRuleEntity)

    suspend fun getBudgets(): List<BudgetEntity>
    suspend fun upsertBudget(budget: BudgetEntity)

    suspend fun getEnabledParseRules(): List<ParseRuleEntity>
    suspend fun getAllParseRules(): List<ParseRuleEntity>
    suspend fun upsertParseRule(rule: ParseRuleEntity)

    suspend fun getCalibrationLogs(): List<BalanceCalibrationLogEntity>
    suspend fun upsertCalibrationLog(log: BalanceCalibrationLogEntity)

    suspend fun restoreSnapshot(
        accounts: List<AccountEntity>,
        categories: List<CategoryEntity>,
        tags: List<TagEntity>,
        tagRefs: List<TransactionTagCrossRef>,
        transactions: List<TransactionEntity>,
        rawEvents: List<RawEventEntity>,
        budgets: List<BudgetEntity>,
        parseRules: List<ParseRuleEntity>,
        merchantRules: List<MerchantCategoryRuleEntity>,
        calibrationLogs: List<BalanceCalibrationLogEntity>
    )
}
