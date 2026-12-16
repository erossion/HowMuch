package com.howmuch.app

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.howmuch.app.data.local.DatabaseSeeder
import com.howmuch.app.service.NotificationHubManager
import com.howmuch.app.service.SummaryAlarmScheduler
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class HowMuchApplication : Application(), Configuration.Provider {

    @Inject lateinit var workerFactory: HiltWorkerFactory
    @Inject lateinit var seeder: DatabaseSeeder
    @Inject lateinit var notificationHubManager: NotificationHubManager
    @Inject lateinit var summaryAlarmScheduler: SummaryAlarmScheduler

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()
        notificationHubManager.ensureChannels()
        appScope.launch {
            seeder.ensureSeeded()
            summaryAlarmScheduler.scheduleNext()
        }
    }
}
