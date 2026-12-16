package com.howmuch.app.service

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.howmuch.app.data.preferences.AppPreferencesRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ListenerHealthScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val preferencesRepository: AppPreferencesRepository
) {
    companion object {
        private const val UNIQUE_WORK_NAME = "howmuch_listener_health_work"
    }

    suspend fun syncSchedule() {
        val intervalMinutes = preferencesRepository.current().healthCheckIntervalMinutes
        val wm = WorkManager.getInstance(context)
        if (intervalMinutes <= 0) {
            wm.cancelUniqueWork(UNIQUE_WORK_NAME)
            return
        }
        val period = intervalMinutes.coerceAtLeast(15).toLong()
        val request = PeriodicWorkRequestBuilder<ListenerHealthWorker>(period, TimeUnit.MINUTES)
            .build()
        wm.enqueueUniquePeriodicWork(
            UNIQUE_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }
}
