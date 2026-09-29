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
    var currentProfile: ParentalProfile = ParentalProfile.CHILD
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

            val candidateRects = mutableListOf<Rect>()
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
                    val expTop = (box.top - (h * 4.0f).coerceAtLeast(0.40f)).coerceIn(0.12f, 0.95f)
                    val expBottom = (box.bottom + (h * 1.5f).coerceAtLeast(0.20f)).coerceIn(0.10f, 0.98f)
                    val expLeft = (box.left - (w * 0.40f).coerceAtLeast(0.10f)).coerceIn(0.02f, 0.98f)
                    val expRight = (box.right + (w * 0.40f).coerceAtLeast(0.10f)).coerceIn(0.02f, 0.98f)
                    expandedBox = RectF(expLeft, expTop, expRight, expBottom)
                } else {
                    expandedBox = box
                }

                val screenRect = CoordinateTransformer.mapNormalizedToScreen(
                    normalizedBox = expandedBox,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight,
                    paddingPx = rule.paddingPx
                )
                candidateRects.add(screenRect)
            }

            // Merge overlapping and adjacent bounding boxes into unified solid shields
            val mergedRects = mutableListOf<Rect>()
            for (rect in candidateRects) {
                mergedRects.add(Rect(rect))
            }

            var merged = true
            while (merged) {
                merged = false
                for (i in 0 until mergedRects.size) {
                    for (j in i + 1 until mergedRects.size) {
                        val r1 = mergedRects[i]
                        val r2 = mergedRects[j]
                        val expandedR1 = Rect(r1.left - 120, r1.top - 120, r1.right + 120, r1.bottom + 120)
                        if (Rect.intersects(expandedR1, r2)) {
                            mergedRects[i] = Rect(
                                minOf(r1.left, r2.left),
                                minOf(r1.top, r2.top),
                                maxOf(r1.right, r2.right),
                                maxOf(r1.bottom, r2.bottom)
                            )
                            mergedRects.removeAt(j)
                            merged = true
                            break
                        }
                    }
                    if (merged) break
                }
            }

            val activeMasks = mergedRects.map { rect ->
                ResolvedMaskRegion(
                    category = triggerCategory ?: SafetyCategory.NUDITY,
                    action = MaskAction.MASK_SOLID_SHIELD,
                    screenBounds = rect,
                    confidence = maxConfidence
                )
            }

            val decision = PolicyDecision(
                isFullScreenBlocked = false,
                regionsToMask = activeMasks,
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
}
