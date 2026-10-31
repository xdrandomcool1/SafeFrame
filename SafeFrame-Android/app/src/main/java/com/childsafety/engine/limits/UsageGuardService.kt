package com.childsafety.engine.limits

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.childsafety.engine.MainActivity
import com.childsafety.engine.R
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.family.UsageRepository

/**
 * Enforces daily limits, downtime, pauses and blocked categories on the child's phone.
 * Works from UsageStatsManager only (which app is in front) — no accessibility service and no
 * screen content. When something is not allowed, it shows [BlockActivity] on top.
 * Polls every 4 s while the screen is on, and sleeps while it is off.
 */
class UsageGuardService : Service() {

    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private lateinit var repo: UsageRepository
    private var usedMinutes = 0
    private var usageCheckedAt = 0L
    private var limitSignalDay = 0L
    private var ignored: Set<String> = emptySet()

    private val tick = object : Runnable {
        override fun run() {
            val delay = try { check() } catch (_: Exception) { POLL_MS }
            handler.postDelayed(this, delay)
        }
    }

    override fun onCreate() {
        super.onCreate()
        FamilyStore.init(this)
        repo = UsageRepository(this)
        ignored = repo.ignoredPackages()
        thread = HandlerThread("SafeFrame-UsageGuard", android.os.Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
        handler = Handler(thread.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startInForeground()
        handler.removeCallbacks(tick)
        handler.post(tick)
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        thread.quitSafely()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** Returns the delay until the next check. */
    private fun check(): Long {
        val state = FamilyStore.state.value
        if (!state.onboarded || state.role != DeviceRole.CHILD) {
            stopSelf()
            return POLL_MS
        }
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (!power.isInteractive) return IDLE_MS
        if (!repo.hasAccess()) return IDLE_MS

        val now = System.currentTimeMillis()
        if (now - usageCheckedAt > USAGE_REFRESH_MS) {
            usedMinutes = repo.today(now).totalMinutes
            usageCheckedAt = now
        }
        val pkg = repo.foregroundPackage(now) ?: return POLL_MS
        if (pkg in ignored) return POLL_MS

        val block = LimitPolicy.decide(state, pkg, repo.categoryOf(pkg), usedMinutes, now)
        if (block == LimitPolicy.Block.NONE) return POLL_MS

        if (block == LimitPolicy.Block.DAILY_LIMIT && limitSignalDay != LimitPolicy.dayKey(now)) {
            limitSignalDay = LimitPolicy.dayKey(now)
            FamilyStore.recordSignal(SignalCategory.LIMIT_REACHED, Severity.LOW, now)
        }
        // Background activity starts are allowed because SafeFrame holds "display over other apps".
        if (Settings.canDrawOverlays(this)) {
            startActivity(
                Intent(this, BlockActivity::class.java)
                    .putExtra(BlockActivity.EXTRA_REASON, block.name)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            )
        }
        return POLL_MS
    }

    private fun startInForeground() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.guard_channel), NotificationManager.IMPORTANCE_MIN).apply {
                setShowBadge(false)
            }
        )
        val open = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_safeframe)
            .setContentTitle(getString(R.string.guard_notification_title))
            .setContentText(getString(R.string.guard_notification_text))
            .setContentIntent(open)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val CHANNEL = "safeframe_guard"
        private const val NOTIFICATION_ID = 4201
        private const val POLL_MS = 4_000L
        private const val IDLE_MS = 15_000L
        private const val USAGE_REFRESH_MS = 60_000L

        /** Starts the guard on a set-up child phone; a no-op elsewhere. */
        fun startIfNeeded(context: Context) {
            val state = FamilyStore.state.value
            if (!state.onboarded || state.role != DeviceRole.CHILD) return
            if (!UsageRepository(context).hasAccess()) return
            try {
                ContextCompat.startForegroundService(context, Intent(context, UsageGuardService::class.java))
            } catch (_: Exception) {
                // Background start not allowed right now; MainActivity/BootReceiver retry later.
            }
        }
    }
}
