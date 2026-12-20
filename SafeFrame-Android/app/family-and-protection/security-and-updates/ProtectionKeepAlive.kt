package com.childsafety.engine.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.childsafety.engine.ChildSafetyApplication
import com.childsafety.engine.capture.ProtectionController
import com.childsafety.engine.dns.FamilyDnsService
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.limits.UsageGuardService
import com.childsafety.engine.location.LocationReporter
import com.childsafety.engine.sync.FamilyActions
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.sync.ParentSyncService
import com.childsafety.engine.sync.SyncNotifications
import com.childsafety.engine.ui.LauncherIcon
import com.childsafety.engine.update.AppUpdater
import java.util.concurrent.TimeUnit

/**
 * 3.7.10: Single coordinator that starts and heals every SafeFrame background function on boot,
 * unlock, app swipe-away (`onTaskRemoved`), unexpected service kill, WorkManager watchdog and
 * periodic keep-alive alarms.
 *
 * Every call swallows per-component failures so one permission or OEM quirk can never prevent
 * the remaining services from starting.
 */
object ProtectionKeepAlive {

    const val ACTION_RESTART_SERVICES = "com.childsafety.engine.action.RESTART_SERVICES"
    const val ACTION_KEEP_ALIVE_TICK = "com.childsafety.engine.action.KEEP_ALIVE_TICK"

    /** Fast revival after task swipe or unexpected OS kill. */
    const val IMMEDIATE_RESTART_DELAY_MS = 1_500L
    /** Backup alarm heartbeat in case WorkManager is deferred by OEM battery managers. */
    const val KEEP_ALIVE_INTERVAL_MS = 5 * 60_000L
    /** Minimum wait before automatically reopening the capture dialog after a user cancel. */
    const val AUTO_PROMPT_COOLDOWN_MS = 2 * 60_000L

    private const val REQ_RESTART = 4801
    private const val REQ_HEARTBEAT = 4802

    /** Pure decision helper (unit-tested): whether [UsageGuardService] should stay alive. */
    fun shouldRunChildGuard(onboarded: Boolean, role: DeviceRole): Boolean =
        onboarded && role == DeviceRole.CHILD

    /**
     * Pure decision helper (unit-tested): whether SafeFrame should automatically launch the
     * official system screen-capture grant dialog right now (e.g. immediately after reboot unlock
     * or after an OEM process kill).
     */
    fun shouldAutoPromptCapture(
        wanted: Boolean,
        running: Boolean,
        canDrawOverlays: Boolean,
        interactive: Boolean,
        keyguardLocked: Boolean,
        nowMs: Long,
        lastDeclinedAtMs: Long,
        cooldownMs: Long = AUTO_PROMPT_COOLDOWN_MS
    ): Boolean {
        if (!wanted || running) return false
        if (!canDrawOverlays || !interactive || keyguardLocked) return false
        if (lastDeclinedAtMs > 0L && nowMs - lastDeclinedAtMs in 0 until cooldownMs) return false
        return true
    }

    /**
     * Ensures every background component for the device's role is running and scheduled.
     * Safe to call from BootReceiver, Application, Services, Workers and Alarms; a no-op while
     * the device is still in Direct Boot (locked before first unlock).
     */
    fun ensureAllRunning(
        context: Context,
        fromBoot: Boolean = false,
        fromUserUnlock: Boolean = false
    ) {
        val app = context.applicationContext
        if (!ChildSafetyApplication.isUserUnlocked(app)) return

        runCatching { FamilyStore.init(app) }
        runCatching { FamilySync.init(app) }
        runCatching { FamilyActions.init(app) }
        runCatching { SyncNotifications.createChannels(app) }

        val state = FamilyStore.state.value
        val isParent = state.onboarded && state.role == DeviceRole.PARENT
        val isChild = shouldRunChildGuard(state.onboarded, state.role)

        runCatching { LauncherIcon.syncWidgets(app, isParent) }
        scheduleWatchdog(app)
        runCatching { AppUpdater.schedule(app) }

        if (!state.onboarded) {
            cancelAlarms(app)
            return
        }

        if (isChild) {
            if (fromBoot || fromUserUnlock) {
                runCatching { ProtectionController.clearAutoPromptDeclined(app) }
            }
            runCatching { UsageGuardService.startIfNeeded(app) }
            runCatching { FamilyDnsService.apply(app) }
            runCatching { LocationReporter.start(app) }
            runCatching {
                ProtectionController.ensureOrPrompt(
                    context = app,
                    autoLaunch = fromBoot || fromUserUnlock,
                    forceRemind = fromBoot || fromUserUnlock
                )
            }
            if ((fromBoot || fromUserUnlock) && FamilySync.isPaired) {
                runCatching { FamilySync.syncNow() }
            }
            // 4.0.3: with the screen off there is nothing to protect, so this check never wakes a
            // sleeping child's phone; it fires when the phone is next awake. The parent's does wake:
            // an SOS must get through.
            scheduleKeepAliveAlarm(app, wake = false)
        } else if (isParent) {
            runCatching { ParentSyncService.startIfNeeded(app) }
            if ((fromBoot || fromUserUnlock) && FamilySync.isPaired) {
                runCatching { FamilySync.syncNow() }
            }
            if (FamilySync.isPaired) {
                scheduleKeepAliveAlarm(app, wake = true)
            } else {
                cancelAlarms(app)
            }
        }
    }

    /** Ensures the 15-minute WorkManager watchdog is always registered. */
    fun scheduleWatchdog(context: Context) {
        val app = context.applicationContext
        if (!ChildSafetyApplication.isUserUnlocked(app)) return
        runCatching {
            val watchdogRequest = PeriodicWorkRequestBuilder<WatchdogWorker>(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(app).enqueueUniquePeriodicWork(
                "SafeFrameWatchdog",
                ExistingPeriodicWorkPolicy.KEEP,
                watchdogRequest
            )
        }
    }

    /**
     * Schedules a fast one-shot wake-up via AlarmManager so if the OS or an OEM task killer
     * terminates the process after app swipe-away (`onTaskRemoved`) or unexpected `onDestroy()`,
     * SafeFrame revives within ~1.5 seconds.
     */
    fun scheduleImmediateRestart(context: Context, delayMs: Long = IMMEDIATE_RESTART_DELAY_MS) {
        val app = context.applicationContext
        if (!ChildSafetyApplication.isUserUnlocked(app)) return
        runCatching {
            val am = app.getSystemService(AlarmManager::class.java) ?: return
            val pi = alarmPendingIntent(app, ACTION_RESTART_SERVICES, REQ_RESTART)
            val triggerAt = SystemClock.elapsedRealtime() + delayMs.coerceAtLeast(500L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            } else {
                am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            }
        }
    }

    /** Schedules the next keep-alive check as a backup to WorkManager; [wake] may wake a sleeping phone. */
    fun scheduleKeepAliveAlarm(context: Context, wake: Boolean, delayMs: Long = KEEP_ALIVE_INTERVAL_MS) {
        val app = context.applicationContext
        if (!ChildSafetyApplication.isUserUnlocked(app)) return
        runCatching {
            val am = app.getSystemService(AlarmManager::class.java) ?: return
            val pi = alarmPendingIntent(app, ACTION_KEEP_ALIVE_TICK, REQ_HEARTBEAT)
            val triggerAt = SystemClock.elapsedRealtime() + delayMs.coerceAtLeast(60_000L)
            if (!wake) {
                am.set(AlarmManager.ELAPSED_REALTIME, triggerAt, pi)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            } else {
                am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            }
        }
    }

    /** Cancels all keep-alive / restart alarms (used on full wipe or non-onboarded state). */
    fun cancelAlarms(context: Context) {
        val app = context.applicationContext
        runCatching {
            val am = app.getSystemService(AlarmManager::class.java) ?: return
            am.cancel(alarmPendingIntent(app, ACTION_RESTART_SERVICES, REQ_RESTART))
            am.cancel(alarmPendingIntent(app, ACTION_KEEP_ALIVE_TICK, REQ_HEARTBEAT))
        }
    }

    private fun alarmPendingIntent(context: Context, action: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, ServiceRestartReceiver::class.java).setAction(action)
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }
}

/**
 * Wakes SafeFrame after `onTaskRemoved`, unexpected `onDestroy`, or a keep-alive alarm tick
 * to restart any stopped foreground services (UsageGuard, FamilyDns, ParentSync, Location,
 * and screen-protection recovery).
 */
class ServiceRestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == ProtectionKeepAlive.ACTION_RESTART_SERVICES ||
            action == ProtectionKeepAlive.ACTION_KEEP_ALIVE_TICK
        ) {
            val isRestart = action == ProtectionKeepAlive.ACTION_RESTART_SERVICES
            ProtectionKeepAlive.ensureAllRunning(
                context = context,
                fromBoot = false,
                fromUserUnlock = isRestart
            )
        }
    }
}
