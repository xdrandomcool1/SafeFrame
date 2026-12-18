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

    /**
     * Scope for work that must finish even if the screen that started it goes away (the
     * "Minden adat törlése" wipe). Not tied to any activity's lifecycle.
     */
    val appScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default
    )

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
        // 3.6.1: the native crash breaker decides before anything in this process can call the
        // Rust engine (crypto in sync, the DNS filter, the keyboard, the model preload).
        com.childsafety.engine.nativebridge.NativeCrashGuard.onProcessStart(this)
        com.childsafety.engine.sync.FamilySync.init(this)
        com.childsafety.engine.sync.FamilyActions.init(this)
        com.childsafety.engine.sync.Push.init(this)
        com.childsafety.engine.sync.SyncNotifications.createChannels(this)
        // Crash handler first and synchronously: it must cover everything that follows.
        // Crash reports stay in filesDir/crash_log.txt; nothing is uploaded.
        installCrashHandler()

        // Everything else (log file I/O, WorkManager database) is deferred
        // off the main thread so it does not delay the first frame.
        com.childsafety.engine.family.FamilyStore.init(this)
        Thread({
            val s = com.childsafety.engine.family.FamilyStore.state.value
            com.childsafety.engine.ui.LauncherIcon.syncWidgets(this, s.onboarded && s.role == com.childsafety.engine.family.DeviceRole.PARENT)
            ensureChannel(this)
            com.childsafety.engine.logging.AppLogger.init(this)
            com.childsafety.engine.nativebridge.NativeCrashGuard.logDecisionOnce()
            com.childsafety.engine.metrics.PerformanceMonitor.init(this)
            scheduleWatchdog()
            // 2.18.1: the self-update also checks in the background (update/UpdateWorker.kt).
            com.childsafety.engine.update.AppUpdater.schedule(this)
            preloadModelIfProtectionWanted()
        }, "SafeFrame-StartupInit").apply { priority = Thread.NORM_PRIORITY - 1 }.start()
    }

    /**
     * 2.8.0 (idea 5): warm the model up on this startup thread when the phone is a child phone
     * that should be protecting, so the first analysed frame after the parent allows capture is
     * not stuck behind a 1-2 s model load + warm-up. Never on the main thread, never when the app
     * was not onboarded or this is a parent-only phone (nothing would use the model), and never
     * fatal: a failure here just means the service loads the model itself as before.
     *
     * warmUp() + close() is the only preload the cascade engine offers today (processFrame,
     * computeRecommendedFps, warmUp, close), and the model runtime is not exposed here, so this
     * does not invent a second entry point. The 3.2 MB asset read, the ONNX graph build and the
     * arenas are then already in the page cache / native heap when the service warms up for real,
     * which is where most of the 1-2 s went.
     */
    private fun preloadModelIfProtectionWanted() {
        try {
            if (!com.childsafety.engine.capture.ProtectionController.wanted()) return
            if (com.childsafety.engine.capture.MediaProjectionService.isServiceRunning) return
            val engine = com.childsafety.engine.ai.SafetyCascadeEngine(this)
            try {
                engine.warmUp()
            } finally {
                engine.close()
            }
        } catch (_: Throwable) {
            // A preload that fails must never affect the app: the service warms up on its own.
        }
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

