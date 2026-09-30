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
                    // Generous coverage to ensure 100% of the subject is completely blocked without leaking edges
                    val padX = (w * 0.45f).coerceIn(0.06f, 0.22f)
                    val padY = (h * 0.50f).coerceIn(0.06f, 0.25f)
                    val expLeft = (box.left - padX).coerceIn(0f, 1f)
                    val expTop = (box.top - padY).coerceIn(0f, 1f)
                    val expRight = (box.right + padX).coerceIn(0f, 1f)
                    val expBottom = (box.bottom + padY).coerceIn(0f, 1f)
                    expandedBox = RectF(expLeft, expTop, expRight, expBottom)
                } else {
                    val w = box.width()
                    val h = box.height()
                    val padX = (w * 0.25f).coerceIn(0.03f, 0.12f)
                    val padY = (h * 0.25f).coerceIn(0.03f, 0.12f)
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

            // Deduplicate/merge overlapping regions on the same item/photo, while keeping distinct items separate
            val distinctRegions = mutableListOf<ResolvedMaskRegion>()
            for (region in candidateRegions) {
                val existingIndex = distinctRegions.indexOfFirst { existing ->
                    val iou = computeIoU(existing.screenBounds, region.screenBounds)
                    val interArea = computeIntersectionArea(existing.screenBounds, region.screenBounds)
                    val minArea = minOf(
                        existing.screenBounds.width().toLong() * existing.screenBounds.height(),
                        region.screenBounds.width().toLong() * region.screenBounds.height()
                    )
                    val overlapRatio = if (minArea > 0) interArea.toFloat() / minArea.toFloat() else 0f
                    iou > 0.30f || overlapRatio > 0.50f
                }
                if (existingIndex >= 0) {
                    val existing = distinctRegions[existingIndex]
                    val mergedBounds = Rect(
                        minOf(existing.screenBounds.left, region.screenBounds.left),
                        minOf(existing.screenBounds.top, region.screenBounds.top),
                        maxOf(existing.screenBounds.right, region.screenBounds.right),
                        maxOf(existing.screenBounds.bottom, region.screenBounds.bottom)
                    )
                    distinctRegions[existingIndex] = existing.copy(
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
        // UNBREAKABLE ANTI-FLICKER SAFETY LATCH WITH INSTANT NAVIGATION DISMISSAL:
        if (lastDecision.regionsToMask.isNotEmpty()) {
            val isWithinGracePeriod = (now - lastMaskTimestamp) < 1200L

            // If the screen changed away (> 12.0f average delta) past initial placement grace period:
            // dismiss immediately on frame 1 without delay!
            if (!isWithinGracePeriod && evaluation.changeScore >= 12.0f) {
                val safeDecision = PolicyDecision(
                    isFullScreenBlocked = false,
                    regionsToMask = emptyList(),
                    triggerCategory = null,
                    highestConfidence = 0f
                )
                lastDecision = safeDecision
                return safeDecision
            }

            // User is looking at the masked image (changeScore < 12.0f) or within grace period:
            // ZERO flicker forever.
            return lastDecision
        }

        // 4. Confirmed navigation away to safe content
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

