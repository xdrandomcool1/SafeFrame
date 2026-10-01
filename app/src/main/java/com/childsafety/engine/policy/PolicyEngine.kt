package com.childsafety.engine.policy

import android.graphics.Rect
import android.graphics.RectF
import com.childsafety.engine.ai.CascadeEvaluationResult
import com.childsafety.engine.ai.CoordinateTransformer
import com.childsafety.engine.ai.DetectedObject

/**
 * Resolved safety action ready to be applied on the screen display.
 */
data class ResolvedMaskRegion(
    val category: SafetyCategory,
    val action: MaskAction,
    val screenBounds: Rect,
    val confidence: Float
)

/**
 * Master decision output from PolicyEngine.
 */
data class PolicyDecision(
    val isFullScreenBlocked: Boolean,
    val regionsToMask: List<ResolvedMaskRegion>,
    val triggerCategory: SafetyCategory? = null,
    val highestConfidence: Float = 0f
)

class PolicyEngine(
    var currentProfile: ParentalProfile = ParentalProfile.STRICT
) {

    private var lastDecision = PolicyDecision(isFullScreenBlocked = false, regionsToMask = emptyList())
    private var lastMaskTimestamp = 0L
    private var emptyStreak = 0

    /**
     * Evaluates AI cascade results against current parental policy rules.
     * Incorporates an Unbreakable Safety Latch to prevent temporal oscillation / flickering.
     */
    fun evaluate(
        evaluation: CascadeEvaluationResult,
        screenWidth: Int,
        screenHeight: Int
    ): PolicyDecision {
        if (evaluation.frameSkippedDueToNoChange) {
            return lastDecision
        }

        // 1. Check if Tiny Classifier alone triggers emergency full-screen block
        evaluation.classification?.let { cls ->
            for ((category, prob) in cls.categoryProbabilities) {
                val rule = currentProfile.rules[category] ?: continue
                if (prob >= rule.threshold && rule.action == MaskAction.BLOCK_FULLSCREEN) {
                    return PolicyDecision(
                        isFullScreenBlocked = true,
                        regionsToMask = emptyList(),
                        triggerCategory = category,
                        highestConfidence = prob
                    )
                }
            }
        }

        // 2. Filter valid spatial detections matching current policy rules
        val activeDetections = evaluation.detections.filter { detection ->
            val rule = currentProfile.rules[detection.category]
            rule != null && detection.confidence >= rule.threshold && rule.action != MaskAction.ALLOW
        }

        val now = System.currentTimeMillis()

        // When sensitive objects are detected, immediately calculate and latch the masks
        if (activeDetections.isNotEmpty()) {
            emptyStreak = 0
            lastMaskTimestamp = now

            val candidateRegions = mutableListOf<ResolvedMaskRegion>()
            var triggerCategory: SafetyCategory? = null
            var maxConfidence = 0f

            for (detection in activeDetections) {
                val rule = currentProfile.rules[detection.category] ?: continue
                if (detection.confidence > maxConfidence) {
                    maxConfidence = detection.confidence
                    triggerCategory = detection.category
                }

                if (rule.action == MaskAction.BLOCK_FULLSCREEN) {
                    val fullDecision = PolicyDecision(
                        isFullScreenBlocked = true,
                        regionsToMask = emptyList(),
                        triggerCategory = detection.category,
                        highestConfidence = detection.confidence
                    )
                    lastDecision = fullDecision
                    return fullDecision
                }

                val box = detection.boundingBox
                val expandedBox: RectF
                if (detection.category == SafetyCategory.NUDITY || detection.category == SafetyCategory.EXPLICIT_SEXUAL) {
                    val w = box.width()
                    val h = box.height()
                    val padX = (w * 0.20f).coerceIn(0.02f, 0.08f)
                    val padY = (h * 0.20f).coerceIn(0.02f, 0.08f)
                    val expLeft = (box.left - padX).coerceIn(0f, 1f)
                    val expTop = (box.top - padY).coerceIn(0f, 1f)
                    val expRight = (box.right + padX).coerceIn(0f, 1f)
                    val expBottom = (box.bottom + padY).coerceIn(0f, 1f)
                    expandedBox = RectF(expLeft, expTop, expRight, expBottom)
                } else {
                    val w = box.width()
                    val h = box.height()
                    val padX = (w * 0.12f).coerceIn(0.02f, 0.06f)
                    val padY = (h * 0.12f).coerceIn(0.02f, 0.06f)
                    expandedBox = RectF(
                        (box.left - padX).coerceIn(0f, 1f),
                        (box.top - padY).coerceIn(0f, 1f),
                        (box.right + padX).coerceIn(0f, 1f),
                        (box.bottom + padY).coerceIn(0f, 1f)
                    )
                }

                val screenRect = CoordinateTransformer.mapNormalizedToScreen(
                    normalizedBox = expandedBox,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight,
                    paddingPx = rule.paddingPx
                )

                candidateRegions.add(
                    ResolvedMaskRegion(
                        category = detection.category,
                        action = rule.action,
                        screenBounds = screenRect,
                        confidence = detection.confidence
                    )
                )
            }

            // Body-Level Clustering: Merge vertically adjacent sensitive regions belonging to the same torso/person
            // (e.g., bikini top + belly + bikini bottom, or bra + panties) to create a seamless, solid privacy pillar.
            val distinctRegions = mutableListOf<ResolvedMaskRegion>()
            for (region in candidateRegions) {
                val matchingIndex = distinctRegions.indexOfFirst { existing ->
                    val b1 = existing.screenBounds
                    val b2 = region.screenBounds

                    // Check horizontal alignment: do the boxes share significant horizontal span?
                    val xOverlap = maxOf(0, minOf(b1.right, b2.right) - maxOf(b1.left, b2.left))
                    val minW = minOf(b1.width(), b2.width())
                    val xOverlapRatio = if (minW > 0) xOverlap.toFloat() / minW.toFloat() else 0f

                    // Check vertical proximity: are they close vertically on the same torso?
                    val vGap = maxOf(0, maxOf(b1.top, b2.top) - minOf(b1.bottom, b2.bottom))
                    val maxAllowedVGap = (screenHeight * 0.065f).toInt() // ~150px on modern screens

                    // Direct overlap (IoU or containment)
                    val iou = computeIoU(b1, b2)
                    val interArea = computeIntersectionArea(b1, b2)
                    val minArea = minOf(b1.width().toLong() * b1.height(), b2.width().toLong() * b2.height())
                    val overlapRatio = if (minArea > 0) interArea.toFloat() / minArea.toFloat() else 0f

                    iou > 0.35f || overlapRatio > 0.60f || (xOverlapRatio > 0.35f && vGap <= maxAllowedVGap)
                }

                if (matchingIndex >= 0) {
                    val existing = distinctRegions[matchingIndex]
                    val mergedBounds = Rect(
                        minOf(existing.screenBounds.left, region.screenBounds.left),
                        minOf(existing.screenBounds.top, region.screenBounds.top),
                        maxOf(existing.screenBounds.right, region.screenBounds.right),
                        maxOf(existing.screenBounds.bottom, region.screenBounds.bottom)
                    )
                    distinctRegions[matchingIndex] = existing.copy(
                        screenBounds = mergedBounds,
                        confidence = maxOf(existing.confidence, region.confidence)
                    )
                } else {
                    distinctRegions.add(region)
                }
            }

            val decision = PolicyDecision(
                isFullScreenBlocked = false,
                regionsToMask = distinctRegions,
                triggerCategory = triggerCategory,
                highestConfidence = maxConfidence
            )
            lastDecision = decision
            return decision
        }

        // 3. No sensitive detections found on this frame.
        // If screen was skipped due to no change, line 46 already returned lastDecision.
        // If the screen changed (user scrolled away), let the overlay manager expire plates smoothly.
        val safeDecision = PolicyDecision(
            isFullScreenBlocked = false,
            regionsToMask = emptyList(),
            triggerCategory = null,
            highestConfidence = 0f
        )
        lastDecision = safeDecision
        return safeDecision
    }

    private fun computeIntersectionArea(r1: Rect, r2: Rect): Long {
        val interLeft = maxOf(r1.left, r2.left)
        val interTop = maxOf(r1.top, r2.top)
        val interRight = minOf(r1.right, r2.right)
        val interBottom = minOf(r1.bottom, r2.bottom)

        return if (interLeft < interRight && interTop < interBottom) {
            (interRight - interLeft).toLong() * (interBottom - interTop)
        } else 0L
    }

    private fun computeIoU(r1: Rect, r2: Rect): Float {
        val interLeft = maxOf(r1.left, r2.left)
        val interTop = maxOf(r1.top, r2.top)
        val interRight = minOf(r1.right, r2.right)
        val interBottom = minOf(r1.bottom, r2.bottom)

        if (interLeft >= interRight || interTop >= interBottom) return 0f
        val intersectionArea = (interRight - interLeft).toLong() * (interBottom - interTop)
        val area1 = r1.width().toLong() * r1.height()
        val area2 = r2.width().toLong() * r2.height()
        val unionArea = area1 + area2 - intersectionArea
        return if (unionArea > 0) intersectionArea.toFloat() / unionArea.toFloat() else 0f
    }
}

