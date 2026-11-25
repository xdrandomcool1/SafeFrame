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
    /**
     * 2.8.0 (idea 91): the effective temperature the FPS policy sees. When the sticky battery
     * broadcast is missing for one sample this keeps the last known reading (up to
     * [SystemMetricsCollector.TEMP_FALLBACK_MS]) instead of 0, so `recommendedFps` does not lose
     * its 8 FPS boost decision on a single failed read (GEMINI.md §3C).
     */
    val batteryTempC: Float,
    /** 2.7.0: plugged in, battery saver on, and Android's thermal status (PowerManager.THERMAL_STATUS_*). */
    val charging: Boolean = false,
    val powerSave: Boolean = false,
    val thermalStatus: Int = 0,
    /** 2.8.0: the last temperature actually read from the battery (-1 = none yet), never a fallback. */
    val lastKnownBatteryTempC: Float = -1f
)

class SystemMetricsCollector(private val context: Context) {

    companion object {
        /**
         * 2.8.0 (idea 92): `registerReceiver(null, ACTION_BATTERY_CHANGED)` was running at 1 Hz
         * although the sticky intent only changes every few seconds. Reading it at most every 5 s
         * removes a binder round trip from the metrics sample; the current draw still comes from
         * BatteryManager on every call.
         */
        const val BATTERY_INTENT_TTL_MS = 5_000L

        /** 2.8.0 (idea 91): how long the last known temperature stays valid for the FPS policy. */
        const val TEMP_FALLBACK_MS = 60_000L
    }

    private var lastCpuTimeMs: Long = Process.getElapsedCpuTime()
    private var lastRealtimeMs: Long = SystemClock.elapsedRealtime()
    private val numCores: Int = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)

    private val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    private val batteryManager = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager

    // Cached sticky battery intent and the last temperature actually read (idea 91, 92).
    private var cachedBatteryStatus: Intent? = null
    private var cachedBatteryStatusAt = 0L
    private var batteryStatusRead = false
    private var lastKnownTempC = -1f
    private var lastKnownTempAt = 0L

    /**
     * The sticky ACTION_BATTERY_CHANGED intent, re-read at most every [BATTERY_INTENT_TTL_MS].
     * A null answer is cached too (and re-tried in the next window), so a missing broadcast
     * cannot turn into a binder call per sample.
     */
    private fun readBatteryStatus(now: Long): Intent? {
        if (batteryStatusRead && now - cachedBatteryStatusAt < BATTERY_INTENT_TTL_MS) {
            return cachedBatteryStatus
        }
        batteryStatusRead = true
        cachedBatteryStatusAt = now
        cachedBatteryStatus = try {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        } catch (_: Exception) {
            null
        }
        return cachedBatteryStatus
    }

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
            val now = SystemClock.elapsedRealtime()
            val batteryStatus: Intent? = readBatteryStatus(now)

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

        // 4. Temperature fallback (idea 91): a device without EXTRA_TEMPERATURE (or one failed
        // read) reports 0, which `recommendedFps` reads as "unknown, never boost". Reuse the last
        // real reading for up to a minute so the 8 FPS boost survives a single missed sample.
        // The value is rounded first, so the fallback reports exactly what a real read would.
        val roundedTempC = (batteryTempC * 10).toInt() / 10f
        if (roundedTempC > 0f) {
            lastKnownTempC = roundedTempC
            lastKnownTempAt = SystemClock.elapsedRealtime()
            batteryTempC = roundedTempC
        } else if (lastKnownTempC > 0f &&
            SystemClock.elapsedRealtime() - lastKnownTempAt <= TEMP_FALLBACK_MS
        ) {
            batteryTempC = lastKnownTempC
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
            powerSave = powerManager?.isPowerSaveMode == true,
            thermalStatus = runCatching { powerManager?.currentThermalStatus ?: 0 }.getOrDefault(0),
            lastKnownBatteryTempC = lastKnownTempC
        )
    }
}

