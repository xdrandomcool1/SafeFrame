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
    /** 3.5.7: true on a fast swipe / page switch so old plates drop at once instead of lingering. */
    val sceneCut: Boolean = false,
    /** 3.5.8: true while broadly scrolling (fewer, larger merged shields for fast max coverage). */
    val scrollMode: Boolean = false,
    /** 3.5.8: 64-bit 8x8 block mask of locally moving zones when not broadly scrolling (0L = still). */
    val movingBlockMask: Long = 0L,
    /** 3.5.8: true on the frame transitioning from scroll/motion big shields back to precise small boxes. */
    val modeRefined: Boolean = false,
    /**
     * 3.6.2: the content scrolled in this frame; the plates are grown by this much (frame-normalized,
     * + = downward) in the scroll direction so they are still over the content when drawn and
     * until the next update. 0 = no measured scroll (DetectionTuning.motion).
     */
    val motionLeadY: Float = 0f
)
