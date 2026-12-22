package com.howmuch.app

import com.howmuch.app.data.local.SeedData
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
import com.howmuch.app.domain.interfaces.AccountingStore
import com.howmuch.app.domain.model.TransactionType

class InMemoryAccountingStore(seedDefaults: Boolean = true) : AccountingStore {
    val postings = linkedMapOf<String, List<LedgerEntry>>()
    override suspend fun entries(id: String) = postings[id].orEmpty()
    override suspend fun entriesAfter(account: String, after: Long) = postings.values.flatten().filter { it.accountId == account && it.occurredAt > after }
    override suspend fun replaceEntries(id: String, entries: List<LedgerEntry>) { postings[id] = entries }
    val accounts = linkedMapOf<String, AccountEntity>()
    val categories = linkedMapOf<String, CategoryEntity>()
    val tags = linkedMapOf<String, TagEntity>()
    val tagRefs = mutableListOf<TransactionTagCrossRef>()
    val transactions = linkedMapOf<String, TransactionEntity>()
    val rawEvents = linkedMapOf<String, RawEventEntity>()
    val budgets = linkedMapOf<String, BudgetEntity>()
    val parseRules = linkedMapOf<String, ParseRuleEntity>()
    val merchantRules = linkedMapOf<String, MerchantCategoryRuleEntity>()
    val calibrationLogs = linkedMapOf<String, BalanceCalibrationLogEntity>()
    val schedules = linkedMapOf<String, com.howmuch.app.data.local.Schedule>()

    override suspend fun attachedPlan(id: String): com.howmuch.app.data.local.Schedule? =
        schedules.values.firstOrNull { it.linked == id }

    override suspend fun relink(id: String, target: String?) {
        val plan = attachedPlan(id) ?: return
        require(target == null || attachedPlan(target) == null)
        require(target != null || plan.seriesId == null) { "周期已推进，请先核对后续期次，无法直接删除关联流水" }
        schedules[plan.id] = plan.copy(linked = target, closed = target != null, reminded = true)
    }

    override suspend fun bookedPlans(): List<TransactionEntity> =
        schedules.values.mapNotNull { it.linked }
            .mapNotNull { transactions[it]?.takeIf { tx -> tx.deletedAt == null && tx.mergedSources == "MANUAL" } }

    init {
        if (seedDefaults) {
            val now = System.currentTimeMillis()
            SeedData.defaultCategories(now).forEach { categories[it.id] = it }
            SeedData.defaultAccounts(now).forEach { accounts[it.id] = it }
            SeedData.defaultTags(now).forEach { tags[it.id] = it }
            SeedData.defaultParseRules(now).forEach { parseRules[it.id] = it }
        }
    }

    override suspend fun getAccounts(): List<AccountEntity> =
        accounts.values.filter { it.deletedAt == null && !it.isArchived }

    override suspend fun getAccountById(id: String): AccountEntity? =
        accounts[id]?.takeIf { it.deletedAt == null }

    override suspend fun findAccountByLast4(last4: String): AccountEntity? =
        accounts.values.firstOrNull { it.deletedAt == null && it.cardLast4 == last4 }

    override suspend fun upsertAccount(account: AccountEntity) {
        accounts[account.id] = account
    }

    override suspend fun getCategories(): List<CategoryEntity> =
        categories.values.filter { it.deletedAt == null }.sortedBy { it.sortOrder }

    override suspend fun getCategoriesByType(type: TransactionType): List<CategoryEntity> =
        categories.values.filter { it.deletedAt == null && it.type == type }.sortedBy { it.sortOrder }

    override suspend fun getCategoryById(id: String): CategoryEntity? =
        categories[id]?.takeIf { it.deletedAt == null }

    override suspend fun upsertCategory(category: CategoryEntity) {
        categories[category.id] = category
    }

    override suspend fun getTags(): List<TagEntity> =
        tags.values.filter { it.deletedAt == null }

    override suspend fun upsertTag(tag: TagEntity) {
        tags[tag.id] = tag
    }

    override suspend fun getTagIdsForTransaction(txId: String): List<String> =
        tagRefs.filter { it.transactionId == txId }.map { it.tagId }

    override suspend fun addTagToTransaction(txId: String, tagId: String) {
        val ref = TransactionTagCrossRef(txId, tagId)
        if (ref !in tagRefs) tagRefs += ref
    }

    override suspend fun setTransactionTags(txId: String, tagIds: List<String>) {
        tagRefs.removeAll { it.transactionId == txId }
        tagIds.distinct().forEach { tagRefs += TransactionTagCrossRef(txId, it) }
    }

    override suspend fun getAllTagCrossRefs(): List<TransactionTagCrossRef> = tagRefs.toList()

    override suspend fun getAllTransactions(): List<TransactionEntity> =
        transactions.values.filter { it.deletedAt == null }.sortedByDescending { it.occurredAt }

    override suspend fun getTransactionById(id: String): TransactionEntity? =
        transactions[id]?.takeIf { it.deletedAt == null }

    override suspend fun getTransactionsInRange(startMs: Long, endMs: Long): List<TransactionEntity> =
        transactions.values.filter {
            it.deletedAt == null && it.occurredAt in startMs..endMs
        }.sortedByDescending { it.occurredAt }

    override suspend fun getRelatedTransactions(relatedId: String): List<TransactionEntity> =
        transactions.values.filter { it.deletedAt == null && it.relatedTransactionId == relatedId }

    override suspend fun upsertTransaction(transaction: TransactionEntity) {
        transactions[transaction.id] = transaction
    }

    override suspend fun findRecentRawEventByFingerprint(
        fingerprint: String,
        sinceMs: Long
    ): RawEventEntity? = rawEvents.values.firstOrNull {
        it.deletedAt == null && it.fingerprint == fingerprint && it.occurredAt >= sinceMs
    }

    override suspend fun getRawEventsForTransaction(txId: String): List<RawEventEntity> =
        rawEvents.values.filter { it.deletedAt == null && it.transactionId == txId }.sortedBy { it.occurredAt }

    override suspend fun upsertRawEvent(event: RawEventEntity) {
        rawEvents[event.id] = event
    }

    override suspend fun deleteRawEventById(id: String) {
        rawEvents.remove(id)
    }

    override suspend fun deleteUnlinkedRawEvents() {
        rawEvents.entries.removeAll { it.value.transactionId == null }
    }

    override suspend fun deleteAllRawEvents() {
        rawEvents.clear()
    }

    override suspend fun trimOldRawEvents(keepLimit: Int) {
        val expireBeforeMs = System.currentTimeMillis() - 14L * 24 * 60 * 60 * 1000L
        val keepUnlinkedIds = rawEvents.values
            .filter { it.transactionId == null && it.occurredAt >= expireBeforeMs }
            .sortedByDescending { it.occurredAt }
            .take(keepLimit)
            .map { it.id }
            .toSet()
        val keepLinkedIds = rawEvents.values
            .filter { it.transactionId != null }
            .sortedByDescending { it.occurredAt }
            .take(500)
            .map { it.id }
            .toSet()
        rawEvents.keys.retainAll(keepUnlinkedIds + keepLinkedIds)
    }

    override suspend fun getMerchantRules(): List<MerchantCategoryRuleEntity> =
        merchantRules.values.filter { it.deletedAt == null }.sortedByDescending { it.hitCount }

    override suspend fun findMerchantRule(keyword: String, type: TransactionType): MerchantCategoryRuleEntity? =
        merchantRules.values.firstOrNull {
            it.deletedAt == null && it.merchantKeyword == keyword && it.transactionType == type
        }

    override suspend fun upsertMerchantRule(rule: MerchantCategoryRuleEntity) {
        merchantRules[rule.id] = rule
    }

    override suspend fun getBudgets(): List<BudgetEntity> =
        budgets.values.filter { it.deletedAt == null }

    override suspend fun upsertBudget(budget: BudgetEntity) {
        budgets[budget.id] = budget
    }

    override suspend fun getEnabledParseRules(): List<ParseRuleEntity> =
        parseRules.values.filter { it.deletedAt == null && it.enabled }.sortedBy { it.priority }

    override suspend fun getAllParseRules(): List<ParseRuleEntity> =
        parseRules.values.filter { it.deletedAt == null }.sortedBy { it.priority }

    override suspend fun upsertParseRule(rule: ParseRuleEntity) {
        parseRules[rule.id] = rule
    }

    override suspend fun getCalibrationLogs(): List<BalanceCalibrationLogEntity> =
        calibrationLogs.values.filter { it.deletedAt == null }.sortedByDescending { it.occurredAt }

    override suspend fun upsertCalibrationLog(log: BalanceCalibrationLogEntity) {
        calibrationLogs[log.id] = log
    }

    override suspend fun <T> atomic(block: suspend () -> T): T {
        val undo = listOf(postings, accounts, categories, tags, transactions, rawEvents, budgets, parseRules, merchantRules, calibrationLogs, schedules)
            .map { map -> snapshotMap(map) }
        val before = tagRefs.toList()
        try {
            return block()
        } catch (error: Throwable) {
            undo.forEach { it() }
            tagRefs.clear()
            tagRefs.addAll(before)
            throw error
        }
    }

    private fun <T> snapshotMap(map: MutableMap<String, T>): () -> Unit {
        val snapshot = map.toMap()
        return { map.clear(); map.putAll(snapshot) }
    }

    override suspend fun restoreSnapshot(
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
    ) {
        listOf(this.accounts, this.categories, this.tags, this.transactions, this.rawEvents,
            this.budgets, this.parseRules, this.merchantRules, this.calibrationLogs).forEach { it.clear() }
        postings.clear()
        transactions.forEach { postings[it.id] = it.postings() }
        this.tagRefs.clear()
        accounts.forEach { this.accounts[it.id] = it }
        categories.forEach { this.categories[it.id] = it }
        tags.forEach { this.tags[it.id] = it }
        this.tagRefs.addAll(tagRefs)
        transactions.forEach { this.transactions[it.id] = it }
        rawEvents.forEach { this.rawEvents[it.id] = it }
        budgets.forEach { this.budgets[it.id] = it }
        parseRules.forEach { this.parseRules[it.id] = it }
        merchantRules.forEach { this.merchantRules[it.id] = it }
        calibrationLogs.forEach { this.calibrationLogs[it.id] = it }
    }
}
