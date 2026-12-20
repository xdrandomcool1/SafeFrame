package com.childsafety.engine.metrics

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import kotlin.math.abs

data class HardwareMetrics(
    val cpuUsagePercent: Float,
    /** Heap RAM actually used by the app (Runtime total - free). Never PSS: Debug.getPss was
     * removed from this 1 Hz path (10-50 ms per call) and the old `pssUsedMb` field only ever
     * duplicated heapUsedMb under a wrong name (3.7.12 removed the mislabel). */
    val heapUsedMb: Float,
    val availRamMb: Float,
    val totalRamMb: Float,
    /** Battery power draw. [SystemMetricsCollector.UNKNOWN_VALUE] when the phone provided no
     * current and/or no voltage reading — never a fabricated estimate (3.7.12). */
    val batteryWatts: Float,
    /** Battery voltage; 0 when the sticky broadcast carried no EXTRA_VOLTAGE. */
    val batteryVoltageMv: Int,
    /** Battery current draw. [SystemMetricsCollector.UNKNOWN_VALUE] when the phone has no current
     * sensor (most emulators) — the old fabricated 380 mA fallback is gone (3.7.12). */
    val batteryCurrentMa: Float,
    val batteryPct: Float,
    /**
     * Battery temperature for diagnostics. A missed sticky-broadcast read reuses the last real
     * reading for up to [SystemMetricsCollector.TEMP_FALLBACK_MS]; [batteryTempAvailable] says
     * whether this sample has a real/current fallback value. Temperature has not gated FPS since
     * 2.12.0 (GEMINI.md §3C, §11).
     */
    val batteryTempC: Float,
    /** 2.7.0: plugged in, battery saver on, and Android's thermal status (PowerManager.THERMAL_STATUS_*). */
    val charging: Boolean = false,
    val powerSave: Boolean = false,
    val thermalStatus: Int = 0,
    /**
     * 3.7.12: true when [thermalStatus] is a real reading. False when Android returned the
     * [PowerManager.THERMAL_STATUS_NONE] sentinel (or there is no PowerManager): the PerfMetrics
     * line then logs the unknown token `?` instead of a plausible-looking 0.
     */
    val thermalStatusAvailable: Boolean = false,
    /**
     * 3.7.12: sensor availability behind the battery values. When a flag is false the matching
     * value field carries [SystemMetricsCollector.UNKNOWN_VALUE] (voltage: 0) and the PerfMetrics
     * line logs `?` for it (PerformanceMonitor.batterySegment), so a missing sensor can never be
     * mistaken for a measured number.
     */
    val batteryVoltageAvailable: Boolean = false,
    val batteryCurrentAvailable: Boolean = false,
    val batteryPowerAvailable: Boolean = false,
    /** 2.8.0: the last temperature actually read from the battery (-1 = none yet), never a fallback. */
    val lastKnownBatteryTempC: Float = -1f,
    /** 3.7.12: false when neither a real reading nor the bounded fallback is available; logs `?`. */
    val batteryTempAvailable: Boolean = false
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

        /**
         * 3.7.12: sentinel for a sensor value the phone did not provide (battery current, power).
         * Negative, so it can never be mistaken for a real draw; the log line shows `?` for it.
         */
        const val UNKNOWN_VALUE = -1f
    }

    private var lastCpuTimeMs: Long = Process.getElapsedCpuTime()
    private var lastRealtimeMs: Long = SystemClock.elapsedRealtime()
    private val numCores: Int = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)

    private val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    private val batteryManager = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager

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
        // Unknown means unknown (3.7.12): a phone without a current shunt (most emulators)
        // reports BATTERY_PROPERTY_CURRENT_NOW as 0 / Int.MIN_VALUE, and the old code answered
        // with a fabricated 380 mA and estimated watts — a number that looked measured and was
        // not. The unavailable value is now the UNKNOWN_VALUE sentinel plus an explicit
        // availability flag, and the PerfMetrics line logs `?` for it.
        var batteryWatts = UNKNOWN_VALUE
        var voltageMv = 0
        var currentMa = UNKNOWN_VALUE
        var batteryPct = 0f
        var batteryTempC = 0f
        var charging = false
        var voltageAvailable = false
        var currentAvailable = false
        var powerAvailable = false
        var temperatureAvailable = false

        try {
            val now = SystemClock.elapsedRealtime()
            val batteryStatus: Intent? = readBatteryStatus(now)

            if (batteryStatus != null) {
                voltageMv = batteryStatus.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0)
                voltageAvailable = voltageMv > 0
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
                currentAvailable = true
                if (voltageAvailable) {
                    powerAvailable = true
                    batteryWatts = (voltageMv / 1000f) * (absMa / 1000f)
                }
            }
        } catch (e: Exception) {
            // A failed read leaves the unknown sentinels in place: an unavailable sensor, not a 0.
        }

        // 4. Temperature fallback (idea 91): reuse the last real reading for up to a minute after
        // one missed sample. The value is rounded first, so the fallback reports exactly what a
        // real read would. Availability is explicit for the log/UI; the historic <= 0 policy
        // sentinel and all FPS decisions stay unchanged.
        val roundedTempC = (batteryTempC * 10).toInt() / 10f
        if (roundedTempC > 0f) {
            lastKnownTempC = roundedTempC
            lastKnownTempAt = SystemClock.elapsedRealtime()
            batteryTempC = roundedTempC
            temperatureAvailable = true
        } else if (lastKnownTempC > 0f &&
            SystemClock.elapsedRealtime() - lastKnownTempAt <= TEMP_FALLBACK_MS
        ) {
            batteryTempC = lastKnownTempC
            temperatureAvailable = true
        }

        // 5. Android thermal status (API 29+): THERMAL_STATUS_NONE is the "not available"
        // sentinel, not a real reading, so it gets its own availability flag and the PerfMetrics
        // line logs `?` for it (PerformanceMonitor.thermalSegment). Display only since 2.12.0.
        val thermalStatus = runCatching {
            powerManager?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE
        }.getOrDefault(PowerManager.THERMAL_STATUS_NONE)
        val thermalAvailable = powerManager != null && thermalStatus != PowerManager.THERMAL_STATUS_NONE

        return HardwareMetrics(
            cpuUsagePercent = (cpuPercent * 10).toInt() / 10f,
            heapUsedMb = (heapUsedMb * 10).toInt() / 10f,
            availRamMb = (availRamMb * 10).toInt() / 10f,
            totalRamMb = (totalRamMb * 10).toInt() / 10f,
            batteryWatts = if (powerAvailable) (batteryWatts * 100).toInt() / 100f else UNKNOWN_VALUE,
            batteryVoltageMv = voltageMv,
            batteryCurrentMa = if (currentAvailable) (currentMa * 10).toInt() / 10f else UNKNOWN_VALUE,
            batteryPct = (batteryPct * 10).toInt() / 10f,
            batteryTempC = (batteryTempC * 10).toInt() / 10f,
            charging = charging,
            powerSave = powerManager?.isPowerSaveMode == true,
            thermalStatus = thermalStatus,
            thermalStatusAvailable = thermalAvailable,
            batteryVoltageAvailable = voltageAvailable,
            batteryCurrentAvailable = currentAvailable,
            batteryPowerAvailable = powerAvailable,
            lastKnownBatteryTempC = lastKnownTempC,
            batteryTempAvailable = temperatureAvailable
        )
    }
}

