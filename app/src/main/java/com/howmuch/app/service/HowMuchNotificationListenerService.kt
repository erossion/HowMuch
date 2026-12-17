package com.howmuch.app.service

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Telephony
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.howmuch.app.data.local.entity.RawEventEntity
import com.howmuch.app.data.preferences.AppPreferencesRepository
import com.howmuch.app.domain.interfaces.AccountingStore
import com.howmuch.app.domain.model.DataSource
import com.howmuch.app.domain.model.RawEventInput
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class HowMuchNotificationListenerService : NotificationListenerService() {

    @Inject lateinit var coordinator: TransactionIngestionCoordinator
    @Inject lateinit var store: AccountingStore
    @Inject lateinit var preferencesRepository: AppPreferencesRepository
    @Inject lateinit var diagnostics: ListenerDiagnostics
    @Inject lateinit var notificationHubManager: NotificationHubManager

    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        diagnostics.recordError("Listener协程异常: ${throwable.message ?: throwable.javaClass.simpleName}")
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    companion object {
        private val BUILT_IN_SMS_PACKAGES = setOf(
            "com.android.mms",
            "com.android.mms.service",
            "com.vivo.message",
            "com.vivo.mms",
            "com.bbk.mms",
            "com.google.android.apps.messaging",
            "com.android.messaging"
        )

        private val FINANCIAL_ANCHORS = listOf(
            "工商银行", "工银", "招商银行", "招行", "掌上生活", "云闪付", "微信支付", "支付宝", "95588", "95555"
        )

        fun requestRebindSafe(context: Context) {
            runCatching {
                requestRebind(ComponentName(context, HowMuchNotificationListenerService::class.java))
            }
        }

        fun forceRestartListener(context: Context) {
            runCatching {
                val pm = context.packageManager
                val cn = ComponentName(context, HowMuchNotificationListenerService::class.java)
                pm.setComponentEnabledSetting(
                    cn,
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP
                )
                pm.setComponentEnabledSetting(
                    cn,
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP
                )
                requestRebindSafe(context)
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        diagnostics.setNotificationConnected(true)
        scope.launch {
            preferencesRepository.setConsecutiveHealthDisconnects(0)
            notificationHubManager.cancelListenerDisconnectedAlert()
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        diagnostics.setNotificationConnected(false)
        requestRebindSafe(this)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        // Line-1 self-package guard to prevent infinite notification loops
        if (sbn == null || sbn.packageName in setOf(packageName, "com.howmuch.app", "com.howmuch.app.beta", "com.howmuch.app.debug")) return

        val notif = sbn.notification ?: return
        val isGroupSummary = (notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0
        val extras = notif.extras
        val title = listOfNotNull(
            extras?.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString(),
            extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        ).firstOrNull { it.isNotBlank() }.orEmpty().trim()

        val textLines = extras?.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotBlank) }
            ?.joinToString(" ")
            .orEmpty()

        val bodyParts = listOfNotNull(
            extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()?.takeIf(String::isNotBlank),
            extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()?.takeIf(String::isNotBlank),
            textLines.takeIf(String::isNotBlank),
            extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim()?.takeIf(String::isNotBlank),
            extras?.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)?.toString()?.trim()?.takeIf(String::isNotBlank),
            notif.tickerText?.toString()?.trim()?.takeIf(String::isNotBlank)
        ).distinct()

        val content = bodyParts.joinToString(" ").trim()
        val pkg = sbn.packageName
        diagnostics.recordNotificationSeen(pkg, title.ifBlank { content })

        if (title.isBlank() && content.isBlank()) return

        val postTime = sbn.postTime.takeIf { it > 0L } ?: System.currentTimeMillis()
        val key = sbn.key
        val combined = "$title $content"

        scope.launch {
            try {
                val settings = preferencesRepository.current()
                val defaultSmsPkg = runCatching {
                    Telephony.Sms.getDefaultSmsPackage(this@HowMuchNotificationListenerService)
                }.getOrNull()
                val isSmsPkg = pkg in BUILT_IN_SMS_PACKAGES || pkg == defaultSmsPkg
                val customRulePkgs = store.getEnabledParseRules()
                    .map { it.packageName }
                    .filter { it.isNotBlank() && it != "*" }
                    .toSet()

                val isBuiltInFinancialPkg = pkg == "com.icbc" || pkg.startsWith("com.icbc.") ||
                    pkg == "cmb.pb" || pkg.startsWith("cmb.") || pkg.contains("cmbchina") ||
                    pkg == "com.tencent.mm" ||
                    pkg == "com.eg.android.AlipayGphone" ||
                    pkg == "com.unionpay" || pkg.startsWith("com.unionpay.") ||
                    isSmsPkg

                val isCustomPkg = pkg in customRulePkgs || pkg in settings.customMonitoredPackages
                val hasFinancialAnchor = FINANCIAL_ANCHORS.any { combined.contains(it) }

                val source = when {
                    pkg == "com.icbc" || pkg.startsWith("com.icbc.") -> DataSource.ICBC_APP
                    pkg == "cmb.pb" || pkg.startsWith("cmb.") || pkg.contains("cmbchina") -> DataSource.CMB_APP
                    pkg == "com.tencent.mm" -> DataSource.WECHAT_NOTIFY
                    pkg == "com.eg.android.AlipayGphone" -> DataSource.ALIPAY_NOTIFY
                    pkg == "com.unionpay" || pkg.startsWith("com.unionpay.") -> DataSource.UNIONPAY_NOTIFY
                    isSmsPkg -> detectSmsSource(title, content)
                    isCustomPkg -> DataSource.GENERIC_BANK_NOTIFY
                    hasFinancialAnchor -> detectAnchorSource(combined)
                    else -> {
                        if (settings.debugCaptureAllNotifications) {
                            store.upsertRawEvent(
                                RawEventEntity(
                                    source = DataSource.GENERIC_BANK_NOTIFY,
                                    packageName = pkg,
                                    rawTitle = title,
                                    rawContent = content.take(600),
                                    confidence = 0,
                                    fingerprint = "diag_${pkg}_$postTime",
                                    occurredAt = postTime,
                                    isMerged = false,
                                    ignoreReason = "全量抓包记录 (包名: $pkg)"
                                )
                            )
                            store.trimOldRawEvents(300)
                        }
                        return@launch
                    }
                }

                // Persist & parse BEFORE attempting any notification cancellation
                val result = coordinator.processIncomingEvent(
                    input = RawEventInput(
                        source = source,
                        packageName = pkg,
                        rawTitle = title,
                        rawContent = content,
                        occurredAt = postTime
                    ),
                    isMonitoredPackage = isBuiltInFinancialPkg || isCustomPkg || hasFinancialAnchor
                )

                if (!result.isFinancialEvent) return@launch
                if (isGroupSummary) return@launch

                val shouldCancel = when {
                    pkg == "com.icbc" || pkg.startsWith("com.icbc.") -> settings.cancelIcbcNotify
                    pkg == "cmb.pb" || pkg.startsWith("cmb.") || pkg.contains("cmbchina") -> settings.cancelCmbNotify
                    pkg == "com.unionpay" || pkg.startsWith("com.unionpay.") -> settings.cancelUnionPayNotify
                    pkg == "com.eg.android.AlipayGphone" -> settings.cancelAlipayNotify
                    isSmsPkg -> settings.cancelSmsNotify
                    pkg == "com.tencent.mm" -> {
                        val isStandalonePay = (title.contains("微信支付") || content.contains("微信支付")) &&
                            !content.contains(":") && !content.contains("条消息")
                        settings.cancelWeChatPayNotify && isStandalonePay
                    }
                    else -> false
                }

                if (shouldCancel) {
                    runCatching { cancelNotification(key) }
                }
            } catch (t: Throwable) {
                diagnostics.recordError("${pkg}: ${t.message ?: t.javaClass.simpleName}")
            }
        }
    }

    private fun detectSmsSource(title: String, content: String): DataSource = when {
        title.contains("95588") || content.contains("工商银行") || content.contains("工行") -> DataSource.ICBC_SMS
        title.contains("95555") || content.contains("招商银行") || content.contains("招行") -> DataSource.CMB_SMS
        else -> DataSource.GENERIC_BANK_SMS
    }

    private fun detectAnchorSource(combined: String): DataSource = when {
        combined.contains("工商银行") || combined.contains("工银") || combined.contains("95588") -> DataSource.ICBC_APP
        combined.contains("招商银行") || combined.contains("招行") || combined.contains("掌上生活") || combined.contains("95555") -> DataSource.CMB_APP
        combined.contains("云闪付") -> DataSource.UNIONPAY_NOTIFY
        combined.contains("微信支付") -> DataSource.WECHAT_NOTIFY
        combined.contains("支付宝") -> DataSource.ALIPAY_NOTIFY
        else -> DataSource.GENERIC_BANK_NOTIFY
    }
}
