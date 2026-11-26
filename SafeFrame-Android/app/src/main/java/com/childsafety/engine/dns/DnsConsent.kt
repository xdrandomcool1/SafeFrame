package com.childsafety.engine.dns

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.childsafety.engine.ChildSafetyApplication
import com.childsafety.engine.R

/**
 * Android asks once before an app may run a VPN (2.6.0). The parent switches the family DNS on from
 * their phone; the child's phone then shows a notification, and this invisible activity opens the
 * system's consent dialog. On "OK" the filter starts.
 *
 * 2.10.1: the consent is the only way in, and it is revocable. When the person holding the phone
 * takes it away, [FamilyDnsService.onRevoke] clears the setting so nothing shows as on while it is
 * not, and this notification can ask again.
 *
 * Needs in AndroidManifest.xml (not owned by this change, see the port report): the activity with
 * `android:exported="false"`, `android:excludeFromRecents="true"` and a plain app theme, and the
 * service with `android:permission="android.permission.BIND_VPN_SERVICE"` plus the
 * `android.net.VpnService` intent filter.
 */
class DnsConsentActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ask = VpnService.prepare(this)
        if (ask == null) {
            done()
        } else {
            try { startActivityForResult(ask, REQUEST) } catch (_: Exception) { finish() }
        }
    }

    @Deprecated("Activity result API is not used for one system dialog")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST && resultCode == RESULT_OK) done() else finish()
    }

    private fun done() {
        DnsConsent.cancel(this)
        FamilyDnsService.apply(this)
        finish()
    }

    companion object {
        private const val REQUEST = 7301
    }
}

object DnsConsent {
    private const val NOTIFICATION_ID = 4302

    /** 2.10.1: at most one reminder per hour, so the boot and 15-minute watchdogs cannot spam it. */
    private const val PREFS = "sf_dns_remind"
    private const val KEY_REMIND_AT = "remind_at"
    private const val REMIND_MIN_INTERVAL_MS = 60 * 60_000L

    /**
     * Whether the system still wants the VPN consent dialog. False means the consent is in place;
     * it becomes true again the moment the user (or another VPN app) takes it away.
     */
    fun needsConsent(context: Context): Boolean =
        runCatching { VpnService.prepare(context) != null }.getOrDefault(true)

    /** Opens the consent flow right away (the caller is in front, e.g. a tap on the settings screen). */
    fun ask(context: Context) {
        runCatching {
            context.startActivity(
                Intent(context, DnsConsentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    fun remind(context: Context) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val now = System.currentTimeMillis()
        if (now - lastRemindAt(context) < REMIND_MIN_INTERVAL_MS) return
        ChildSafetyApplication.ensureChannel(context)
        val open = PendingIntent.getActivity(
            context, NOTIFICATION_ID,
            Intent(context, DnsConsentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val text = context.getString(R.string.dns_consent_text)
        val n = NotificationCompat.Builder(context, ChildSafetyApplication.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_safeframe)
            .setContentTitle(context.getString(R.string.dns_consent_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .build()
        // Only a post that went through counts, so a refused one (no permission yet) can retry.
        val posted = runCatching { NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, n) }.isSuccess
        if (posted) recordRemind(context, now)
    }

    fun cancel(context: Context) {
        runCatching { NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID) }
        // The consent screen was reached: the next reminder is a new event, not a repeat.
        recordRemind(context, 0L)
    }

    private fun lastRemindAt(context: Context): Long = runCatching {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_REMIND_AT, 0L)
    }.getOrDefault(0L)

    private fun recordRemind(context: Context, at: Long) {
        runCatching {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_REMIND_AT, at).apply()
        }
    }
}
