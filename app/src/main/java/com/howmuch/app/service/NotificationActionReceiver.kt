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
        const val ACTION_MARK_TRANSFER = "com.howmuch.app.ACTION_MARK_TRANSFER"
        const val ACTION_IGNORE_TX = "com.howmuch.app.ACTION_IGNORE_TX"
    }

    @Inject lateinit var store: AccountingStore
    @Inject lateinit var accountingEngine: AccountingEngine
    @Inject lateinit var notificationHubManager: NotificationHubManager

    override fun onReceive(context: Context, intent: Intent) {
        val txId = intent.getStringExtra(NotificationHubManager.EXTRA_TX_ID) ?: return
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                when (intent.action) {
                    ACTION_MARK_TRANSFER -> {
                        val tx = store.getTransactionById(txId)
                        if (tx != null && tx.type != TransactionType.TRANSFER) {
                            accountingEngine.applyBalanceEffect(tx, reverse = true)
                            val updated = tx.copy(
                                type = TransactionType.TRANSFER,
                                transferSubType = TransferSubType.GENERAL_TRANSFER,
                                categoryId = null,
                                autoNote = "${tx.autoNote} | 通知栏快捷标为内部转账",
                                updatedAt = System.currentTimeMillis(),
                                syncVersion = tx.syncVersion + 1
                            )
                            store.upsertTransaction(updated)
                            accountingEngine.applyBalanceEffect(updated, reverse = false)
                        }
                        notificationHubManager.cancelTransactionNotification(txId)
                    }
                    ACTION_IGNORE_TX -> {
                        accountingEngine.changeTransactionStatus(txId, TransactionStatus.IGNORED)
                        notificationHubManager.cancelTransactionNotification(txId)
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
