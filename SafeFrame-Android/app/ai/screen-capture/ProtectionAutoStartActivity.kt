package com.childsafety.engine.capture

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.policy.ParentalProfile

/**
 * 3.7.10: Lightweight translucent trampoline activity that opens Android's official screen-capture
 * consent dialog right after a reboot/unlock or unexpected OS kill, starts [MediaProjectionService]
 * immediately on approval, and finishes cleanly without opening the full SafeFrame UI.
 *
 * Launched only when [ProtectionController.wanted] is true, capture is not yet running, the phone
 * is unlocked/interactive, and SafeFrame holds `SYSTEM_ALERT_WINDOW` (same official Android
 * background-start exemption used by `BlockActivity`).
 */
class ProtectionAutoStartActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        FamilyStore.init(this)
        if (!ProtectionController.wanted() || MediaProjectionService.isServiceRunning) {
            finish()
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            ProtectionController.remind(this, force = true)
            finish()
            return
        }
        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
        if (projectionManager == null) {
            ProtectionController.remind(this, force = true)
            finish()
            return
        }
        val captureIntent = if (Build.VERSION.SDK_INT >= 34) {
            projectionManager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            projectionManager.createScreenCaptureIntent()
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(captureIntent, REQUEST_CAPTURE)
        } catch (_: Throwable) {
            ProtectionController.remind(this, force = true)
            finish()
        }
    }

    @Deprecated("Lightweight Activity without AppCompat for zero-overhead capture recovery")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_CAPTURE) {
            if (resultCode == RESULT_OK && data != null) {
                MediaProjectionService.markStarting()
                val startIntent = Intent(this, MediaProjectionService::class.java).apply {
                    action = MediaProjectionService.ACTION_START
                    putExtra(MediaProjectionService.EXTRA_RESULT_CODE, resultCode)
                    putExtra(MediaProjectionService.EXTRA_RESULT_DATA, data)
                    putExtra(MediaProjectionService.EXTRA_PROFILE_ID, ParentalProfile.STRICT.id)
                }
                runCatching { ContextCompat.startForegroundService(this, startIntent) }
                FamilyStore.update { it.copy(screenProtectionEnabled = true) }
                ProtectionController.cancelReminder(this)
                ProtectionController.clearAutoPromptDeclined(this)
            } else {
                // User cancelled: back off briefly so we never trap the screen in a loop, while
                // keeping the ongoing notification up until protection is enabled.
                ProtectionController.recordAutoPromptDeclined(this)
                ProtectionController.remind(this, force = true)
            }
        }
        finish()
    }

    companion object {
        private const val REQUEST_CAPTURE = 7401
    }
}
