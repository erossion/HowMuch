package com.howmuch.app.service

import android.app.Notification
import android.provider.Telephony
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.howmuch.app.data.preferences.AppPreferencesRepository
import com.howmuch.app.domain.interfaces.AccountingStore
import com.howmuch.app.domain.model.DataSource
import com.howmuch.app.domain.model.RawEventInput
import dagger.hilt.android.AndroidEntryPoint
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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    companion object {
        private val BUILT_IN_SMS_PACKAGES = setOf(
            "com.android.mms",
            "com.vivo.message",
            "com.google.android.apps.messaging",
            "com.android.messaging"
        )
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        // Line-1 self-package guard to prevent infinite notification loops
        if (sbn == null || sbn.packageName == packageName) return

        val notif = sbn.notification ?: return
        val isGroupSummary = (notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0
        val extras = notif.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty().trim()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().trim()
        val content = if (bigText.length > text.length) bigText else text

        if (title.isBlank() && content.isBlank()) return

        val pkg = sbn.packageName
        val postTime = sbn.postTime.takeIf { it > 0L } ?: System.currentTimeMillis()
        val key = sbn.key

        scope.launch {
            val defaultSmsPkg = runCatching { Telephony.Sms.getDefaultSmsPackage(this@HowMuchNotificationListenerService) }.getOrNull()
            val isSmsPkg = pkg in BUILT_IN_SMS_PACKAGES || pkg == defaultSmsPkg
            val customRulePkgs = store.getEnabledParseRules().map { it.packageName }.toSet()

            val source = when {
                pkg == "com.icbc" -> DataSource.ICBC_APP
                pkg == "com.cmbchina.pb" || pkg.contains("cmbchina") -> DataSource.CMB_APP
                pkg == "com.tencent.mm" -> DataSource.WECHAT_NOTIFY
                pkg == "com.eg.android.AlipayGphone" -> DataSource.ALIPAY_NOTIFY
                pkg == "com.unionpay" -> DataSource.UNIONPAY_NOTIFY
                isSmsPkg -> detectSmsSource(title, content)
                pkg in customRulePkgs -> DataSource.GENERIC_BANK_NOTIFY
                else -> return@launch
            }

            // Persist & parse BEFORE attempting any notification cancellation
            val result = coordinator.processIncomingEvent(
                RawEventInput(
                    source = source,
                    packageName = pkg,
                    rawTitle = title,
                    rawContent = content,
                    occurredAt = postTime
                )
            )

            if (!result.isFinancialEvent) return@launch
            if (isGroupSummary) return@launch

            val settings = preferencesRepository.current()
            val shouldCancel = when {
                pkg == "com.icbc" -> settings.cancelIcbcNotify
                pkg == "com.cmbchina.pb" || pkg.contains("cmbchina") -> settings.cancelCmbNotify
                pkg == "com.unionpay" -> settings.cancelUnionPayNotify
                pkg == "com.eg.android.AlipayGphone" -> settings.cancelAlipayNotify
                isSmsPkg -> settings.cancelSmsNotify
                pkg == "com.tencent.mm" -> {
                    // Extra guard: only cancel standalone WeChat Pay alerts, never chat notifications
                    val isStandalonePay = (title.contains("微信支付") || content.contains("微信支付")) &&
                        !content.contains(":") && !content.contains("条消息")
                    settings.cancelWeChatPayNotify && isStandalonePay
                }
                else -> false
            }

            if (shouldCancel) {
                runCatching { cancelNotification(key) }
            }
        }
    }

    private fun detectSmsSource(title: String, content: String): DataSource = when {
        title.contains("95588") || content.contains("工商银行") || content.contains("工行") -> DataSource.ICBC_SMS
        title.contains("95555") || content.contains("招商银行") || content.contains("招行") -> DataSource.CMB_SMS
        else -> DataSource.GENERIC_BANK_SMS
    }
}
