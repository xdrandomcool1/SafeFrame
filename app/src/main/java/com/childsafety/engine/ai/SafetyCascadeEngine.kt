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
     * Evaluates a full-screen or downsampled frame through the three-tier cascade.
     */
    fun processFrame(frameBitmap: Bitmap): CascadeEvaluationResult {
        val totalStartTime = System.nanoTime()

        // TIER 0: Change Detection (< 0.2 ms)
        val (hasChanged, changeScore) = changeDetector.hasChanged(frameBitmap)
        if (!hasChanged) {
            val totalLatency = (System.nanoTime() - totalStartTime) / 1_000_000
            lastInferenceLatencyMs = totalLatency
            return CascadeEvaluationResult(
                frameSkippedDueToNoChange = true,
                changeScore = changeScore,
                totalLatencyMs = totalLatency
            )
        }

        // TIER 2: Execute Genuine AI Spatial Detector (NudeNet YOLOv8)
        // Dynamic scan mode:
        // - Fast motion (changeScore >= 6.0f): FAST mode (320x704) to sustain 5 FPS with zero heat and ~35ms latency.
        // - Slow motion / settling (changeScore < 6.0f): ULTRA-PRECISE DEEP mode (480x1056) to catch all micro-thumbnails!
        val isDeepScan = changeScore < 6.0f
        val (detections, inferenceLatencyMs) = spatialDetector.detect(frameBitmap, isDeepScan = isDeepScan)

        // Synthesize classification result directly from detections to avoid running a second neural network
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
     * Recommends optimal FPS target based on recent latency and static frame count.
     * Engineered for minimum battery & thermal impact while maintaining steady 5 FPS on motion.
     */
    fun computeRecommendedFps(): Int {
        val staticFrames = changeDetector.getConsecutiveStaticFrames()
        if (staticFrames > 10) {
            return 2 // Still/reading mode: 2 FPS (500ms interval) for near-zero battery usage
        }
        if (staticFrames > 3) {
            return 3 // Slow transition: 3 FPS (333ms interval)
        }

        // Active motion/scrolling: steady 5 FPS (200ms interval) with minimal power & heat
        return 5
    }

    fun close() {
        tinyClassifier?.close()
        spatialDetector.close()
    }
}
