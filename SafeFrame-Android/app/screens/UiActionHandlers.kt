package com.childsafety.engine.ui

import com.childsafety.engine.family.AppUsage
import com.childsafety.engine.family.TodayUsage
import com.childsafety.engine.metrics.EngineMetricsSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

sealed interface PinCheck {
    data object Ok : PinCheck
    data object Wrong : PinCheck
    data class Locked(val seconds: Long) : PinCheck
}

data class Permissions(
    val usageAccess: Boolean = false,
    val overlay: Boolean = false,
    val notifications: Boolean = true,
    val keyboardEnabled: Boolean = false,
    val batteryUnrestricted: Boolean = true,
    /** Child phone: location shared with the parent ("Hol van?"). */
    val location: Boolean = false,
    val locationAlways: Boolean = false,
    /** Child phone: SafeFrame cannot be uninstalled (device admin, see UninstallProtection). */
    val uninstallProtection: Boolean = false
)

/** Everything the screens need from the platform; MainActivity implements it, previews fake it. */
interface AppActions {
    val permissions: StateFlow<Permissions>
    val usage: StateFlow<TodayUsage>
    val screenProtectionRunning: StateFlow<Boolean>
    val metrics: StateFlow<EngineMetricsSnapshot>

    suspend fun setPin(pin: String): String?
    suspend fun checkPin(pin: String): PinCheck
    suspend fun checkRecoveryCode(code: String): Boolean
    suspend fun launchableApps(): List<AppUsage>

    fun openUsageAccessSettings()
    fun openOverlaySettings()
    fun openKeyboardSettings()
    fun requestNotifications()
    fun requestBatteryExemption()
    fun requestLocation()
    fun requestUninstallProtection()
    /** Parent view only (behind the PIN). */
    fun disableUninstallProtection()
    fun startScreenProtection()
    fun stopScreenProtection()
    fun refresh()
    fun wipeAllData()
}

/** Inert implementation for @Preview. */
class PreviewActions(
    permissions: Permissions = Permissions(usageAccess = true, overlay = true, keyboardEnabled = true),
    usage: TodayUsage = TodayUsage(
        84, listOf(
            AppUsage("a", "YouTube", 38), AppUsage("b", "Minecraft", 27), AppUsage("c", "Duolingo", 12), AppUsage("d", "Chrome", 7)
        )
    )
) : AppActions {
    override val permissions = MutableStateFlow(permissions)
    override val usage = MutableStateFlow(usage)
    override val screenProtectionRunning = MutableStateFlow(false)
    override val metrics = MutableStateFlow(EngineMetricsSnapshot())
    override suspend fun setPin(pin: String) = "ABCD-EFGH"
    override suspend fun checkPin(pin: String): PinCheck = PinCheck.Ok
    override suspend fun checkRecoveryCode(code: String) = true
    override suspend fun launchableApps() = usage.value.apps
    override fun openUsageAccessSettings() {}
    override fun openOverlaySettings() {}
    override fun openKeyboardSettings() {}
    override fun requestNotifications() {}
    override fun requestBatteryExemption() {}
    override fun requestLocation() {}
    override fun requestUninstallProtection() {}
    override fun disableUninstallProtection() {}
    override fun startScreenProtection() {}
    override fun stopScreenProtection() {}
    override fun refresh() {}
    override fun wipeAllData() {}
}
