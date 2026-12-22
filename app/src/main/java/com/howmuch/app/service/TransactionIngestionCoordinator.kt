package com.howmuch.app.service

import com.howmuch.app.data.local.SeedData
import com.howmuch.app.data.local.entity.RawEventEntity
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.data.preferences.AppPreferencesRepository
import com.howmuch.app.domain.engine.DeduplicationFusionEngine
import com.howmuch.app.domain.engine.IngestionOutcome
import com.howmuch.app.domain.engine.LocalRuleCategoryClassifier
import com.howmuch.app.domain.engine.RuleParserEngine
import com.howmuch.app.domain.interfaces.AccountingStore
import com.howmuch.app.domain.model.DataSource
import com.howmuch.app.domain.model.RawEventInput
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import com.howmuch.app.HowMuchApplication
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import com.howmuch.app.domain.model.ParsedEvent
import com.howmuch.app.data.preferences.PendingSecret
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

data class CoordinatorProcessResult(
    val isFinancialEvent: Boolean,
    val outcome: IngestionOutcome? = null
)

@Singleton
class TransactionIngestionCoordinator @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext context: android.content.Context,
    private val store: AccountingStore,
    private val database: com.howmuch.app.data.local.HowMuchDatabase,
    private val optionalClassifier: com.howmuch.app.domain.engine.LlmCategoryClassifier,
    private val parserEngine: RuleParserEngine,
    private val fusionEngine: DeduplicationFusionEngine,
    private val classifier: LocalRuleCategoryClassifier,
    private val preferencesRepository: AppPreferencesRepository,
    private val notificationHubManager: NotificationHubManager
) {
    private val startup=(context.applicationContext as HowMuchApplication).startup
    private val inbox = context.getSharedPreferences("pending-receipts",0)
    private val receiptLock=Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val debounceJobs = ConcurrentHashMap<String, Job>()
    private val sensitive = Regex("验证码|动态码|校验码|密码|口令|verification code|\\bOTP\\b", RegexOption.IGNORE_CASE)
    private val placeholderMutex = Mutex()

    suspend fun processIncomingEvent(
        input: RawEventInput,
        isMonitoredPackage: Boolean = false
    ): CoordinatorProcessResult {
        if (sensitive.containsMatchIn(input.rawTitle + " " + input.rawContent)) return CoordinatorProcessResult(false)
        // A cold SMS receiver has a short lifetime. During a long migration, persist
        // only structured built-in matches using the same encrypted journal as normal.
        val ready=startup.value==HowMuchApplication.Startup.READY ||
            withTimeoutOrNull(3000L) { startup.first { it==HowMuchApplication.Startup.READY } }!=null
        val rules = if(ready) store.getEnabledParseRules() else emptyList()
        val diag = parserEngine.parseWithDiagnostics(input, rules)
        val parsed = diag.parsed

        if (!ready && parsed==null) return CoordinatorProcessResult(false)
        if (parsed == null) {
            val noAmountCue = parserEngine.detectWeChatNoAmountEvent(input)
            if (noAmountCue != null) {
                val createdPlaceholder = placeholderMutex.withLock { store.atomic {
                    val recentZeroPending = store.getTransactionsInRange(
                        input.occurredAt - 60_000L,
                        input.occurredAt + 60_000L
                    ).firstOrNull {
                        it.status == TransactionStatus.PENDING_REVIEW &&
                            it.baseAmountCents == 0L &&
                            (it.merchant == noAmountCue.counterparty || it.title.contains(noAmountCue.counterparty))
                    }
                    if (recentZeroPending != null) {
                        null
                    } else {
                        val now = System.currentTimeMillis()
                        val txId = UUID.randomUUID().toString()
                        val kindLabel = if (noAmountCue.isRedPacket) "微信红包" else "微信转账"
                        val tx = TransactionEntity(
                            id = txId,
                            type = TransactionType.INCOME,
                            status = TransactionStatus.PENDING_REVIEW,
                            title = "待补金额 · ${noAmountCue.counterparty} ($kindLabel)",
                            originalAmountCents = 0L,
                            baseAmountCents = 0L,
                            accountId = SeedData.ACC_WECHAT,
                            categoryId = if (noAmountCue.isRedPacket) "cat_inc_redpacket" else SeedData.CAT_INCOME_UNCATEGORIZED,
                            merchant = noAmountCue.counterparty,
                            autoNote = "来源: 微信无金额通知占位（点击填金额）",
                            confidence = 45,
                            occurredAt = input.occurredAt,
                            sourceCount = 1,
                            mergedSources = DataSource.WECHAT_NOTIFY.name,
                            createdAt = now,
                            updatedAt = now
                        )
                        store.upsertTransaction(tx)
                        store.upsertRawEvent(
                            RawEventEntity(
                                transactionId = txId,
                                source = input.source,
                                packageName = input.packageName,
                                rawTitle = input.rawTitle.take(200),
                                rawContent = "微信待补金额",
                                parsedDirection = TransactionType.INCOME,
                                parsedAmountCents = 0L,
                                parsedMerchant = noAmountCue.counterparty,
                                confidence = 45,
                                fingerprint = "wx_noamt_${noAmountCue.counterparty}_${input.occurredAt / 30_000L}",
                                occurredAt = input.occurredAt,
                                isMerged = false,
                                ignoreReason = "待补全金额占位"
                            )
                        )
                        store.trimOldRawEvents(200)
                        tx
                    }
                } }
                if (createdPlaceholder != null) {
                    notificationHubManager.postWeChatAmountFillPrompt(createdPlaceholder)
                }
                return CoordinatorProcessResult(isFinancialEvent = true)
            }

            return CoordinatorProcessResult(isFinancialEvent = false)
        }

        // Keep only the structured receipt in this device-bound journal. A Room write may be
        // waiting for a restore. A process restart can replay it without posting twice.
        val token=UUID.randomUUID().toString()
        return receiptLock.withLock {
            val queued=runCatching {
                val sealed=PendingSecret.seal(Json.encodeToString(parsed.copy(rawTitle="",rawContent="")))
                inbox.edit().putString(token,sealed).commit()
            }.getOrDefault(false)
            if(startup.value==HowMuchApplication.Startup.READY) accept(parsed,token,queued)
            else CoordinatorProcessResult(false)
        }
    }

    private suspend fun accept(parsed:ParsedEvent,token:String,queued:Boolean):CoordinatorProcessResult {
        val settings = preferencesRepository.current()
        val outcome = store.atomic {
            if(queued) {
                val sql=database.openHelper.writableDatabase
                if(sql.query("SELECT 1 FROM received_event WHERE id=?",arrayOf(token)).use { it.moveToFirst() })
                    return@atomic IngestionOutcome.DuplicateIgnored
                sql.execSQL("INSERT INTO received_event VALUES (?,?)",arrayOf(token,System.currentTimeMillis()))
            }
            val result = fusionEngine.ingestParsedEvent(
            parsed = parsed,
            classifier = classifier,
            realtimeDebounceWindowMs = settings.debounceWindowSeconds * 1000L,
            delayedBackfillWindowMs = settings.delayedBackfillMinutes * 60_000L,
            autoTagId = settings.activeAutoTagId
        )
            val new = result is IngestionOutcome.Created
            val tx = when (result) {
                is IngestionOutcome.Created -> result.transaction
                is IngestionOutcome.Merged -> result.transaction.takeUnless { result.isDelayedBackfill }
                else -> null
            }
            if (tx != null) {
                val queue = database.historyDao()
                queue.enqueue(com.howmuch.app.data.local.entity.QueuedNotice(tx.id,tx.syncVersion,
                    new || queue.pending(tx.id)?.fresh == true))
            }
            result
        }
        if(queued && inbox.edit().remove(token).commit()) {
            database.openHelper.writableDatabase.execSQL("DELETE FROM received_event WHERE id=?",arrayOf(token))
        }
        store.trimOldRawEvents(200)
        if (settings.llmEnabled && outcome is IngestionOutcome.Created) {
            val tx = outcome.transaction
            if (tx.status == TransactionStatus.BOOKED && tx.categoryId in setOf(
                    SeedData.CAT_EXPENSE_UNCATEGORIZED,SeedData.CAT_INCOME_UNCATEGORIZED)) {
                scope.launch {
                    val suggestion = optionalClassifier.classify(tx.merchant,"",tx.type,tx.baseAmountCents)
                    if (suggestion.categoryId != tx.categoryId) store.atomic {
                        val latest = store.getTransactionById(tx.id)
                        if (latest == tx) store.upsertTransaction(tx.copy(categoryId=suggestion.categoryId,
                            syncVersion=tx.syncVersion + 1,updatedAt=System.currentTimeMillis()))
                    }
                }
            }
        }

        when (outcome) {
            is IngestionOutcome.Created -> {
                scheduleDebouncedNotify(
                    txId = outcome.transaction.id,
                    debounceMs = settings.debounceWindowSeconds * 1000L
                )
            }
            is IngestionOutcome.Merged -> {
                if (!outcome.isDelayedBackfill) {
                    scheduleDebouncedNotify(
                        txId = outcome.transaction.id,
                        debounceMs = settings.debounceWindowSeconds * 1000L
                    )
                }
            }
            IngestionOutcome.DuplicateIgnored -> Unit
        }

        return CoordinatorProcessResult(isFinancialEvent = true, outcome = outcome)
    }

    suspend fun recoverNotifications() {
        receiptLock.withLock {
            for((key,value) in inbox.all) {
                runCatching {
                    val parsed=Json.decodeFromString<ParsedEvent>(PendingSecret.open(value as String))
                    accept(parsed,key,true)
                }
            }
        }
        database.historyDao().pending().forEach { scheduleDebouncedNotify(it.transactionId,1000L) }
    }

    @Synchronized
    private fun scheduleDebouncedNotify(txId: String, debounceMs: Long) {
        debounceJobs.remove(txId)?.cancel()
        val job = scope.launch {
            delay(debounceMs.coerceAtLeast(1000L))
            val queue = database.historyDao()
            val pending = queue.pending(txId) ?: return@launch
            try {
                if (notificationHubManager.dispatchAfterDebounce(txId, pending.fresh, false)) {
                    queue.delivered(txId, pending.version)
                }
            } catch (e: SecurityException) {
                // Keep the pending item for the next application launch after permission recovery.
            } finally {
                kotlin.coroutines.coroutineContext[Job]?.let { debounceJobs.remove(txId, it) }
            }
        }
        debounceJobs[txId] = job
    }
}
