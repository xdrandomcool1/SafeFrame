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
                val w = (box.right - box.left).coerceAtLeast(0f)
                val h = (box.bottom - box.top).coerceAtLeast(0f)
                val expandedBox: RectF
                if (w > 0f && h > 0f) {
                    if (detection.category == SafetyCategory.NUDITY || detection.category == SafetyCategory.EXPLICIT_SEXUAL) {
                        // Moderate padding: 0.12f..0.15f with 0.015f..0.06f clamp to avoid swallowing innocent regions
                        val padX = (w * 0.12f).coerceIn(0.015f, 0.06f)
                        val padY = (h * 0.15f).coerceIn(0.015f, 0.06f)
                        val expLeft = (box.left - padX).coerceIn(0f, 1f)
                        val expTop = (box.top - padY).coerceIn(0f, 1f)
                        val expRight = (box.right + padX).coerceIn(0f, 1f)
                        val expBottom = (box.bottom + padY).coerceIn(0f, 1f)
                        expandedBox = RectF(expLeft, expTop, expRight, expBottom).apply {
                            this.left = expLeft
                            this.top = expTop
                            this.right = expRight
                            this.bottom = expBottom
                        }
                    } else {
                        val padX = (w * 0.10f).coerceIn(0.015f, 0.05f)
                        val padY = (h * 0.10f).coerceIn(0.015f, 0.05f)
                        val expLeft = (box.left - padX).coerceIn(0f, 1f)
                        val expTop = (box.top - padY).coerceIn(0f, 1f)
                        val expRight = (box.right + padX).coerceIn(0f, 1f)
                        val expBottom = (box.bottom + padY).coerceIn(0f, 1f)
                        expandedBox = RectF(expLeft, expTop, expRight, expBottom).apply {
                            this.left = expLeft
                            this.top = expTop
                            this.right = expRight
                            this.bottom = expBottom
                        }
                    }
                } else {
                    expandedBox = box
                }

                val screenRect = CoordinateTransformer.mapNormalizedToScreen(
                    normalizedBox = expandedBox,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight,
                    paddingPx = rule.paddingPx
                ).apply {
                    if (this.left == 0 && this.right == 0 && (expandedBox.right > expandedBox.left)) {
                        this.left = ((expandedBox.left * screenWidth).toInt() - rule.paddingPx).coerceIn(0, screenWidth)
                        this.top = ((expandedBox.top * screenHeight).toInt() - rule.paddingPx).coerceIn(0, screenHeight)
                        this.right = ((expandedBox.right * screenWidth).toInt() + rule.paddingPx).coerceIn(0, screenWidth)
                        this.bottom = ((expandedBox.bottom * screenHeight).toInt() + rule.paddingPx).coerceIn(0, screenHeight)
                    }
                }

                candidateRegions.add(
                    ResolvedMaskRegion(
                        category = detection.category,
                        action = rule.action,
                        screenBounds = screenRect,
                        confidence = detection.confidence
                    )
                )
            }

            // Mild grouping: group directly touching/overlapping regions, while keeping distinct items separate
            val distinctRegions = mutableListOf<ResolvedMaskRegion>()
            for (region in candidateRegions) {
                val existingIndex = distinctRegions.indexOfFirst { existing ->
                    val r1 = existing.screenBounds
                    val r2 = region.screenBounds

                    // 1. Must directly intersect
                    val intersects = (r1.left < r2.right && r2.left < r1.right && r1.top < r2.bottom && r2.top < r1.bottom)
                    if (!intersects) return@indexOfFirst false

                    // 2. Must have significant overlap / contact
                    val iou = computeIoU(r1, r2)
                    val interArea = computeIntersectionArea(r1, r2)
                    val area1 = (r1.right - r1.left).toLong() * (r1.bottom - r1.top)
                    val area2 = (r2.right - r2.left).toLong() * (r2.bottom - r2.top)
                    val minArea = minOf(area1, area2)
                    val overlapRatio = if (minArea > 0L) interArea.toFloat() / minArea.toFloat() else 0f
                    if (iou <= 0.18f && overlapRatio <= 0.40f) return@indexOfFirst false

                    // 3. Compactness constraint: union box area must not exceed 1.6 * (area1 + area2)
                    val unionLeft = minOf(r1.left, r2.left)
                    val unionTop = minOf(r1.top, r2.top)
                    val unionRight = maxOf(r1.right, r2.right)
                    val unionBottom = maxOf(r1.bottom, r2.bottom)
                    val unionArea = (unionRight - unionLeft).toLong() * (unionBottom - unionTop)
                    val maxAllowedUnionArea = 1.6 * (area1 + area2).toDouble()

                    unionArea <= maxAllowedUnionArea
                }
                if (existingIndex >= 0) {
                    val existing = distinctRegions[existingIndex]
                    val mLeft = minOf(existing.screenBounds.left, region.screenBounds.left)
                    val mTop = minOf(existing.screenBounds.top, region.screenBounds.top)
                    val mRight = maxOf(existing.screenBounds.right, region.screenBounds.right)
                    val mBottom = maxOf(existing.screenBounds.bottom, region.screenBounds.bottom)
                    val mergedBounds = Rect(mLeft, mTop, mRight, mBottom).apply {
                        this.left = mLeft
                        this.top = mTop
                        this.right = mRight
                        this.bottom = mBottom
                    }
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
        val area1 = (r1.right - r1.left).toLong() * (r1.bottom - r1.top)
        val area2 = (r2.right - r2.left).toLong() * (r2.bottom - r2.top)
        val unionArea = area1 + area2 - intersectionArea
        return if (unionArea > 0) intersectionArea.toFloat() / unionArea.toFloat() else 0f
    }
}

