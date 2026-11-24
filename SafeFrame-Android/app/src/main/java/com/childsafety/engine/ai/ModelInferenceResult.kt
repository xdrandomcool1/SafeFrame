package com.childsafety.engine.ai

import android.graphics.RectF
import com.childsafety.engine.policy.SafetyCategory

/**
 * Normalized bounding box result from spatial detector (0.0 to 1.0 coordinates).
 */
data class DetectedObject(
    val category: SafetyCategory,
    val confidence: Float,
    val boundingBox: RectF, // [left, top, right, bottom] in normalized (0..1) coords
    /** NudeNet class (0..17), for the debug label; -1 when unknown. */
    val classId: Int = -1,
    /** Skin share in the box (SkinTone.ratio); -1 when the colour could not decide. */
    val skin: Float = -1f,
    /** The score this box needed (class threshold raised by the size rule); -1 unknown. */
    val threshold: Float = -1f
)

/**
 * Result of Tier 1 Tiny Safety Classifier.
 */
data class ClassificationResult(
    val categoryProbabilities: Map<SafetyCategory, Float>,
    val maxSuspiciousProbability: Float,
    val primaryCategory: SafetyCategory,
    val requiresDeepScan: Boolean,
    val latencyMs: Long
)

/**
 * Raw output of the Tier 2 spatial detector.
 */
data class SpatialDetectionResult(
    val detections: List<DetectedObject>,
    val latencyMs: Long,
    val inferenceFailed: Boolean
)

/**
 * Consolidated decision from the full safety cascade.
 */
data class CascadeEvaluationResult(
    val frameSkippedDueToNoChange: Boolean = false,
    val changeScore: Float = 0f,
    val classification: ClassificationResult? = null,
    val detections: List<DetectedObject> = emptyList(),
    val totalLatencyMs: Long = 0L,
    val inferenceFailed: Boolean = false,
    val timestampMs: Long = System.currentTimeMillis(),
    /** The frame held no skin, so the model was not run (SkinGate, 2.6.0); detections are the held plates. */
    val frameSkippedNoSkin: Boolean = false
)
