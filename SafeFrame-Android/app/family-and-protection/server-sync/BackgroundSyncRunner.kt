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
    @Volatile private var lastCompletedElapsedMs = 0L

    /** Returns false when the relay could not be reached (the worker then retries). */
    suspend fun run(context: Context): Boolean {
        if (!lock.tryLock()) return true // a round is already running
        try {
            return withContext(Dispatchers.IO) { round(context.applicationContext) }
        } finally {
            lastCompletedElapsedMs = android.os.SystemClock.elapsedRealtime()
            lock.unlock()
        }
    }

    /**
     * 3.7.0: runs a sync round only if at least [minIntervalMs] passed since the previous round
     * completed. Keeps [ParentSyncService] from duplicating polls while [MainActivity] is open.
     */
    suspend fun runIfDue(context: Context, minIntervalMs: Long): Boolean {
        val elapsed = android.os.SystemClock.elapsedRealtime() - lastCompletedElapsedMs
        if (lastCompletedElapsedMs > 0L && elapsed in 0 until minIntervalMs) return true
        return run(context)
    }

    private fun round(app: Context): Boolean {
        FamilyStore.init(app)
        FamilySync.init(app)
        if (!FamilySync.isConfigured) return true
        val prefs = app.getSharedPreferences("safeframe_sync_meta", Context.MODE_PRIVATE)

        val isChild = FamilySync.isPaired && FamilyStore.state.value.role == DeviceRole.CHILD
        if (isChild) {
            val last = prefs.getLong("last_signal_sent_at", 0L)
            prefs.edit().putLong("last_signal_sent_at", FamilyActions.sendNewSignals(last)).apply()
            heartbeat(app, prefs)
            sendAppListIfDue(app, prefs, UsageRepository(app))
        }
        // 2.18.0: every child's family gets its own hello (FamilyStore/FamilySync follow the scope).
        if (FamilySync.isPaired && FamilyStore.state.value.role == DeviceRole.PARENT) FamilySync.forEachFamily { helloIfDue(prefs) }

        var changed = false
        var protectionChanged = false
        var appListRequested = false
        // 2.17.0: a parent change was applied this round, so the child confirms it in the same round.
        var applied = false
        val ok = FamilySync.runSync { incoming ->
            val effect = FamilyActions.handle(incoming, usage = { used, _ -> ParentUsage.save(app, used) })
            if (effect is FamilyActions.Effect.PinUpdate) PinSync.receive(app, effect)
            if (effect is FamilyActions.Effect.ProtectionChanged) protectionChanged = true
            if (effect is FamilyActions.Effect.Answered &&
                effect.kind == com.childsafety.engine.family.RequestKind.PROTECTION_PAUSE &&
                effect.approved
            ) {
                protectionChanged = true
                applied = true
            }
            if (effect is FamilyActions.Effect.AppListRequested) appListRequested = true
            if (effect is FamilyActions.Effect.ChildSettingsChanged) ChildDeviceProbe.applySettings(app, effect.settings)
            if (effect is FamilyActions.Effect.ProtectionChanged || effect is FamilyActions.Effect.ChildSettingsChanged ||
                effect == FamilyActions.Effect.LimitsChanged
            ) applied = true
            changed = true
            SyncNotifications.show(app, effect)
        }
        if (protectionChanged) com.childsafety.engine.capture.ProtectionController.onParentChanged(app)
        // 4.0 (SOS 2.0): reconcile parent→child location sharing with the incident list after
        // every round — a resolved or opted-out incident stops sharing immediately.
        if (FamilyStore.state.value.role == DeviceRole.PARENT) {
            Sos2ParentLocationSharing.syncWithIncidents(app)
        }
        if (appListRequested && FamilyStore.state.value.role == DeviceRole.CHILD) {
            prefs.edit().remove(KEY_APPS_FP).remove(KEY_APPS_AT).apply()
            sendAppListIfDue(app, prefs, UsageRepository(app))
            FamilySync.syncNow()
        }
        if (applied && isChild) {
            // The heartbeat's fingerprint changed (applied revisions), so it goes out now, not in 15 minutes.
            heartbeat(app, prefs)
            FamilySync.flushOnly()
        }
        if (changed) {
            kotlinx.coroutines.runBlocking {
                com.childsafety.engine.widget.SafeFrameWidget.updateAllNow(app)
            }
        }
        if (ok && FamilySync.isPaired) prefs.edit().putLong("last_sync_ok", System.currentTimeMillis()).apply()
        return ok
    }

    /** Child phone: today's minutes plus (2.17.0) what this phone applied and how it is set up. */
    private fun heartbeat(app: Context, prefs: android.content.SharedPreferences) {
        val usage = UsageRepository(app)
        val used = if (usage.hasAccess()) usage.today().totalMinutes else 0
        val (battery, charging) = battery(app)
        val s = FamilyStore.state.value
        val report = runCatching {
            FamilyActions.childReport(s, ChildDeviceProbe.settings(app, s), ChildDeviceProbe.device(app, s))
        }.getOrNull()
        FamilyActions.heartbeat(
            used, week(prefs, usage, used), prefs.getString("hb_fp", null), prefs.getLong("hb_at", 0L),
            protectionRunning = com.childsafety.engine.capture.MediaProjectionService.isServiceRunning,
            usageAccess = usage.hasAccess(), batteryPct = battery, charging = charging, report = report
        )?.let { (fp, at) ->
            prefs.edit().putString("hb_fp", fp).putLong("hb_at", at).apply()
        }
    }

    /**
     * 2.17.0, parent phone: `parent_hello` after pairing, after an update and then once a day, so
     * the child phone knows this parent manages its settings remotely.
     */
    private fun helloIfDue(prefs: android.content.SharedPreferences) {
        val now = System.currentTimeMillis()
        val vc = com.childsafety.engine.BuildConfig.VERSION_CODE
        val vcKey = ParentHousehold.key(KEY_HELLO_VC)
        val atKey = ParentHousehold.key(KEY_HELLO_AT)
        if (prefs.getInt(vcKey, 0) == vc && now - prefs.getLong(atKey, 0L) in 0 until HELLO_EVERY_MS) return
        FamilyActions.parentHello(now)
        prefs.edit().putInt(vcKey, vc).putLong(atKey, now).apply()
    }

    /** After a new pairing the hello goes out again in the next round (to every child's family). */
    fun resetHello(context: Context) {
        val p = context.applicationContext.getSharedPreferences("safeframe_sync_meta", Context.MODE_PRIVATE)
        p.edit().apply {
            p.all.keys.filter { it.startsWith(KEY_HELLO_AT) || it.startsWith(KEY_HELLO_VC) }.forEach { remove(it) }
        }.apply()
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
     * Child phone (2.7.0): the last 7 days for the parent's week chart. The six past days are read
     * from UsageStatsManager at most every [WEEK_REFRESH_MS] (seven event queries), today's entry
     * is always the fresh total.
     */
    private fun week(prefs: android.content.SharedPreferences, usage: UsageRepository, usedToday: Int): List<Int> {
        if (!usage.hasAccess()) return emptyList()
        val now = System.currentTimeMillis()
        val day = com.childsafety.engine.family.LimitPolicy.dayKey(now)
        val cached = prefs.getString(KEY_WEEK, null)?.split(',')?.mapNotNull { it.toIntOrNull() }
        val fresh = cached != null && cached.size == 7 && prefs.getLong(KEY_WEEK_DAY, 0L) == day &&
            now - prefs.getLong(KEY_WEEK_AT, 0L) < WEEK_REFRESH_MS
        val week = if (fresh) cached!! else usage.week(now).also {
            prefs.edit().putString(KEY_WEEK, it.joinToString(",")).putLong(KEY_WEEK_AT, now).putLong(KEY_WEEK_DAY, day).apply()
        }
        return if (week.size == 7) week.dropLast(1) + usedToday else week
    }

    /** Battery percent and whether it charges, from the sticky broadcast (no receiver kept). */
    private fun battery(app: Context): Pair<Int?, Boolean?> {
        val i = runCatching {
            app.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull() ?: return null to null
        val level = i.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1)
        val plugged = i.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) != 0
        return (if (level >= 0 && scale > 0) level * 100 / scale else null) to plugged
    }

    private const val KEY_WEEK = "week"
    private const val KEY_WEEK_AT = "week_at"
    private const val KEY_WEEK_DAY = "week_day"
    private const val WEEK_REFRESH_MS = 15 * 60_000L
    private const val KEY_APPS_FP = "apps_fp"
    private const val KEY_APPS_AT = "apps_at"
    private const val APPS_CHECK_MS = 10 * 60_000L
    private const val KEY_HELLO_AT = "hello_at"
    private const val KEY_HELLO_VC = "hello_vc"
    private const val HELLO_EVERY_MS = 24 * 60 * 60_000L
}
