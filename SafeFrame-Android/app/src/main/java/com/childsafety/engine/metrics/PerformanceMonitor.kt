package com.childsafety.engine.metrics

import android.content.Context
import com.childsafety.engine.logging.AppLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Performance metrics snapshot reported periodically for monitoring and benchmarking.
 */
data class EngineMetricsSnapshot(
    val currentFps: Float = 0f,
    val targetFps: Int = 5,
    val avgInferenceLatencyMs: Float = 0f,
    val framesProcessedTotal: Long = 0L,
    val framesSkippedNoChange: Long = 0L,
    val tier1DetectionsTotal: Long = 0L,
    val tier2DeepScansTotal: Long = 0L,
    val memoryUsageMb: Float = 0f,
    val availDeviceRamMb: Float = 0f,
    val totalDeviceRamMb: Float = 0f,
    val cpuUsagePercent: Float = 0f,
    val batteryWatts: Float = 0f,
    val batteryVoltageMv: Int = 0,
    val batteryCurrentMa: Float = 0f,
    val batteryPct: Float = 0f,
    val batteryTempC: Float = 0f,
    val isRunning: Boolean = false,
    val skipRatioPercent: Float = 0f,
    val activeModel: String = "",
    val charging: Boolean = false,
    val powerSave: Boolean = false,
    val thermalHeadroom: Float = Float.NaN,
    val thermalStatus: Int = -1,
    /** Share of analysed frames skipped because they held no skin (SkinGate, 2.6.0). */
    val skinSkipPercent: Float = 0f
)

object PerformanceMonitor {

    private val _metrics = MutableStateFlow(EngineMetricsSnapshot())
    val metrics: StateFlow<EngineMetricsSnapshot> = _metrics.asStateFlow()

    private var metricsCollector: SystemMetricsCollector? = null

    private var framesCountInWindow = 0
    private var windowStartTimestamp = System.currentTimeMillis()
    private var lastLogTimestamp = 0L
    private var totalFramesProcessed = 0L
    private var totalFramesSkipped = 0L
    private var totalTier1Runs = 0L
    private var totalTier2Runs = 0L
    private var totalSkinSkipped = 0L

    private val latencyHistory = ArrayDeque<Long>(30)

    fun init(context: Context) {
        metricsCollector = SystemMetricsCollector(context.applicationContext)
    }

    @Synchronized
    fun recordFrame(
        latencyMs: Long,
        wasSkippedNoChange: Boolean,
        tier1Triggered: Boolean,
        tier2Triggered: Boolean,
        targetFps: Int,
        skippedNoSkin: Boolean = false
    ) {
        totalFramesProcessed++
        framesCountInWindow++
        if (skippedNoSkin) totalSkinSkipped++

        if (wasSkippedNoChange) {
            totalFramesSkipped++
        } else {
            latencyHistory.addLast(latencyMs)
            if (latencyHistory.size > 30) latencyHistory.removeFirst()
        }

        if (tier1Triggered) totalTier1Runs++
        if (tier2Triggered) totalTier2Runs++

        val now = System.currentTimeMillis()
        val elapsed = now - windowStartTimestamp

        if (elapsed >= 1000) {
            val measuredFps = (framesCountInWindow * 1000f) / elapsed
            framesCountInWindow = 0
            windowStartTimestamp = now

            val avgLatency = if (latencyHistory.isNotEmpty()) {
                latencyHistory.average().toFloat()
            } else {
                0f
            }

            val skipRatio = if (totalFramesProcessed > 0) {
                (totalFramesSkipped.toFloat() / totalFramesProcessed) * 100f
            } else {
                0f
            }

            // Sample hardware metrics (CPU, RAM, Battery Watts)
            val hw = metricsCollector?.sample()

            val snapshot = EngineMetricsSnapshot(
                currentFps = (measuredFps * 10).toInt() / 10f,
                targetFps = targetFps,
                avgInferenceLatencyMs = (avgLatency * 10).toInt() / 10f,
                framesProcessedTotal = totalFramesProcessed,
                framesSkippedNoChange = totalFramesSkipped,
                tier1DetectionsTotal = totalTier1Runs,
                tier2DeepScansTotal = totalTier2Runs,
                memoryUsageMb = hw?.heapUsedMb ?: 0f,
                availDeviceRamMb = hw?.availRamMb ?: 0f,
                totalDeviceRamMb = hw?.totalRamMb ?: 0f,
                cpuUsagePercent = hw?.cpuUsagePercent ?: 0f,
                batteryWatts = hw?.batteryWatts ?: 0f,
                batteryVoltageMv = hw?.batteryVoltageMv ?: 0,
                batteryCurrentMa = hw?.batteryCurrentMa ?: 0f,
                batteryPct = hw?.batteryPct ?: 0f,
                batteryTempC = hw?.batteryTempC ?: 0f,
                isRunning = true,
                skipRatioPercent = (skipRatio * 10).toInt() / 10f,
                activeModel = activeModel,
                charging = hw?.charging ?: false,
                powerSave = hw?.powerSave ?: false,
                thermalHeadroom = hw?.thermalHeadroom ?: Float.NaN,
                thermalStatus = hw?.thermalStatus ?: -1,
                skinSkipPercent = if (totalFramesProcessed > 0) ((totalSkinSkipped * 1000f / totalFramesProcessed).toInt() / 10f) else 0f
            )

            _metrics.value = snapshot

            // Log diagnostic metric line every 2.5 seconds
            if (now - lastLogTimestamp >= 2500) {
                lastLogTimestamp = now
                AppLogger.metric(
                    "PerfMetrics",
                    "CPU: ${snapshot.cpuUsagePercent}% | RAM: ${snapshot.memoryUsageMb}MB (Free: ${snapshot.availDeviceRamMb.toInt()}MB) | " +
                            "Akku: ${snapshot.batteryWatts}W (${snapshot.batteryVoltageMv}mV, ${snapshot.batteryCurrentMa.toInt()}mA, ${snapshot.batteryTempC}°C) | " +
                            "FPS: ${snapshot.currentFps}/${snapshot.targetFps} | Latency: ${snapshot.avgInferenceLatencyMs}ms | Mozgáskihagyás: ${snapshot.skipRatioPercent}% | " +
                            "Bőrkihagyás: ${snapshot.skinSkipPercent}% | " +
                            "Csempe: $tilesUsed/$tilesAllowed (p90 ${latencyP90Ms}ms${if (tilesAllowed < 2) ", hővédelem" else ""})" +
                            (if (snapshot.thermalHeadroom.isNaN()) "" else " | Hőtartalék: ${(snapshot.thermalHeadroom * 100).toInt() / 100f}") +
                            (if (snapshot.powerSave) " | Energiatakarékos" else "")
                )
            }
        }
    }

    @Volatile private var activeModel: String = ""

    // Thermal guard state (GEMINI.md §11): tiles used on the last frame, tiles allowed, p90.
    @Volatile private var tilesUsed = 0
    @Volatile private var tilesAllowed = 2
    @Volatile private var latencyP90Ms = -1L

    /** From the detector after every analysed frame (no allocation). */
    fun setTiles(used: Int, allowed: Int, p90Ms: Long) {
        tilesUsed = used
        tilesAllowed = allowed
        latencyP90Ms = p90Ms
    }

    fun setEngineRunning(running: Boolean) {
        _metrics.value = _metrics.value.copy(isRunning = running)
    }

    fun setActiveModel(assetPath: String) {
        activeModel = assetPath.substringAfterLast('/')
        _metrics.value = _metrics.value.copy(activeModel = activeModel)
    }

    fun reset() {
        framesCountInWindow = 0
        windowStartTimestamp = System.currentTimeMillis()
        totalFramesProcessed = 0L
        totalFramesSkipped = 0L
        totalTier1Runs = 0L
        totalTier2Runs = 0L
        totalSkinSkipped = 0L
        latencyHistory.clear()
        _metrics.value = EngineMetricsSnapshot()
    }
}
