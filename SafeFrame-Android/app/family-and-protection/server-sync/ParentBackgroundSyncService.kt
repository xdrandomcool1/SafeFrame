package com.childsafety.engine.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.childsafety.engine.MainActivity
import com.childsafety.engine.R
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 3.7.0: Background listener on a paired parent phone so child SOS alerts and requests arrive
 * within seconds even when the parent app is closed, swiped away, or the screen is off — including
 * on builds without Firebase/FCM push. Mirrors [com.childsafety.engine.limits.UsageGuardService]'s
 * quiet ongoing notification (`IMPORTANCE_MIN`, silent) and stops itself whenever this device is
 * not a paired parent phone.
 */
class ParentSyncService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pollJob: Job? = null
    @Volatile private var intentionalStop = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        FamilyStore.init(this)
        FamilySync.init(this)
        FamilyActions.init(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startInForeground()
        if (intent?.action == ACTION_STOP || !shouldRun(this)) {
            intentionalStop = true
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        intentionalStop = false
        if (pollJob?.isActive != true) {
            pollJob = scope.launch {
                while (isActive) {
                    if (!shouldRun(this@ParentSyncService)) {
                        intentionalStop = true
                        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                        stopSelf()
                        break
                    }
                    val intervalMs = pollIntervalMs(FamilySync.families.size)
                    runCatching { SyncRunner.runIfDue(applicationContext, minIntervalMs = intervalMs - 1_000L) }
                    delay(intervalMs)
                }
            }
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!intentionalStop && shouldRun(applicationContext)) {
            com.childsafety.engine.service.ProtectionKeepAlive.scheduleImmediateRestart(applicationContext)
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        pollJob?.cancel()
        scope.cancel()
        if (!intentionalStop && shouldRun(applicationContext)) {
            com.childsafety.engine.service.ProtectionKeepAlive.scheduleImmediateRestart(applicationContext)
        }
        super.onDestroy()
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm?.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.parent_sync_channel), NotificationManager.IMPORTANCE_MIN).apply {
                setShowBadge(false)
            }
        )
        val open = PendingIntent.getActivity(
            this, 4210, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_safeframe)
            .setContentTitle(getString(R.string.parent_sync_title))
            .setContentText(getString(R.string.parent_sync_text))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val ACTION_STOP = "com.childsafety.engine.sync.STOP_PARENT"
        private const val CHANNEL = "safeframe_parent_sync"
        private const val NOTIFICATION_ID = 4210

        /**
         * Rate-limit-safe background polling interval: 5 s for one child (24 req/min vs the
         * relay's 120 req/min limit), scaling linearly with additional children.
         */
        fun pollIntervalMs(familyCount: Int): Long = maxOf(5_000L, familyCount.coerceAtLeast(1) * 3_000L)

        fun shouldRun(context: Context): Boolean {
            FamilyStore.init(context)
            FamilySync.init(context)
            val s = FamilyStore.state.value
            return s.onboarded && s.role == DeviceRole.PARENT && FamilySync.isConfigured && FamilySync.isPaired
        }

        fun startIfNeeded(context: Context) {
            if (!shouldRun(context)) return
            runCatching {
                ContextCompat.startForegroundService(context.applicationContext, Intent(context.applicationContext, ParentSyncService::class.java))
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.applicationContext.startService(
                    Intent(context.applicationContext, ParentSyncService::class.java).setAction(ACTION_STOP)
                )
            }.onFailure {
                runCatching {
                    context.applicationContext.stopService(Intent(context.applicationContext, ParentSyncService::class.java))
                }
            }
        }
    }
}
