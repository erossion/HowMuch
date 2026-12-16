package com.howmuch.app.service

import com.howmuch.app.data.local.entity.RawEventEntity
import com.howmuch.app.data.preferences.AppPreferencesRepository
import com.howmuch.app.domain.engine.DeduplicationFusionEngine
import com.howmuch.app.domain.engine.IngestionOutcome
import com.howmuch.app.domain.engine.LlmCategoryClassifier
import com.howmuch.app.domain.engine.RuleParserEngine
import com.howmuch.app.domain.interfaces.AccountingStore
import com.howmuch.app.domain.model.RawEventInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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

    suspend fun processIncomingEvent(input: RawEventInput): CoordinatorProcessResult {
        val rules = store.getEnabledParseRules()
        val diag = parserEngine.parseWithDiagnostics(input, rules)
        val parsed = diag.parsed

        if (parsed == null) {
            // Log unmatched notifications from tracked packages (or numeric texts) for Rule Sandbox inspection
            val isTrackedPkg = input.packageName in setOf(
                "com.icbc", "cmb.pb", "com.cmbchina.pb", "com.tencent.mm",
                "com.eg.android.AlipayGphone", "com.unionpay", "sms"
            ) || input.packageName.startsWith("cmb.") || input.packageName.startsWith("com.icbc.")
            if ((isTrackedPkg || input.rawContent.any { it.isDigit() }) && input.rawContent.length <= 500) {
                store.upsertRawEvent(
                    RawEventEntity(
                        source = input.source,
                        packageName = input.packageName,
                        rawTitle = input.rawTitle,
                        rawContent = input.rawContent,
                        confidence = 0,
                        fingerprint = "ignored_${input.packageName}_${input.occurredAt}",
                        occurredAt = input.occurredAt,
                        isMerged = false,
                        ignoreReason = diag.ignoreReason
                    )
                )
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
