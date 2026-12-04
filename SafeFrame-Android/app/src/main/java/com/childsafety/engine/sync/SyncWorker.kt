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
}
