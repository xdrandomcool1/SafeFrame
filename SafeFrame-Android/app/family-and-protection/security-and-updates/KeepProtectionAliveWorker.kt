package com.childsafety.engine.service

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

/**
 * Every 15 minutes: verifies every SafeFrame background service (limit guard, DNS filter,
 * location reporting, parent background sync, keep-alive alarms, and screen-protection recovery)
 * is running and restarts anything the system stopped.
 */
class WatchdogWorker(private val context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        ProtectionKeepAlive.ensureAllRunning(context, fromBoot = false, fromUserUnlock = false)
        return Result.success()
    }
}
