package com.childsafety.engine.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.limits.UsageGuardService

/**
 * After a reboot or an app update: restart the limit guard on a child phone. Screen protection needs the user to
 * grant screen capture again, so a reminder notification opens that dialog instead.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == "android.intent.action.QUICKBOOT_POWERON" ||
            intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            FamilyStore.init(context)
            val s = FamilyStore.state.value
            com.childsafety.engine.ui.LauncherIcon.syncWidgets(context, s.onboarded && s.role == com.childsafety.engine.family.DeviceRole.PARENT)
            UsageGuardService.startIfNeeded(context)
            com.childsafety.engine.sync.FamilySync.init(context)
            com.childsafety.engine.sync.ParentSyncService.startIfNeeded(context)
            com.childsafety.engine.location.LocationReporter.start(context) // updates end on reboot
            // Screen capture needs the child's phone to allow it again after every restart.
            com.childsafety.engine.capture.ProtectionController.remindIfNeeded(context)
        }
    }
}
