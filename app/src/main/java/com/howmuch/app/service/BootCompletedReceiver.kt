package com.howmuch.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import com.howmuch.app.data.preferences.AppPreferencesRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class BootCompletedReceiver : BroadcastReceiver() {

    @Inject lateinit var preferencesRepository: AppPreferencesRepository
    @Inject lateinit var listenerHealthScheduler: ListenerHealthScheduler

    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context ?: return
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return

        if (NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)) {
            HowMuchNotificationListenerService.requestRebindSafe(ctx)
        }

        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                listenerHealthScheduler.syncSchedule()
                val settings = preferencesRepository.current()
                if (settings.keepAliveServiceEnabled) {
                    runCatching { KeepAliveForegroundService.start(ctx) }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
