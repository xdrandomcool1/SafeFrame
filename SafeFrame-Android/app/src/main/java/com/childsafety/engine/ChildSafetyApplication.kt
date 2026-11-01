package com.childsafety.engine

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

class ChildSafetyApplication : Application() {

    companion object {
        const val CHANNEL_ID = "child_safety_engine_channel"
        const val CHANNEL_NAME = "SafeFrame"

        fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = context.getString(R.string.channel_protection_description)
                    setShowBadge(false)
                    lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
                }
                val manager = context.getSystemService(NotificationManager::class.java)
                manager?.createNotificationChannel(channel)
            }
        }

        fun getLastCrash(context: Context): String? {
            val file = File(context.filesDir, "crash_log.txt")
            return if (file.exists()) file.readText() else null
        }

        fun clearLastCrash(context: Context) {
            val file = File(context.filesDir, "crash_log.txt")
            if (file.exists()) file.delete()
        }
    }

    override fun onCreate() {
        super.onCreate()
        com.childsafety.engine.sync.FamilySync.init(this)
        com.childsafety.engine.sync.Push.init(this)
        com.childsafety.engine.sync.SyncNotifications.createChannels(this)
        // Crash handler first and synchronously: it must cover everything that follows.
        // Crash reports stay in filesDir/crash_log.txt; nothing is uploaded.
        installCrashHandler()

        // Everything else (log file I/O, WorkManager database) is deferred
        // off the main thread so it does not delay the first frame.
        com.childsafety.engine.family.FamilyStore.init(this)
        Thread({
            ensureChannel(this)
            com.childsafety.engine.logging.AppLogger.init(this)
            com.childsafety.engine.metrics.PerformanceMonitor.init(this)
            scheduleWatchdog()
        }, "SafeFrame-StartupInit").apply { priority = Thread.NORM_PRIORITY - 1 }.start()
    }

    private fun scheduleWatchdog() {
        // Watchdog Worker to ensure foreground service stays alive
        val watchdogRequest = androidx.work.PeriodicWorkRequestBuilder<com.childsafety.engine.service.WatchdogWorker>(
            15, java.util.concurrent.TimeUnit.MINUTES
        ).build()
        androidx.work.WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "SafeFrameWatchdog",
            androidx.work.ExistingPeriodicWorkPolicy.KEEP,
            watchdogRequest
        )
    }

    private fun installCrashHandler() {
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            // Suppress known Android Compose framework hover exit bug on Samsung pointer/touch events
            val isComposeHoverBug = throwable is IllegalStateException &&
                    throwable.message?.contains("ACTION_HOVER_EXIT") == true
            if (isComposeHoverBug) {
                return@setDefaultUncaughtExceptionHandler
            }

            try {
                com.childsafety.engine.logging.AppLogger.flush()
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val crashText = "Crash on ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, SDK ${Build.VERSION.SDK_INT}):\n${sw}"
                File(filesDir, "crash_log.txt").writeText(crashText)
            } catch (e: Exception) {
                e.printStackTrace()
            }
            defaultHandler?.uncaughtException(thread, throwable)
        }
    }
}

