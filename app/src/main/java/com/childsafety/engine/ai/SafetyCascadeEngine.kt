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

    /**
     * Evaluates a frame through the fast AI cascade.
     */
    fun processFrame(frameBitmap: Bitmap, hasActiveMasks: Boolean = false): CascadeEvaluationResult {
        val totalStartTime = System.nanoTime()

        // TIER 0: Temporal Change Detection (< 0.2 ms)
        val (hasChanged, changeScore) = changeDetector.hasChanged(frameBitmap)
        val staticFrames = changeDetector.getConsecutiveStaticFrames()

        // Only skip if the screen has been static for MORE than 1 consecutive frame
        // (guaranteeing that the first settled, sharp frame is ALWAYS scanned!)
        // AND there are no active masks on screen.
        if (!hasChanged && staticFrames > 1 && !hasActiveMasks) {
            val totalLatency = (System.nanoTime() - totalStartTime) / 1_000_000
            lastInferenceLatencyMs = totalLatency
            return CascadeEvaluationResult(
                frameSkippedDueToNoChange = true,
                changeScore = changeScore,
                totalLatencyMs = totalLatency
            )
        }

        // TIER 2: Fast On-Device AI Spatial Detection (NudeNet YOLOv8, ~25ms latency)
        val (detections, inferenceLatencyMs) = spatialDetector.detect(frameBitmap)

        val maxSuspicious = detections.maxByOrNull { it.confidence }
        val categoryProbabilities = detections.associate { it.category to it.confidence }
        val classification = ClassificationResult(
            categoryProbabilities = categoryProbabilities,
            maxSuspiciousProbability = maxSuspicious?.confidence ?: 0f,
            primaryCategory = maxSuspicious?.category ?: com.childsafety.engine.policy.SafetyCategory.SAFE,
            requiresDeepScan = detections.isNotEmpty(),
            latencyMs = inferenceLatencyMs
        )

        val totalLatency = (System.nanoTime() - totalStartTime) / 1_000_000
        lastInferenceLatencyMs = totalLatency

        return CascadeEvaluationResult(
            frameSkippedDueToNoChange = false,
            changeScore = changeScore,
            classification = classification,
            detections = detections,
            totalLatencyMs = totalLatency
        )
    }

    /**
     * Recommends optimal FPS target based on recent latency and static frame count:
     * - Active motion/scrolling: 6 FPS (166ms interval) for smooth, instant masking without lagging.
     * - Slow transition: 3 FPS (333ms interval)
     * - Reading / still: 2 FPS (500ms interval) for near-zero battery usage.
     */
    fun computeRecommendedFps(): Int {
        val staticFrames = changeDetector.getConsecutiveStaticFrames()
        if (staticFrames > 10) {
            return 2 // Still/reading mode: 2 FPS (500ms interval) for near-zero battery usage
        }
        if (staticFrames > 3) {
            return 3 // Slow transition: 3 FPS (333ms interval)
        }

        // Active motion/scrolling: steady 6 FPS (166ms interval) for lightning-fast, smooth response
        return 6
    }

    fun close() {
        tinyClassifier?.close()
        spatialDetector.close()
    }
}
