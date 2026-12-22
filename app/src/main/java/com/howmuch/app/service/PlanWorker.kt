package com.howmuch.app.service

import android.app.*
import android.content.*
import androidx.hilt.work.HiltWorker
import androidx.work.*
import com.howmuch.app.data.local.HowMuchDatabase
import com.howmuch.app.ui.MainActivity
import dagger.assisted.*
import androidx.room.withTransaction
import java.util.concurrent.TimeUnit

fun schedulePlans(context:Context) {
    val work=PeriodicWorkRequestBuilder<PlanWorker>(1,TimeUnit.HOURS).build()
    WorkManager.getInstance(context).enqueueUniquePeriodicWork("planned-payments",ExistingPeriodicWorkPolicy.KEEP,work)
}

@HiltWorker
class PlanWorker @AssistedInject constructor(@Assisted context:Context,@Assisted params:WorkerParameters,
    private val database:HowMuchDatabase):CoroutineWorker(context,params) {
    override suspend fun doWork():Result {
        val app=applicationContext as com.howmuch.app.HowMuchApplication
        if(app.startup.value!=com.howmuch.app.HowMuchApplication.Startup.READY) return Result.retry()
        val manager=applicationContext.getSystemService(NotificationManager::class.java)
        if(!manager.areNotificationsEnabled()) return Result.success()
        val plans=database.timeline()
        val due=plans.due(System.currentTimeMillis())
        if(due.isEmpty()) return Result.success()
        manager.createNotificationChannel(NotificationChannel("plans","计划到期提醒",NotificationManager.IMPORTANCE_DEFAULT))
        val open=PendingIntent.getActivity(applicationContext,0,Intent(applicationContext,MainActivity::class.java).setAction("howmuch.plans"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        try {
            manager.notify(63007,Notification.Builder(applicationContext,"plans").setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentTitle("HowMuch · 计划到期").setContentText("请在计划页核对实际流水")
                .setContentIntent(open).setAutoCancel(true).setVisibility(Notification.VISIBILITY_PRIVATE).build())
        } catch(_:SecurityException) { return Result.success() }
        database.withTransaction {
            for(plan in due) if(plans.plan(plan.id)==plan) plans.save(plan.copy(reminded=true))
        }
        return Result.success()
    }
}
