package com.childsafety.engine.sync

import android.content.Context
import com.childsafety.engine.family.ChildApp
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.UsageRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/**
 * One sync round: deliver the outbox, pull new envelopes, apply them and post notifications. On
 * the child's phone it also forwards new signals (category + time only) and a heartbeat with
 * today's minutes. Shared by the SyncWorker (background), the open app (every few seconds) and
 * the child's limit guard (once a minute while the screen is on); rounds never overlap.
 */
object SyncRunner {
    private val lock = Mutex()

    /** Returns false when the relay could not be reached (the worker then retries). */
    suspend fun run(context: Context): Boolean {
        if (!lock.tryLock()) return true // a round is already running
        try {
            return withContext(Dispatchers.IO) { round(context.applicationContext) }
        } finally {
            lock.unlock()
        }
    }

    private fun round(app: Context): Boolean {
        FamilyStore.init(app)
        FamilySync.init(app)
        if (!FamilySync.isConfigured) return true
        val prefs = app.getSharedPreferences("safeframe_sync_meta", Context.MODE_PRIVATE)

        if (FamilySync.isPaired && FamilyStore.state.value.role == DeviceRole.CHILD) {
            val last = prefs.getLong("last_signal_sent_at", 0L)
            prefs.edit().putLong("last_signal_sent_at", FamilyActions.sendNewSignals(last)).apply()
            val usage = UsageRepository(app)
            val used = if (usage.hasAccess()) usage.today().totalMinutes else 0
            val battery = BatteryState.read(app)
            FamilyActions.heartbeat(
                used, weekIfDue(app, prefs, usage), prefs.getString("hb_fp", null), prefs.getLong("hb_at", 0L),
                protectionRunning = com.childsafety.engine.capture.MediaProjectionService.isServiceRunning,
                batteryPct = battery.first, charging = battery.second,
                coveragePct = com.childsafety.engine.limits.UsageGuardService.coveragePercent(app)
            )?.let { (fp, at) ->
                prefs.edit().putString("hb_fp", fp).putLong("hb_at", at).apply()
            }
            sendAppListIfDue(app, prefs, usage)
        }

        var changed = false
        var protectionChanged = false
        var appListRequested = false
        val ok = FamilySync.runSync { incoming ->
            val effect = FamilyActions.handle(incoming, usage = { used, _ -> ParentUsage.save(app, used) })
            if (effect is FamilyActions.Effect.PinUpdate) PinSync.receive(app, effect)
            if (effect is FamilyActions.Effect.ProtectionChanged) protectionChanged = true
            if (effect is FamilyActions.Effect.AppListRequested) appListRequested = true
            changed = true
            SyncNotifications.show(app, effect)
        }
        if (protectionChanged) com.childsafety.engine.capture.ProtectionController.onParentChanged(app)
        if (appListRequested && FamilyStore.state.value.role == DeviceRole.CHILD) {
            prefs.edit().remove(KEY_APPS_FP).remove(KEY_APPS_AT).apply()
            sendAppListIfDue(app, prefs, UsageRepository(app))
            FamilySync.syncNow()
        }
        if (changed) com.childsafety.engine.widget.SafeFrameWidget.requestUpdate(app)
        // Parent phone, Sunday evening: the weekly summary (2.6.0).
        if (FamilyStore.state.value.role == DeviceRole.PARENT && FamilySync.isPaired) {
            val now = System.currentTimeMillis()
            val shown = prefs.getInt(KEY_WEEK_SHOWN, 0)
            // Only with minutes from a 2.6.0+ child phone; an empty week is no summary.
            if (FamilyStore.state.value.childWeek.isNotEmpty() && com.childsafety.engine.family.WeeklySummary.isDue(now, shown)) {
                prefs.edit().putInt(KEY_WEEK_SHOWN, com.childsafety.engine.family.WeeklySummary.weekKey(now)).apply()
                val s = FamilyStore.state.value
                SyncNotifications.showWeekly(app, com.childsafety.engine.family.WeeklySummary.of(s.childWeek, s.signals, now))
            }
        }
        if (ok && FamilySync.isPaired) prefs.edit().putLong("last_sync_ok", System.currentTimeMillis()).apply()
        return ok
    }

    /**
     * Child phone: the launcher apps for the parent's protection picker. Looked at every
     * [APPS_CHECK_MS] (installs and removals show up then), sent only when the list changed.
     */
    private fun sendAppListIfDue(app: Context, prefs: android.content.SharedPreferences, usage: UsageRepository) {
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(KEY_APPS_AT, 0L) < APPS_CHECK_MS) return
        val apps = usage.launchableApps().map { ChildApp(it.packageName, it.label) }
        val fp = FamilyActions.sendAppList(apps, prefs.getString(KEY_APPS_FP, null))
        prefs.edit().putLong(KEY_APPS_AT, now).apply { if (fp != null) putString(KEY_APPS_FP, fp) }.apply()
    }

    /**
     * The last 7 days' minutes for the parent's weekly summary: recounted at most hourly (it reads a
     * week of usage events), the cached list otherwise.
     */
    private fun weekIfDue(app: Context, prefs: android.content.SharedPreferences, usage: UsageRepository): List<Int> {
        val now = System.currentTimeMillis()
        val cached = prefs.getString(KEY_WEEK, null)
        if (cached != null && now - prefs.getLong(KEY_WEEK_AT, 0L) < WEEK_REFRESH_MS) {
            return cached.split(',').mapNotNull { it.toIntOrNull() }
        }
        val week = runCatching { usage.week(now) }.getOrDefault(emptyList())
        prefs.edit().putString(KEY_WEEK, week.joinToString(",")).putLong(KEY_WEEK_AT, now).apply()
        return week
    }

    private const val KEY_WEEK = "week_minutes"
    private const val KEY_WEEK_AT = "week_minutes_at"
    private const val KEY_WEEK_SHOWN = "week_summary_shown"
    private const val WEEK_REFRESH_MS = 60 * 60_000L

    private const val KEY_APPS_FP = "apps_fp"
    private const val KEY_APPS_AT = "apps_at"
    private const val APPS_CHECK_MS = 10 * 60_000L
}
