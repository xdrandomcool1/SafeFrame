package com.childsafety.engine.metrics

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
    val isRunning: Boolean = false,
    val skipRatioPercent: Float = 0f
)

object PerformanceMonitor {

    private val _metrics = MutableStateFlow(EngineMetricsSnapshot())
    val metrics: StateFlow<EngineMetricsSnapshot> = _metrics.asStateFlow()

    private var framesCountInWindow = 0
    private var windowStartTimestamp = System.currentTimeMillis()
    private var totalFramesProcessed = 0L
    private var totalFramesSkipped = 0L
    private var totalTier1Runs = 0L
    private var totalTier2Runs = 0L

    private val latencyHistory = ArrayDeque<Long>(30)

    @Synchronized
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

            val runtime = Runtime.getRuntime()
            val usedMemMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024f * 1024f)

            val skipRatio = if (totalFramesProcessed > 0) {
                (totalFramesSkipped.toFloat() / totalFramesProcessed) * 100f
            } else {
                0f
            }

            _metrics.value = EngineMetricsSnapshot(
                currentFps = (measuredFps * 10).toInt() / 10f,
                targetFps = targetFps,
                avgInferenceLatencyMs = (avgLatency * 10).toInt() / 10f,
                framesProcessedTotal = totalFramesProcessed,
                framesSkippedNoChange = totalFramesSkipped,
                tier1DetectionsTotal = totalTier1Runs,
                tier2DeepScansTotal = totalTier2Runs,
                memoryUsageMb = (usedMemMb * 10).toInt() / 10f,
                isRunning = true,
                skipRatioPercent = (skipRatio * 10).toInt() / 10f
            )
        }
    }

    fun setEngineRunning(running: Boolean) {
        _metrics.value = _metrics.value.copy(isRunning = running)
    }

    fun reset() {
        framesCountInWindow = 0
        windowStartTimestamp = System.currentTimeMillis()
        totalFramesProcessed = 0L
        totalFramesSkipped = 0L
        totalTier1Runs = 0L
        totalTier2Runs = 0L
        latencyHistory.clear()
        _metrics.value = EngineMetricsSnapshot()
    }
}
