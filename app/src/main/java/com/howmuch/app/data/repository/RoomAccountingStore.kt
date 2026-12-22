package com.howmuch.app.data.repository

import androidx.room.withTransaction
import com.howmuch.app.data.local.entity.PreviousValues
import com.howmuch.app.data.local.ScheduleSeries
import com.howmuch.app.data.local.Schedule
import com.howmuch.app.domain.engine.instance
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import com.howmuch.app.data.local.DatabaseSeeder
import com.howmuch.app.data.local.HowMuchDatabase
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
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RoomAccountingStore @Inject constructor(
    private val db: HowMuchDatabase,
    private val seeder: DatabaseSeeder
) : AccountingStore {

    override suspend fun attachedPlan(id:String)=db.timeline().linked(id)
    override suspend fun linkedTransactionIds(ids: List<String>): Set<String> =
        if (ids.isEmpty()) emptySet() else ids.distinct().chunked(400).flatMap { db.timeline().linkedIds(it) }.toSet()
    override suspend fun protectedTransactionIds(ids: List<String>): Set<String> =
        if (ids.isEmpty()) emptySet() else ids.distinct().chunked(400).flatMap { db.timeline().protectedIds(it) }.toSet()
    override suspend fun bookedPlans()=db.timeline().manualPlans()
    suspend fun savePlan(plan:com.howmuch.app.data.local.Schedule) {
        coroutineContext[UndoFrame]?.capture("schedule",plan.id) {
            PreviousValues(plan.id,plan=db.timeline().plan(plan.id))
        }
        db.timeline().save(plan)
    }

    suspend fun saveSeries(series:ScheduleSeries) {
        requireNotNull(coroutineContext[UndoFrame]).capture("series",series.id) {
            PreviousValues(series.id,series=db.timeline().series(series.id))
        }
        db.timeline().saveSeries(series)
    }

    suspend fun finishPlan(before:Schedule,after:Schedule):Schedule? {
        check(coroutineContext[UndoFrame]!=null)
        require(!before.closed && before==db.timeline().plan(before.id)) { "计划已更新" }
        require(before.id==after.id && before.seriesId==after.seriesId && before.periodIndex==after.periodIndex)
        if(before.seriesId==null || !after.closed) {
            savePlan(after)
            return null
        }
        val series=requireNotNull(db.timeline().series(before.seriesId))
        require(!series.stopped)
        val reason=if(after.linked!=null) "LINKED" else after.closeReason
        require(reason in setOf("LINKED","SKIPPED","STOPPED") && (reason=="LINKED")== (after.linked!=null))
        savePlan(after.copy(closeReason=reason))
        if(reason=="STOPPED") {
            saveSeries(series.copy(stopped=true,revision=series.revision+1))
            return null
        }
        val next=series.instance(requireNotNull(before.periodIndex)+1)
        savePlan(next)
        return next
    }

    override suspend fun relink(id:String,target:String?) {
        val plan=attachedPlan(id)?:return
        require(target==null || attachedPlan(target)==null)
        require(target!=null || plan.seriesId==null) { "周期已推进，请先核对后续期次，无法直接删除关联流水" }
        savePlan(plan.copy(linked=target,closed=target!=null,reminded=true))
    }
    override suspend fun entries(id: String) = db.transactionDao().entries(id)
    override suspend fun entriesAfter(account: String, after: Long) = db.transactionDao().entriesAfter(account, after)
    override suspend fun replaceEntries(id: String, entries: List<LedgerEntry>) {
        db.transactionDao().removeEntries(id)
        db.transactionDao().addEntries(entries)
    }
    override suspend fun <T> atomic(block: suspend () -> T): T {
        seeder.ensureSeeded()
        if (coroutineContext[UndoFrame] != null) return block()
        return db.withTransaction {
            val frame = UndoFrame(db)
            val result = withContext(frame) { block() }
            frame.commit()
            result
        }
    }

    // Keep the last confirmed repair independent of the normal one-command undo slot.
    private suspend fun repairStamp(key: String): String {
        val id = key.substringAfter('/')
        val current = when (key.substringBefore('/')) {
            "tx" -> listOf(getTransactionById(id), getTagIdsForTransaction(id).sorted(),
                entries(id).sortedBy { it.accountId }, getRelatedTransactions(id).map { it.id }.sorted()).let {
                val linked=attachedPlan(id)
                if(linked==null) it else it+linked
            }
            "schedule" -> db.timeline().plan(id)
            "account" -> listOf(getAccountById(id),getCalibrationLogs().filter { it.accountId == id }.map { it.id }.sorted())
            "log" -> listOf(getCalibrationLogs().singleOrNull { it.id == id })
            else -> error("未知修复记录")
        }
        return com.howmuch.app.domain.engine.digestOf(current.toString().toByteArray())
    }

    suspend fun commitRepair(plan: com.howmuch.app.domain.engine.RepairPlan) = db.withTransaction {
        com.howmuch.app.domain.engine.HistoryRepair(this@RoomAccountingStore).apply(plan)
        val h = db.historyDao()
        val token = requireNotNull(h.latestToken())
        val parts = h.parts(token).map {
            com.howmuch.app.data.local.entity.RepairPart(it.rowKey,token,it.payload,repairStamp(it.rowKey))
        }
        require(parts.isNotEmpty())
        h.clearRepair()
        h.saveRepair(parts)
    }

    suspend fun undoRepair() = db.withTransaction {
        val h = db.historyDao()
        val parts = h.repairParts()
        require(parts.isNotEmpty()) { "没有可撤回的修复批次" }
        require(parts.all { it.afterHash == repairStamp(it.rowKey) }) { "相关流水或账户已有后续改动，未执行撤回" }
        h.clearUndo()
        h.save(parts.map { com.howmuch.app.data.local.entity.UndoPart(it.rowKey,it.token,it.payload) })
        db.revertLatest(parts.first().token)
    }

    fun undoToken() = db.historyDao().observeToken()
    suspend fun undo(token: String) = db.withTransaction { db.revertLatest(token) }

    private suspend fun captureTransaction(id: String) {
        coroutineContext[UndoFrame]?.capture("tx",id) {
            PreviousValues(id, planAware=true, transaction = getTransactionById(id), tags = getTagIdsForTransaction(id))
        }
    }

    fun observeAccounts(): Flow<List<AccountEntity>> = db.accountDao().observeActive()
    fun observeCategories(): Flow<List<CategoryEntity>> = db.categoryDao().observeAll()
    fun observeTags(): Flow<List<TagEntity>> = db.tagDao().observeAll()
    fun observeTagCrossRefs(): Flow<List<TransactionTagCrossRef>> = db.tagDao().observeAllCrossRefs()
    fun observeTransactions(): Flow<List<TransactionEntity>> = db.transactionDao().observeAll()
    fun observeRawEvents(): Flow<List<RawEventEntity>> = db.rawEventDao().observeRecent(200)
    fun observeBudgets(): Flow<List<BudgetEntity>> = db.budgetDao().observeAll()
    fun observeParseRules(): Flow<List<ParseRuleEntity>> = db.parseRuleDao().observeAll()
    fun observeCalibrationLogs(): Flow<List<BalanceCalibrationLogEntity>> = db.balanceCalibrationDao().observeAll()

    override suspend fun getAccounts(): List<AccountEntity> {
        seeder.ensureSeeded()
        return db.accountDao().getAllActive()
    }

    override suspend fun getAccountById(id: String): AccountEntity? {
        seeder.ensureSeeded()
        return db.accountDao().getById(id)
    }

    override suspend fun findAccountByLast4(last4: String): AccountEntity? {
        seeder.ensureSeeded()
        return db.accountDao().findByLast4(last4)
    }

    override suspend fun upsertAccount(account: AccountEntity) {
        seeder.ensureSeeded()
        coroutineContext[UndoFrame]?.capture("account",account.id) {
            PreviousValues(account.id, account = getAccountById(account.id))
        }
        db.accountDao().upsert(account)
    }

    override suspend fun getCategories(): List<CategoryEntity> {
        seeder.ensureSeeded()
        return db.categoryDao().getAllActive()
    }

    override suspend fun getCategoriesByType(type: TransactionType): List<CategoryEntity> {
        seeder.ensureSeeded()
        return db.categoryDao().getByType(type)
    }

    override suspend fun getCategoryById(id: String): CategoryEntity? {
        seeder.ensureSeeded()
        return db.categoryDao().getById(id)
    }

    override suspend fun upsertCategory(category: CategoryEntity) {
        seeder.ensureSeeded()
        db.categoryDao().upsert(category)
    }

    override suspend fun getTags(): List<TagEntity> {
        seeder.ensureSeeded()
        return db.tagDao().getAllActive()
    }

    override suspend fun upsertTag(tag: TagEntity) {
        seeder.ensureSeeded()
        db.tagDao().upsertTag(tag)
    }

    override suspend fun getTagIdsForTransaction(txId: String): List<String> =
        db.tagDao().getTagIdsForTransaction(txId)

    override suspend fun addTagToTransaction(txId: String, tagId: String) {
        captureTransaction(txId)
        db.tagDao().addTagToTransaction(TransactionTagCrossRef(txId, tagId))
    }

    override suspend fun setTransactionTags(txId: String, tagIds: List<String>) {
        captureTransaction(txId)
        db.withTransaction {
            db.tagDao().clearTagsForTransaction(txId)
            tagIds.distinct().forEach { tagId ->
                db.tagDao().addTagToTransaction(TransactionTagCrossRef(txId, tagId))
            }
        }
    }

    override suspend fun getAllTagCrossRefs(): List<TransactionTagCrossRef> =
        db.tagDao().getAllCrossRefs()

    override suspend fun byProof(start: Long,end: Long) = db.transactionDao().importRange(start,end).filter { it.deletedAt == null }
    override suspend fun importCandidates(rows: List<com.howmuch.app.domain.engine.ImportedBillRow>): List<TransactionEntity> {
        if (rows.isEmpty()) return emptyList()
        seeder.ensureSeeded()
        val margin = 36 * 3600000L
        val dao = db.transactionDao()
        val recent = dao.importRange(rows.minOf { it.occurredAt }-margin, rows.maxOf { it.occurredAt }+margin)
        val ordered = rows.mapNotNull { it.externalOrderNo }.distinct().chunked(500).flatMap { dao.withNumbers(it) }
        return (recent + ordered).distinctBy { it.id }
    }

    override suspend fun getAllTransactions(): List<TransactionEntity> {
        seeder.ensureSeeded()
        return db.transactionDao().getAllActive()
    }

    override suspend fun getTransactionById(id: String): TransactionEntity? {
        seeder.ensureSeeded()
        return db.transactionDao().getById(id)
    }

    override suspend fun getTransactionsInRange(startMs: Long, endMs: Long): List<TransactionEntity> {
        seeder.ensureSeeded()
        return db.transactionDao().getInRange(startMs, endMs)
    }

    override suspend fun expenseWindow(refund:TransactionEntity,start:Long) =
        db.timeline().expenseWindow(refund.accountId,refund.originalCurrency,start,refund.occurredAt,refund.baseAmountCents)

    override suspend fun relatedRows(ids:List<String>) = ids.chunked(400).flatMap { db.timeline().relatedRows(it) }

    override suspend fun getRelatedTransactions(relatedId: String): List<TransactionEntity> =
        db.transactionDao().getByRelatedId(relatedId)

    override suspend fun upsertTransaction(transaction: TransactionEntity) {
        seeder.ensureSeeded()
        captureTransaction(transaction.id)
        db.withTransaction {
            db.transactionDao().upsert(transaction)
            db.timeline().clearProof(transaction.id)
            db.timeline().index(transaction.evidence.map { com.howmuch.app.data.local.ProofIndex(transaction.id,it.time) }.distinct())
        }
    }

    override suspend fun findRecentRawEventByFingerprint(
        fingerprint: String,
        sinceMs: Long
    ): RawEventEntity? = db.rawEventDao().findRecentByFingerprint(fingerprint, sinceMs)

    override suspend fun getRawEventsForTransaction(txId: String): List<RawEventEntity> =
        db.rawEventDao().getForTransaction(txId)

    override suspend fun upsertRawEvent(event: RawEventEntity) {
        coroutineContext[UndoFrame]?.capture("raw",event.id) {
            val raw = db.historyDao().raw(event.id)
            PreviousValues(event.id,rawOwner=raw?.transactionId,rawExisted=raw != null,rawMerged=raw?.isMerged,rawUpdated=raw?.updatedAt)
        }
        db.rawEventDao().upsert(event)
    }

    override suspend fun deleteRawEventById(id: String) {
        db.rawEventDao().deleteById(id)
    }

    override suspend fun deleteUnlinkedRawEvents() {
        db.rawEventDao().deleteUnlinkedEvents()
    }

    override suspend fun deleteAllRawEvents() {
        db.rawEventDao().deleteAllEvents()
    }

    override suspend fun trimOldRawEvents(keepLimit: Int) {
        val expireBeforeMs = System.currentTimeMillis() - 14L * 24 * 60 * 60 * 1000L
        db.rawEventDao().trimUnlinkedEvents(keepLimit = keepLimit, expireBeforeMs = expireBeforeMs)
        db.rawEventDao().trimLinkedEvents(keepLimit = 500)
    }

    override suspend fun getMerchantRules(): List<MerchantCategoryRuleEntity> =
        db.merchantCategoryRuleDao().getAllActive()

    override suspend fun findMerchantRule(
        keyword: String,
        type: TransactionType
    ): MerchantCategoryRuleEntity? = db.merchantCategoryRuleDao().find(keyword, type)

    override suspend fun historicalMerchantRule(keyword:String,type:com.howmuch.app.domain.model.TransactionType) =
        db.merchantCategoryRuleDao().includingDeleted(keyword,type)

    override suspend fun upsertMerchantRule(rule: MerchantCategoryRuleEntity) {
        coroutineContext[UndoFrame]?.capture("rule",rule.id) {
            PreviousValues(rule.id, rule = db.merchantCategoryRuleDao().includingDeleted(rule.merchantKeyword,rule.transactionType))
        }
        db.merchantCategoryRuleDao().upsert(rule)
    }

    override suspend fun getBudgets(): List<BudgetEntity> {
        seeder.ensureSeeded()
        return db.budgetDao().getAllActive()
    }

    override suspend fun upsertBudget(budget: BudgetEntity) {
        seeder.ensureSeeded()
        db.budgetDao().upsert(budget)
    }

    override suspend fun getEnabledParseRules(): List<ParseRuleEntity> {
        seeder.ensureSeeded()
        return db.parseRuleDao().getEnabledRules()
    }

    override suspend fun getAllParseRules(): List<ParseRuleEntity> {
        seeder.ensureSeeded()
        return db.parseRuleDao().getAllRaw().filter { it.deletedAt == null }
    }

    override suspend fun upsertParseRule(rule: ParseRuleEntity) {
        seeder.ensureSeeded()
        db.parseRuleDao().upsert(rule)
    }

    override suspend fun getCalibrationLogs(): List<BalanceCalibrationLogEntity> =
        db.balanceCalibrationDao().getAllRaw().filter { it.deletedAt == null }

    override suspend fun upsertCalibrationLog(log: BalanceCalibrationLogEntity) {
        coroutineContext[UndoFrame]?.capture("log",log.id) {
            PreviousValues(log.id, calibration = getCalibrationLogs().find { it.id == log.id })
        }
        db.balanceCalibrationDao().upsert(log)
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
        atomic {
            // Delete and reinsert in ONE transaction. A restore is a full replacement.
            db.historyDao().clearRepair()
            db.historyDao().clearUndo()
            db.historyDao().clearQueue()
            db.transactionDao().clearEntries()
            db.transactionDao().clearRefs()
            db.rawEventDao().deleteAllEvents()
            db.transactionDao().clearTransactions()
            db.transactionDao().clearAccounts()
            db.transactionDao().clearCategories()
            db.transactionDao().clearTags()
            db.transactionDao().clearBudgets()
            db.transactionDao().clearParseRules()
            db.transactionDao().clearMerchantRules()
            db.transactionDao().clearCalibrations()
            db.accountDao().upsertAll(accounts)
            db.categoryDao().upsertAll(categories)
            db.tagDao().upsertAllTags(tags)
            db.tagDao().upsertAllCrossRefs(tagRefs)
            db.transactionDao().upsertAll(transactions)
            db.transactionDao().addEntries(transactions.flatMap { it.postings() })
            db.rawEventDao().upsertAll(rawEvents)
            db.budgetDao().upsertAll(budgets)
            db.parseRuleDao().upsertAll(parseRules)
            db.merchantCategoryRuleDao().upsertAll(merchantRules)
            db.balanceCalibrationDao().upsertAll(calibrationLogs)
        }
    }
}
