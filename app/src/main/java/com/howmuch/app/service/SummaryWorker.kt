package com.howmuch.app.service

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.howmuch.app.data.preferences.AppPreferencesRepository
import com.howmuch.app.domain.model.NotificationMode
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

@HiltWorker
class SummaryWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val preferencesRepository: AppPreferencesRepository,
    private val notificationHubManager: NotificationHubManager,
    private val summaryAlarmScheduler: SummaryAlarmScheduler
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app=applicationContext as com.howmuch.app.HowMuchApplication
        if(app.startup.value!=com.howmuch.app.HowMuchApplication.Startup.READY) return Result.retry()
        val settings = preferencesRepository.current()
        if ((settings.notificationMode == NotificationMode.PERIODIC_SUMMARY ||
                settings.notificationMode == NotificationMode.HYBRID) &&
            settings.periodicTimeEnabled
        ) {
            notificationHubManager.sendPeriodicSummaryNow()
        }
        summaryAlarmScheduler.scheduleNext()
        return Result.success()
    }
}
