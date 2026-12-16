package com.howmuch.app.service

import com.howmuch.app.data.local.SeedData
import com.howmuch.app.data.local.entity.RawEventEntity
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.data.preferences.AppPreferencesRepository
import com.howmuch.app.domain.engine.DeduplicationFusionEngine
import com.howmuch.app.domain.engine.IngestionOutcome
import com.howmuch.app.domain.engine.LlmCategoryClassifier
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

data class CoordinatorProcessResult(
    val isFinancialEvent: Boolean,
    val outcome: IngestionOutcome? = null
)

@Singleton
class TransactionIngestionCoordinator @Inject constructor(
    private val store: AccountingStore,
    private val parserEngine: RuleParserEngine,
    private val fusionEngine: DeduplicationFusionEngine,
    private val classifier: LlmCategoryClassifier,
    private val preferencesRepository: AppPreferencesRepository,
    private val notificationHubManager: NotificationHubManager
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val debounceJobs = ConcurrentHashMap<String, Job>()
    private val placeholderMutex = Mutex()

    suspend fun processIncomingEvent(
        input: RawEventInput,
        isMonitoredPackage: Boolean = false
    ): CoordinatorProcessResult {
        val rules = store.getEnabledParseRules()
        val diag = parserEngine.parseWithDiagnostics(input, rules)
        val parsed = diag.parsed

        if (parsed == null) {
            val noAmountCue = parserEngine.detectWeChatNoAmountEvent(input)
            if (noAmountCue != null) {
                val createdPlaceholder = placeholderMutex.withLock {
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
                            autoNote = "来源: 微信无金额通知占位 | 原文: ${noAmountCue.rawSummary}（点击可直接填金额，或导入微信账单自动核销）",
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
                                rawContent = input.rawContent.take(600),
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
                }
                if (createdPlaceholder != null) {
                    notificationHubManager.postWeChatAmountFillPrompt(createdPlaceholder)
                }
                return CoordinatorProcessResult(isFinancialEvent = true)
            }

            val isTrackedPkg = isMonitoredPackage || input.packageName in setOf(
                "com.icbc", "com.icbc.im", "cmb.pb", "com.cmbchina.pb",
                "com.cmbchina.ccd.pluto.cmbActivity", "com.tencent.mm",
                "com.eg.android.AlipayGphone", "com.unionpay", "sms"
            ) || input.packageName.startsWith("cmb.") ||
                input.packageName.startsWith("com.icbc.") ||
                input.packageName.startsWith("com.unionpay.")
            val hasDigitCue = input.rawTitle.any { it.isDigit() } || input.rawContent.any { it.isDigit() }
            if (isTrackedPkg || hasDigitCue) {
                store.upsertRawEvent(
                    RawEventEntity(
                        source = input.source,
                        packageName = input.packageName,
                        rawTitle = input.rawTitle.take(200),
                        rawContent = input.rawContent.take(600),
                        confidence = 0,
                        fingerprint = "ignored_${input.packageName}_${input.occurredAt}",
                        occurredAt = input.occurredAt,
                        isMerged = false,
                        ignoreReason = diag.ignoreReason ?: "未匹配交易规则"
                    )
                )
                store.trimOldRawEvents(200)
            }
            return CoordinatorProcessResult(isFinancialEvent = false)
        }

        val settings = preferencesRepository.current()
        val outcome = fusionEngine.ingestParsedEvent(
            parsed = parsed,
            classifier = classifier,
            realtimeDebounceWindowMs = settings.debounceWindowSeconds * 1000L,
            delayedBackfillWindowMs = settings.delayedBackfillMinutes * 60_000L,
            autoTagId = settings.activeAutoTagId
        )
        store.trimOldRawEvents(200)

        when (outcome) {
            is IngestionOutcome.Created -> {
                scheduleDebouncedNotify(
                    txId = outcome.transaction.id,
                    isNewTransaction = true,
                    isDelayedBackfill = false,
                    debounceMs = settings.debounceWindowSeconds * 1000L
                )
            }
            is IngestionOutcome.Merged -> {
                if (!outcome.isDelayedBackfill) {
                    scheduleDebouncedNotify(
                        txId = outcome.transaction.id,
                        isNewTransaction = false,
                        isDelayedBackfill = false,
                        debounceMs = settings.debounceWindowSeconds * 1000L
                    )
                }
            }
            IngestionOutcome.DuplicateIgnored -> Unit
        }

        return CoordinatorProcessResult(isFinancialEvent = true, outcome = outcome)
    }

    private fun scheduleDebouncedNotify(
        txId: String,
        isNewTransaction: Boolean,
        isDelayedBackfill: Boolean,
        debounceMs: Long
    ) {
        val existingJob = debounceJobs[txId]
        val preserveNewFlag = isNewTransaction || existingJob != null
        existingJob?.cancel()
        val job = scope.launch {
            delay(debounceMs.coerceAtLeast(1_000L))
            debounceJobs.remove(txId)
            notificationHubManager.dispatchAfterDebounce(
                txId = txId,
                isNewTransaction = preserveNewFlag,
                isDelayedBackfill = isDelayedBackfill
            )
        }
        debounceJobs[txId] = job
    }
}
