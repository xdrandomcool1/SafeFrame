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
import com.childsafety.engine.family.CoverageCounter
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.LimitWarnings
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
    // 2.14.1: the last app UsageStatsManager reported in front. queryEvents only looks back
    // 5 minutes, so inside one app older than that no fresh ACTIVITY_RESUMED lands and the
    // window goes empty — without this memory the daily limit, downtime, pause and category
    // blocks would silently stop applying to the app already on screen.
    private var lastForeground: String? = null
    private var syncedAt = 0L
    private var shownLeft: Int? = -1
    // 2.10.1 (from the family line): how much of today's screen-on time the protection covered,
    // and the child's own "10 / 5 minutes left" notices.
    private var lastTickAt = 0L
    private var cov: CoverageCounter? = null
    private var covTicks = 0
    // 3.0.0: screen-on use without the protection the parent wants (e.g. after an unlock on
    // Android 15 QPR1+, where the lock ended the capture) reaches the parent once per episode.
    private val unprotectedUse = com.childsafety.engine.family.UnprotectedUseWatch()
    private var earlyLimitWarnDay = 0L
    private val earlyLimitWarned = HashSet<Int>()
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
        // 2.10.1: the heartbeat reads the child's battery with BatteryState.read; the guard is the
        // component that runs while the child's phone is in use, so it hands over the context.
        com.childsafety.engine.sync.FamilyActions.init(this)
        repo = UsageRepository(this)
        ignored = repo.ignoredPackages()
        thread = HandlerThread("SafeFrame-UsageGuard", android.os.Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
        handler = Handler(thread.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startInForeground()
        handler.removeCallbacks(tick)
        handler.post(tick)
        // 3.3.0: a null intent is the system restarting this sticky service after the process was
        // killed (low memory, an OEM battery manager). The screen capture died with the process
        // and only the child can allow it again, so ask at once instead of after the 2-minute
        // unprotected-use check or the 15-minute watchdog.
        if (intent == null) {
            handler.post { runCatching { com.childsafety.engine.capture.ProtectionController.remindIfNeeded(this) } }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        // 2.10.1: the last partial minute of coverage is written before the process may go.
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
        if (!power.isInteractive) {
            // 2.10.1: the screen is off, so the next tick starts a fresh coverage step instead of
            // counting the time the phone slept. The app in front when it returns may differ.
            lastTickAt = 0L
            lastForeground = null
            return IDLE_MS
        }
        // 2.10.1: the screen is on, so this tick's time goes to the coverage counter. It needs the
        // protection, not the app in front, so it is fed before the usage-access check.
        countCoverage(state, System.currentTimeMillis())
        if (!repo.hasAccess()) return IDLE_MS

        val now = System.currentTimeMillis()
        if (now - usageCheckedAt > USAGE_REFRESH_MS) {
            usedMinutes = repo.today(now).totalMinutes
            usageCheckedAt = now
            val left = LimitPolicy.minutesLeft(state, usedMinutes, now)
            val prevLeft = shownLeft
            showTimeLeft(left, LimitPolicy.limitToday(state, now))
            if (left != prevLeft) {
                scope.launch { com.childsafety.engine.widget.SafeFrameWidget.updateAllNow(this@UsageGuardService) }
            }
            // 2.10.1: the limit thresholds are decided first, so the 2.7.0 five-minute notice below
            // never repeats what LimitWarnings.due already said.
            warnLimitThresholds(left, now)
            warnAhead(state, left, now)
        }
        // 3.7.3: poll every 4 s while waiting on an open time/pause request answer (15 s otherwise)
        // so approved extra minutes update the child's widgets and limits within seconds without FCM.
        val hasOpenRequest = state.requests.any { it.isOpen(now) }
        val syncInterval = if (hasOpenRequest) SYNC_PENDING_MS else SYNC_MS
        if (now - syncedAt > syncInterval && FamilySync.isPaired) {
            syncedAt = now
            scope.launch { SyncRunner.run(this@UsageGuardService) }
        }
        val pkg = repo.foregroundPackage(now)?.also { lastForeground = it }
            ?: lastForeground // 2.14.1: keep enforcing inside an app open longer than the 5-minute event window
            ?: return POLL_MS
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
     * 2.10.1: the same notice [SCHOOL_WARN_MINUTES] before school time starts.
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
        // 2.10.1: school time pauses only the picked categories, so this is a heads-up, not a warning.
        val untilSchool = LimitPolicy.minutesUntilSchool(state.limits, now)
        if (untilSchool != null && untilSchool in 1..SCHOOL_WARN_MINUTES && schoolWarnDay != day) {
            schoolWarnDay = day
            notifyAhead(
                WARN_SCHOOL_ID,
                getString(R.string.school101_warn_title, untilSchool),
                getString(R.string.school101_warn_text)
            )
        }
    }

    /**
     * 2.10.1 (from the family line): screen-on time with and without the AI protection running,
     * while the parent wants it on. [CoverageCounter] caps one step at [CoverageCounter.MAX_STEP_MS],
     * so a long gap (the phone slept, the process was killed) can never invent coverage, and
     * [CoverageCounter.percent] answers null before a minute of screen time.
     */
    private fun countCoverage(state: com.childsafety.engine.family.FamilyState, now: Long) {
        val elapsed = if (lastTickAt == 0L) 0L else now - lastTickAt
        lastTickAt = now
        watchUnprotectedUse(state, elapsed, now)
        if (!state.protection.enabled || elapsed <= 0L) return
        val c = cov ?: coverage(this).also { cov = it }
        c.add(LimitPolicy.dayKey(now), elapsed, com.childsafety.engine.capture.MediaProjectionService.isServiceRunning)
        // In memory every tick, on disk about once a minute: the prefs copy is what the UI reads.
        if (++covTicks % 15 == 0) saveCoverage(this, c)
    }

    /**
     * 3.0.0: one SCREEN_PROTECTION_OFF signal when the phone has been in use for two minutes of
     * screen-on time without the protection the parent wants, unless the capture service already
     * reported this stop itself ([UnprotectedUseWatch]). The signal carries category and severity
     * only, like every other one, and goes out at once instead of at the next sync round.
     */
    private fun watchUnprotectedUse(state: com.childsafety.engine.family.FamilyState, elapsed: Long, now: Long) {
        val lastSignalAt = state.signals
            .filter { it.category == SignalCategory.SCREEN_PROTECTION_OFF }
            .maxOfOrNull { it.atMillis } ?: 0L
        val tell = unprotectedUse.onScreenOnTick(
            wanted = com.childsafety.engine.capture.ProtectionController.wanted(),
            running = com.childsafety.engine.capture.MediaProjectionService.isServiceRunning,
            elapsedMs = elapsed,
            now = now,
            lastSignalAt = lastSignalAt
        )
        if (!tell) return
        FamilyStore.recordSignal(SignalCategory.SCREEN_PROTECTION_OFF, Severity.MEDIUM, now)
        // The child may have missed the first reminder (it arrived while the screen was locked).
        runCatching { com.childsafety.engine.capture.ProtectionController.remindIfNeeded(this) }
        com.childsafety.engine.sync.FamilySync.syncNow()
    }

    /**
     * 2.10.1 (from the family line): the child's own calm notice when 10 and then 5 minutes are
     * left ([LimitWarnings.due]), at most once per threshold per day. Runs before [warnAhead] and
     * sets its day flag, so the 2.7.0 five-minute notice there cannot repeat the same five minutes
     * as a second notification.
     */
    private fun warnLimitThresholds(left: Int?, now: Long) {
        val day = LimitPolicy.dayKey(now)
        if (day != earlyLimitWarnDay) {
            earlyLimitWarnDay = day
            earlyLimitWarned.clear()
        }
        val leftNow = left ?: return
        if (LimitWarnings.due(leftNow, earlyLimitWarned) == null) return
        // Every threshold the time left is already at or under is done: the child heard one calm
        // notice about the closest one, so a later tick (left = 3, say) cannot repeat it.
        LimitWarnings.THRESHOLDS.filter { leftNow <= it }.forEach { earlyLimitWarned.add(it) }
        limitWarnDay = day
        // The real minutes left, not the threshold: "Még 7 perc" when seven are left, never a
        // rounded-up number the phone cannot stand behind.
        notifyAhead(
            WARN_LIMIT_EARLY_ID,
            resources.getQuantityString(R.plurals.extra101_limit_warn_title, leftNow, leftNow),
            getString(R.string.extra101_limit_warn_text)
        )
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
    private var schoolWarnDay = 0L

    /** "Ma még 35 perc" with a bar: the counterpart of the iOS Live Activity, updated locally. */
    private fun showTimeLeft(left: Int?, limit: Int) {
        if (left == shownLeft) return
        shownLeft = left
        val notif = buildNotification(left, limit).also { lastNotification = it }
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notif)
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

    private var foregroundStarted = false
    private var lastNotification: Notification? = null

    private fun startInForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.guard_channel), NotificationManager.IMPORTANCE_MIN).apply {
                setShowBadge(false)
            }
        )
        val notification = if (!foregroundStarted) {
            foregroundStarted = true
            shownLeft = -1
            usageCheckedAt = 0L
            buildNotification(null, 0).also { lastNotification = it }
        } else {
            lastNotification ?: buildNotification(null, 0).also { lastNotification = it }
        }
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
        private const val WARN_SCHOOL_ID = 4204
        /** 2.10.1: the "10 / 5 minutes left" notice, a separate id so it never overwrites the others. */
        private const val WARN_LIMIT_EARLY_ID = 4205
        const val LIMIT_WARN_MINUTES = 5
        const val DOWNTIME_WARN_MINUTES = 10

        /** 2.10.1: how long before school time the heads-up comes. */
        const val SCHOOL_WARN_MINUTES = 10
        private const val POLL_MS = 4_000L
        private const val IDLE_MS = 15_000L
        private const val USAGE_REFRESH_MS = 60_000L
        private const val SYNC_MS = 15_000L
        private const val SYNC_PENDING_MS = 4_000L

        /** 2.10.1: today's coverage, written here and read by the parent view and the heartbeat. */
        private const val COVERAGE_PREFS = "safeframe_coverage"

        private fun coverage(context: Context): CoverageCounter {
            val p = context.getSharedPreferences(COVERAGE_PREFS, Context.MODE_PRIVATE)
            return CoverageCounter(p.getLong("day", 0L), p.getLong("on", 0L), p.getLong("prot", 0L))
        }

        private fun saveCoverage(context: Context, c: CoverageCounter) {
            context.getSharedPreferences(COVERAGE_PREFS, Context.MODE_PRIVATE).edit()
                .putLong("day", c.day).putLong("on", c.screenOnMs).putLong("prot", c.protectedMs).apply()
        }

        /**
         * 2.10.1: today's protection coverage (0..100), or null before a minute of screen-on time
         * today (and on a phone that never ran the guard). Callers show nothing rather than a
         * made-up 0 % or 100 %.
         */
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
