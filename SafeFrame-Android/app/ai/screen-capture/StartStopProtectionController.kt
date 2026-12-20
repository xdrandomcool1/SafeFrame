package com.childsafety.engine.capture

import android.Manifest
import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.childsafety.engine.ChildSafetyApplication
import com.childsafety.engine.MainActivity
import com.childsafety.engine.R
import com.childsafety.engine.dns.FamilyDnsService
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.service.ProtectionKeepAlive

/**
 * Child phone: follows the parent's AI screen protection setting.
 *
 * Android only lets the person holding the phone allow screen capture (a system dialog), so the
 * parent's "on" cannot start it silently: the child's phone shows an ongoing notification and (when
 * unlocked with overlay permission after a reboot/kill) opens [ProtectionAutoStartActivity] right
 * away to present the system dialog. The parent's "off" stops it right away. Which apps are watched
 * and how often is read by [ScreenFrameProcessor] from [FamilyStore] on every frame, so those
 * changes need nothing here.
 */
object ProtectionController {

    const val EXTRA_START_PROTECTION = "sf_start_protection"
    private const val NOTIFICATION_ID = 4301
    /** 2.8.0 (idea 95): at most one "allow screen capture" reminder per this interval (unless forced). */
    private const val REMIND_MIN_INTERVAL_MS = 10 * 60_000L
    private const val PREFS = "sf_remind_throttle"
    private const val KEY_REMIND_AT = "remind_posted_at"
    private const val KEY_AUTO_DECLINED_AT = "auto_prompt_declined_at"

    /** Whether this child phone should be running the protection (parent's or local choice). */
    fun wanted(): Boolean {
        val s = FamilyStore.state.value
        return s.onboarded && s.role == DeviceRole.CHILD && (s.protection.enabled || s.screenProtectionEnabled)
    }

    /**
     * 2.10.1: the family DNS filter follows its own setting (ScreenProtection.familyDns) and
     * nothing else. It runs in [FamilyDnsService], a VPN of its own, so switching the AI protection
     * on or off never starts or stops it, and the other way round. Called after every protection
     * change, at boot and by the watchdog, so a revoked consent or a killed process is caught up.
     */
    fun applyDns(context: Context) {
        val s = FamilyStore.state.value
        if (!s.onboarded || s.role != DeviceRole.CHILD) return
        FamilyDnsService.apply(context)
    }

    /** Called after a parent's change arrived (SyncRunner). */
    fun onParentChanged(context: Context) {
        val s = FamilyStore.state.value
        if (s.role != DeviceRole.CHILD) return
        // Before the AI branch: the DNS filter is independent of that toggle.
        applyDns(context)
        if (!s.protection.enabled) {
            cancelReminder(context)
            clearAutoPromptDeclined(context)
            if (MediaProjectionService.isServiceRunning || s.screenProtectionEnabled) stop(context)
            return
        }
        if (!MediaProjectionService.isServiceRunning) {
            ensureOrPrompt(context, autoLaunch = true, forceRemind = true)
        }
    }

    /** Stops capture on purpose (parent's "off", parent view, "Minden adat törlése"). */
    fun stop(context: Context) {
        FamilyStore.update { it.copy(screenProtectionEnabled = false) }
        cancelReminder(context)
        clearAutoPromptDeclined(context)
        if (MediaProjectionService.isServiceRunning) {
            runCatching {
                context.startService(
                    Intent(context, MediaProjectionService::class.java).setAction(MediaProjectionService.ACTION_STOP)
                )
            }
        }
    }

    /** Boot, watchdog, a stopped capture: ask the child to allow screen capture again. */
    fun remindIfNeeded(context: Context) {
        ensureOrPrompt(context, autoLaunch = false, forceRemind = false)
    }

    /**
     * 3.7.10: Ensures DNS is applied and, when AI screen protection should be running but is not,
     * posts a persistent ongoing reminder notification and (when [autoLaunch] is true and the phone
     * is unlocked with overlay permission) launches [ProtectionAutoStartActivity] to present the
     * system screen-capture consent dialog immediately.
     */
    fun ensureOrPrompt(context: Context, autoLaunch: Boolean = false, forceRemind: Boolean = false) {
        val app = context.applicationContext
        applyDns(app)
        if (!wanted() || MediaProjectionService.isServiceRunning) return
        remind(app, force = forceRemind)
        if (!autoLaunch) return

        val pm = app.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val km = app.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val canPrompt = ProtectionKeepAlive.shouldAutoPromptCapture(
            wanted = true,
            running = MediaProjectionService.isServiceRunning,
            canDrawOverlays = Settings.canDrawOverlays(app),
            interactive = pm?.isInteractive == true,
            keyguardLocked = km?.isKeyguardLocked == true,
            nowMs = System.currentTimeMillis(),
            lastDeclinedAtMs = lastAutoPromptDeclinedAt(app)
        )
        if (canPrompt) {
            runCatching {
                app.startActivity(
                    Intent(app, ProtectionAutoStartActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                )
            }
        }
    }

    /**
     * Shows the ongoing "allow screen capture" notification, at most once per [REMIND_MIN_INTERVAL_MS]
     * unless [force] is true (boot, unlock, unexpected capture stop). Marked ongoing so it stays
     * visible until capture actually starts or the parent turns protection off.
     */
    @Synchronized
    fun remind(context: Context, force: Boolean = false) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val now = System.currentTimeMillis()
        if (!force && now - lastRemindAt(context) < REMIND_MIN_INTERVAL_MS) return
        ChildSafetyApplication.ensureChannel(context)
        val open = PendingIntent.getActivity(
            context, NOTIFICATION_ID,
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_START_PROTECTION, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(context, ChildSafetyApplication.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_safeframe)
            .setContentTitle(context.getString(R.string.protection_remind_title))
            .setContentText(context.getString(R.string.protection_remind_text))
            .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(R.string.protection_remind_text)))
            .setContentIntent(open)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        val posted = runCatching { NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, n) }.isSuccess
        if (posted) recordRemind(context, now)
    }

    fun recordAutoPromptDeclined(context: Context, now: Long = System.currentTimeMillis()) {
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putLong(KEY_AUTO_DECLINED_AT, now).apply()
        }
    }

    fun clearAutoPromptDeclined(context: Context) {
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putLong(KEY_AUTO_DECLINED_AT, 0L).apply()
        }
    }

    fun lastAutoPromptDeclinedAt(context: Context): Long = runCatching {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_AUTO_DECLINED_AT, 0L)
    }.getOrDefault(0L)

    private fun lastRemindAt(context: Context): Long = runCatching {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_REMIND_AT, 0L)
    }.getOrDefault(0L)

    private fun recordRemind(context: Context, now: Long) {
        runCatching {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putLong(KEY_REMIND_AT, now).apply()
        }
    }

    fun cancelReminder(context: Context) {
        runCatching { NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID) }
        // Capture actually started: the next "please allow it again" is a new event, not a repeat.
        recordRemind(context, 0L)
    }
}
