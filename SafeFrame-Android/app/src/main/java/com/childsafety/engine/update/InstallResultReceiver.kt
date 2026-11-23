package com.childsafety.engine.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** PackageInstaller's answer for a self-update session (see [AppUpdater]). */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        AppUpdater.onInstallStatus(context.applicationContext, intent)
    }
}
