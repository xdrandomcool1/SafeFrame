package com.childsafety.engine.parent

import android.content.Context
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.Network
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings

/**
 * Process-wide wiring for parent alerts: schedules the heartbeat, flushes any queued alerts
 * and reports immediately when the keyboard or accessibility settings are changed (tamper).
 */
object ParentMonitoring {

    @Volatile private var started = false

    fun start(context: Context) {
        val app = context.applicationContext
        if (ParentLinkStore.get(app).isPaired) {
            HeartbeatWorker.schedule(app)
            if (ParentAlerts.queue(app).size() > 0) AlertUploadWorker.enqueue(app)
        }
        if (started) return
        started = true

        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                if (ParentLinkStore.get(app).isPaired) HeartbeatWorker.sendNow(app)
            }
        }
        // Retry queued alerts the moment any network appears (also unvalidated / captive ones).
        app.getSystemService(ConnectivityManager::class.java)?.registerDefaultNetworkCallback(
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (ParentLinkStore.get(app).isPaired && ParentAlerts.queue(app).size() > 0) {
                        AlertUploadWorker.enqueue(app)
                    }
                }
            }
        )

        val resolver = app.contentResolver
        listOf(
            Settings.Secure.DEFAULT_INPUT_METHOD,
            Settings.Secure.ENABLED_INPUT_METHODS,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).forEach { key ->
            resolver.registerContentObserver(Settings.Secure.getUriFor(key), false, observer)
        }
    }

    /** Called after a successful pairing. */
    fun onPaired(context: Context) {
        HeartbeatWorker.schedule(context)
        HeartbeatWorker.sendNow(context)
    }

    /** Called after the parent PIN confirmed unpairing. */
    fun onUnpaired(context: Context) {
        HeartbeatWorker.cancel(context)
        ParentAlerts.queue(context).clear()
    }
}
