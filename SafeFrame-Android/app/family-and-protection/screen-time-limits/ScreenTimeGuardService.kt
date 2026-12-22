package com.childsafety.engine.limits

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import com.childsafety.engine.family.WarnLedger
import com.childsafety.engine.family.WarnStep
import com.childsafety.engine.family.WarnSteps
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
    private var sosFixAt = 0L
    private var shownLeft: Int? = -1
    // 2.10.1 (from the family line): how much of today's screen-on time the protection covered,
    // and the child's own "10 / 5 minutes left" notices.
    private var lastTickAt = 0L
    private var cov: CoverageCounter? = null
    private var covTicks = 0
    // 3.0.0: screen-on use without the protection the parent wants (e.g. after an unlock on
    // Android 15 QPR1+, where the lock ended the capture) reaches the parent once per episode.
    private val unprotectedUse = com.childsafety.engine.family.UnprotectedUseWatch()
    // 3.7.6: the two-step heads-up already shown today, persisted so a restart cannot repeat a step.
    private var warnLedger: WarnLedger? = null
    private var serviceHealthCheckedAt = 0L
    @Volatile private var intentionalStop = false
    /** Screen-on wakes the guard, so the idle check can be rare; without the receiver it must poll. */
    @Volatile private var screenEventsOn = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // 3.7.10: wake immediately when the child unlocks the screen (including first unlock after
    // reboot or after Android 15 QPR1+ stopped capture on lock) so censorship & limits resume right away.
    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_USER_PRESENT -> {
                    handler.removeCallbacks(tick)
                    handler.post(tick)
                    handler.post {
                        runCatching {
                            com.childsafety.engine.capture.ProtectionController.clearAutoPromptDeclined(this@UsageGuardService)
                            com.childsafety.engine.capture.ProtectionController.ensureOrPrompt(
                                this@UsageGuardService,
                                autoLaunch = true,
                                forceRemind = true
                            )
                            com.childsafety.engine.dns.FamilyDnsService.apply(this@UsageGuardService)
                            com.childsafety.engine.location.LocationReporter.start(this@UsageGuardService)
                        }
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    handler.removeCallbacks(tick)
                    handler.post(tick)
                }
                // 4.0.3: go idle now instead of at the next tick, so the phone can sleep at once and
                // the time it sleeps is never counted as screen-on time.
                Intent.ACTION_SCREEN_OFF -> {
                    handler.removeCallbacks(tick)
                    handler.post(tick)
                }
            }
        }
    }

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
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        screenEventsOn = runCatching { registerReceiver(screenStateReceiver, filter) }.isSuccess
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startInForeground()
        if (intent?.action == ACTION_STOP) {
            intentionalStop = true
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        intentionalStop = false
        if (!shouldRun(this)) {
            intentionalStop = true
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        handler.removeCallbacks(tick)
        handler.post(tick)
        // 3.3.0 / 3.7.10: a null intent is the system restarting this sticky service after the
        // process was killed (low memory, an OEM battery manager). Restore DNS, location and
        // screen-capture recovery at once instead of waiting for the 15-minute watchdog.
        if (intent == null) {
            handler.post {
                runCatching {
                    com.childsafety.engine.dns.FamilyDnsService.apply(this)
                    com.childsafety.engine.location.LocationReporter.start(this)
                    com.childsafety.engine.capture.ProtectionController.ensureOrPrompt(
                        this,
                        autoLaunch = true,
                        forceRemind = true
                    )
                }
            }
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 3.7.10: swiping SafeFrame out of recents must never stop protection. Schedule a fast
        // self-restart safety net in case an OEM task killer terminates the process.
        if (!intentionalStop && shouldRun(applicationContext)) {
            com.childsafety.engine.service.ProtectionKeepAlive.scheduleImmediateRestart(applicationContext)
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(screenStateReceiver) }
        // 2.10.1: the last partial minute of coverage is written before the process may go.
        cov?.let { saveCoverage(this, it) }
        handler.removeCallbacksAndMessages(null)
        thread.quitSafely()
        scope.cancel()
        if (!intentionalStop && shouldRun(applicationContext)) {
            com.childsafety.engine.service.ProtectionKeepAlive.scheduleImmediateRestart(applicationContext)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun isMetered(): Boolean = runCatching {
        getSystemService(android.net.ConnectivityManager::class.java).isActiveNetworkMetered
    }.getOrDefault(false)

    /** Returns the delay until the next check. */
    private fun check(): Long {
        val state = FamilyStore.state.value
        if (!com.childsafety.engine.service.ProtectionKeepAlive.shouldRunChildGuard(state.onboarded, state.role)) {
            intentionalStop = true
            stopSelf()
            return POLL_MS
        }
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!power.isInteractive) {
            // 2.10.1: the screen is off, so the next tick starts a fresh coverage step instead of
            // counting the time the phone slept. The app in front when it returns may differ.
            lastTickAt = 0L
            lastForeground = null
            return GuardCadence.idleMs(screenEventsOn)
        }
        val now = System.currentTimeMillis()
        // 2.10.1: the screen is on, so this tick's time goes to the coverage counter. It needs the
        // protection, not the app in front, so it is fed before the usage-access check.
        countCoverage(state, now)

        // 3.7.10: sync and heal sibling services (DNS, location) even if Usage Access is not yet granted.
        val hasOpenRequest = state.requests.any { it.isOpen(now) }
        val sinceSync = now - syncedAt
        val syncDue = if (hasOpenRequest) sinceSync > GuardCadence.SYNC_PENDING_MS
        else sinceSync > GuardCadence.SYNC_MS &&
            sinceSync > GuardCadence.syncMs(
                metered = isMetered(),
                freshSos = state.sosIncidents.any { it.incident.isActive && now - it.incident.createdAt < GuardCadence.SOS_FAST_WINDOW_MS }
            )
        // 4.3.0: during an open SOS the position is asked for again once a minute.
        if (now - sosFixAt >= GuardCadence.SOS_FIX_MS &&
            state.sosIncidents.any { it.incident.isActive && now - it.incident.createdAt < GuardCadence.SOS_FAST_WINDOW_MS }
        ) {
            sosFixAt = now
            com.childsafety.engine.location.LocationReporter.requestForSos(this)
        }
        if (syncDue && FamilySync.isPaired) {
            syncedAt = now
            scope.launch { SyncRunner.run(this@UsageGuardService) }
        }
        if (now - serviceHealthCheckedAt > USAGE_REFRESH_MS) {
            serviceHealthCheckedAt = now
            runCatching { com.childsafety.engine.dns.FamilyDnsService.apply(this) }
            runCatching { com.childsafety.engine.location.LocationReporter.start(this) }
        }
        if (!repo.hasAccess()) return POLL_MS

        if (now - usageCheckedAt > USAGE_REFRESH_MS) {
            usedMinutes = repo.today(now).totalMinutes
            usageCheckedAt = now
            val left = LimitPolicy.minutesLeft(state, usedMinutes, now)
            val prevLeft = shownLeft
            showTimeLeft(left, LimitPolicy.limitToday(state, now))
            if (left != prevLeft) {
                scope.launch { com.childsafety.engine.widget.SafeFrameWidget.updateAllNow(this@UsageGuardService) }
            }
            warnAhead(state, left, now)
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
     * 3.7.6: a two-step heads-up before the daily limit and before the downtime, each step at most
     * once a day ([WarnSteps.due]): a quiet notice [WarnStep.EARLY] (10) minutes before, then the
     * heads-up on the warnings channel [WarnStep.FINAL] (2) minutes before. Both steps share one
     * notification id per kind, so the second replaces the first. The ledger lives in prefs, so a
     * restarted service cannot repeat a step. 2.10.1: one notice [SCHOOL_WARN_MINUTES] before school.
     */
    private fun warnAhead(state: com.childsafety.engine.family.FamilyState, left: Int?, now: Long) {
        val day = LimitPolicy.dayKey(now)
        val before = (warnLedger ?: loadWarnLedger(this)).forDay(day)
        var ledger = before
        val limitStep = WarnSteps.due(left, ledger.limit)
        if (limitStep != null && left != null) {
            ledger = ledger.copy(limit = ledger.limit + WarnSteps.covered(left))
            // The real minutes left, not the threshold: never a number the phone cannot stand behind.
            if (limitStep.quiet) {
                notifyStep(WARN_LIMIT_ID, limitStep, resources.getQuantityString(R.plurals.cw_warn_limit_early_title, left, left), getString(R.string.cw_warn_limit_early_text))
            } else {
                notifyStep(WARN_LIMIT_ID, limitStep, resources.getQuantityString(R.plurals.cw_warn_limit_final_title, left, left), getString(R.string.cw_warn_limit_final_text))
            }
        }
        val untilDowntime = LimitPolicy.minutesUntilDowntime(state, now)
        val downtimeStep = WarnSteps.due(untilDowntime, ledger.downtime)
        if (downtimeStep != null && untilDowntime != null) {
            ledger = ledger.copy(downtime = ledger.downtime + WarnSteps.covered(untilDowntime))
            if (downtimeStep.quiet) {
                notifyStep(WARN_DOWNTIME_ID, downtimeStep, resources.getQuantityString(R.plurals.cw_warn_downtime_early_title, untilDowntime, untilDowntime), getString(R.string.cw_warn_downtime_early_text))
            } else {
                notifyStep(WARN_DOWNTIME_ID, downtimeStep, resources.getQuantityString(R.plurals.cw_warn_downtime_final_title, untilDowntime, untilDowntime), getString(R.string.cw_warn_downtime_final_text))
            }
        }
        // 2.10.1: school time pauses only the picked categories, so this is a heads-up, not a warning.
        val untilSchool = LimitPolicy.minutesUntilSchool(state.limits, now)
        if (untilSchool != null && untilSchool in 1..SCHOOL_WARN_MINUTES && !ledger.school) {
            ledger = ledger.copy(school = true)
            notifyAhead(
                WARN_SCHOOL_ID,
                getString(R.string.school101_warn_title, untilSchool),
                getString(R.string.school101_warn_text)
            )
        }
        warnLedger = ledger
        if (ledger != before) saveWarnLedger(this, ledger)
    }

    private fun notifyStep(id: Int, step: WarnStep, title: String, text: String) {
        if (step.quiet) notifyQuiet(id, title, text) else notifyAhead(id, title, text)
    }

    /** 3.7.6: the 10-minute step: a low-importance, silent notice (no sound, no heads-up). */
    private fun notifyQuiet(id: Int, title: String, text: String) {
        val manager = getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_AHEAD_QUIET, getString(R.string.cw_channel_ahead_quiet), NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            }
        )
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        manager.notify(
            id,
            NotificationCompat.Builder(this, CHANNEL_AHEAD_QUIET)
                .setSmallIcon(R.drawable.ic_stat_safeframe)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(open)
                .setAutoCancel(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setTimeoutAfter(15 * 60_000L)
                .build()
        )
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
        const val ACTION_STOP = "com.childsafety.engine.limits.STOP"
        private const val CHANNEL = "safeframe_guard"
        private const val CHANNEL_AHEAD = "safeframe_ahead"
        /** 3.7.6: the quiet 10-minute step ([WarnStep.EARLY]). */
        private const val CHANNEL_AHEAD_QUIET = "safeframe_ahead_quiet"
        private const val NOTIFICATION_ID = 4201
        private const val WARN_LIMIT_ID = 4202
        private const val WARN_DOWNTIME_ID = 4203
        private const val WARN_SCHOOL_ID = 4204

        /** 2.10.1: how long before school time the heads-up comes. */
        const val SCHOOL_WARN_MINUTES = 10
        private const val POLL_MS = 4_000L
        private const val USAGE_REFRESH_MS = 60_000L

        /** 3.7.6: [WarnLedger], one small prefs file (day + two bit masks + the school flag). */
        private const val WARN_PREFS = "safeframe_warn_steps"

        private fun loadWarnLedger(context: Context): WarnLedger {
            val p = context.getSharedPreferences(WARN_PREFS, Context.MODE_PRIVATE)
            return WarnLedger(
                day = p.getLong("day", 0L),
                limit = WarnSteps.decode(p.getInt("limit", 0)),
                downtime = WarnSteps.decode(p.getInt("downtime", 0)),
                school = p.getBoolean("school", false)
            )
        }

        private fun saveWarnLedger(context: Context, l: WarnLedger) {
            context.getSharedPreferences(WARN_PREFS, Context.MODE_PRIVATE).edit()
                .putLong("day", l.day).putInt("limit", WarnSteps.encode(l.limit))
                .putInt("downtime", WarnSteps.encode(l.downtime)).putBoolean("school", l.school).apply()
        }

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

        fun shouldRun(context: Context): Boolean {
            FamilyStore.init(context)
            val state = FamilyStore.state.value
            return com.childsafety.engine.service.ProtectionKeepAlive.shouldRunChildGuard(state.onboarded, state.role)
        }

        /**
         * 3.7.10: Starts the guard on every set-up child phone (even before Usage Access is granted)
         * so background sync, unprotected-use monitoring, DNS healing and censorship recovery stay alive.
         */
        fun startIfNeeded(context: Context) {
            if (!shouldRun(context)) return
            try {
                ContextCompat.startForegroundService(context.applicationContext, Intent(context.applicationContext, UsageGuardService::class.java))
            } catch (_: Exception) {
                // Background start not allowed right now; BootReceiver/Watchdog/Alarm retry later.
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.applicationContext.startService(
                    Intent(context.applicationContext, UsageGuardService::class.java).setAction(ACTION_STOP)
                )
            }.onFailure {
                runCatching {
                    context.applicationContext.stopService(Intent(context.applicationContext, UsageGuardService::class.java))
                }
            }
        }
    }
}
