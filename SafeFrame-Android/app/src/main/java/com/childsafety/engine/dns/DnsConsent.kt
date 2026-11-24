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

    fun remind(context: Context) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        ChildSafetyApplication.ensureChannel(context)
        val open = PendingIntent.getActivity(
            context, NOTIFICATION_ID,
            Intent(context, DnsConsentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = NotificationCompat.Builder(context, ChildSafetyApplication.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_safeframe)
            .setContentTitle(context.getString(R.string.dns_consent_title))
            .setContentText(context.getString(R.string.dns_consent_text))
            .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(R.string.dns_consent_text)))
            .setContentIntent(open)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, n) }
    }

    fun cancel(context: Context) {
        runCatching { NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID) }
    }
}
