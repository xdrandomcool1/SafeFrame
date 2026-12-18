package com.childsafety.engine.sync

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
import java.util.concurrent.atomic.AtomicInteger

/**
 * 3.7.1 / 3.7.2: Immediately starts the 5-second multi-stream SOS alert ([SosAlertPlayer.startAsync])
 * and best-effort launches [SosAlertService] to hold Foreground Service priority for the duration.
 * [stop] silences the alert immediately when the parent taps "Leállítás" on the SOS notification.
 */
object SosAlertController {
    const val EXTRA_CHILD_NAME = "sf_sos_child_name"
    const val EXTRA_HAS_LOCATION = "sf_sos_has_location"
    const val EXTRA_FAMILY_ID = "sf_sos_family_id"

    fun trigger(context: Context, childName: String, hasLocation: Boolean, familyId: String?) {
        val app = context.applicationContext
        // Start audio on all 3 streams + continuous vibration immediately (with WakeLock).
        SosAlertPlayer.startAsync(app)
        // Best-effort foreground service keeps the process elevated until the 5-second alert ends.
        val intent = Intent(app, SosAlertService::class.java)
            .putExtra(EXTRA_CHILD_NAME, childName)
            .putExtra(EXTRA_HAS_LOCATION, hasLocation)
            .apply { if (familyId != null) putExtra(EXTRA_FAMILY_ID, familyId) }
        runCatching { ContextCompat.startForegroundService(app, intent) }
        runCatching { com.childsafety.engine.widget.SafeFrameWidget.requestUpdate(app) }
    }

    /** Stops the 5-second SOS sound and vibration immediately and dismisses the FGS banner. */
    fun stop(context: Context) {
        val app = context.applicationContext
        SosAlertPlayer.stopNow(app)
        runCatching { app.stopService(Intent(app, SosAlertService::class.java)) }
        runCatching { com.childsafety.engine.widget.SafeFrameWidget.requestUpdate(app) }
    }
}

/**
 * 3.7.1 / 3.7.2: Short-lived `specialUse` foreground service that keeps process priority elevated
 * while [SosAlertPlayer] runs the 5-second multi-stream SOS alert (alarm + media + notification +
 * continuous max vibration) and stops itself cleanly afterwards (or immediately on user stop).
 */
class SosAlertService : Service() {

    private val activeRuns = AtomicInteger(0)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        SyncNotifications.createChannels(this)
        val childName = intent?.getStringExtra(SosAlertController.EXTRA_CHILD_NAME)
            ?.takeIf { it.isNotBlank() }
            ?: getString(R.string.child_default_name)
        val hasLocation = intent?.getBooleanExtra(SosAlertController.EXTRA_HAS_LOCATION, false) == true
        val familyId = intent?.getStringExtra(SosAlertController.EXTRA_FAMILY_ID)
        val open = PendingIntent.getActivity(
            this,
            (familyId?.hashCode() ?: 0) xor 0x505,
            Intent(this, MainActivity::class.java).apply {
                if (familyId != null) putExtra(SyncNotifications.EXTRA_FAMILY, familyId)
                putExtra(
                    SyncNotifications.EXTRA_DESTINATION,
                    if (hasLocation) SyncNotifications.DEST_LOCATION else SyncNotifications.DEST_SIGNALS
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(this, SyncNotifications.CHANNEL_SOS)
            .setSmallIcon(R.drawable.sf_ic_phone)
            .setContentTitle(getString(R.string.sos101_notif_title, childName))
            .setContentText(getString(if (hasLocation) R.string.sos101_notif_body_location else R.string.sos101_notif_body))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setSilent(true) // Audio + vibration are driven directly by SosAlertPlayer on all 3 streams.
            .setContentIntent(open)
            .addAction(0, getString(R.string.sos101_action_stop), SyncNotifications.stopSosIntent(this))
            .setOngoing(true)
            .build()

        runCatching {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(FGS_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(FGS_NOTIFICATION_ID, notification)
            }
        }

        activeRuns.incrementAndGet()
        Thread({
            try {
                SosAlertPlayer.ensurePlayingAndAwait(applicationContext)
            } finally {
                if (activeRuns.decrementAndGet() <= 0) {
                    runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
                    stopSelf()
                }
            }
        }, "SafeFrame-SosAlertService").start()

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        SosAlertPlayer.stopNow(applicationContext)
        super.onDestroy()
    }

    companion object {
        private const val FGS_NOTIFICATION_ID = 7199
    }
}
