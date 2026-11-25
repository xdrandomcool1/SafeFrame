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
    /** 2.7.0: median warm-up of the chosen model, why it was chosen, tiles and the thermal state. */
    val warmupMs: Long = -1L,
    val modelChoice: String = "",
    val tilesUsed: Int = 0,
    val tilesAllowed: Int = 2,
    val latencyP90Ms: Long = -1L,
    val thermalStatus: Int = 0,
    val charging: Boolean = false,
    val powerSave: Boolean = false,
    /**
     * 2.8.0: frames that went through the cascade instead of being skipped as unchanged. This
     * replaces the misleading `tier1DetectionsTotal`: there never was a Tier 1, the cascade runs
     * one model (GEMINI.md §3). A blank frame counts here too: this is the frame count the FPS and
     * the skip ratio are about, not the number of model runs.
     *
     * Appended last so every existing positional construction stays valid.
     */
    val framesAnalysedTotal: Long = 0L,
    /** 2.8.0: frames that ended with at least one mask after the mask rules (old `tier2DeepScansTotal`). */
    val framesMaskedTotal: Long = 0L
) {
    /**
     * Deprecated aliases, kept so the parent view and the diagnostics report keep compiling
     * unchanged (ui/parent/DiagnosticsSection.kt). They carry [framesAnalysedTotal] and
     * [framesMaskedTotal]; the old names described a two-tier cascade that does not exist.
     */
    @Deprecated("There is no Tier 1: use framesAnalysedTotal", ReplaceWith("framesAnalysedTotal"))
    val tier1DetectionsTotal: Long get() = framesAnalysedTotal

    @Deprecated("There is no Tier 2: use framesMaskedTotal", ReplaceWith("framesMaskedTotal"))
    val tier2DeepScansTotal: Long get() = framesMaskedTotal
}

object PerformanceMonitor {

    /** Latency samples kept for the average: ~6 s at 5 FPS, the same window the old deque had. */
    private const val LATENCY_WINDOW = 30

    /** The p90 is a display value; the guard's own update still runs per frame. */
    private const val P90_REFRESH_MS = 1_000L

    /** 2.8.0 (idea 93): the PerfMetrics line every 10 s (was 2500 ms). */
    private const val LOG_INTERVAL_MS = 10_000L

    private val _metrics = MutableStateFlow(EngineMetricsSnapshot())
    val metrics: StateFlow<EngineMetricsSnapshot> = _metrics.asStateFlow()

    private var metricsCollector: SystemMetricsCollector? = null

    private var framesCountInWindow = 0
    private var windowStartTimestamp = System.currentTimeMillis()
    private var lastLogTimestamp = 0L
    private var totalFramesProcessed = 0L
    private var totalFramesSkipped = 0L
    private var totalFramesAnalysed = 0L
    private var totalFramesMasked = 0L

    /**
     * 2.8.0: the latency history is a fixed primitive ring (like ThermalGuard's) instead of an
     * ArrayDeque<Long>: the old deque boxed every sample and removed the head every frame, which
     * is allocation and GC pressure on the frame lane for a number shown once per second.
     */
    private val latencyRing = LongArray(LATENCY_WINDOW)
    private var latencyHead = 0
    private var latencyCount = 0
    private var latencySum = 0L

    fun init(context: Context) {
        metricsCollector = SystemMetricsCollector(context.applicationContext)
    }

    @Synchronized
    @Suppress("UNUSED_PARAMETER") // tier1Triggered stays in the signature: ScreenFrameProcessor calls it
    fun recordFrame(
        latencyMs: Long,
        wasSkippedNoChange: Boolean,
        tier1Triggered: Boolean,
        tier2Triggered: Boolean,
        targetFps: Int
    ) {
        totalFramesProcessed++
        framesCountInWindow++

        if (wasSkippedNoChange) {
            totalFramesSkipped++
        } else {
            // 2.8.0: "analysed" is every frame that reached the cascade (the tier1Triggered flag is
            // not used: it only says a classification object came back, which is true for every
            // such frame anyway). A blank frame counts here without a model run (GEMINI.md §13).
            totalFramesAnalysed++
            pushLatency(latencyMs)
        }

        // 2.8.0: no Tier 2 exists. tier2Triggered is "the frame ended with at least one mask"
        // (detect() only returns the decisions MaskRules accepted), so it is the masked count.
        if (tier2Triggered) totalFramesMasked++

        val now = System.currentTimeMillis()
        val elapsed = now - windowStartTimestamp

        if (elapsed >= 1000) {
            val measuredFps = (framesCountInWindow * 1000f) / elapsed
            framesCountInWindow = 0
            windowStartTimestamp = now

            val avgLatency = if (latencyCount > 0) latencySum.toFloat() / latencyCount else 0f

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
                framesAnalysedTotal = totalFramesAnalysed,
                framesMaskedTotal = totalFramesMasked,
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
                warmupMs = warmupMs,
                modelChoice = modelChoice,
                tilesUsed = tilesUsed,
                tilesAllowed = tilesAllowed,
                latencyP90Ms = latencyP90Ms,
                thermalStatus = hw?.thermalStatus ?: 0,
                charging = hw?.charging ?: false,
                powerSave = hw?.powerSave ?: false
            )
            thermalStatus = snapshot.thermalStatus

            _metrics.value = snapshot

            // 2.8.0 (idea 93): one diagnostic line per 10 s instead of per 2.5 s. The format is
            // unchanged because the relay and tools/eval parse it (GEMINI.md §5). The very first
            // window still logs at once (lastLogTimestamp = 0), so a restart shows the line fast.
            if (now - lastLogTimestamp >= LOG_INTERVAL_MS) {
                lastLogTimestamp = now
                AppLogger.metric(
                    "PerfMetrics",
                    "CPU: ${snapshot.cpuUsagePercent}% | RAM: ${snapshot.memoryUsageMb}MB (Free: ${snapshot.availDeviceRamMb.toInt()}MB) | " +
                            "Akku: ${snapshot.batteryWatts}W (${snapshot.batteryVoltageMv}mV, ${snapshot.batteryCurrentMa.toInt()}mA, ${snapshot.batteryTempC}°C) | " +
                            "FPS: ${snapshot.currentFps}/${snapshot.targetFps} | Latency: ${snapshot.avgInferenceLatencyMs}ms | Mozgáskihagyás: ${snapshot.skipRatioPercent}% | " +
                            "Csempe: $tilesUsed/$tilesAllowed (p90 ${latencyP90Ms}ms${if (tilesAllowed < 2) ", hővédelem" else ""}) | " +
                            "Termál: ${snapshot.thermalStatus}${if (snapshot.powerSave) " | Takarékos" else ""}"
                )
            }
        }
    }

    /** Adds one sample to the latency ring, dropping the oldest one (no boxing, no allocation). */
    private fun pushLatency(latencyMs: Long) {
        val value = latencyMs.coerceAtLeast(0L)
        if (latencyCount == LATENCY_WINDOW) {
            latencySum -= latencyRing[latencyHead]
        } else {
            latencyCount++
        }
        latencyRing[latencyHead] = value
        latencySum += value
        latencyHead = (latencyHead + 1) % LATENCY_WINDOW
    }

    @Volatile private var activeModel: String = ""
    @Volatile private var warmupMs: Long = -1L
    @Volatile private var modelChoice: String = ""

    /** Android's thermal status from the last 1 s sample (0 = none or unknown), read by the thermal guard. */
    @Volatile var thermalStatus: Int = 0
        private set

    const val LOW_BATTERY_PCT = 20f

    /**
     * 2.7.0: whether the 8 FPS motion boost is allowed: not in battery saver mode, and not on a low
     * battery (<= [LOW_BATTERY_PCT] %) that is not charging. The 5 FPS default is never lowered.
     */
    fun boostAllowed(): Boolean {
        val m = _metrics.value
        if (m.powerSave) return false
        return m.charging || m.batteryPct <= 0f || m.batteryPct > LOW_BATTERY_PCT
    }

    // Thermal guard state (GEMINI.md §11): tiles used on the last frame, tiles allowed, p90.
    @Volatile private var tilesUsed = 0
    @Volatile private var tilesAllowed = 2
    @Volatile private var latencyP90Ms = -1L
    @Volatile private var latencyP90SampledAt = 0L

    /**
     * From the detector after every analysed frame (no allocation).
     *
     * 2.8.0: the p90 comes from ThermalGuard.p90(), which sorts 30 samples on every call. The
     * displayed value only changes once per second (the snapshot), so the first sample of each
     * second wins and the rest are cached: the tiles themselves are still taken every frame,
     * because the guard's decision is immediate (GEMINI.md §11).
     */
    fun setTiles(used: Int, allowed: Int, p90Ms: Long) {
        tilesUsed = used
        tilesAllowed = allowed
        val now = System.currentTimeMillis()
        if (now - latencyP90SampledAt >= P90_REFRESH_MS) {
            latencyP90SampledAt = now
            latencyP90Ms = p90Ms
        }
    }

    fun setEngineRunning(running: Boolean) {
        _metrics.value = _metrics.value.copy(isRunning = running)
    }

    fun setActiveModel(assetPath: String, warmup: Long = -1L, choice: String = "") {
        activeModel = assetPath.substringAfterLast('/')
        warmupMs = warmup
        modelChoice = choice
        _metrics.value = _metrics.value.copy(activeModel = activeModel, warmupMs = warmup, modelChoice = choice)
    }

    fun reset() {
        framesCountInWindow = 0
        windowStartTimestamp = System.currentTimeMillis()
        lastLogTimestamp = 0L
        totalFramesProcessed = 0L
        totalFramesSkipped = 0L
        totalFramesAnalysed = 0L
        totalFramesMasked = 0L
        latencyRing.fill(0L)
        latencyHead = 0
        latencyCount = 0
        latencySum = 0L
        latencyP90SampledAt = 0L
        PerfBreakdown.reset()
        _metrics.value = EngineMetricsSnapshot()
    }
}
