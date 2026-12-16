package com.howmuch.app.service

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.howmuch.app.data.preferences.AppPreferencesRepository
import com.howmuch.app.domain.model.NotificationMode
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Calendar
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SummaryAlarmScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferencesRepository: AppPreferencesRepository
) {
    companion object {
        private const val UNIQUE_WORK_NAME = "howmuch_periodic_summary_work"
    }

    suspend fun scheduleNext() {
        val settings = preferencesRepository.current()
        val wm = WorkManager.getInstance(context)
        val shouldSchedule = (settings.notificationMode == NotificationMode.PERIODIC_SUMMARY ||
            settings.notificationMode == NotificationMode.HYBRID) &&
            settings.periodicTimeEnabled &&
            settings.periodicTimes.isNotEmpty()

        if (!shouldSchedule) {
            wm.cancelUniqueWork(UNIQUE_WORK_NAME)
            return
        }

        val now = Calendar.getInstance()
        val nowMs = now.timeInMillis
        val candidateDelays = settings.periodicTimes.mapNotNull { timeStr ->
            val parts = timeStr.split(":")
            val hour = parts.getOrNull(0)?.toIntOrNull() ?: return@mapNotNull null
            val min = parts.getOrNull(1)?.toIntOrNull() ?: return@mapNotNull null
            val target = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
                set(Calendar.MINUTE, min.coerceIn(0, 59))
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                if (timeInMillis <= nowMs + 10_000L) {
                    add(Calendar.DAY_OF_YEAR, 1)
                }
            }
            target.timeInMillis - nowMs
        }

        val nextDelayMs = candidateDelays.minOrNull() ?: TimeUnit.HOURS.toMillis(6)
        val request = OneTimeWorkRequestBuilder<SummaryWorker>()
            .setInitialDelay(nextDelayMs, TimeUnit.MILLISECONDS)
            .build()
        wm.enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.REPLACE, request)
    }
}
