package com.childsafety.engine.ai

import android.content.Context
import android.graphics.Bitmap
import com.childsafety.engine.metrics.PerformanceMonitor

/**
 * Master AI Cascade Engine orchestrating Tier 0, Tier 1, and Tier 2 models.
 * Implements aggressive short-circuit evaluation for extreme energy efficiency.
 */
class SafetyCascadeEngine(
    context: Context,
    val changeDetector: ChangeDetector = ChangeDetector(),
    val spatialDetector: PreciseSpatialDetector = PreciseSpatialDetector(context)
) {
    private var lastInferenceLatencyMs: Long = 5L

    private var lastDetections: List<DetectedObject> = emptyList()
    private var lastClassification: ClassificationResult = ClassificationResult(
        emptyMap(), 0f, com.childsafety.engine.policy.SafetyCategory.SAFE, false, 0
    )
    private var lastRealScanTimestampMs = 0L

    companion object {
        // Belt-and-braces: even when the change detector reports a static screen, force a
        // full AI scan at this interval so a stuck "unchanged" state can never leave the
        // engine blind indefinitely.
        private const val FORCED_RESCAN_INTERVAL_MS = 2000L

        // Frame-rate policy (see GEMINI.md section 3C)
        const val FPS_STILL = 2
        const val FPS_DEFAULT = 5
        const val FPS_MOTION_BOOST = 8
        // Motion boost is only allowed while the battery is at or below this temperature
        const val BOOST_MAX_BATTERY_TEMP_C = 35f

        fun recommendedFps(consecutiveStaticFrames: Int, batteryTempC: Float): Int = when {
            consecutiveStaticFrames > 10 -> FPS_STILL
            consecutiveStaticFrames > 3 -> FPS_DEFAULT
            // Unknown temperature (0 before the first sample) never boosts
            batteryTempC in 1f..BOOST_MAX_BATTERY_TEMP_C -> FPS_MOTION_BOOST
            else -> FPS_DEFAULT
        }
    }

    /** Loads the model and runs warm-up inferences. Call once off the main thread. */
    fun warmUp(): Boolean {
        val ok = spatialDetector.ensureLoaded()
        PerformanceMonitor.setActiveModel(spatialDetector.activeModelName)
        return ok
    }

    /**
     * Evaluates a frame through the fast AI cascade.
     */
    fun processFrame(frameBitmap: Bitmap): CascadeEvaluationResult {
        val totalStartTime = System.nanoTime()

        // TIER 0: Temporal Change Tracking for metrics and adaptive FPS (< 0.2 ms)
        val hasChanged = changeDetector.hasChanged(frameBitmap)
        val changeScore = changeDetector.lastScore

        if (!hasChanged) {
            val nowMs = System.currentTimeMillis()
            if (nowMs - lastRealScanTimestampMs < FORCED_RESCAN_INTERVAL_MS) {
                // Short-circuit: The screen hasn't changed, return cached results instantly
                return CascadeEvaluationResult(
                    frameSkippedDueToNoChange = true,
                    changeScore = changeScore,
                    classification = lastClassification,
                    detections = lastDetections,
                    totalLatencyMs = 0
                )
            }
            // Static for too long: fall through to a forced full scan below
        }

        // TIER 2: Fast On-Device AI Spatial Detection (NudeNet YOLOv8, ~25ms latency)
        val spatialResult = spatialDetector.detect(frameBitmap)
        val detections = spatialResult.detections

        val maxSuspicious = detections.maxByOrNull { it.confidence }
        val categoryProbabilities = detections.associate { it.category to it.confidence }
        val classification = ClassificationResult(
            categoryProbabilities = categoryProbabilities,
            maxSuspiciousProbability = maxSuspicious?.confidence ?: 0f,
            primaryCategory = maxSuspicious?.category ?: com.childsafety.engine.policy.SafetyCategory.SAFE,
            requiresDeepScan = detections.isNotEmpty(),
            latencyMs = spatialResult.latencyMs
        )

        // Fail-closed: on inference failure do NOT overwrite the last good detections,
        // so the policy layer keeps masking instead of treating the frame as clean.
        if (!spatialResult.inferenceFailed) {
            lastDetections = detections
            lastClassification = classification
            lastRealScanTimestampMs = System.currentTimeMillis()
        }

        val totalLatency = (System.nanoTime() - totalStartTime) / 1_000_000
        lastInferenceLatencyMs = totalLatency

        return CascadeEvaluationResult(
            frameSkippedDueToNoChange = false,
            changeScore = changeScore,
            classification = classification,
            detections = detections,
            totalLatencyMs = totalLatency,
            inferenceFailed = spatialResult.inferenceFailed
        )
    }

    /**
     * Still/reading (>10 static frames, ~2 s): 2 FPS. Settling: 5 FPS. Real motion: 5 FPS,
     * boosted to 8 FPS only while the battery stays at or below 35 °C. A single changed frame
     * resets the static counter, so the next frame is already back at the higher rate.
     */
    fun computeRecommendedFps(): Int = recommendedFps(
        changeDetector.getConsecutiveStaticFrames(),
        PerformanceMonitor.metrics.value.batteryTempC
    )

    fun close() {
        spatialDetector.close()
    }
}
