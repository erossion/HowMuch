package com.howmuch.app.service

import android.content.Context
import androidx.core.app.NotificationManagerCompat
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.howmuch.app.data.preferences.AppPreferencesRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

@HiltWorker
class ListenerHealthWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val preferencesRepository: AppPreferencesRepository,
    private val diagnostics: ListenerDiagnostics,
    private val notificationHubManager: NotificationHubManager
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val settings = preferencesRepository.current()
        if (settings.healthCheckIntervalMinutes <= 0) {
            return Result.success()
        }

        val permissionGranted = NotificationManagerCompat
            .getEnabledListenerPackages(applicationContext)
            .contains(applicationContext.packageName)
        if (!permissionGranted) {
            return Result.success()
        }

        if (diagnostics.state.value.notificationListenerConnected) {
            if (settings.consecutiveHealthDisconnects > 0) {
                preferencesRepository.setConsecutiveHealthDisconnects(0)
                notificationHubManager.cancelListenerDisconnectedAlert()
            }
            return Result.success()
        }

        val misses = settings.consecutiveHealthDisconnects + 1
        preferencesRepository.setConsecutiveHealthDisconnects(misses)
        if (misses == 1) {
            HowMuchNotificationListenerService.requestRebindSafe(applicationContext)
        } else {
            HowMuchNotificationListenerService.forceRestartListener(applicationContext)
            if (settings.notifyOnListenerDisconnect && (misses == 2 || misses % 4 == 0)) {
                notificationHubManager.postListenerDisconnectedAlert()
            }
        }
        return Result.success()
    }
}
