package com.childsafety.engine.parent

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.childsafety.engine.BuildConfig
import com.childsafety.engine.accessibility.SafeFrameAccessibilityService
import com.childsafety.engine.capture.MediaProjectionService
import com.childsafety.engine.keyboard.SafeKeyboardService
import com.childsafety.engine.logging.AppLogger
import java.io.File
import java.util.concurrent.TimeUnit

object ParentAlerts {
    fun queue(context: Context) = AlertQueue(File(context.applicationContext.filesDir, "parent_alerts"))
}

/*
 * No network constraint on purpose: JobScheduler's CONNECTIVITY constraint waits for a *validated*
 * network, which never happens on school Wi-Fi with a captive portal, on networks that block the
 * Google connectivity check, or on a LAN-only parent server. Workers simply try and back off;
 * ParentMonitoring additionally kicks the queue as soon as any network comes up.
 */

/**
 * Drains the on-disk [AlertQueue]. Runs whenever an alert is queued, after connectivity returns,
 * and from every heartbeat. Exponential backoff on server/network errors, so nothing is dropped.
 */
class AlertUploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val store = ParentLinkStore.get(applicationContext)
        val link = store.current ?: return Result.success()
        if (link.revoked) return Result.success()

        val queue = ParentAlerts.queue(applicationContext)
        val api = ParentApiClient()
        for (item in queue.list()) {
            when (val r = api.uploadAlert(link, item.alert, item.screenshot)) {
                is ApiResult.Ok -> queue.remove(item.alert.id)
                is ApiResult.Unauthorized -> {
                    store.markRevoked()
                    return Result.success()
                }
                is ApiResult.Rejected -> {
                    if ((r.code == 413 || r.code == 415) && item.screenshot != null) {
                        // Keep the alert, send it without the picture next time.
                        queue.dropScreenshot(item.alert.id)
                        return Result.retry()
                    }
                    AppLogger.w(TAG, "Alert ${item.alert.id} rejected permanently: ${r.code} ${r.message}")
                    queue.remove(item.alert.id)
                }
                is ApiResult.Retry -> {
                    AppLogger.w(TAG, "Alert upload deferred: ${r.message}")
                    return Result.retry()
                }
            }
        }
        return Result.success()
    }

    companion object {
        private const val TAG = "AlertUploadWorker"
        private const val NAME = "parent-alert-upload"

        fun enqueue(context: Context) {
            val req = OneTimeWorkRequestBuilder<AlertUploadWorker>()
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 20, TimeUnit.SECONDS)
                .build()
            // REPLACE: a new alert or a network change restarts the upload immediately instead of
            // waiting out a long backoff. A cancelled in-flight upload is simply sent again; the
            // server de-duplicates by alert id.
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, req)
        }
    }
}

/** Reports device/protection status to the server; the server raises tamper/offline alerts. */
class HeartbeatWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val store = ParentLinkStore.get(applicationContext)
        val link = store.current ?: return Result.success()
        if (link.revoked) return Result.success()

        val status = DeviceStatus.collect(applicationContext)
        // Every heartbeat also drains the alert queue, whatever the heartbeat result.
        if (status.pendingAlerts > 0) AlertUploadWorker.enqueue(applicationContext)
        val oneShot = inputData.getBoolean(KEY_ONE_SHOT, false)
        return when (val r = ParentApiClient().heartbeat(link, status)) {
            is ApiResult.Ok -> Result.success()
            is ApiResult.Unauthorized -> { store.markRevoked(); Result.success() }
            is ApiResult.Rejected -> { AppLogger.w(TAG, "Heartbeat rejected: ${r.message}"); Result.success() }
            // A periodic heartbeat just waits for its next 15-minute slot.
            is ApiResult.Retry -> if (oneShot) Result.retry() else Result.success()
        }
    }

    companion object {
        private const val TAG = "HeartbeatWorker"
        private const val PERIODIC = "parent-heartbeat"
        private const val NOW = "parent-heartbeat-now"
        private const val KEY_ONE_SHOT = "one_shot"

        /** Idempotent; called on app start and after pairing. */
        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<HeartbeatWorker>(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, req)
        }

        /** Immediate status report, e.g. right after the keyboard or accessibility setting changed. */
        fun sendNow(context: Context) {
            val req = OneTimeWorkRequestBuilder<HeartbeatWorker>()
                .setInputData(workDataOf(KEY_ONE_SHOT to true))
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE, req)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
            WorkManager.getInstance(context).cancelUniqueWork(NOW)
        }
    }
}

object DeviceStatus {

    fun keyboardComponent(context: Context) = ComponentName(context, SafeKeyboardService::class.java)
    fun accessibilityComponent(context: Context) = ComponentName(context, SafeFrameAccessibilityService::class.java)

    fun isKeyboardEnabled(context: Context): Boolean {
        val imm = context.getSystemService(InputMethodManager::class.java) ?: return false
        val me = keyboardComponent(context)
        return imm.enabledInputMethodList.any { it.packageName == me.packageName && it.serviceName == me.className }
    }

    fun isKeyboardSelected(context: Context): Boolean {
        val id = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?: return false
        return ComponentName.unflattenFromString(id) == keyboardComponent(context)
    }

    fun isAccessibilityEnabled(context: Context): Boolean {
        val list = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        val me = accessibilityComponent(context)
        return list.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    fun collect(context: Context) = DeviceStatusReport(
        appVersion = BuildConfig.VERSION_NAME,
        keyboardEnabled = isKeyboardEnabled(context),
        keyboardSelected = isKeyboardSelected(context),
        accessibilityEnabled = isAccessibilityEnabled(context),
        protectionRunning = MediaProjectionService.isServiceRunning,
        pendingAlerts = ParentAlerts.queue(context).size()
    )
}
