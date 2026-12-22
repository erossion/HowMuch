package com.howmuch.app.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.howmuch.app.data.local.SeedData
import com.howmuch.app.data.local.entity.AccountEntity
import com.howmuch.app.data.local.entity.BalanceCalibrationLogEntity
import com.howmuch.app.data.local.entity.BudgetEntity
import com.howmuch.app.data.local.entity.CategoryEntity
import com.howmuch.app.data.local.entity.ParseRuleEntity
import com.howmuch.app.data.local.entity.RawEventEntity
import com.howmuch.app.data.local.entity.TagEntity
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.data.preferences.AppPreferencesRepository
import com.howmuch.app.data.preferences.AppSettings
import com.howmuch.app.data.repository.RoomAccountingStore
import com.howmuch.app.domain.engine.AccountingEngine
import com.howmuch.app.domain.engine.AndroidPdfExtractor
import com.howmuch.app.domain.engine.BillDecodeResult
import com.howmuch.app.domain.engine.BillFileDecoder
import com.howmuch.app.domain.engine.BillImportReconciler
import com.howmuch.app.domain.engine.BillParseReport
import com.howmuch.app.domain.engine.BudgetCycleCalculator
import com.howmuch.app.domain.engine.BudgetProgress
import com.howmuch.app.domain.engine.CycleStats
import com.howmuch.app.domain.engine.DeduplicationFusionEngine
import com.howmuch.app.domain.engine.DuplicateDetector
import com.howmuch.app.domain.engine.DuplicateSuspectGroup
import com.howmuch.app.domain.engine.LlmCategoryClassifier
import com.howmuch.app.domain.engine.LocalEncryptedBackupProvider
import com.howmuch.app.domain.engine.LocalRuleCategoryClassifier
import com.howmuch.app.domain.engine.ReconciliationPreview
import com.howmuch.app.domain.engine.RuleParserEngine
import com.howmuch.app.domain.engine.RuleTestResult
import com.howmuch.app.domain.interfaces.SyncResult
import com.howmuch.app.domain.model.AccountType
import com.howmuch.app.domain.model.AmountFormatter
import com.howmuch.app.domain.model.DashboardCardType
import com.howmuch.app.domain.model.DataSource
import com.howmuch.app.domain.model.NotificationMode
import com.howmuch.app.domain.model.RawEventInput
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.domain.model.TransferSubType
import com.howmuch.app.domain.model.hasReviewReason
import com.howmuch.app.service.KeepAliveForegroundService
import com.howmuch.app.service.ListenerDiagnosticState
import com.howmuch.app.service.ListenerDiagnostics
import com.howmuch.app.service.ListenerHealthScheduler
import com.howmuch.app.service.NotificationHubManager
import com.howmuch.app.service.SummaryAlarmScheduler
import com.howmuch.app.service.TransactionIngestionCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import com.howmuch.app.domain.engine.*
import com.howmuch.app.data.local.TimeChange
import com.howmuch.app.data.local.Schedule
import com.howmuch.app.data.local.ScheduleSeries
import com.howmuch.app.data.local.HowMuchDatabase
import com.howmuch.app.data.local.statsRevision
import com.howmuch.app.data.local.trends
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOn
import com.howmuch.app.domain.engine.*
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import javax.inject.Inject

sealed class BillImportPreviewUiResult {
    data class Success(
        val preview: ReconciliationPreview,
        val report: BillParseReport
    ) : BillImportPreviewUiResult()

    data class PasswordRequired(
        val isPdf: Boolean,
        val isWrongPassword: Boolean,
        val fileName: String
    ) : BillImportPreviewUiResult()

    data class Error(
        val message: String,
        val diagnostics: List<String> = emptyList()
    ) : BillImportPreviewUiResult()
}

data class MainUiState(
    val settings: AppSettings = AppSettings(),
    val accounts: List<AccountEntity> = emptyList(),
    val categories: List<CategoryEntity> = emptyList(),
    val tags: List<TagEntity> = emptyList(),
    val txTagMap: Map<String, List<String>> = emptyMap(),
    val transactions: List<TransactionEntity> = emptyList(),
    val rawEvents: List<RawEventEntity> = emptyList(),
    val budgets: List<BudgetEntity> = emptyList(),
    val parseRules: List<ParseRuleEntity> = emptyList(),
    val calibrationLogs: List<BalanceCalibrationLogEntity> = emptyList(),
    val cycleOffset: Int = 0,
    val cycleStats: CycleStats? = null,
    val homeCycleStats: CycleStats? = null,
    val homeBudgetProgresses: List<BudgetProgress> = emptyList(),
    val trends:List<Pair<Triple<String,Long,Long>,Triple<String,Long,Long>>> = emptyList(),
    val cashStats: CycleStats? = null,
    val revision:Long = -1,
    val refunds:Map<String,Long> = emptyMap(),
    val budgetProgresses: List<BudgetProgress> = emptyList(),
    val pendingUncategorizedCount: Int = 0,
    val pendingReviewCount: Int = 0,
    val duplicateSuspects: List<DuplicateSuspectGroup> = emptyList(),
    val diagnostics: ListenerDiagnosticState = ListenerDiagnosticState(),
    val hideAmounts: Boolean = false
)

@HiltViewModel
class MainViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val database:HowMuchDatabase,
    private val store: RoomAccountingStore,
    private val preferencesRepository: AppPreferencesRepository,
    private val accountingEngine: AccountingEngine,
    private val fusionEngine: DeduplicationFusionEngine,
    private val localClassifier: LocalRuleCategoryClassifier,
    private val llmClassifier: LlmCategoryClassifier,
    private val parserEngine: RuleParserEngine,
    private val billImportReconciler: BillImportReconciler,
    private val restoreGuard: com.howmuch.app.data.repository.RestoreGuard,
    val managedBackups: com.howmuch.app.service.ManagedBackups,
    private val backupProvider: LocalEncryptedBackupProvider,
    private val notificationHubManager: NotificationHubManager,
    private val summaryAlarmScheduler: SummaryAlarmScheduler,
    private val listenerHealthScheduler: ListenerHealthScheduler,
    private val listenerDiagnostics: ListenerDiagnostics,
    private val sessionPrivacyState: com.howmuch.app.ui.security.SessionPrivacyState
) : ViewModel() {

    val timeline = database.timeline()
    private val batchSupplementRunner = BatchSupplementRunner(store, timeline, fusionEngine)
    suspend fun fetch(id:String) = store.getTransactionById(id)
    suspend fun attachedPlan(txId: String): Schedule? = withContext(Dispatchers.IO) { store.attachedPlan(txId) }
    private val editor=TimeEditor(store,timeline,accountingEngine)
    var undoPreview by androidx.compose.runtime.mutableStateOf<UndoTimes?>(null)
        private set
    data class UndoTimes(val proposed:Map<TransactionEntity,BookTime>, val records:List<TimeChange>,val conflicts:Int)

    fun feedback(action:suspend ()->String) {
        viewModelScope.launch {
            val text=try { action() }
            catch(e:kotlinx.coroutines.CancellationException) { throw e }
            catch(e:IllegalArgumentException) { e.message?:"数据无效，已回滚" }
            catch(_:Exception) { "账本已变化或存在冲突，请刷新核对。未修改账本。" }
            if(text.isNotBlank()) android.widget.Toast.makeText(appContext,text,android.widget.Toast.LENGTH_LONG).show()
        }
    }
    fun impact(tx:TransactionEntity,time:BookTime):String {
        val after=runCatching { tx.retime(time) }.getOrElse { return it.message.orEmpty() }
        if(after.fundsAt!=null) return "保留资金日期和原始凭据，重算消费归属与预算"
        val logs=uiState.value.calibrationLogs
        val info=tx.postings().mapNotNull { entry ->
            val accountLogs=logs.filter { it.accountId==entry.accountId }
            if(time.dayOnly && accountLogs.any { it.occurredAt.ledgerDate()==time.ms.ledgerDate() }) return "同日有余额校准，请选实际时间"
            val before=accountLogs.filter { it.occurredAt>=entry.occurredAt || tx.coverage=="BEFORE:"+it.id }.minByOrNull { it.occurredAt }?.takeUnless { tx.coverage=="AFTER:"+it.id }
            val following=accountLogs.filter { it.occurredAt>=time.ms }.minByOrNull { it.occurredAt }
            if(before==following) return@mapNotNull null
            val delta=(if(following==null) entry.deltaCents else 0L)-(if(before==null) entry.deltaCents else 0L)
            val name=uiState.value.accounts.find { it.id==entry.accountId }?.name.orEmpty()
            "$name 跨校准，余额变动 ${AmountFormatter.formatCentsPlain(delta)}，同步重算差额"
        }
        return info.joinToString(" · ").ifBlank { "资金时间同步调整，重新计算账期与预算" }
    }

    fun moveTimes(items:Map<TransactionEntity,BookTime>)=feedback { "已修改 ${editor.apply(items)} 笔" }
    fun previewUndoTimes()=feedback {
        val records=timeline.last()
        val changes=linkedMapOf<TransactionEntity,BookTime>()
        val safe=records.filter {
            val after=Json.decodeFromString<TransactionEntity>(it.afterJson)
            if(store.getTransactionById(after.id)!=after) false else {
                changes[after]=Json.decodeFromString<TransactionEntity>(it.beforeJson).bookTime()
                true
            }
        }
        if(safe.isEmpty()) "没有可安全撤销的批次，已保护后续修改"
        else { undoPreview=UndoTimes(changes,safe,records.size-safe.size); "" }
    }
    fun finishUndo(accept:Boolean) {
        val preview=undoPreview?:return
        undoPreview=null
        if(accept) feedback { "已撤销 ${editor.apply(preview.proposed,preview.records)} 笔" }
    }

    val plans=timeline.watch().stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),emptyList())
    val series=timeline.watchSeries().stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),emptyList())
    private val planActions=PlanActions(store,timeline,accountingEngine,fusionEngine) {
        preferencesRepository.current().activeAutoTagId
    }

    fun changePlan(plan:Schedule,expected:ScheduleSeries?,action:String,time:BookTime?=null,
                   cents:Long?=null,preview:List<Long> = emptyList())=feedback {
        planActions.changePlan(plan,expected,action,time,cents,preview)
        "计划已更新"
    }
    suspend fun suggestions(plan:Schedule,entire:Boolean=false)=planActions.suggestions(plan,entire)
    fun resolve(
        plan: Schedule,
        match: TransactionEntity? = null,
        action: String = "link",
        companion: TransactionEntity? = null,
        allowFxDifference: Boolean = false,
        expectedCandidateIds: List<String>? = null
    ) = feedback {
        planActions.resolve(plan, match, action, companion, allowFxDifference, expectedCandidateIds)
        "计划已更新"
    }

    val lastOperation = store.undoToken().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    fun undo(token: String) {
        viewModelScope.launch {
            val message = runCatching {
                store.undo(token).forEach { notificationHubManager.cancelTransactionNotification(it) }
                "已撤销最近一次账务操作"
            }.getOrElse { it.message ?: "未撤销，请核对账本" }
            android.widget.Toast.makeText(appContext, message, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    private val cycleOffsetFlow = MutableStateFlow(0)

    fun toggleHideAmounts() {
        sessionPrivacyState.toggle()
    }

    private val coreCollectionsFlow = combine(
        preferencesRepository.settings,
        store.observeAccounts(),
        store.observeCategories(),
        store.observeTags(),
        store.observeTagCrossRefs().map { rows -> rows.groupBy({it.transactionId},{it.tagId}) }
    ) { settings, accounts, categories, tags, tagRefs ->
        CoreTuple(settings, accounts, categories, tags, tagRefs)
    }

    private val reviewIndex = com.howmuch.app.domain.engine.DuplicateReviewIndex()
    private val duplicateFlow = combine(
        database.invalidationTracker.createFlow("transactions","proof_index").conflate()
            .map { com.howmuch.app.data.local.collectSuspectCandidates(timeline) },
        preferencesRepository.settings.map { it.dismissedDuplicatePairs }.distinctUntilChanged()
    ) { candidates, dismissed -> reviewIndex.update(candidates, dismissed) }.flowOn(Dispatchers.IO)

    private val activityFlow = combine(
        store.observeRawEvents(), store.observeParseRules(), store.observeCalibrationLogs()
    ) { events, rules, logs -> Triple(events,rules,logs) }

    private suspend fun snapshot(day:Int,offset:Int): MainUiState {
        val before = database.openHelper.readableDatabase.statsRevision()
        val cycle = BudgetCycleCalculator.cycleForOffset(day, offset)
        val homeCycle = BudgetCycleCalculator.cycleForOffset(day, 0)
        val recentStart = homeCycle.startMs - 100L*86400000
        val trendStart = cycle.startMs
        val refundRows=timeline.refundRows()
        val extra = if (trendStart < recentStart) timeline.range(trendStart,minOf(cycle.endMs,recentStart-1)) else emptyList()
        val transactions = (timeline.latest()+extra+timeline.range(recentStart,Long.MAX_VALUE)+refundRows)
            .distinctBy { it.id }.sortedByDescending { it.occurredAt }
        val stats = accountingEngine.computeCycleStats(cycle,transactions)
        val cashStats = accountingEngine.computeCycleStats(cycle,transactions.map { t -> t.fundsAt?.let { t.copy(occurredAt=it) } ?: t })
        val progresses = accountingEngine.computeBudgetProgress(cycle, stats)
        val homeStats = if (offset == 0) stats else accountingEngine.computeCycleStats(homeCycle, transactions)
        val homeProgresses = if (offset == 0) progresses else accountingEngine.computeBudgetProgress(homeCycle, homeStats)
        val uncatCount = timeline.unclassified(listOf(SeedData.CAT_EXPENSE_UNCATEGORIZED,SeedData.CAT_INCOME_UNCATEGORIZED))
        return MainUiState(
            transactions = transactions,
            cashStats = cashStats,
            trends=database.trends(day,offset,refundRows),
            revision = before,
            refunds = com.howmuch.app.domain.engine.refundAllocations(transactions),
            cycleOffset = offset,
            cycleStats = stats,
            homeCycleStats = homeStats,
            homeBudgetProgresses = homeProgresses,
            budgetProgresses = progresses,
            pendingUncategorizedCount = uncatCount,
            pendingReviewCount = timeline.pendingCount()
        )
    }

    private val totalsFlow = combine(
        database.invalidationTracker.createFlow("transactions","budgets","accounts","categories").conflate(),
        preferencesRepository.settings.map { it.budgetCycleStartDay }.distinctUntilChanged(),
        cycleOffsetFlow
    ) { _,day,offset ->
        var result = snapshot(day,offset)
        while (result.revision != database.openHelper.readableDatabase.statsRevision()) {
            kotlinx.coroutines.yield()
            result = snapshot(day,offset)
        }
        result
    }.flowOn(Dispatchers.IO)

    val uiState: StateFlow<MainUiState> = combine(
        totalsFlow, coreCollectionsFlow, activityFlow, duplicateFlow, store.observeBudgets()
    ) { state, core, activity, suspects, budgets ->
        state.copy(settings=core.settings,accounts=core.accounts,categories=core.categories,
            tags=core.tags,txTagMap=core.tagRefs,rawEvents=activity.first,parseRules=activity.second,
            calibrationLogs=activity.third,duplicateSuspects=suspects,budgets=budgets)
    }.flowOn(Dispatchers.Default)
        .combine(listenerDiagnostics.state) { state, diag -> state.copy(diagnostics = diag) }
        .combine(sessionPrivacyState.hideAmounts) { state, hidden -> state.copy(hideAmounts = hidden) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = MainUiState()
        )

    private data class CoreTuple(
        val settings: AppSettings,
        val accounts: List<AccountEntity>,
        val categories: List<CategoryEntity>,
        val tags: List<TagEntity>,
        val tagRefs: Map<String,List<String>>
    )

    suspend fun overview(state:MainUiState,cash:Boolean,hide:Boolean) = withContext(Dispatchers.IO) {
        database.overviewText(state,cash,hide)
    }

    fun setCycleOffset(offset: Int) {
        cycleOffsetFlow.value = offset
    }

    fun addManualTransaction(
        type: TransactionType,
        title: String,
        originalAmountCents: Long,
        originalCurrency: String,
        exchangeRate: Double,
        accountId: String,
        targetAccountId: String?,
        categoryId: String?,
        tagIds: List<String>,
        userNote: String,
        occurredAt: Long = System.currentTimeMillis(), dayOnly:Boolean=false
    ) {
        feedback {
            store.atomic {
            val now = System.currentTimeMillis()
            val baseCents = if (originalCurrency.equals("CNY", true)) {
                originalAmountCents
            } else {
                kotlin.math.round(originalAmountCents * exchangeRate).toLong().coerceAtLeast(1L)
            }
            val cleanTitle = title.trim().ifBlank {
                when (type) {
                    TransactionType.TRANSFER -> "内部转账"
                    TransactionType.REFUND -> "手动退款"
                    else -> store.getCategoryById(categoryId ?: "")?.name ?: type.label
                }
            }
            if (type == TransactionType.TRANSFER && (targetAccountId.isNullOrBlank() || accountId == targetAccountId)) return@atomic
            if (baseCents <= 0L) return@atomic
            val acc = store.getAccountById(accountId)
            val targetAcc = targetAccountId?.let { store.getAccountById(it) }
            val autoNote = buildString {
                append("来源: 手动记账")
                if (type == TransactionType.TRANSFER && acc != null && targetAcc != null) {
                    append(" | ${acc.name} → ${targetAcc.name}")
                }
                if (!originalCurrency.equals("CNY", true)) {
                    append(" | 原币种: ${AmountFormatter.formatCentsPlain(originalAmountCents, originalCurrency)}")
                }
            }
            val tx = TransactionEntity(
                id = UUID.randomUUID().toString(),
                type = type,
                transferSubType = if (type == TransactionType.TRANSFER) {
                    if (targetAcc?.type == AccountType.CREDIT_CARD) TransferSubType.CREDIT_CARD_REPAY else TransferSubType.GENERAL_TRANSFER
                } else null,
                status = TransactionStatus.BOOKED,
                title = cleanTitle,
                originalAmountCents = originalAmountCents,
                originalCurrency = originalCurrency.uppercase(),
                exchangeRate = exchangeRate,
                baseAmountCents = baseCents,
                accountId = accountId,
                targetAccountId = if (type == TransactionType.TRANSFER) targetAccountId else null,
                categoryId = if (type == TransactionType.TRANSFER) null else categoryId,
                merchant = cleanTitle,
                userNote = userNote.trim(),
                autoNote = autoNote,
                confidence = 100,
                occurredAt = occurredAt,dateOnly=dayOnly,
                mergedSources = DataSource.MANUAL.name,
                createdAt = now,
                updatedAt = now
            )
            if(tx.bookTime().future()) {
                store.savePlan(Schedule(tx.id,tx.occurredAt,Json.encodeToString(tx),Json.encodeToString(tagIds)))
                return@atomic
            }
            require(!dayOnly || store.getCalibrationLogs().none { it.accountId in listOf(accountId,targetAccountId) &&
                it.occurredAt.ledgerDate()==occurredAt.ledgerDate() }) { "当天有校准，请选实际时分" }
            store.upsertTransaction(tx)
            accountingEngine.applyBalanceEffect(tx)
            if (tx.type == TransactionType.REFUND) {
                accountingEngine.findAndLinkRefundTarget(tx)
            }
            val settings = preferencesRepository.current()
            val finalTags = (tagIds + listOfNotNull(settings.activeAutoTagId)).distinct()
            store.setTransactionTags(tx.id, finalTags)
            }
            ""
        }
    }

    suspend fun updateTransactionDetails(
        txId: String,
        newType: TransactionType,
        newTitle: String,
        newCategoryId: String?,
        newAccountId: String,
        newTargetAccountId: String?,
        newUserNote: String,
        newTagIds: List<String>,
        learnMerchant: Boolean,
        expectedVersion: Long,
        newAmountCents: Long? = null,
        time: BookTime? = null
    ): TransactionSaveResult {
        val result = executeSafeTransactionSave(
            store = store,
            accountingEngine = accountingEngine,
            txId = txId,
            newType = newType,
            newTitle = newTitle,
            newCategoryId = newCategoryId,
            newAccountId = newAccountId,
            newTargetAccountId = newTargetAccountId,
            newUserNote = newUserNote,
            newTagIds = newTagIds,
            learnMerchant = learnMerchant,
            expectedVersion = expectedVersion,
            newAmountCents = newAmountCents,
            time = time,
            checkLinks = { timed -> editor.checkLinks(timed, emptyMap()) },
            onLearnMerchant = { merchant, type, catId -> localClassifier.learnMerchantMapping(merchant, type, catId) }
        )
        if (result is TransactionSaveResult.Success && result.wasPending) {
            notificationHubManager.cancelTransactionNotification(result.updated.id)
        }
        return result
    }

    suspend fun ledgerRevision()=withContext(Dispatchers.IO) { database.openHelper.readableDatabase.statsRevision() }
    val merchantRules = database.merchantCategoryRuleDao().watchRules()

    suspend fun merchantRows()=timeline.merchantRows(SeedData.CAT_EXPENSE_UNCATEGORIZED,SeedData.CAT_INCOME_UNCATEGORIZED)

    fun changeMerchantRule(rule:com.howmuch.app.data.local.entity.MerchantCategoryRuleEntity,category:String?,disable:Boolean) = feedback {
        store.atomic {
            check(store.historicalMerchantRule(rule.merchantKeyword,rule.transactionType)==rule)
            if(category!=null) check(store.getCategoryById(category)?.let {
                it.type==rule.transactionType && it.deletedAt==null && !it.isUncategorized }==true)
            val now=System.currentTimeMillis()
            store.upsertMerchantRule(rule.copy(categoryId=category?:rule.categoryId,updatedAt=now,
                syncVersion=rule.syncVersion+1,deletedAt=if(disable) now else null))
        }
        "规则已更新，可撤销"
    }

    fun applyMerchantRows(
        preview: List<MerchantChange>,
        learn: Boolean,
        revision: Long,
        expectedRules: List<com.howmuch.app.data.local.entity.MerchantCategoryRuleEntity>? = null
    ) = feedback {
        store.atomic {
            check(preview.isNotEmpty() && database.openHelper.readableDatabase.statsRevision() == revision)
            if (expectedRules != null) {
                val activeCatIds = store.getCategories()
                    .filter { it.deletedAt == null && !it.isUncategorized }
                    .map { it.id }
                    .toSet()
                val liveRules = store.getMerchantRules().filter { it.categoryId in activeCatIds }
                val liveRows = timeline.merchantRows(
                    SeedData.CAT_EXPENSE_UNCATEGORIZED,
                    SeedData.CAT_INCOME_UNCATEGORIZED
                )
                check(backfill(liveRows, liveRules) == preview) { "商户规则或待分类记录已变化，请重新试算" }
            }
            val categories=preview.map { it.category }.distinct().associateWith { store.getCategoryById(it) }
            val loaded=preview.map { it.row.id }.chunked(400).flatMap { timeline.load(it) }.associateBy { it.id }
            for ((row,category) in preview) {
                val tx=loaded.getValue(row.id)
                val expected=if(row.type==TransactionType.INCOME) SeedData.CAT_INCOME_UNCATEGORIZED else SeedData.CAT_EXPENSE_UNCATEGORIZED
                check(tx.deletedAt==null && tx.syncVersion==row.syncVersion && tx.status==TransactionStatus.BOOKED && tx.type==row.type &&
                    tx.categoryId==expected && tx.merchant==row.merchant && tx.title==row.title &&
                    categories[category]?.let { it.type==row.type && it.deletedAt==null && !it.isUncategorized }==true)
                store.upsertTransaction(tx.copy(categoryId=category,userConfirmed=true,
                    updatedAt=System.currentTimeMillis(),syncVersion=tx.syncVersion+1))
            }
            if(learn) {
                val first=preview.first()
                val name=requireNotNull(first.row.merchant).trim()
                check(canLearn(name) && preview.all { it.row.type==first.row.type && it.row.merchant?.trim()==name && it.category==first.category })
                localClassifier.learnMerchantMapping(name,first.row.type,first.category)
            }
        }
        "已归类 "+preview.size+" 笔，可整批撤销"
    }

    fun batchCategorize(txIds: List<String>, categoryId: String, learnMerchants: Boolean = false) {
        viewModelScope.launch {
            store.atomic {
            val now = System.currentTimeMillis()
            for (id in txIds) {
                val tx = store.getTransactionById(id) ?: continue
                if (tx.status != TransactionStatus.BOOKED || tx.deletedAt != null ||
                    tx.type != TransactionType.EXPENSE || tx.categoryId != SeedData.CAT_EXPENSE_UNCATEGORIZED) continue
                store.upsertTransaction(
                    tx.copy(
                        categoryId = categoryId,
                        userConfirmed = true,
                        status = TransactionStatus.BOOKED,
                        updatedAt = now,
                        syncVersion = tx.syncVersion + 1
                    )
                )
                if (learnMerchants && !tx.merchant.isNullOrBlank()) {
                    localClassifier.learnMerchantMapping(tx.merchant, tx.type, categoryId)
                }
            }
            }
        }
    }

    fun batchCategorizeSelected(txIds: List<String>, categoryId: String) {
        feedback {
            var updated = 0
            var skipped = 0
            store.atomic {
                val now = System.currentTimeMillis()
                val category = store.getCategoryById(categoryId)
                for (id in txIds.distinct()) {
                    val tx = store.getTransactionById(id)
                    val expectedCatType = if (tx?.type == TransactionType.INCOME) TransactionType.INCOME else TransactionType.EXPENSE
                    if (tx == null || tx.deletedAt != null || tx.status != TransactionStatus.BOOKED ||
                        tx.type == TransactionType.TRANSFER || category == null || category.type != expectedCatType
                    ) {
                        skipped++
                        continue
                    }
                    store.upsertTransaction(
                        tx.copy(
                            categoryId = categoryId,
                            userConfirmed = true,
                            updatedAt = now,
                            syncVersion = tx.syncVersion + 1
                        )
                    )
                    updated++
                }
            }
            "已归类 $updated 笔" + if (skipped > 0) "（跳过 $skipped 笔不适用记录）" else ""
        }
    }

    suspend fun confirmPendingWithAccount(
        txId: String,
        accountId: String,
        targetAccountId: String? = null
    ): Boolean = runCatching {
        accountingEngine.confirmIndependent(txId, accountId, targetAccountId)
        notificationHubManager.cancelTransactionNotification(txId)
        true
    }.getOrDefault(false)

    suspend fun previewMerge(
        primary: TransactionEntity,
        duplicate: TransactionEntity,
        chosen: Boolean
    ): MergeImpactPreview = MainViewModelReconcileHelper.previewForPair(
        store = store,
        primary = primary,
        duplicate = duplicate,
        chosen = chosen,
        accounts = uiState.value.accounts,
        calibrationLogs = uiState.value.calibrationLogs
    )

    suspend fun mergeTransactionsWithResult(
        primaryId: String,
        secondaryId: String,
        preview: MergeImpactPreview? = null
    ): MergeExecutionResult = MainViewModelReconcileHelper.mergeWithResult(
        store = store,
        fusionEngine = fusionEngine,
        primaryId = primaryId,
        secondaryId = secondaryId,
        preview = preview
    )

    suspend fun batchOptions(groups: List<DuplicateSuspectGroup>) = withContext(Dispatchers.IO) {
        batchSupplementRunner.computeOptions(groups)
    }

    suspend fun supplement(selected: List<Pair<DuplicateSuspectGroup, BatchMatch>>): BatchMergeReport =
        withContext(Dispatchers.IO) {
            batchSupplementRunner.supplement(selected, preferencesRepository.current().dismissedDuplicatePairs)
        }

    fun assignRefund(tx: TransactionEntity, originalId: String?) {
        viewModelScope.launch {
            val message = runCatching {
                accountingEngine.assignRefund(tx.id, tx.syncVersion, originalId)
                "已更新退款归属，账户余额不变"
            }.getOrElse { "流水已更新或超出可退款余额，请核实" }
            android.widget.Toast.makeText(appContext,message,android.widget.Toast.LENGTH_LONG).show()
        }
    }

    suspend fun confirmPendingTransactionChecked(txId: String, expectedVersion: Long? = null): ActionFeedback = try {
        val result = accountingEngine.changeTransactionStatusChecked(
            txId = txId,
            newStatus = TransactionStatus.BOOKED,
            expectedVersion = expectedVersion,
            expectedStatus = if (expectedVersion != null) TransactionStatus.PENDING_REVIEW else null
        )
        when (result.kind) {
            StatusChangeKind.UPDATED -> {
                notificationHubManager.cancelTransactionNotification(txId)
                ActionFeedback(true, "已确认入账")
            }
            StatusChangeKind.UNCHANGED -> ActionFeedback(true, "已处于入账状态")
            else -> ActionFeedback(false, result.message)
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: IllegalArgumentException) {
        ActionFeedback(false, e.message ?: "无法入账，请核对流水")
    } catch (_: Exception) {
        ActionFeedback(false, "入账失败，账本未修改")
    }

    suspend fun ignoreTransactionChecked(txId: String, expectedVersion: Long? = null): ActionFeedback = try {
        val result = accountingEngine.changeTransactionStatusChecked(
            txId = txId,
            newStatus = TransactionStatus.IGNORED,
            expectedVersion = expectedVersion
        )
        when (result.kind) {
            StatusChangeKind.UPDATED, StatusChangeKind.UNCHANGED -> {
                notificationHubManager.cancelTransactionNotification(txId)
                ActionFeedback(true, "已忽略")
            }
            else -> ActionFeedback(false, result.message)
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: IllegalArgumentException) {
        ActionFeedback(false, e.message ?: "无法忽略，请核对流水")
    } catch (_: Exception) {
        ActionFeedback(false, "忽略失败，账本未修改")
    }

    suspend fun deleteTransactionChecked(txId: String, expectedVersion: Long? = null): ActionFeedback = try {
        val deleted = accountingEngine.softDeleteTransaction(txId, expectedVersion)
        if (deleted) {
            notificationHubManager.cancelTransactionNotification(txId)
            ActionFeedback(true, "已删除")
        } else {
            ActionFeedback(false, "流水已不存在，请刷新")
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: IllegalArgumentException) {
        ActionFeedback(false, e.message ?: "无法删除")
    } catch (_: Exception) {
        ActionFeedback(false, "删除失败，账本未修改")
    }

    suspend fun splitMergedTransactionChecked(txId: String, expectedVersion: Long? = null): ActionFeedback = try {
        val created = fusionEngine.splitMergedTransaction(txId, expectedVersion)
        if (created.isEmpty()) {
            ActionFeedback(false, "当前流水不符合拆分条件（需非转账且含至少 2 份凭据）")
        } else {
            ActionFeedback(true, "已拆出待核对凭据")
        }
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: IllegalArgumentException) {
        ActionFeedback(false, e.message ?: "无法拆分")
    } catch (_: Exception) {
        ActionFeedback(false, "拆分失败，账本未修改")
    }

    fun confirmPendingTransaction(txId: String) = feedback {
        confirmPendingTransactionChecked(txId).message
    }

    fun ignoreTransaction(txId: String) = feedback {
        ignoreTransactionChecked(txId).message
    }

    fun deleteTransaction(txId: String) = feedback {
        deleteTransactionChecked(txId).message
    }

    fun splitMergedTransaction(txId: String) = feedback {
        splitMergedTransactionChecked(txId).message
    }

    fun mergeTransactionsManually(primaryId: String, secondaryId: String) {
        viewModelScope.launch {
            val result = mergeTransactionsWithResult(primaryId, secondaryId)
            android.widget.Toast.makeText(appContext, result.message, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    fun mergeDuplicateGroup(group: DuplicateSuspectGroup) =
        mergeTransactionsManually(group.primary.id, group.duplicate.id)

    fun dismissDuplicateGroup(pairKey: String) {
        viewModelScope.launch {
            store.atomic {
                val parts = pairKey.split("|")
                if (parts.size != 2) return@atomic
                val a = store.getTransactionById(parts.first()) ?: return@atomic
                val b = store.getTransactionById(parts.last()) ?: return@atomic
                store.upsertTransaction(DuplicateDetector.keepBoth(a,b))
            }
        }
    }

    suspend fun getRawEventsForTransaction(txId: String): List<RawEventEntity> =
        store.getRawEventsForTransaction(txId)

    fun upsertAccount(account: AccountEntity) {
        feedback {
            store.atomic {
                val current = store.getAccountById(account.id)
                if (current != null && current.syncVersion != account.syncVersion) {
                    return@atomic "账户已变动，请重新打开核对"
                }
                if (current != null && current.balanceCents != account.balanceCents) {
                    accountingEngine.calibrateBalance(account.id, account.balanceCents, DataSource.MANUAL, null, System.currentTimeMillis())
                }
                store.upsertAccount(account.copy(updatedAt = System.currentTimeMillis(), syncVersion = account.syncVersion + 1))
                ""
            }
        }
    }

    fun repayCreditCard(fromAccountId: String, creditCardId: String, amountCents: Long, note: String) {
        addManualTransaction(
            type = TransactionType.TRANSFER,
            title = "信用卡还款",
            originalAmountCents = amountCents,
            originalCurrency = "CNY",
            exchangeRate = 1.0,
            accountId = fromAccountId,
            targetAccountId = creditCardId,
            categoryId = null,
            tagIds = emptyList(),
            userNote = note
        )
    }

    fun resolveCalibrationLog(log: BalanceCalibrationLogEntity) {
        viewModelScope.launch {
            store.atomic {
            val latest = store.getCalibrationLogs().find { it.id == log.id } ?: return@atomic
            store.upsertCalibrationLog(latest.copy(resolved = true, updatedAt = System.currentTimeMillis()))
            }
        }
    }

    fun upsertCategory(name: String, type: TransactionType, colorHex: String) {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            store.upsertCategory(
                CategoryEntity(
                    id = UUID.randomUUID().toString(),
                    name = name.trim(),
                    type = type,
                    colorHex = colorHex,
                    sortOrder = 50,
                    createdAt = now,
                    updatedAt = now
                )
            )
        }
    }

    fun deleteCategory(category: CategoryEntity) {
        if (category.isSystem) return
        viewModelScope.launch {
            store.upsertCategory(category.copy(deletedAt = System.currentTimeMillis()))
        }
    }

    fun addTag(name: String) {
        val clean = name.trim().removePrefix("#")
        if (clean.isBlank()) return
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            store.upsertTag(
                TagEntity(
                    id = UUID.randomUUID().toString(),
                    name = clean,
                    createdAt = now,
                    updatedAt = now
                )
            )
        }
    }

    fun setActiveAutoTag(tagId: String?) {
        viewModelScope.launch {
            preferencesRepository.setActiveAutoTagId(tagId)
        }
    }

    fun upsertBudget(budget: BudgetEntity) {
        viewModelScope.launch {
            store.upsertBudget(budget.copy(updatedAt = System.currentTimeMillis(), syncVersion = budget.syncVersion + 1))
        }
    }

    fun deleteBudget(budget: BudgetEntity) {
        viewModelScope.launch {
            store.upsertBudget(budget.copy(deletedAt = System.currentTimeMillis()))
        }
    }

    fun setLedgerDefault(period: String) {
        viewModelScope.launch { preferencesRepository.setLedgerDefault(period) }
    }

    fun setBudgetCycleStartDay(day: Int) {
        viewModelScope.launch {
            preferencesRepository.setBudgetCycleStartDay(day)
        }
    }

    fun setNotificationMode(mode: NotificationMode) {
        viewModelScope.launch {
            preferencesRepository.setNotificationMode(mode)
            summaryAlarmScheduler.scheduleNext()
        }
    }

    fun updateHybridSettings(
        thresholdCents: Long? = null,
        notifyLarge: Boolean? = null,
        notifyIncome: Boolean? = null,
        notifyLowConf: Boolean? = null,
        notifyBudget: Boolean? = null
    ) {
        viewModelScope.launch {
            preferencesRepository.updateHybridSettings(
                thresholdCents = thresholdCents,
                notifyLarge = notifyLarge,
                notifyIncome = notifyIncome,
                notifyLowConf = notifyLowConf,
                notifyBudget = notifyBudget
            )
        }
    }

    fun updatePeriodicSettings(
        timeEnabled: Boolean? = null,
        times: List<String>? = null,
        countEnabled: Boolean? = null,
        countThreshold: Int? = null
    ) {
        viewModelScope.launch {
            preferencesRepository.updatePeriodicSettings(timeEnabled, times, countEnabled, countThreshold)
            summaryAlarmScheduler.scheduleNext()
        }
    }

    fun updateMergeWindows(debounceSeconds: Int, backfillMinutes: Int) {
        viewModelScope.launch {
            preferencesRepository.updateMergeWindows(debounceSeconds, backfillMinutes)
        }
    }

    fun updateCancelNotify(
        icbc: Boolean? = null,
        cmb: Boolean? = null,
        unionPay: Boolean? = null,
        alipay: Boolean? = null,
        sms: Boolean? = null,
        wechat: Boolean? = null
    ) {
        viewModelScope.launch {
            preferencesRepository.updateCancelNotify(icbc, cmb, unionPay, alipay, sms, wechat)
        }
    }

    fun triggerSummaryNow(onDone: (Boolean) -> Unit) {
        viewModelScope.launch {
            val sent = notificationHubManager.sendPeriodicSummaryNow()
            onDone(sent)
        }
    }

    fun setAccessibilityEnabledByUser(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setAccessibilityEnabledByUser(enabled)
        }
    }

    fun toggleKeepAlive(context: Context, enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setKeepAliveServiceEnabled(enabled)
            if (enabled) KeepAliveForegroundService.start(context)
            else KeepAliveForegroundService.stop(context)
        }
    }

    fun setDebugCaptureAllNotifications(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setDebugCaptureAllNotifications(enabled)
        }
    }

    fun setCustomMonitoredPackages(packages: Set<String>) {
        viewModelScope.launch {
            preferencesRepository.setCustomMonitoredPackages(packages)
        }
    }

    fun calibrateInvestmentEquity(accountId: String, newEquityCents: Long, note: String) {
        viewModelScope.launch {
            accountingEngine.calibrateInvestmentEquity(accountId, newEquityCents, note)
        }
    }

    fun setHealthCheckIntervalMinutes(minutes: Int) {
        viewModelScope.launch {
            preferencesRepository.setHealthCheckIntervalMinutes(minutes)
            listenerHealthScheduler.syncSchedule()
        }
    }

    fun setNotifyOnListenerDisconnect(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepository.setNotifyOnListenerDisconnect(enabled)
            if (!enabled) {
                notificationHubManager.cancelListenerDisconnectedAlert()
            }
        }
    }

    fun deleteRawEvent(id: String) {
        viewModelScope.launch {
            store.deleteRawEventById(id)
        }
    }

    fun clearUnlinkedRawEvents() {
        viewModelScope.launch {
            store.deleteUnlinkedRawEvents()
        }
    }

    fun clearAllRawEvents() {
        viewModelScope.launch {
            store.deleteAllRawEvents()
        }
    }

    private fun resolveSourceFromPackage(packageName: String): DataSource = when {
        packageName == "com.icbc" || packageName.startsWith("com.icbc.") -> DataSource.ICBC_APP
        packageName == "cmb.pb" || packageName.startsWith("cmb.") || packageName.contains("cmbchina") -> DataSource.CMB_APP
        packageName == "com.tencent.mm" -> DataSource.WECHAT_NOTIFY
        packageName == "com.eg.android.AlipayGphone" -> DataSource.ALIPAY_NOTIFY
        packageName == "com.unionpay" || packageName.startsWith("com.unionpay.") -> DataSource.UNIONPAY_NOTIFY
        packageName == "sms" -> DataSource.GENERIC_BANK_SMS
        else -> DataSource.GENERIC_BANK_NOTIFY
    }

    fun testParseInSandbox(packageName: String, title: String, content: String): RuleTestResult {
        val source = resolveSourceFromPackage(packageName)
        return parserEngine.parseWithDiagnostics(
            RawEventInput(source, packageName, title, content),
            uiState.value.parseRules
        )
    }

    fun bookRawEventManually(
        rawEvent: RawEventEntity,
        type: TransactionType,
        title: String,
        amountCents: Long,
        accountId: String,
        onDone: () -> Unit = {}
    ) {
        viewModelScope.launch {
            store.atomic {
            if (amountCents <= 0L || type == TransactionType.TRANSFER || rawEvent.transactionId != null) return@atomic
            val now = System.currentTimeMillis()
            val cleanTitle = title.trim().ifBlank { rawEvent.rawTitle.ifBlank { type.label } }
            val catId = when (type) {
                TransactionType.TRANSFER -> null
                TransactionType.REFUND -> SeedData.CAT_EXPENSE_UNCATEGORIZED
                else -> localClassifier.classify(cleanTitle, rawEvent.rawContent, type, amountCents).categoryId
            }
            val txId = "inbox-" + rawEvent.id
            if (store.getTransactionById(txId) != null) return@atomic
            val tx = TransactionEntity(
                id = txId,
                type = type,
                status = TransactionStatus.BOOKED,
                title = cleanTitle,
                originalAmountCents = amountCents,
                originalCurrency = "CNY",
                exchangeRate = 1.0,
                baseAmountCents = amountCents,
                accountId = accountId,
                categoryId = catId,
                merchant = cleanTitle,
                autoNote = "来源: 通知收件箱手动转记 [${rawEvent.packageName}]".take(240),
                confidence = 100,
                occurredAt = rawEvent.occurredAt,
                mergedSources = rawEvent.source.name,
                createdAt = now,
                updatedAt = now
            )
            store.upsertTransaction(tx)
            accountingEngine.applyBalanceEffect(tx)
            store.upsertRawEvent(
                rawEvent.copy(
                    transactionId = txId,
                    isMerged = true,
                    ignoreReason = "已手动转记账",
                    updatedAt = now,
                    syncVersion = rawEvent.syncVersion + 1
                )
            )
            onDone()
            }
        }
    }

    fun upsertParseRule(rule: ParseRuleEntity) {
        viewModelScope.launch {
            store.upsertParseRule(rule.copy(updatedAt = System.currentTimeMillis(), syncVersion = rule.syncVersion + 1))
        }
    }

    suspend fun previewBillImport(
        bytes: ByteArray,
        fileName: String,
        password: String? = null
    ): BillImportPreviewUiResult = withContext(Dispatchers.IO) {
        when (
            val decoded = BillFileDecoder.decodeBillFile(
                bytes = bytes,
                fileName = fileName,
                password = password,
                pdfExtractor = { pdfBytes, pwd -> AndroidPdfExtractor.extractText(appContext, pdfBytes, pwd) },
                cacheDir = appContext.cacheDir
            )
        ) {
            is BillDecodeResult.Success -> {
                val preview = billImportReconciler.preview(decoded.report.rows, com.howmuch.app.domain.engine.digestOf(bytes))
                BillImportPreviewUiResult.Success(preview = preview, report = decoded.report)
            }
            is BillDecodeResult.PasswordRequired -> BillImportPreviewUiResult.PasswordRequired(
                isPdf = decoded.isPdf,
                isWrongPassword = decoded.isWrongPassword,
                fileName = decoded.fileName
            )
            is BillDecodeResult.Error -> BillImportPreviewUiResult.Error(
                message = decoded.message,
                diagnostics = decoded.diagnostics
            )
        }
    }

    suspend fun scanHistory(file: ReconciliationPreview?) = withContext(Dispatchers.IO) {
        com.howmuch.app.domain.engine.HistoryRepair(store).scan(file)
    }
    suspend fun applyRepair(plan: com.howmuch.app.domain.engine.RepairPlan) = withContext(Dispatchers.IO) {
        store.commitRepair(plan)
    }
    suspend fun undoRepair() = withContext(Dispatchers.IO) { store.undoRepair() }

    suspend fun bindInstrument(offer: com.howmuch.app.domain.engine.BindingOffer, id: String,
                               p: ReconciliationPreview) = withContext(Dispatchers.IO) {
        billImportReconciler.bind(offer, id, p)
    }

    suspend fun applyBillImport(preview: ReconciliationPreview, covered: Map<String, Boolean> = emptyMap(),
                                feeIncluded: Boolean? = null, progress: (Int) -> Unit = {}): Pair<Int, Int> =
        withContext(Dispatchers.IO) {
            billImportReconciler.applyReconciliation(preview, localClassifier, importMissing = true, covered = covered, feeIncluded = feeIncluded, progress = progress)
        }

    suspend fun restoreWithRollback(input:java.io.InputStream, password:String,file:java.io.File,migration:Int?=null,approve:suspend (String)->Boolean) =
        input.use { restoreGuard.restore(it,password,file,migration,approve) }

    suspend fun exportCsvText(): String =
        backupProvider.exportCsv()

    fun updateSecuritySettings(
        biometricEnabled: Boolean? = null,
        graceSeconds: Long? = null,
        quickSheetRequireAuth: Boolean? = null,
        flagSecureEnabled: Boolean? = null
    ) {
        viewModelScope.launch {
            preferencesRepository.updateSecuritySettings(
                biometricEnabled = biometricEnabled,
                graceSeconds = graceSeconds,
                quickSheetRequireAuth = quickSheetRequireAuth,
                flagSecureEnabled = flagSecureEnabled
            )
        }
    }

    fun setDashboardCards(cards: List<DashboardCardType>) {
        viewModelScope.launch {
            preferencesRepository.setDashboardCards(cards)
        }
    }

    fun updateLlmSettings(
        enabled: Boolean,
        baseUrl: String,
        apiKey: String,
        model: String,
        onlyForUnknown: Boolean
    ) {
        viewModelScope.launch {
            preferencesRepository.updateLlmSettings(enabled, baseUrl, apiKey, model, onlyForUnknown)
        }
    }

    fun setCloudSyncEndpoint(endpoint: String) {
        viewModelScope.launch {
            preferencesRepository.setCloudSyncEndpoint(endpoint)
        }
    }
}
