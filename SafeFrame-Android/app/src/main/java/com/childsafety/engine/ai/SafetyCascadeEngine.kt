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
        // 2.8.0: 4 s. A static screen still gets a full rescan, just half as often; the plate
        // persistence and the 10 s box-level dedupe in the relay keep this invisible to the parent.
        private const val FORCED_RESCAN_INTERVAL_MS = 4000L

        // Frame-rate policy (see GEMINI.md section 3C)
        const val FPS_STILL = 2
        const val FPS_DEFAULT = 5
        const val FPS_MOTION_BOOST = 8
        // Motion boost is only allowed while the battery is at or below this temperature
        const val BOOST_MAX_BATTERY_TEMP_C = 35f

        /**
         * [boostAllowed] (2.7.0): false in battery saver mode or on a low battery that is not
         * charging (PerformanceMonitor.boostAllowed); only the 8 FPS boost depends on it.
         */
        fun recommendedFps(consecutiveStaticFrames: Int, batteryTempC: Float, boostAllowed: Boolean = true): Int = when {
            consecutiveStaticFrames > 10 -> FPS_STILL
            consecutiveStaticFrames > 3 -> FPS_DEFAULT
            !boostAllowed -> FPS_DEFAULT
            // Unknown temperature (0 before the first sample) never boosts
            batteryTempC in 1f..BOOST_MAX_BATTERY_TEMP_C -> FPS_MOTION_BOOST
            else -> FPS_DEFAULT
        }

        private val NO_CLASSIFICATION = ClassificationResult(
            emptyMap(), 0f, com.childsafety.engine.policy.SafetyCategory.SAFE, false, 0
        )
    }

    /** Loads the model and runs warm-up inferences. Call once off the main thread. */
    fun warmUp(): Boolean {
        val ok = spatialDetector.ensureLoaded()
        PerformanceMonitor.setActiveModel(spatialDetector.activeModelName, spatialDetector.warmupMs, spatialDetector.modelChoice.name)
        return ok
    }

    /**
     * 2.7.0: another app came to the front. The next frame is analysed at once (no "unchanged"
     * short-cut from the old app) and the previous app's boxes cannot confirm anything.
     */
    fun onAppChanged() {
        changeDetector.reset()
        spatialDetector.resetTemporal()
        lastRealScanTimestampMs = 0L
    }

    /**
     * Evaluates a frame through the fast AI cascade.
     */
    fun processFrame(frameBitmap: Bitmap): CascadeEvaluationResult {
        val totalStartTime = System.nanoTime()

        // TIER 0: Temporal Change Tracking for metrics and adaptive FPS (< 0.2 ms)
        // 2.8.0: two thresholds. `hasChanged` (0.8) still decides the static counter and the FPS, but
        // reusing the cached detections now needs a much stronger change (skipThreshold, 2.5):
        // a video player used to re-run the model on every frame because one block moved a little.
        changeDetector.hasChanged(frameBitmap)
        val changeScore = changeDetector.lastScore

        if (!changeDetector.lastFrameChangedStrongly) {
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

        // 2.7.0: a frame that would be analysed is one flat colour (screen going dark, a loading page):
        // nothing for the model to find, so it is not run; the result is the same as a clean frame.
        if (changeDetector.lastFrameBlank) {
            lastDetections = emptyList()
            lastClassification = NO_CLASSIFICATION
            lastRealScanTimestampMs = System.currentTimeMillis()
            return CascadeEvaluationResult(
                frameSkippedDueToNoChange = false,
                changeScore = changeScore,
                classification = NO_CLASSIFICATION,
                detections = emptyList(),
                totalLatencyMs = (System.nanoTime() - totalStartTime) / 1_000_000
            )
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
     * boosted to 8 FPS only while the battery stays at or below 35 °C, is not low and battery
     * saver is off. A single changed frame resets the static counter, so the next frame is
     * already back at the higher rate.
     */
    fun computeRecommendedFps(): Int = recommendedFps(
        changeDetector.getConsecutiveStaticFrames(),
        PerformanceMonitor.metrics.value.batteryTempC,
        PerformanceMonitor.boostAllowed()
    )

    /**
     * Releases the per-detector resources. From 2.8.0 this does NOT free the ONNX session: it
     * belongs to the process-wide [ModelRuntime], so the next MediaProjectionService start reuses
     * the loaded model instead of re-reading the asset and re-running graph optimization
     * (GEMINI.md §3A). Only [ModelRuntime.shutdown] / [ModelRuntime.invalidate] free it.
     */
    fun close() {
        spatialDetector.close()
    }
}
