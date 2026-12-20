package com.childsafety.engine.sync

import android.content.Context
import android.os.PowerManager
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.core.app.NotificationManagerCompat
import com.childsafety.engine.family.ChildDeviceStatus
import com.childsafety.engine.family.ChildSettings
import com.childsafety.engine.family.FamilyState

/**
 * 2.17.0, child phone: what the heartbeat reports about this phone's own setup — the switches only
 * the person holding the phone can change (Android permissions, system dialogs) — and the child
 * settings as they really run. Booleans and three-word states; every read is guarded, and a read the
 * platform refuses is left out (null), never reported as "off".
 */
object ChildDeviceProbe {

    fun settings(context: Context, s: FamilyState): ChildSettings = ChildSettings(
        keyboardNudges = s.keyboardNudges,
        haptics = s.haptics,
        plateDebug = runCatching { com.childsafety.engine.overlay.OverlayDebug.showConfidence(context) }.getOrDefault(false),
        detectionLog = runCatching { com.childsafety.engine.telemetry.DetectionLog.isEnabled(context) }.getOrDefault(false),
        revision = s.childSettings.revision
    )

    fun device(context: Context, s: FamilyState): ChildDeviceStatus {
        val app = context.applicationContext
        fun <T> read(block: () -> T): T? = runCatching(block).getOrNull()
        val detection = read { com.childsafety.engine.telemetry.DetectionLog.status.value }
        val detectionOn = read { com.childsafety.engine.telemetry.DetectionLog.isEnabled(app) } == true
        return ChildDeviceStatus(
            overlay = read { Settings.canDrawOverlays(app) },
            notifications = read { NotificationManagerCompat.from(app).areNotificationsEnabled() },
            keyboardEnabled = read {
                val imm = app.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                val enabled = imm.enabledInputMethodList.any { it.packageName == app.packageName }
                val defaultIme = Settings.Secure.getString(app.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
                enabled && (defaultIme.isNullOrBlank() || com.childsafety.engine.MainActivity.isDefaultInputMethod(defaultIme, app.packageName))
            },
            location = read {
                when {
                    com.childsafety.engine.location.LocationReporter.hasBackground(app) -> "always"
                    com.childsafety.engine.location.LocationReporter.hasForeground(app) -> "foreground"
                    else -> "off"
                }
            },
            uninstallProtection = read { com.childsafety.engine.security.UninstallProtection.isActive(app) },
            batteryUnrestricted = read {
                (app.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isIgnoringBatteryOptimizations(app.packageName)
            },
            dns = read {
                when {
                    s.protection.familyDns.isBlank() -> "off"
                    com.childsafety.engine.dns.FamilyDnsService.runningFlow.value -> "running"
                    com.childsafety.engine.dns.DnsConsent.needsConsent(app) -> "consent"
                    else -> "off"
                }
            },
            detectionLogFailing = if (detectionOn) detection?.failing else null,
            // Rounded down to 15 minutes, so a running upload does not change every heartbeat.
            detectionLogSentAt = if (detectionOn) detection?.lastSentAt?.takeIf { it > 0 }?.let { it - it % (15 * 60_000L) } else null
        )
    }

    /** Applies the parent's settings that live outside FamilyStore (they need a Context). */
    fun applySettings(context: Context, settings: ChildSettings) {
        val app = context.applicationContext
        runCatching { com.childsafety.engine.overlay.OverlayDebug.setShowConfidence(app, settings.plateDebug) }
        runCatching {
            if (com.childsafety.engine.telemetry.DetectionLog.isEnabled(app) != settings.detectionLog) {
                com.childsafety.engine.telemetry.DetectionLog.setEnabled(app, settings.detectionLog)
            }
        }
    }
}
