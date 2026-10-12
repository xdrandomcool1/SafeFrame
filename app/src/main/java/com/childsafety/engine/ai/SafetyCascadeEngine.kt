package com.childsafety.engine.ai

import android.content.Context
import android.graphics.Bitmap

/**
 * Master AI Cascade Engine orchestrating Tier 0, Tier 1, and Tier 2 models.
 * Implements aggressive short-circuit evaluation for extreme energy efficiency.
 */
class SafetyCascadeEngine(
    context: Context,
    val changeDetector: ChangeDetector = ChangeDetector(),
    val tinyClassifier: TinySafetyClassifier? = null,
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
    }

    /**
     * Evaluates a frame through the fast AI cascade.
     */
    fun processFrame(frameBitmap: Bitmap): CascadeEvaluationResult {
        val totalStartTime = System.nanoTime()

        // TIER 0: Temporal Change Tracking for metrics and adaptive FPS (< 0.2 ms)
        val (hasChanged, changeScore) = changeDetector.hasChanged(frameBitmap)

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
     * Recommends optimal FPS target based on recent motion and static frame count:
     * - Minimum 5 FPS at all times (200ms interval) as strictly requested by user.
     * - Active motion/scrolling: 8 FPS (125ms interval) for lightning-fast, smooth masking.
     */
    fun computeRecommendedFps(): Int {
        val staticFrames = changeDetector.getConsecutiveStaticFrames()
        if (staticFrames > 8) {
            return 5 // Still/reading mode: solid 5 FPS (200ms interval) minimum floor
        }
        if (staticFrames > 3) {
            return 6 // Moderate transition: 6 FPS (166ms interval)
        }

        // Active motion/scrolling: steady 8 FPS (125ms interval) for ultra-fast, smooth tracking
        return 8
    }

    fun close() {
        tinyClassifier?.close()
        spatialDetector.close()
    }
}
