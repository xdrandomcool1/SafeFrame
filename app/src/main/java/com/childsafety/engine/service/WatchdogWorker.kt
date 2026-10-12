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
import com.childsafety.engine.logging.AppLogger

class WatchdogWorker(private val context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        AppLogger.i("WatchdogWorker", "Checking if SafeFrame protection is running...")
        
        if (!MediaProjectionService.isServiceRunning) {
            AppLogger.w("WatchdogWorker", "Protection is NOT running! Alerting user.")
            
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
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle("⚠️ SafeFrame Szünetel!")
                .setContentText("A védelem leállt. Kattints ide az újraindításhoz!")
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setFullScreenIntent(pendingIntent, true)
                .setAutoCancel(true)
                .build()

            try {
                // Ignore permission check for now as we have POST_NOTIFICATIONS in manifest
                val notificationManager = NotificationManagerCompat.from(context)
                notificationManager.notify(9999, notification)
            } catch (e: Exception) {
                AppLogger.e("WatchdogWorker", "Failed to show watchdog notification", e)
            }
        }
        
        return Result.success()
    }
}
