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
            FamilyActions.heartbeat(
                used, emptyList(), prefs.getString("hb_fp", null), prefs.getLong("hb_at", 0L),
                protectionRunning = com.childsafety.engine.capture.MediaProjectionService.isServiceRunning,
                usageAccess = usage.hasAccess()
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

    private const val KEY_APPS_FP = "apps_fp"
    private const val KEY_APPS_AT = "apps_at"
    private const val APPS_CHECK_MS = 10 * 60_000L
}
