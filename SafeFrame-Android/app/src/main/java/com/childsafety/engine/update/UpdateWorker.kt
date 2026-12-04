package com.childsafety.engine.update

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

/** 2.18.1: the self-update's background check (scheduled by [AppUpdater.schedule]). */
class UpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        AppUpdater.checkInBackground(applicationContext)
        // A failed check waits for the next period: retrying sooner would only drain the battery.
        return Result.success()
    }
}
