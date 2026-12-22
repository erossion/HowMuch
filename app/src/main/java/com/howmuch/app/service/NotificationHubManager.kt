package com.howmuch.app.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.howmuch.app.R
import com.howmuch.app.data.local.SeedData
import com.howmuch.app.data.local.entity.TransactionEntity
import com.howmuch.app.data.preferences.AppPreferencesRepository
import com.howmuch.app.data.preferences.AppSettings
import com.howmuch.app.domain.engine.AccountingEngine
import com.howmuch.app.domain.engine.BudgetCycleCalculator
import com.howmuch.app.domain.engine.DuplicateDetector
import com.howmuch.app.domain.interfaces.AccountingStore
import com.howmuch.app.domain.model.AmountFormatter
import com.howmuch.app.domain.model.NotificationMode
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.domain.model.hasReviewReason
import com.howmuch.app.ui.MainActivity
import com.howmuch.app.ui.quick.QuickCategorizeActivity
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Calendar
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class NotificationHubManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: AccountingStore,
    private val accountingEngine: AccountingEngine,
    private val preferencesRepository: AppPreferencesRepository
) {
    companion object {
        const val CHANNEL_SINGLE = "tx_single"
        const val CHANNEL_SUMMARY = "tx_summary"
        const val CHANNEL_ALERT = "tx_alert"
        const val CHANNEL_KEEP_ALIVE = "keep_alive"

        const val EXTRA_TX_ID = "extra_tx_id"
        const val EXTRA_TX_VERSION = "extra_tx_version"
        const val EXTRA_TX_STATUS = "extra_tx_status"
        const val EXTRA_OPEN_SETTINGS_PAGE = "extra_open_settings_page"
        const val SUMMARY_NOTIFICATION_ID = 9001
        const val KEEP_ALIVE_NOTIFICATION_ID = 9002
        const val LISTENER_ALERT_NOTIFICATION_ID = 9003
    }

    fun ensureChannels() {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channels = listOf(
            NotificationChannel(CHANNEL_SINGLE, "单笔合并记账提醒", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "自动合并多渠道通知后的单笔记账确认提醒"
            },
            NotificationChannel(CHANNEL_SUMMARY, "周期收支汇总提醒", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "按设定时段或累计笔数发送的收支汇总日报"
            },
            NotificationChannel(CHANNEL_ALERT, "重点与预算预警提醒", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "大额支出、收入到账、待确认异常及预算超支提醒"
            },
            NotificationChannel(CHANNEL_KEEP_ALIVE, "后台低功耗保活服务", NotificationManager.IMPORTANCE_MIN).apply {
                description = "用于在 OriginOS 保持通知汇总与记账监听器稳定运行"
                setShowBadge(false)
            }
        )
        nm.createNotificationChannels(channels)
    }

    fun buildKeepAliveNotification(): Notification {
        ensureChannels()
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pi = PendingIntent.getActivity(
            context,
            100,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(context, CHANNEL_KEEP_ALIVE)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("HowMuch 自动记账运行中")
            .setContentText("正在低功耗守候动账通知与汇总调度")
            .setContentIntent(pi)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    suspend fun dispatchAfterDebounce(
        txId: String,
        isNewTransaction: Boolean,
        isDelayedBackfill: Boolean
    ): Boolean {
        if (isDelayedBackfill) return true // Delayed backfill silently enriches DB without annoying 2nd alert

        val tx = store.getTransactionById(txId) ?: return true
        if (tx.status == TransactionStatus.IGNORED) return true
        if (!canPostNotifications()) return false
        val settings = preferencesRepository.current()

        // Check budget alert regardless of mode when hybrid budget alert is enabled
        val budgetAlert = if (tx.type == TransactionType.EXPENSE && settings.hybridNotifyBudgetAlert) {
            checkBudgetAlert(settings)
        } else null

        when (settings.notificationMode) {
            NotificationMode.SINGLE_MERGE -> {
                return postSingleTransactionNotification(tx, isAlert = budgetAlert != null, budgetAlert = budgetAlert)
            }
            NotificationMode.PERIODIC_SUMMARY -> {
                if (isNewTransaction) {
                    val count = preferencesRepository.incrementPendingSummaryCount()
                    if (settings.periodicCountEnabled && count >= settings.periodicCountThreshold) {
                        sendPeriodicSummaryNow()
                    }
                }
                if (budgetAlert != null) {
                    postBudgetAlertOnly(budgetAlert)
                }
            }
            NotificationMode.HYBRID -> {
                val isLargeExpense = settings.hybridNotifyLargeExpense &&
                    tx.type == TransactionType.EXPENSE &&
                    tx.baseAmountCents >= settings.hybridExpenseThresholdCents
                val isIncome = settings.hybridNotifyIncome &&
                    (tx.type == TransactionType.INCOME || tx.type == TransactionType.REFUND)
                val isLowConf = settings.hybridNotifyLowConfidence &&
                    tx.status == TransactionStatus.PENDING_REVIEW
                val isBudgetTrigger = budgetAlert != null

                if (isLargeExpense || isIncome || isLowConf || isBudgetTrigger) {
                    return postSingleTransactionNotification(
                        tx = tx,
                        isAlert = true,
                        budgetAlert = budgetAlert
                    )
                } else if (isNewTransaction) {
                    val count = preferencesRepository.incrementPendingSummaryCount()
                    if (settings.periodicCountEnabled && count >= settings.periodicCountThreshold) {
                        sendPeriodicSummaryNow()
                    }
                }
            }
        }
        return true
    }

    private suspend fun checkBudgetAlert(settings: AppSettings): String? {
        val cycle = BudgetCycleCalculator.currentCycle(settings.budgetCycleStartDay)
        val progresses = accountingEngine.computeBudgetProgress(cycle)
        val exceeded = progresses.firstOrNull { it.percent >= it.budget.alertPercent2 }
        if (exceeded != null) {
            return "预算超支预警：${exceeded.budget.name}已用 ${exceeded.percent}%（${AmountFormatter.formatCentsPlain(exceeded.spentCents)} / ${AmountFormatter.formatCentsPlain(exceeded.budget.limitCents)}）"
        }
        val warning = progresses.firstOrNull { it.percent >= it.budget.alertPercent1 }
        if (warning != null) {
            return "预算提醒：${warning.budget.name}已达 ${warning.percent}%"
        }
        return null
    }

    private suspend fun postSingleTransactionNotification(
        tx: TransactionEntity,
        isAlert: Boolean,
        budgetAlert: String?
    ): Boolean {
        if (!canPostNotifications()) return false
        ensureChannels()

        val settings = preferencesRepository.current()
        val recent10m = store.getTransactionsInRange(tx.occurredAt - 10 * 60_000L, tx.occurredAt + 10 * 60_000L)
        val suspect = DuplicateDetector.findSuspectForTransaction(tx, recent10m, settings.dismissedDuplicatePairs)

        val account = store.getAccountById(tx.accountId)
        val targetAcc = tx.targetAccountId?.let { store.getAccountById(it) }
        val category = tx.categoryId?.let { store.getCategoryById(it) }

        val amountStr = AmountFormatter.formatSigned(
            baseCents = tx.baseAmountCents,
            type = tx.type,
            originalCents = tx.originalAmountCents,
            originalCurrency = tx.originalCurrency
        )
        val typeTag = tx.type.label
        val title = "[$typeTag] ${tx.title}  $amountStr"

        val accountFlow = if (tx.type == TransactionType.TRANSFER && targetAcc != null) {
            "${account?.name.orEmpty()} → ${targetAcc.name}"
        } else {
            account?.name ?: "默认账户"
        }
        val catText = category?.name ?: (tx.transferSubType?.label ?: tx.type.label)
        val statusText = if (tx.status == TransactionStatus.PENDING_REVIEW) " · 待确认" else ""
        val body = buildString {
            append("$accountFlow · $catText$statusText")
            if (tx.sourceCount > 1) append(" · 已合并${tx.sourceCount}条提醒")
            if (suspect != null) append("\n⚠ 疑似与刚才一笔同金额流水重复，点此核对")
            if (!budgetAlert.isNullOrBlank()) append("\n$budgetAlert")
            else if (tx.autoNote.isNotBlank()) append("\n${tx.autoNote}")
        }

        val detailIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_TX_ID, tx.id)
        }
        val contentPi = PendingIntent.getActivity(
            context,
            tx.id.hashCode(),
            detailIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val quickCatIntent = Intent(context, QuickCategorizeActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_TX_ID, tx.id)
            putExtra(EXTRA_TX_VERSION, tx.syncVersion)
            putExtra(EXTRA_TX_STATUS, tx.status.name)
        }
        val quickCatPi = PendingIntent.getActivity(
            context,
            tx.id.hashCode() + 1,
            quickCatIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val ignoreIntent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_IGNORE_TX
            putExtra(EXTRA_TX_ID, tx.id)
            putExtra(EXTRA_TX_VERSION, tx.syncVersion)
            putExtra(EXTRA_TX_STATUS, tx.status.name)
        }
        val ignorePi = PendingIntent.getBroadcast(
            context,
            tx.id.hashCode() + 3,
            ignoreIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val channelId = if (isAlert || suspect != null) CHANNEL_ALERT else CHANNEL_SINGLE
        val builder = NotificationCompat.Builder(context, channelId)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(contentPi)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "改分类/备注", if (tx.hasReviewReason || tx.type == TransactionType.TRANSFER) contentPi else quickCatPi)
            .addAction(0, "核对账户", contentPi)
            .addAction(0, "忽略", ignorePi)

        return tryNotify(tx.id.hashCode(), builder.build())
    }

    private fun postBudgetAlertOnly(alertMessage: String) {
        if (!canPostNotifications()) return
        ensureChannels()
        val intent = Intent(context, MainActivity::class.java)
        val pi = PendingIntent.getActivity(
            context,
            9010,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ALERT)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("HowMuch 预算预警")
            .setContentText(alertMessage)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        tryNotify(9010, notification)
    }

    suspend fun sendPeriodicSummaryNow(): Boolean {
        if (!canPostNotifications()) return false
        ensureChannels()
        val settings = preferencesRepository.current()
        val now = System.currentTimeMillis()
        val sinceMs = if (settings.lastSummarySentAtMs > 0L) {
            settings.lastSummarySentAtMs
        } else {
            Calendar.getInstance(java.util.TimeZone.getTimeZone("Asia/Shanghai")).apply {
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        }

        val recent = store.getTransactionsInRange(sinceMs, now)
            .filter { it.status != TransactionStatus.IGNORED && it.occurredAt > settings.lastSummarySentAtMs &&
                it.mergedSources.split(",").any { source -> source != "BILL_IMPORT" } }
        if (recent.isEmpty()) {
            preferencesRepository.markSummarySent(now)
            return false
        }

        val expenses = recent.filter { it.type == TransactionType.EXPENSE && it.status == TransactionStatus.BOOKED }
        val incomes = recent.filter { it.type == TransactionType.INCOME && it.status == TransactionStatus.BOOKED }
        val refunds = recent.filter { it.type == TransactionType.REFUND && it.status == TransactionStatus.BOOKED }
        val pendingUncat = recent.count {
            it.categoryId == SeedData.CAT_EXPENSE_UNCATEGORIZED ||
                it.categoryId == SeedData.CAT_INCOME_UNCATEGORIZED ||
                it.status == TransactionStatus.PENDING_REVIEW
        }

        val expSum = expenses.sumOf { it.baseAmountCents }
        val incSum = incomes.sumOf { it.baseAmountCents }
        val refSum = refunds.sumOf { it.baseAmountCents }

        val title = "记账汇总：支出 ${expenses.size}笔 ${AmountFormatter.formatCentsPlain(expSum)} · 收入 ${incomes.size}笔 ${AmountFormatter.formatCentsPlain(incSum)}"
        val lines = buildList {
            if (refunds.isNotEmpty()) add("另有退款 ${refunds.size} 笔 (+${AmountFormatter.formatCentsPlain(refSum)})")
            if (pendingUncat > 0) add("待分类/待确认：$pendingUncat 笔")
            recent.take(5).forEach { tx ->
                add("· [${tx.type.label}] ${tx.title} ${AmountFormatter.formatSigned(tx.baseAmountCents, tx.type)}")
            }
        }
        val body = lines.joinToString("\n")

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            context,
            SUMMARY_NOTIFICATION_ID,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_SUMMARY)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()

        if (!tryNotify(SUMMARY_NOTIFICATION_ID, notification)) return false
        preferencesRepository.markSummarySent(now)
        return true
    }

    fun cancelTransactionNotification(txId: String) {
        NotificationManagerCompat.from(context).cancel(txId.hashCode())
    }

    fun postListenerDisconnectedAlert() {
        if (!canPostNotifications()) return
        ensureChannels()
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_SETTINGS_PAGE, "PERMISSION_HEALTH")
        }
        val pi = PendingIntent.getActivity(
            context,
            LISTENER_ALERT_NOTIFICATION_ID,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ALERT)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("HowMuch 通知监听已与系统断开")
            .setContentText("连续后台巡检均检测到监听未连接，请点此打开权限体检恢复自动记账")
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText("连续后台巡检均检测到监听未连接，OriginOS 可能已回收监听绑定，请点此一键重绑恢复自动记账。")
            )
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        tryNotify(LISTENER_ALERT_NOTIFICATION_ID, notification)
    }

    fun cancelListenerDisconnectedAlert() {
        NotificationManagerCompat.from(context).cancel(LISTENER_ALERT_NOTIFICATION_ID)
    }

    fun postWeChatAmountFillPrompt(tx: TransactionEntity) {
        if (!canPostNotifications()) return
        ensureChannels()
        val quickIntent = Intent(context, QuickCategorizeActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_TX_ID, tx.id)
            putExtra(EXTRA_TX_VERSION, tx.syncVersion)
            putExtra(EXTRA_TX_STATUS, tx.status.name)
        }
        val pi = PendingIntent.getActivity(
            context,
            tx.id.hashCode() + 4,
            quickIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val ignoreIntent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_IGNORE_TX
            putExtra(EXTRA_TX_ID, tx.id)
            putExtra(EXTRA_TX_VERSION, tx.syncVersion)
            putExtra(EXTRA_TX_STATUS, tx.status.name)
        }
        val ignorePi = PendingIntent.getBroadcast(
            context,
            tx.id.hashCode() + 3,
            ignoreIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val body = "微信通知未携带数额。点此 1 秒填入金额入账；也可留待导入微信账单时自动核销补齐。"
        val notification = NotificationCompat.Builder(context, CHANNEL_ALERT)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(tx.title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .addAction(0, "1秒填金额", pi)
            .addAction(0, "忽略", ignorePi)
            .build()
        tryNotify(tx.id.hashCode(), notification)
    }

    private fun tryNotify(id: Int, notice: Notification): Boolean {
        if (!canPostNotifications()) return false
        return try {
            NotificationManagerCompat.from(context).notify(id,notice)
            true
        } catch (_: SecurityException) {
            false // permission may have changed between checking and posting
        }
    }

    private fun canPostNotifications(): Boolean {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else true
    }
}
