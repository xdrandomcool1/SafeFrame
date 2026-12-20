package com.childsafety.engine

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.UserManager
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

class ChildSafetyApplication : Application(), androidx.work.Configuration.Provider {

    /**
     * 4.0.3: WorkManager starts on first use instead of through androidx.startup's provider (removed
     * in the manifest). That provider is not Direct Boot aware: when the keyboard had started this
     * process on the lock screen after a reboot, [initAfterUnlock] could reach WorkManager before
     * the system installed the provider, and the app died with "WorkManager is not initialized".
     */
    override val workManagerConfiguration: androidx.work.Configuration
        get() = androidx.work.Configuration.Builder().build()

    /**
     * Scope for work that must finish even if the screen that started it goes away (the
     * "Minden adat törlése" wipe). Not tied to any activity's lifecycle.
     */
    val appScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default
    )

    @Volatile
    private var unlockedInitialized = false

    companion object {
        const val CHANNEL_ID = "child_safety_engine_channel"
        const val CHANNEL_NAME = "SafeFrame"
        /** Silent channel for the mandatory ongoing MediaProjection foreground notification. */
        const val SERVICE_CHANNEL_ID = "child_safety_engine_service_v2"

        /**
         * 3.7.10: True once the user has unlocked the device after reboot (credential-encrypted
         * storage is readable). False while Direct-Boot components (`SafeFrameKeyboardService`,
         * `BootReceiver`) run on the lock screen right after reboot.
         */
        fun isUserUnlocked(context: Context): Boolean = runCatching {
            context.getSystemService(UserManager::class.java)?.isUserUnlocked ?: true
        }.getOrDefault(true)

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

        /** A new channel id is intentional: an existing HIGH-importance channel cannot be silenced retroactively. */
        fun ensureServiceChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    SERVICE_CHANNEL_ID,
                    context.getString(R.string.service_notification_title),
                    NotificationManager.IMPORTANCE_MIN
                ).apply {
                    description = context.getString(R.string.channel_protection_description)
                    setShowBadge(false)
                    setSound(null, null)
                    enableVibration(false)
                    lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
                }
                val manager = context.getSystemService(NotificationManager::class.java)
                manager?.createNotificationChannel(channel)
            }
        }

        fun getLastCrash(context: Context): String? {
            if (!isUserUnlocked(context)) return null
            val file = File(context.filesDir, "crash_log.txt")
            return if (file.exists()) file.readText() else null
        }

        fun clearLastCrash(context: Context) {
            if (!isUserUnlocked(context)) return
            val file = File(context.filesDir, "crash_log.txt")
            if (file.exists()) file.delete()
        }
    }

    override fun onCreate() {
        super.onCreate()
        // Crash handler first and synchronously: it must cover everything that follows, including
        // Direct Boot before unlock.
        installCrashHandler()

        if (isUserUnlocked(this)) {
            initAfterUnlock()
        } else {
            // 3.7.10: Direct Boot (e.g. SafeFrameKeyboardService loaded on lock screen immediately
            // after reboot). Never touch credential-encrypted storage until ACTION_USER_UNLOCKED.
            runCatching {
                registerReceiver(object : BroadcastReceiver() {
                    override fun onReceive(context: Context?, intent: Intent?) {
                        if (intent?.action == Intent.ACTION_USER_UNLOCKED) {
                            runCatching { unregisterReceiver(this) }
                            initAfterUnlock(fromUserUnlock = true)
                        }
                    }
                }, IntentFilter(Intent.ACTION_USER_UNLOCKED))
            }
        }
    }

    @Synchronized
    private fun initAfterUnlock(fromUserUnlock: Boolean = false) {
        if (unlockedInitialized) return
        unlockedInitialized = true
        // 3.6.1: the native crash breaker decides before anything in this process can call the
        // Rust engine (crypto in sync, the DNS filter, the keyboard, the model preload).
        com.childsafety.engine.nativebridge.NativeCrashGuard.onProcessStart(this)
        com.childsafety.engine.sync.FamilySync.init(this)
        com.childsafety.engine.sync.FamilyActions.init(this)
        com.childsafety.engine.sync.Push.init(this)
        com.childsafety.engine.sync.SyncNotifications.createChannels(this)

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
            com.childsafety.engine.telemetry.DetectionLog.init(this)
            com.childsafety.engine.service.ProtectionKeepAlive.ensureAllRunning(
                this,
                fromBoot = fromUserUnlock,
                fromUserUnlock = fromUserUnlock
            )
            preloadModelIfProtectionWanted()
        }, "SafeFrame-StartupInit").apply { priority = Thread.NORM_PRIORITY - 1 }.start()
    }

    /**
     * 2.8.0 (idea 5): warm the model up on this startup thread when the phone is a child phone
     * that should be protecting, so the first analysed frame after the parent allows capture is
     * not stuck behind a 1-2 s model load + warm-up. Never on the main thread, never when the app
     * was not onboarded or this is a parent-only phone (nothing would use the model), and never
     * fatal: a failure here just means the service loads the model itself as before.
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
                val dir = if (isUserUnlocked(this)) filesDir else createDeviceProtectedStorageContext().filesDir
                File(dir, "crash_log.txt").writeText(crashText)
            } catch (e: Exception) {
                e.printStackTrace()
            }
            defaultHandler?.uncaughtException(thread, throwable)
        }
    }
}

