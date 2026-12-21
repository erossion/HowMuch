package com.howmuch.app.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.howmuch.app.domain.model.DashboardCardType
import com.howmuch.app.domain.model.NotificationMode
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "howmuch_prefs")

data class AppSettings(
    val notificationMode: NotificationMode = NotificationMode.HYBRID,
    val hybridExpenseThresholdCents: Long = 500_00L,
    val hybridNotifyLargeExpense: Boolean = true,
    val hybridNotifyIncome: Boolean = true,
    val hybridNotifyLowConfidence: Boolean = true,
    val hybridNotifyBudgetAlert: Boolean = true,
    val periodicTimeEnabled: Boolean = true,
    val periodicTimes: List<String> = listOf("12:30", "21:30"),
    val periodicCountEnabled: Boolean = false,
    val periodicCountThreshold: Int = 5,
    val debounceWindowSeconds: Int = 8,
    val delayedBackfillMinutes: Int = 5,
    val cancelIcbcNotify: Boolean = (com.howmuch.app.BuildConfig.BUILD_TYPE != "beta"),
    val cancelCmbNotify: Boolean = (com.howmuch.app.BuildConfig.BUILD_TYPE != "beta"),
    val cancelUnionPayNotify: Boolean = (com.howmuch.app.BuildConfig.BUILD_TYPE != "beta"),
    val cancelAlipayNotify: Boolean = (com.howmuch.app.BuildConfig.BUILD_TYPE != "beta"),
    val cancelSmsNotify: Boolean = (com.howmuch.app.BuildConfig.BUILD_TYPE != "beta"),
    val cancelWeChatPayNotify: Boolean = false,
    val accessibilityEnabledByUser: Boolean = true,
    val keepAliveServiceEnabled: Boolean = false,
    val debugCaptureAllNotifications: Boolean = false,
    val customMonitoredPackages: Set<String> = emptySet(),
    val budgetCycleStartDay: Int = 1,
    val ledgerDefault: String = "MONTH",
    val activeAutoTagId: String? = null,
    val biometricLockEnabled: Boolean = false,
    val lockGracePeriodSeconds: Long = 60L,
    val quickSheetRequireAuth: Boolean = true,
    val flagSecureEnabled: Boolean = false,
    val enabledDashboardCards: List<DashboardCardType> = listOf(
        DashboardCardType.MONTHLY_OVERVIEW,
        DashboardCardType.PENDING_ACTIONS,
        DashboardCardType.RECENT_LEDGER,
        DashboardCardType.BUDGET_PROGRESS,
        DashboardCardType.CREDIT_CARD_DUE,
        DashboardCardType.NET_WORTH
    ),
    val llmEnabled: Boolean = false,
    val llmBaseUrl: String = "https://api.openai.com/v1",
    val llmApiKey: String = "",
    val llmModel: String = "gpt-4o-mini",
    val llmOnlyForUnknown: Boolean = true,
    val cloudSyncEndpoint: String = "",
    val pendingSummaryCount: Int = 0,
    val lastSummarySentAtMs: Long = 0L,
    val healthCheckIntervalMinutes: Int = 15,
    val notifyOnListenerDisconnect: Boolean = true,
    val consecutiveHealthDisconnects: Int = 0,
    val dismissedDuplicatePairs: Set<String> = emptySet()
)

@Singleton
class AppPreferencesRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private object Keys {
        val NOTIFICATION_MODE = stringPreferencesKey("notification_mode")
        val HYBRID_THRESHOLD_CENTS = longPreferencesKey("hybrid_threshold_cents")
        val HYBRID_NOTIFY_LARGE = booleanPreferencesKey("hybrid_notify_large")
        val HYBRID_NOTIFY_INCOME = booleanPreferencesKey("hybrid_notify_income")
        val HYBRID_NOTIFY_LOW_CONF = booleanPreferencesKey("hybrid_notify_low_conf")
        val HYBRID_NOTIFY_BUDGET = booleanPreferencesKey("hybrid_notify_budget")
        val PERIODIC_TIME_ENABLED = booleanPreferencesKey("periodic_time_enabled")
        val PERIODIC_TIMES = stringPreferencesKey("periodic_times")
        val PERIODIC_COUNT_ENABLED = booleanPreferencesKey("periodic_count_enabled")
        val PERIODIC_COUNT_THRESHOLD = intPreferencesKey("periodic_count_threshold")
        val DEBOUNCE_SECONDS = intPreferencesKey("debounce_seconds")
        val BACKFILL_MINUTES = intPreferencesKey("backfill_minutes")
        val CANCEL_ICBC = booleanPreferencesKey("cancel_icbc")
        val CANCEL_CMB = booleanPreferencesKey("cancel_cmb")
        val CANCEL_UNIONPAY = booleanPreferencesKey("cancel_unionpay")
        val CANCEL_ALIPAY = booleanPreferencesKey("cancel_alipay")
        val CANCEL_SMS = booleanPreferencesKey("cancel_sms")
        val CANCEL_WECHAT = booleanPreferencesKey("cancel_wechat")
        val A11Y_USER_ENABLED = booleanPreferencesKey("a11y_user_enabled")
        val KEEP_ALIVE_ENABLED = booleanPreferencesKey("keep_alive_enabled")
        val DEBUG_CAPTURE_ALL = booleanPreferencesKey("debug_capture_all")
        val CUSTOM_MONITORED_PACKAGES = stringPreferencesKey("custom_monitored_packages")
        val LEDGER_DEFAULT = stringPreferencesKey("ledger_default")
        val BUDGET_CYCLE_START_DAY = intPreferencesKey("budget_cycle_start_day")
        val ACTIVE_AUTO_TAG_ID = stringPreferencesKey("active_auto_tag_id")
        val BIOMETRIC_LOCK_ENABLED = booleanPreferencesKey("biometric_lock_enabled")
        val LOCK_GRACE_SECONDS = longPreferencesKey("lock_grace_seconds")
        val QUICK_SHEET_REQUIRE_AUTH = booleanPreferencesKey("quick_sheet_require_auth")
        val FLAG_SECURE_ENABLED = booleanPreferencesKey("flag_secure_enabled")
        val DASHBOARD_CARDS = stringPreferencesKey("dashboard_cards")
        val LLM_ENABLED = booleanPreferencesKey("llm_enabled")
        val LLM_BASE_URL = stringPreferencesKey("llm_base_url")
        val LLM_API_KEY = stringPreferencesKey("llm_api_key")
        val LLM_MODEL = stringPreferencesKey("llm_model")
        val LLM_ONLY_UNKNOWN = booleanPreferencesKey("llm_only_unknown")
        val CLOUD_SYNC_ENDPOINT = stringPreferencesKey("cloud_sync_endpoint")
        val PENDING_SUMMARY_COUNT = intPreferencesKey("pending_summary_count")
        val LAST_SUMMARY_SENT_AT = longPreferencesKey("last_summary_sent_at")
        val HEALTH_CHECK_INTERVAL_MIN = intPreferencesKey("health_check_interval_min")
        val NOTIFY_LISTENER_DISCONNECT = booleanPreferencesKey("notify_listener_disconnect")
        val CONSECUTIVE_HEALTH_DISCONNECTS = intPreferencesKey("consecutive_health_disconnects")
        val DISMISSED_DUPLICATE_PAIRS = stringPreferencesKey("dismissed_duplicate_pairs")
    }

    val settings: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        val mode = prefs[Keys.NOTIFICATION_MODE]?.let {
            runCatching { NotificationMode.valueOf(it) }.getOrNull()
        } ?: NotificationMode.HYBRID

        val times = prefs[Keys.PERIODIC_TIMES]
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.matches(Regex("\\d{2}:\\d{2}")) }
            ?.takeIf { it.isNotEmpty() }
            ?: listOf("12:30", "21:30")

        val cards = prefs[Keys.DASHBOARD_CARDS]
            ?.split(",")
            ?.mapNotNull { name -> runCatching { DashboardCardType.valueOf(name.trim()) }.getOrNull() }
            ?.takeIf { it.isNotEmpty() }
            ?: listOf(
                DashboardCardType.MONTHLY_OVERVIEW,
                DashboardCardType.PENDING_ACTIONS,
                DashboardCardType.RECENT_LEDGER,
                DashboardCardType.BUDGET_PROGRESS,
                DashboardCardType.CREDIT_CARD_DUE,
                DashboardCardType.NET_WORTH
            )

        val customPkgs = prefs[Keys.CUSTOM_MONITORED_PACKAGES]
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotBlank() }
            ?.toSet()
            ?: emptySet()

        val dismissedPairs = prefs[Keys.DISMISSED_DUPLICATE_PAIRS]
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotBlank() }
            ?.toSet()
            ?: emptySet()

        val rawHealthMin = prefs[Keys.HEALTH_CHECK_INTERVAL_MIN] ?: 15
        val healthInterval = when (rawHealthMin) {
            0, 15, 30 -> rawHealthMin
            else -> 15
        }

        AppSettings(
            notificationMode = mode,
            hybridExpenseThresholdCents = prefs[Keys.HYBRID_THRESHOLD_CENTS] ?: 500_00L,
            hybridNotifyLargeExpense = prefs[Keys.HYBRID_NOTIFY_LARGE] ?: true,
            hybridNotifyIncome = prefs[Keys.HYBRID_NOTIFY_INCOME] ?: true,
            hybridNotifyLowConfidence = prefs[Keys.HYBRID_NOTIFY_LOW_CONF] ?: true,
            hybridNotifyBudgetAlert = prefs[Keys.HYBRID_NOTIFY_BUDGET] ?: true,
            periodicTimeEnabled = prefs[Keys.PERIODIC_TIME_ENABLED] ?: true,
            periodicTimes = times,
            periodicCountEnabled = prefs[Keys.PERIODIC_COUNT_ENABLED] ?: false,
            periodicCountThreshold = prefs[Keys.PERIODIC_COUNT_THRESHOLD] ?: 5,
            debounceWindowSeconds = prefs[Keys.DEBOUNCE_SECONDS] ?: 8,
            delayedBackfillMinutes = prefs[Keys.BACKFILL_MINUTES] ?: 5,
            cancelIcbcNotify = prefs[Keys.CANCEL_ICBC] ?: (com.howmuch.app.BuildConfig.BUILD_TYPE != "beta"),
            cancelCmbNotify = prefs[Keys.CANCEL_CMB] ?: (com.howmuch.app.BuildConfig.BUILD_TYPE != "beta"),
            cancelUnionPayNotify = prefs[Keys.CANCEL_UNIONPAY] ?: (com.howmuch.app.BuildConfig.BUILD_TYPE != "beta"),
            cancelAlipayNotify = prefs[Keys.CANCEL_ALIPAY] ?: (com.howmuch.app.BuildConfig.BUILD_TYPE != "beta"),
            cancelSmsNotify = prefs[Keys.CANCEL_SMS] ?: (com.howmuch.app.BuildConfig.BUILD_TYPE != "beta"),
            cancelWeChatPayNotify = prefs[Keys.CANCEL_WECHAT] ?: false,
            accessibilityEnabledByUser = prefs[Keys.A11Y_USER_ENABLED] ?: true,
            keepAliveServiceEnabled = prefs[Keys.KEEP_ALIVE_ENABLED] ?: false,
            debugCaptureAllNotifications = prefs[Keys.DEBUG_CAPTURE_ALL] ?: false,
            customMonitoredPackages = customPkgs,
            ledgerDefault = prefs[Keys.LEDGER_DEFAULT] ?: "MONTH",
            budgetCycleStartDay = (prefs[Keys.BUDGET_CYCLE_START_DAY] ?: 1).coerceIn(1, 31),
            activeAutoTagId = prefs[Keys.ACTIVE_AUTO_TAG_ID]?.takeIf { it.isNotBlank() },
            biometricLockEnabled = prefs[Keys.BIOMETRIC_LOCK_ENABLED] ?: false,
            lockGracePeriodSeconds = prefs[Keys.LOCK_GRACE_SECONDS] ?: 60L,
            quickSheetRequireAuth = prefs[Keys.QUICK_SHEET_REQUIRE_AUTH] ?: true,
            flagSecureEnabled = prefs[Keys.FLAG_SECURE_ENABLED] ?: false,
            enabledDashboardCards = cards,
            llmEnabled = prefs[Keys.LLM_ENABLED] ?: false,
            llmBaseUrl = prefs[Keys.LLM_BASE_URL] ?: "https://api.openai.com/v1",
            llmApiKey = DeviceSecrets.open(prefs[Keys.LLM_API_KEY].orEmpty()),
            llmModel = prefs[Keys.LLM_MODEL] ?: "gpt-4o-mini",
            llmOnlyForUnknown = prefs[Keys.LLM_ONLY_UNKNOWN] ?: true,
            cloudSyncEndpoint = prefs[Keys.CLOUD_SYNC_ENDPOINT] ?: "",
            pendingSummaryCount = prefs[Keys.PENDING_SUMMARY_COUNT] ?: 0,
            lastSummarySentAtMs = prefs[Keys.LAST_SUMMARY_SENT_AT] ?: 0L,
            healthCheckIntervalMinutes = healthInterval,
            notifyOnListenerDisconnect = prefs[Keys.NOTIFY_LISTENER_DISCONNECT] ?: true,
            consecutiveHealthDisconnects = prefs[Keys.CONSECUTIVE_HEALTH_DISCONNECTS] ?: 0,
            dismissedDuplicatePairs = dismissedPairs
        )
    }

    suspend fun current(): AppSettings = settings.first()

    suspend fun setNotificationMode(mode: NotificationMode) {
        context.dataStore.edit { it[Keys.NOTIFICATION_MODE] = mode.name }
    }

    suspend fun updateHybridSettings(
        thresholdCents: Long? = null,
        notifyLarge: Boolean? = null,
        notifyIncome: Boolean? = null,
        notifyLowConf: Boolean? = null,
        notifyBudget: Boolean? = null
    ) {
        context.dataStore.edit { prefs ->
            thresholdCents?.let { prefs[Keys.HYBRID_THRESHOLD_CENTS] = it.coerceAtLeast(0L) }
            notifyLarge?.let { prefs[Keys.HYBRID_NOTIFY_LARGE] = it }
            notifyIncome?.let { prefs[Keys.HYBRID_NOTIFY_INCOME] = it }
            notifyLowConf?.let { prefs[Keys.HYBRID_NOTIFY_LOW_CONF] = it }
            notifyBudget?.let { prefs[Keys.HYBRID_NOTIFY_BUDGET] = it }
        }
    }

    suspend fun updatePeriodicSettings(
        timeEnabled: Boolean? = null,
        times: List<String>? = null,
        countEnabled: Boolean? = null,
        countThreshold: Int? = null
    ) {
        context.dataStore.edit { prefs ->
            timeEnabled?.let { prefs[Keys.PERIODIC_TIME_ENABLED] = it }
            times?.let { prefs[Keys.PERIODIC_TIMES] = it.joinToString(",") }
            countEnabled?.let { prefs[Keys.PERIODIC_COUNT_ENABLED] = it }
            countThreshold?.let { prefs[Keys.PERIODIC_COUNT_THRESHOLD] = it.coerceIn(1, 50) }
        }
    }

    suspend fun updateMergeWindows(debounceSeconds: Int, backfillMinutes: Int) {
        context.dataStore.edit { prefs ->
            prefs[Keys.DEBOUNCE_SECONDS] = debounceSeconds.coerceIn(3, 60)
            prefs[Keys.BACKFILL_MINUTES] = backfillMinutes.coerceIn(1, 30)
        }
    }

    suspend fun updateCancelNotify(
        icbc: Boolean? = null,
        cmb: Boolean? = null,
        unionPay: Boolean? = null,
        alipay: Boolean? = null,
        sms: Boolean? = null,
        wechat: Boolean? = null
    ) {
        context.dataStore.edit { prefs ->
            icbc?.let { prefs[Keys.CANCEL_ICBC] = it }
            cmb?.let { prefs[Keys.CANCEL_CMB] = it }
            unionPay?.let { prefs[Keys.CANCEL_UNIONPAY] = it }
            alipay?.let { prefs[Keys.CANCEL_ALIPAY] = it }
            sms?.let { prefs[Keys.CANCEL_SMS] = it }
            wechat?.let { prefs[Keys.CANCEL_WECHAT] = it }
        }
    }

    suspend fun setAccessibilityEnabledByUser(enabled: Boolean) {
        context.dataStore.edit { it[Keys.A11Y_USER_ENABLED] = enabled }
    }

    suspend fun setKeepAliveServiceEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.KEEP_ALIVE_ENABLED] = enabled }
    }

    suspend fun setDebugCaptureAllNotifications(enabled: Boolean) {
        context.dataStore.edit { it[Keys.DEBUG_CAPTURE_ALL] = enabled }
    }

    suspend fun setCustomMonitoredPackages(packages: Set<String>) {
        val cleaned = packages.map { it.trim() }.filter { it.isNotBlank() }.toSortedSet()
        context.dataStore.edit { prefs ->
            if (cleaned.isEmpty()) prefs.remove(Keys.CUSTOM_MONITORED_PACKAGES)
            else prefs[Keys.CUSTOM_MONITORED_PACKAGES] = cleaned.joinToString(",")
        }
    }

    suspend fun setLedgerDefault(period: String) {
        context.dataStore.edit { it[Keys.LEDGER_DEFAULT] = period }
    }

    suspend fun setBudgetCycleStartDay(day: Int) {
        context.dataStore.edit { it[Keys.BUDGET_CYCLE_START_DAY] = day.coerceIn(1, 31) }
    }

    suspend fun setActiveAutoTagId(tagId: String?) {
        context.dataStore.edit { prefs ->
            if (tagId.isNullOrBlank()) prefs.remove(Keys.ACTIVE_AUTO_TAG_ID)
            else prefs[Keys.ACTIVE_AUTO_TAG_ID] = tagId
        }
    }

    suspend fun updateSecuritySettings(
        biometricEnabled: Boolean? = null,
        graceSeconds: Long? = null,
        quickSheetRequireAuth: Boolean? = null,
        flagSecureEnabled: Boolean? = null
    ) {
        context.dataStore.edit { prefs ->
            biometricEnabled?.let { prefs[Keys.BIOMETRIC_LOCK_ENABLED] = it }
            graceSeconds?.let { prefs[Keys.LOCK_GRACE_SECONDS] = it.coerceAtLeast(0L) }
            quickSheetRequireAuth?.let { prefs[Keys.QUICK_SHEET_REQUIRE_AUTH] = it }
            flagSecureEnabled?.let { prefs[Keys.FLAG_SECURE_ENABLED] = it }
        }
    }

    suspend fun setDashboardCards(cards: List<DashboardCardType>) {
        context.dataStore.edit { prefs ->
            prefs[Keys.DASHBOARD_CARDS] = cards.joinToString(",") { it.name }
        }
    }

    suspend fun updateLlmSettings(
        enabled: Boolean,
        baseUrl: String,
        apiKey: String,
        model: String,
        onlyForUnknown: Boolean
    ) {
        context.dataStore.edit { prefs ->
            prefs[Keys.LLM_ENABLED] = enabled
            prefs[Keys.LLM_BASE_URL] = baseUrl.trim()
            prefs[Keys.LLM_API_KEY] = DeviceSecrets.seal(apiKey.trim())
            prefs[Keys.LLM_MODEL] = model.trim()
            prefs[Keys.LLM_ONLY_UNKNOWN] = onlyForUnknown
        }
    }

    suspend fun setCloudSyncEndpoint(endpoint: String) {
        context.dataStore.edit { it[Keys.CLOUD_SYNC_ENDPOINT] = endpoint.trim() }
    }

    suspend fun incrementPendingSummaryCount(): Int {
        var newCount = 0
        context.dataStore.edit { prefs ->
            newCount = (prefs[Keys.PENDING_SUMMARY_COUNT] ?: 0) + 1
            prefs[Keys.PENDING_SUMMARY_COUNT] = newCount
        }
        return newCount
    }

    suspend fun markSummarySent(sentAtMs: Long = System.currentTimeMillis()) {
        context.dataStore.edit { prefs ->
            prefs[Keys.PENDING_SUMMARY_COUNT] = 0
            prefs[Keys.LAST_SUMMARY_SENT_AT] = sentAtMs
        }
    }

    suspend fun setHealthCheckIntervalMinutes(minutes: Int) {
        val valid = when (minutes) {
            0, 15, 30 -> minutes
            else -> 15
        }
        context.dataStore.edit { it[Keys.HEALTH_CHECK_INTERVAL_MIN] = valid }
    }

    suspend fun setNotifyOnListenerDisconnect(enabled: Boolean) {
        context.dataStore.edit { it[Keys.NOTIFY_LISTENER_DISCONNECT] = enabled }
    }

    suspend fun setConsecutiveHealthDisconnects(count: Int) {
        context.dataStore.edit { it[Keys.CONSECUTIVE_HEALTH_DISCONNECTS] = count.coerceAtLeast(0) }
    }

    suspend fun addDismissedDuplicatePair(pairKey: String) {
        val clean = pairKey.trim()
        if (clean.isBlank()) return
        context.dataStore.edit { prefs ->
            val current = prefs[Keys.DISMISSED_DUPLICATE_PAIRS]
                ?.split(",")
                ?.map { it.trim() }
                ?.filter { it.isNotBlank() }
                ?.toMutableList()
                ?: mutableListOf()
            if (clean !in current) {
                current += clean
            }
            val capped = if (current.size > 500) current.takeLast(500) else current
            prefs[Keys.DISMISSED_DUPLICATE_PAIRS] = capped.joinToString(",")
        }
    }
}
