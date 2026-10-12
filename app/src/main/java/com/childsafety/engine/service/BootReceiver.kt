package com.childsafety.engine.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.childsafety.engine.MainActivity
import com.childsafety.engine.logging.AppLogger

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == "android.intent.action.QUICKBOOT_POWERON") {
            AppLogger.i("BootReceiver", "Device rebooted. Launching SafeFrame to request protection start.")
            
            val launchIntent = Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            try {
                context.startActivity(launchIntent)
            } catch (e: Exception) {
                AppLogger.e("BootReceiver", "Failed to launch MainActivity on boot", e)
            }
        }
    }
}
