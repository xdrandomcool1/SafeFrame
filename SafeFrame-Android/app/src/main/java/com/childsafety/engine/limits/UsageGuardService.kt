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
    // 2.6.0: protection coverage while the screen is on, and the "10 / 5 minutes left" warnings.
    private var lastTickAt = 0L
    private var warnedDay = 0L
    private val warned = HashSet<Int>()
    private var cov: com.childsafety.engine.family.CoverageCounter? = null
    private var covTicks = 0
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
        // As a foreground service this may start the family DNS filter, which a boot receiver or a
        // background sync may not (Android's background start limits). 2.6.0.
        com.childsafety.engine.dns.FamilyDnsService.apply(this)
        handler.removeCallbacks(tick)
        handler.post(tick)
        return START_STICKY
    }

    override fun onDestroy() {
        cov?.let { saveCoverage(this, it) }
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
        if (!power.isInteractive) { lastTickAt = 0L; return IDLE_MS }
        val now = System.currentTimeMillis()
        countCoverage(state, now)
        if (!repo.hasAccess()) return IDLE_MS

        if (now - usageCheckedAt > USAGE_REFRESH_MS) {
            usedMinutes = repo.today(now).totalMinutes
            usageCheckedAt = now
            val left = LimitPolicy.minutesLeft(state, usedMinutes, now)
            showTimeLeft(left, state.limits.dailyLimitMinutes + LimitPolicy.bonusToday(state, now))
            warnIfDue(left, now)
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

    /** Screen-on time with and without the AI protection running, while the parent wants it on. */
    private fun countCoverage(state: com.childsafety.engine.family.FamilyState, now: Long) {
        val elapsed = if (lastTickAt == 0L) 0L else now - lastTickAt
        lastTickAt = now
        if (!state.protection.enabled || elapsed <= 0L) return
        val c = cov ?: coverage(this).also { cov = it }
        c.add(LimitPolicy.dayKey(now), elapsed, com.childsafety.engine.capture.MediaProjectionService.isServiceRunning)
        // In memory every tick, on disk about once a minute (the heartbeat reads the disk copy).
        if (++covTicks % 15 == 0) saveCoverage(this, c)
    }

    /** "Még 10 perc" / "Még 5 perc" once each per day (LimitWarnings). */
    private fun warnIfDue(left: Int?, now: Long) {
        val day = LimitPolicy.dayKey(now)
        if (day != warnedDay) { warnedDay = day; warned.clear() }
        val t = com.childsafety.engine.family.LimitWarnings.due(left, warned) ?: return
        // Both thresholds at or above the time left are done once the closer one was shown.
        com.childsafety.engine.family.LimitWarnings.THRESHOLDS.filter { it >= t }.forEach { warned.add(it) }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_WARN, getString(R.string.guard_warn_channel), NotificationManager.IMPORTANCE_DEFAULT)
        )
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, CHANNEL_WARN)
            .setSmallIcon(R.drawable.ic_stat_safeframe)
            .setContentTitle(resources.getQuantityString(R.plurals.guard_time_left, left ?: t, left ?: t))
            .setContentText(getString(R.string.guard_warn_body))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try { manager.notify(WARN_ID, n) } catch (_: SecurityException) {}
    }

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
        private const val NOTIFICATION_ID = 4201
        private const val POLL_MS = 4_000L
        private const val IDLE_MS = 15_000L
        private const val USAGE_REFRESH_MS = 60_000L
        private const val SYNC_MS = 60_000L
        private const val CHANNEL_WARN = "safeframe_guard_warn"
        private const val WARN_ID = 4202
        private const val COVERAGE_PREFS = "safeframe_coverage"

        private fun coverage(context: Context): com.childsafety.engine.family.CoverageCounter {
            val p = context.getSharedPreferences(COVERAGE_PREFS, Context.MODE_PRIVATE)
            return com.childsafety.engine.family.CoverageCounter(p.getLong("day", 0L), p.getLong("on", 0L), p.getLong("prot", 0L))
        }

        private fun saveCoverage(context: Context, c: com.childsafety.engine.family.CoverageCounter) {
            context.getSharedPreferences(COVERAGE_PREFS, Context.MODE_PRIVATE).edit()
                .putLong("day", c.day).putLong("on", c.screenOnMs).putLong("prot", c.protectedMs).apply()
        }

        /** Today's protection coverage (0..100) for the heartbeat, null before a minute of screen time. */
        fun coveragePercent(context: Context, now: Long = System.currentTimeMillis()): Int? =
            coverage(context).percent(LimitPolicy.dayKey(now))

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
