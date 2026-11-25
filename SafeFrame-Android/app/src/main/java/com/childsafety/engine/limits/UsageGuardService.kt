package com.childsafety.engine.limits

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.childsafety.engine.MainActivity
import com.childsafety.engine.R
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.family.UsageRepository
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.sync.SyncRunner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Enforces daily limits, downtime, pauses and blocked categories on the child's phone.
 * Works from UsageStatsManager only (which app is in front) — no accessibility service and no
 * screen content. When something is not allowed, it shows [BlockActivity] on top.
 * Polls every 4 s while the screen is on, and sleeps while it is off. While the screen is on it
 * also syncs once a minute, so a parent's answer or "Szünet" arrives quickly, and keeps the
 * time left in its ongoing notification.
 */
class UsageGuardService : Service() {

    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private lateinit var repo: UsageRepository
    private var usedMinutes = 0
    private var usageCheckedAt = 0L
    private var limitSignalDay = 0L
    private var ignored: Set<String> = emptySet()
    private var syncedAt = 0L
    private var shownLeft: Int? = -1
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val tick = object : Runnable {
        override fun run() {
            val delay = try { check() } catch (_: Exception) { POLL_MS }
            handler.postDelayed(this, delay)
        }
    }

    override fun onCreate() {
        super.onCreate()
        FamilyStore.init(this)
        repo = UsageRepository(this)
        ignored = repo.ignoredPackages()
        thread = HandlerThread("SafeFrame-UsageGuard", android.os.Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
        handler = Handler(thread.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startInForeground()
        handler.removeCallbacks(tick)
        handler.post(tick)
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        thread.quitSafely()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** Returns the delay until the next check. */
    private fun check(): Long {
        val state = FamilyStore.state.value
        if (!state.onboarded || state.role != DeviceRole.CHILD) {
            stopSelf()
            return POLL_MS
        }
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!power.isInteractive) return IDLE_MS
        if (!repo.hasAccess()) return IDLE_MS

        val now = System.currentTimeMillis()
        if (now - usageCheckedAt > USAGE_REFRESH_MS) {
            usedMinutes = repo.today(now).totalMinutes
            usageCheckedAt = now
            val left = LimitPolicy.minutesLeft(state, usedMinutes, now)
            showTimeLeft(left, LimitPolicy.limitToday(state, now))
            warnAhead(state, left, now)
        }
        if (now - syncedAt > SYNC_MS && FamilySync.isPaired) {
            syncedAt = now
            scope.launch { SyncRunner.run(this@UsageGuardService) }
        }
        val pkg = repo.foregroundPackage(now) ?: return POLL_MS
        if (pkg in ignored) return POLL_MS

        val block = LimitPolicy.decide(state, pkg, repo.categoryOf(pkg), usedMinutes, now)
        if (block == LimitPolicy.Block.NONE) return POLL_MS

        if (block == LimitPolicy.Block.DAILY_LIMIT && limitSignalDay != LimitPolicy.dayKey(now)) {
            limitSignalDay = LimitPolicy.dayKey(now)
            FamilyStore.recordSignal(SignalCategory.LIMIT_REACHED, Severity.LOW, now)
        }
        // Background activity starts are allowed because SafeFrame holds "display over other apps".
        if (Settings.canDrawOverlays(this)) {
            startActivity(
                Intent(this, BlockActivity::class.java)
                    .putExtra(BlockActivity.EXTRA_REASON, block.name)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            )
        }
        return POLL_MS
    }

    /**
     * 2.7.0: a heads-up once a day when [LIMIT_WARN_MINUTES] are left and [DOWNTIME_WARN_MINUTES]
     * before downtime starts, so neither comes as a surprise in the middle of something.
     */
    private fun warnAhead(state: com.childsafety.engine.family.FamilyState, left: Int?, now: Long) {
        val day = LimitPolicy.dayKey(now)
        if (left != null && left in 1..LIMIT_WARN_MINUTES && limitWarnDay != day) {
            limitWarnDay = day
            notifyAhead(WARN_LIMIT_ID, getString(R.string.guard_warn_limit_title, left), getString(R.string.guard_warn_limit_text))
        }
        val untilDowntime = LimitPolicy.minutesUntilDowntime(state, now)
        if (untilDowntime != null && untilDowntime in 1..DOWNTIME_WARN_MINUTES && downtimeWarnDay != day) {
            downtimeWarnDay = day
            notifyAhead(
                WARN_DOWNTIME_ID,
                getString(R.string.guard_warn_downtime_title, untilDowntime),
                getString(R.string.guard_warn_downtime_text)
            )
        }
    }

    private fun notifyAhead(id: Int, title: String, text: String) {
        val manager = getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_AHEAD, getString(R.string.guard_channel_ahead), NotificationManager.IMPORTANCE_DEFAULT)
        )
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        manager.notify(
            id,
            NotificationCompat.Builder(this, CHANNEL_AHEAD)
                .setSmallIcon(R.drawable.ic_stat_safeframe)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(open)
                .setAutoCancel(true)
                .setTimeoutAfter(15 * 60_000L)
                .build()
        )
    }

    private var limitWarnDay = 0L
    private var downtimeWarnDay = 0L

    /** "Ma még 35 perc" with a bar: the counterpart of the iOS Live Activity, updated locally. */
    private fun showTimeLeft(left: Int?, limit: Int) {
        if (left == shownLeft) return
        shownLeft = left
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(left, limit))
        com.childsafety.engine.widget.SafeFrameWidget.requestUpdate(this)
    }

    private fun buildNotification(left: Int?, limit: Int): Notification {
        val open = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_safeframe)
            .setContentTitle(
                when (left) {
                    null -> getString(R.string.guard_notification_title)
                    0 -> getString(R.string.guard_time_up)
                    else -> resources.getQuantityString(R.plurals.guard_time_left, left, left)
                }
            )
            .setContentText(getString(R.string.guard_notification_text))
            .apply { if (left != null && limit > 0) setProgress(limit, (limit - left).coerceIn(0, limit), false) }
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
    }

    private fun startInForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.guard_channel), NotificationManager.IMPORTANCE_MIN).apply {
                setShowBadge(false)
            }
        )
        shownLeft = -1
        usageCheckedAt = 0L
        val notification = buildNotification(null, 0)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val CHANNEL = "safeframe_guard"
        private const val CHANNEL_AHEAD = "safeframe_ahead"
        private const val NOTIFICATION_ID = 4201
        private const val WARN_LIMIT_ID = 4202
        private const val WARN_DOWNTIME_ID = 4203
        const val LIMIT_WARN_MINUTES = 5
        const val DOWNTIME_WARN_MINUTES = 10
        private const val POLL_MS = 4_000L
        private const val IDLE_MS = 15_000L
        private const val USAGE_REFRESH_MS = 60_000L
        private const val SYNC_MS = 60_000L

        /** Starts the guard on a set-up child phone; a no-op elsewhere. */
        fun startIfNeeded(context: Context) {
            val state = FamilyStore.state.value
            if (!state.onboarded || state.role != DeviceRole.CHILD) return
            if (!UsageRepository(context).hasAccess()) return
            try {
                ContextCompat.startForegroundService(context, Intent(context, UsageGuardService::class.java))
            } catch (_: Exception) {
                // Background start not allowed right now; MainActivity/BootReceiver retry later.
            }
        }
    }
}
