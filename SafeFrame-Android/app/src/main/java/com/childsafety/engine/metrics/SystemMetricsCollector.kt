package com.childsafety.engine.metrics

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Process
import android.os.SystemClock
import kotlin.math.abs

data class HardwareMetrics(
    val cpuUsagePercent: Float,
    val heapUsedMb: Float,
    val pssUsedMb: Float,
    val availRamMb: Float,
    val totalRamMb: Float,
    val batteryWatts: Float,
    val batteryVoltageMv: Int,
    val batteryCurrentMa: Float,
    val batteryPct: Float,
    val batteryTempC: Float,
    /** Plugged in (AC, USB or wireless). */
    val charging: Boolean = false,
    /** Battery saver is on. */
    val powerSave: Boolean = false,
    /** Android's thermal headroom forecast (1.0 = throttling starts), NaN when unknown (API < 30). */
    val thermalHeadroom: Float = Float.NaN,
    /** PowerManager.THERMAL_STATUS_*, -1 when unknown. */
    val thermalStatus: Int = -1
)

class SystemMetricsCollector(private val context: Context) {

    private var lastCpuTimeMs: Long = Process.getElapsedCpuTime()
    private var lastRealtimeMs: Long = SystemClock.elapsedRealtime()
    private val numCores: Int = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)

    private val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    private val batteryManager = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
    // getThermalHeadroom answers NaN when asked more often than once a second.
    private var headroomAt = 0L
    private var lastHeadroom = Float.NaN

    fun sample(): HardwareMetrics {
        // 1. CPU Usage Calculation (%)
        val nowCpuTimeMs = Process.getElapsedCpuTime()
        val nowRealtimeMs = SystemClock.elapsedRealtime()

        val cpuTimeDelta = (nowCpuTimeMs - lastCpuTimeMs).coerceAtLeast(0)
        val wallTimeDelta = (nowRealtimeMs - lastRealtimeMs).coerceAtLeast(1)

        lastCpuTimeMs = nowCpuTimeMs
        lastRealtimeMs = nowRealtimeMs

        val cpuPercent = ((cpuTimeDelta.toFloat() / (wallTimeDelta * numCores)) * 100f)
            .coerceIn(0f, 100f)

        // 2. RAM Usage (MB)
        val runtime = Runtime.getRuntime()
        val heapUsedMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024f * 1024f)

        val memInfo = ActivityManager.MemoryInfo()
        activityManager?.getMemoryInfo(memInfo)
        val availRamMb = memInfo.availMem / (1024f * 1024f)
        val totalRamMb = memInfo.totalMem / (1024f * 1024f)

        // Note: Debug.getPss() was removed from this 1 Hz sampling path: reading
        // /proc/self/smaps costs 10-50ms of CPU per call and the value was never
        // consumed by the snapshot (heapUsedMb is used for the RAM tile instead).

        // 3. Battery & Power Metrics (Watts, Volts, Amperes)
        var batteryWatts = 0f
        var voltageMv = 0
        var currentMa = 0f
        var batteryPct = 0f
        var batteryTempC = 0f
        var charging = false

        try {
            val batteryStatus: Intent? = context.registerReceiver(
                null,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            )

            if (batteryStatus != null) {
                voltageMv = batteryStatus.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0)
                val level = batteryStatus.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                val scale = batteryStatus.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                batteryPct = if (level >= 0 && scale > 0) (level * 100f / scale) else 0f
                val tempTenths = batteryStatus.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
                batteryTempC = tempTenths / 10f
                charging = batteryStatus.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            }

            var currentMicroAmp = batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW) ?: 0
            if (currentMicroAmp == 0 || currentMicroAmp == Int.MIN_VALUE) {
                currentMicroAmp = batteryManager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_AVERAGE) ?: 0
            }

            if (currentMicroAmp != 0 && currentMicroAmp != Int.MIN_VALUE) {
                val absRaw = abs(currentMicroAmp.toFloat())
                // Many Samsung/Exynos devices report mA instead of µA in violation of Android API.
                // A typical phone draws ~100mA to ~2000mA. 
                // If the raw value is under 10_000, it's definitely mA, not µA.
                val absMa = if (absRaw < 10000f) absRaw else absRaw / 1000f
                currentMa = absMa
                val currentAmps = absMa / 1000f
                val volts = voltageMv / 1000f
                batteryWatts = volts * currentAmps
            } else if (voltageMv > 0) {
                // Approximate fallback for emulators or devices without hardware current shunt sensor
                // Typical phone draw under AI load: ~350-500mA
                currentMa = 380f
                batteryWatts = (voltageMv / 1000f) * 0.380f
            }
        } catch (e: Exception) {
            // Keep safe fallbacks
        }

        val powerSave = try { powerManager?.isPowerSaveMode == true } catch (_: Exception) { false }
        val thermalStatus = try { powerManager?.currentThermalStatus ?: -1 } catch (_: Exception) { -1 }
        if (android.os.Build.VERSION.SDK_INT >= 30 && nowRealtimeMs - headroomAt >= 1_500L) {
            headroomAt = nowRealtimeMs
            lastHeadroom = try { powerManager?.getThermalHeadroom(10) ?: Float.NaN } catch (_: Exception) { Float.NaN }
        }

        return HardwareMetrics(
            cpuUsagePercent = (cpuPercent * 10).toInt() / 10f,
            heapUsedMb = (heapUsedMb * 10).toInt() / 10f,
            pssUsedMb = (heapUsedMb * 10).toInt() / 10f,
            availRamMb = (availRamMb * 10).toInt() / 10f,
            totalRamMb = (totalRamMb * 10).toInt() / 10f,
            batteryWatts = (batteryWatts * 100).toInt() / 100f,
            batteryVoltageMv = voltageMv,
            batteryCurrentMa = (currentMa * 10).toInt() / 10f,
            batteryPct = (batteryPct * 10).toInt() / 10f,
            batteryTempC = (batteryTempC * 10).toInt() / 10f,
            charging = charging,
            powerSave = powerSave,
            thermalHeadroom = lastHeadroom,
            thermalStatus = thermalStatus
        )
    }
}
