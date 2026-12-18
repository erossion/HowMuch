package com.howmuch.app

import android.app.Application
import androidx.core.app.NotificationManagerCompat
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.howmuch.app.data.local.DatabaseSeeder
import com.howmuch.app.service.HowMuchNotificationListenerService
import com.howmuch.app.service.ListenerHealthScheduler
import com.howmuch.app.service.NotificationHubManager
import com.howmuch.app.service.SummaryAlarmScheduler
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class HowMuchApplication : Application(), Configuration.Provider {

    @Inject lateinit var ingestion: com.howmuch.app.service.TransactionIngestionCoordinator
    @Inject lateinit var backups: com.howmuch.app.service.ManagedBackups
    @Inject lateinit var workerFactory: HiltWorkerFactory
    @Inject lateinit var seeder: DatabaseSeeder
    @Inject lateinit var notificationHubManager: NotificationHubManager
    @Inject lateinit var summaryAlarmScheduler: SummaryAlarmScheduler
    @Inject lateinit var listenerHealthScheduler: ListenerHealthScheduler

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    enum class Startup { OPENING, READY, RETRY }
    private val state = kotlinx.coroutines.flow.MutableStateFlow(Startup.OPENING)
    val startup: kotlinx.coroutines.flow.StateFlow<Startup> get() = state

    fun retryOpening() {
        if (state.compareAndSet(Startup.RETRY, Startup.OPENING)) openLedger()
    }

    private fun openLedger() {
        appScope.launch {
            try {
                seeder.ensureSeeded()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                state.value = Startup.RETRY
                return@launch
            }
            state.value = Startup.READY
            runCatching { ingestion.recoverNotifications() }
            runCatching { summaryAlarmScheduler.scheduleNext() }
            runCatching { listenerHealthScheduler.syncSchedule() }
        }
    }

    override fun onCreate() {
        super.onCreate()
        runCatching { PDFBoxResourceLoader.init(applicationContext) }
        notificationHubManager.ensureChannels()
        if (NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)) {
            HowMuchNotificationListenerService.requestRebindSafe(this)
        }
        com.howmuch.app.service.schedulePlans(this)
        appScope.launch { runCatching { backups.resume() } }
        openLedger()
    }
}
