package com.childsafety.engine.service

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.childsafety.engine.ChildSafetyApplication
import com.childsafety.engine.MainActivity
import com.childsafety.engine.R
import com.childsafety.engine.capture.MediaProjectionService
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.limits.UsageGuardService
import com.childsafety.engine.logging.AppLogger

class WatchdogWorker(private val context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        FamilyStore.init(context)
        UsageGuardService.startIfNeeded(context)
        // Only remind when the parent turned the optional screen protection on.
        if (FamilyStore.state.value.screenProtectionEnabled && !MediaProjectionService.isServiceRunning) {
            val launchIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            }
            val pendingIntent = PendingIntent.getActivity(
                context,
                0,
                launchIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            val notification = NotificationCompat.Builder(context, ChildSafetyApplication.CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_safeframe)
                .setContentTitle(context.getString(R.string.watchdog_title))
                .setContentText(context.getString(R.string.watchdog_text))
                .setContentIntent(pendingIntent)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setAutoCancel(true)
                .build()

            try {
                val notificationManager = NotificationManagerCompat.from(context)
                notificationManager.notify(9999, notification)
            } catch (e: Exception) {
                AppLogger.e("WatchdogWorker", "Failed to show watchdog notification", e)
            }
        }
        
        return Result.success()
    }
}
