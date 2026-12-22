package com.howmuch.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.howmuch.app.domain.engine.AccountingEngine
import com.howmuch.app.domain.interfaces.AccountingStore
import com.howmuch.app.domain.model.TransactionStatus
import com.howmuch.app.domain.model.TransactionType
import com.howmuch.app.domain.model.TransferSubType
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class NotificationActionReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_IGNORE_TX = "com.howmuch.app.ACTION_IGNORE_TX"
    }

    @Inject lateinit var prefs: com.howmuch.app.data.preferences.AppPreferencesRepository
    @Inject lateinit var store: AccountingStore
    @Inject lateinit var accountingEngine: AccountingEngine
    @Inject lateinit var notificationHubManager: NotificationHubManager

    override fun onReceive(context: Context, intent: Intent) {
        val txId = intent.getStringExtra(NotificationHubManager.EXTRA_TX_ID) ?: return
        val expectedVersion = if (intent.hasExtra(NotificationHubManager.EXTRA_TX_VERSION)) {
            intent.getLongExtra(NotificationHubManager.EXTRA_TX_VERSION, -1L).takeIf { it > 0L }
        } else null
        val expectedStatus = intent.getStringExtra(NotificationHubManager.EXTRA_TX_STATUS)
            ?.let { raw -> runCatching { TransactionStatus.valueOf(raw) }.getOrNull() }
        val appContext = context.applicationContext
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                if (prefs.current().biometricLockEnabled) return@launch
                when (intent.action) {
                    ACTION_IGNORE_TX -> {
                        if (expectedVersion == null) {
                            showToast(appContext, "旧通知已失效，请打开应用核对")
                            return@launch
                        }
                        val result = accountingEngine.changeTransactionStatusChecked(
                            txId = txId,
                            newStatus = TransactionStatus.IGNORED,
                            expectedVersion = expectedVersion,
                            expectedStatus = expectedStatus
                        )
                        when (result.kind) {
                            com.howmuch.app.domain.engine.StatusChangeKind.UPDATED,
                            com.howmuch.app.domain.engine.StatusChangeKind.UNCHANGED -> {
                                notificationHubManager.cancelTransactionNotification(txId)
                            }
                            else -> {
                                showToast(appContext, result.message)
                            }
                        }
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showToast(appContext, "操作失败，请打开应用核对")
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun showToast(context: Context, message: String) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_LONG).show()
        }
    }
}
