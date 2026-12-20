package com.childsafety.engine.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.childsafety.engine.ChildSafetyApplication

/**
 * 3.7.10: Immediately starts every SafeFrame protection service after a phone reboot, first unlock
 * (Direct Boot transition), fast boot (OEM), or app update (`MY_PACKAGE_REPLACED`).
 *
 * Marked `directBootAware="true"` in the manifest so `LOCKED_BOOT_COMPLETED` and `USER_UNLOCKED`
 * arrive without delay; credential-encrypted storage is only touched once the user has unlocked.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in BOOT_ACTIONS) return
        if (action == Intent.ACTION_LOCKED_BOOT_COMPLETED && !ChildSafetyApplication.isUserUnlocked(context)) {
            // Direct Boot before first unlock: SafeFrameKeyboardService is already directBootAware.
            // ACTION_USER_UNLOCKED / ACTION_BOOT_COMPLETED will start all CE-backed services right
            // after unlock.
            return
        }
        val fromUnlock = action == Intent.ACTION_USER_UNLOCKED
        ProtectionKeepAlive.ensureAllRunning(
            context = context,
            fromBoot = true,
            fromUserUnlock = fromUnlock
        )
    }

    companion object {
        private val BOOT_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_USER_UNLOCKED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_REBOOT,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON"
        )
    }
}
