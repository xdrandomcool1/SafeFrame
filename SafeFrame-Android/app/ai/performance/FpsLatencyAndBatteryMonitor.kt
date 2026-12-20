package com.childsafety.engine.metrics

import android.content.Context
import com.childsafety.engine.ai.GridRegions
import com.childsafety.engine.ai.GridScheduler
import com.childsafety.engine.ai.SafetyCascadeEngine
import com.childsafety.engine.logging.AppLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Performance metrics snapshot reported periodically for monitoring and benchmarking.
 */
data class EngineMetricsSnapshot(
    val currentFps: Float = 0f,
    val targetFps: Int = SafetyCascadeEngine.FPS_DEFAULT,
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
    /** 2.7.0: median warm-up of the model, tiles and the thermal state (2.11.0: one model, no choice). */
    val warmupMs: Long = -1L,
    val tilesUsed: Int = 0,
    val tilesAllowed: Int = GridRegions.COUNT,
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
    val framesMaskedTotal: Long = 0L,
    /**
     * 3.7.12: sensor availability behind the battery/thermal values. When a flag is false the
     * matching value is unknown (the collector's -1 sentinel, voltage 0) and the PerfMetrics line
     * logs the stable unknown token `?` for it — never a fabricated number. Appended last so
     * every existing positional construction stays valid.
     */
    val batteryVoltageAvailable: Boolean = false,
    val batteryCurrentAvailable: Boolean = false,
    val batteryPowerAvailable: Boolean = false,
    val thermalStatusAvailable: Boolean = false,
    val batteryTempAvailable: Boolean = false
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

    /** Latency samples kept for the average; the time span depends on the analysed-frame rate. */
    private const val LATENCY_WINDOW = 30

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
     * 2.8.0: the latency history is a fixed primitive ring instead of an ArrayDeque<Long>: the
     * old deque boxed every sample and removed the head every frame, which is allocation and
     * GC pressure on the frame lane for a number shown once per second.
     */
    private val latencyRing = LongArray(LATENCY_WINDOW)
    private val p90Scratch = LongArray(LATENCY_WINDOW)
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

            // 2.12.0: the p90 display value comes from this ring (raw total frame latency — the
            // old thermal guard's two-tile equivalence is gone), computed here once per second,
            // never per frame. -1 until ~10 samples, like the old guard's MIN_SAMPLES.
            latencyP90Ms = if (latencyCount < 10) -1L else {
                System.arraycopy(latencyRing, 0, p90Scratch, 0, latencyCount)
                java.util.Arrays.sort(p90Scratch, 0, latencyCount)
                p90Scratch[((latencyCount - 1) * 9) / 10]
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
                tilesUsed = tilesUsed,
                tilesAllowed = tilesAllowed,
                latencyP90Ms = latencyP90Ms,
                thermalStatus = hw?.thermalStatus ?: 0,
                charging = hw?.charging ?: false,
                powerSave = hw?.powerSave ?: false,
                batteryVoltageAvailable = hw?.batteryVoltageAvailable ?: false,
                batteryCurrentAvailable = hw?.batteryCurrentAvailable ?: false,
                batteryPowerAvailable = hw?.batteryPowerAvailable ?: false,
                thermalStatusAvailable = hw?.thermalStatusAvailable ?: false,
                batteryTempAvailable = hw?.batteryTempAvailable ?: false
            )
            thermalStatus = snapshot.thermalStatus

            _metrics.value = snapshot

            // 2.8.0 (idea 93): one diagnostic line per 10 s instead of per 2.5 s. Known values
            // keep the legacy format; unavailable sensors use `?`, parsed by tools/device_perf_capture.py.
            // The very first
            // window still logs at once (lastLogTimestamp = 0), so a restart shows the line fast.
            if (now - lastLogTimestamp >= LOG_INTERVAL_MS) {
                lastLogTimestamp = now
                // Tile reuse (after 3.2.0): the share of tiles in this window whose candidates were
                // kept instead of running the model again (appended last; nothing parses it).
                val tilesDue = windowTiles
                val reusePct = if (tilesDue > 0) windowTilesReused * 100 / tilesDue else 0
                windowTiles = 0
                windowTilesReused = 0
                AppLogger.metric(
                    "PerfMetrics",
                    "CPU: ${snapshot.cpuUsagePercent}% | RAM: ${snapshot.memoryUsageMb}MB (Free: ${snapshot.availDeviceRamMb.toInt()}MB) | " +
                            batterySegment(snapshot) +
                            "FPS: ${snapshot.currentFps}/${snapshot.targetFps} | Latency: ${snapshot.avgInferenceLatencyMs}ms | Mozgáskihagyás: ${snapshot.skipRatioPercent}% | " +
                            "Csempe: $tilesUsed/$tilesAllowed (p90 ${latencyP90Ms}ms${if (tilesAllowed < 2) ", 1 csempe" else ""}) | " +
                            thermalSegment(snapshot) +
                            "Csempe-újra: $reusePct%" +
                            // 3.4.0 (#2): p50/p90 per stage, appended last like the reuse share.
                            " | ${StageTimes.live.formatSegment()}" +
                            // 3.5.0: the grid scheduler's state, appended last (nothing parses it).
                            " | ${schedulerSegment()}"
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

    /** Android's thermal status from the last 1 s sample (0 = none or unknown); display only since 2.12.0. */
    @Volatile var thermalStatus: Int = 0
        private set

    const val LOW_BATTERY_PCT = 20f

    /**
     * Whether the 15 FPS motion boost is allowed: not in battery saver mode, and not on a low
     * battery (<= [LOW_BATTERY_PCT] %) that is not charging. The 10 FPS default is never lowered.
     */
    fun boostAllowed(): Boolean {
        val m = _metrics.value
        if (m.powerSave) return false
        return m.charging || m.batteryPct <= 0f || m.batteryPct > LOW_BATTERY_PCT
    }

    // Tile state: regions used on the last slot and regions allowed (11 on the default grid path).
    @Volatile private var tilesUsed = 0
    @Volatile private var tilesAllowed = GridRegions.COUNT
    @Volatile private var latencyP90Ms = -1L

    // Tile reuse counters of the current log window (display only: a lost update from a Proof Room
    // photo on another thread only skews one 10 s percentage).
    @Volatile private var windowTiles = 0
    @Volatile private var windowTilesReused = 0

    /**
     * From the detector after every analysed frame (no allocation). [reused]: tiles/squares of this
     * frame whose cached results were kept instead of running the model.
     */
    fun setTiles(used: Int, allowed: Int, reused: Int = 0, considered: Int = used) {
        tilesUsed = used
        tilesAllowed = allowed
        windowTiles += considered
        windowTilesReused += reused
    }

    /** [setScheduler] mode of the legacy tile path (`"scheduler": 0`). */
    const val SCHEDULER_OFF = -1

    // Grid scheduler state after the last analysed live slot (display only).
    @Volatile private var schedulerMode = SCHEDULER_OFF
    @Volatile private var schedulerHot = 0
    @Volatile private var schedulerSweepMs = -1L

    /**
     * From the detector after every analysed live frame (no allocation): [mode] is
     * GridScheduler.MODE_SEARCH / MODE_TRACK, or [SCHEDULER_OFF] on the tile path;
     * [hotCells] the number of hot squares; [sweepMs] the last full grid sweep (-1 none).
     */
    fun setScheduler(mode: Int, hotCells: Int, sweepMs: Long) {
        schedulerMode = mode
        schedulerHot = hotCells
        schedulerSweepMs = sweepMs
    }

    /** "Rács: keres, forró 0, kör 200ms" or "Rács: ki"; built once per log line. */
    internal fun schedulerSegment(
        mode: Int = schedulerMode, hot: Int = schedulerHot, sweepMs: Long = schedulerSweepMs
    ): String {
        val name = when (mode) {
            GridScheduler.MODE_SEARCH -> "keres"
            GridScheduler.MODE_TRACK -> "követ"
            else -> return "Rács: ki"
        }
        return "Rács: $name, forró $hot, kör ${if (sweepMs >= 0L) "${sweepMs}ms" else "-"}"
    }

    /**
     * The `Akku: …` segment of the PerfMetrics line. Known values keep the exact pre-3.7.12
     * format (`Akku: 1.23W (3850mV, 420mA, 32.5°C)`), so existing parsers keep working; a sensor
     * the phone did not provide is the stable unknown token `?`
     * (`Akku: ?W (3850mV, ?mA, 32.5°C)`) — never a fabricated number (the old 380 mA / estimated
     * watts fallback is gone, 3.7.12). tools/device_perf_capture.py parses both forms.
     */
    internal fun batterySegment(
        watts: Float, voltageMv: Int, currentMa: Float, tempC: Float,
        voltageAvailable: Boolean, currentAvailable: Boolean, powerAvailable: Boolean,
        temperatureAvailable: Boolean
    ): String {
        val w = if (powerAvailable) "${watts}W" else "?W"
        val v = if (voltageAvailable) "${voltageMv}mV" else "?mV"
        val c = if (currentAvailable) "${currentMa.toInt()}mA" else "?mA"
        val t = if (temperatureAvailable) "${tempC}°C" else "?°C"
        return "Akku: $w ($v, $c, $t) | "
    }

    internal fun batterySegment(s: EngineMetricsSnapshot): String =
        batterySegment(
            s.batteryWatts, s.batteryVoltageMv, s.batteryCurrentMa, s.batteryTempC,
            s.batteryVoltageAvailable, s.batteryCurrentAvailable, s.batteryPowerAvailable,
            s.batteryTempAvailable
        )

    /**
     * The `Termál: …` segment: `Termál: 2` for a real Android thermal reading, `Termál: ?` when
     * Android returned the THERMAL_STATUS_NONE sentinel (unknown, not a plausible-looking 0).
     * The battery-saver suffix is unchanged.
     */
    internal fun thermalSegment(status: Int, available: Boolean, powerSave: Boolean): String =
        "Termál: ${if (available) status else "?"}${if (powerSave) " | Takarékos" else ""} | "

    internal fun thermalSegment(s: EngineMetricsSnapshot): String =
        thermalSegment(s.thermalStatus, s.thermalStatusAvailable, s.powerSave)

    fun setEngineRunning(running: Boolean) {
        _metrics.value = _metrics.value.copy(isRunning = running)
    }

    fun setActiveModel(assetPath: String, warmup: Long = -1L) {
        activeModel = assetPath.substringAfterLast('/')
        warmupMs = warmup
        _metrics.value = _metrics.value.copy(activeModel = activeModel, warmupMs = warmup)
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
        StageTimes.live.reset()
        schedulerMode = SCHEDULER_OFF
        schedulerHot = 0
        schedulerSweepMs = -1L
        _metrics.value = EngineMetricsSnapshot()
    }
}
