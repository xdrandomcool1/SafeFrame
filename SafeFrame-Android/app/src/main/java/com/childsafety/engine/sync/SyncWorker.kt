package com.childsafety.engine.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.UsageRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Delivers the outbox, pulls new envelopes, applies them and posts notifications. On the child's
 * phone it also forwards new signals (category + time only) and a heartbeat with today's minutes.
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        FamilyStore.init(applicationContext)
        FamilySync.init(applicationContext)
        val prefs = applicationContext.getSharedPreferences("safeframe_sync_meta", Context.MODE_PRIVATE)

        if (FamilySync.isPaired && FamilyStore.state.value.role == DeviceRole.CHILD) {
            val last = prefs.getLong("last_signal_sent_at", 0L)
            prefs.edit().putLong("last_signal_sent_at", FamilyActions.sendNewSignals(last)).apply()
            val usage = UsageRepository(applicationContext)
            val used = if (usage.hasAccess()) usage.today().totalMinutes else 0
            FamilyActions.heartbeat(used, emptyList(), prefs.getString("hb_fp", null), prefs.getLong("hb_at", 0L))?.let { (fp, at) ->
                prefs.edit().putString("hb_fp", fp).putLong("hb_at", at).apply()
            }
        }

        val ok = FamilySync.runSync { incoming ->
            val effect = FamilyActions.handle(incoming, usage = { used, _ -> ParentUsage.save(applicationContext, used) })
            SyncNotifications.show(applicationContext, effect)
        }
        if (ok) Result.success() else Result.retry()
    }
}

/** On the parent's phone: the child's minutes from the last heartbeat. */
object ParentUsage {
    fun save(context: Context, minutes: Int) {
        context.getSharedPreferences("safeframe_sync_meta", Context.MODE_PRIVATE).edit()
            .putInt("child_used", minutes).putLong("child_used_at", System.currentTimeMillis()).apply()
    }

    fun load(context: Context): Int =
        context.getSharedPreferences("safeframe_sync_meta", Context.MODE_PRIVATE).getInt("child_used", 0)
}
