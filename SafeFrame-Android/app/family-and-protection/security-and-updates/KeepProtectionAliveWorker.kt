package com.childsafety.engine.service

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.childsafety.engine.capture.ProtectionController
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.limits.UsageGuardService

/**
 * Every 15 minutes: keeps the limit guard alive on a child phone and, when the AI screen
 * protection should be on but is not running, asks the child's phone to allow it again.
 */
class WatchdogWorker(private val context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        FamilyStore.init(context)
        UsageGuardService.startIfNeeded(context)
        com.childsafety.engine.sync.ParentSyncService.startIfNeeded(context)
        ProtectionController.remindIfNeeded(context)
        return Result.success()
    }
}
