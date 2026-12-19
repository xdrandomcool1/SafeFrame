package com.childsafety.engine.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

/** Background delivery (WorkManager): one [SyncRunner] round, retried with backoff when offline. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result =
        if (SyncRunner.run(applicationContext)) Result.success() else Result.retry()
}

/** On the parent's phone: the child's minutes from the last heartbeat (2.18.0: per child). */
object ParentUsage {
    fun save(context: Context, minutes: Int) {
        context.getSharedPreferences("safeframe_sync_meta", Context.MODE_PRIVATE).edit()
            .putInt(ParentHousehold.key("child_used"), minutes).putLong(ParentHousehold.key("child_used_at"), System.currentTimeMillis()).apply()
    }

    fun load(context: Context): Int =
        context.getSharedPreferences("safeframe_sync_meta", Context.MODE_PRIVATE).getInt(ParentHousehold.key("child_used"), 0)

    /** 3.7.6: when [save] last ran for this child; null = never (then [load]'s 0 is not a number to show). */
    fun savedAt(context: Context): Long? =
        context.getSharedPreferences("safeframe_sync_meta", Context.MODE_PRIVATE)
            .getLong(ParentHousehold.key("child_used_at"), 0L).takeIf { it > 0L }
}
