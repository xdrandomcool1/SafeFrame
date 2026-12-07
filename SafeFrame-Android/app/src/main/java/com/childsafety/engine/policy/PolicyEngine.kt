package com.childsafety.engine.policy

import android.graphics.Rect
import android.graphics.RectF
import com.childsafety.engine.ai.CaptureMapping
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
    val confidence: Float,
    /** NudeNet class of the strongest detection behind this plate (debug label); -1 unknown. */
    val classId: Int = -1,
    /** Skin share in that detection's box (SkinTone.ratio); -1 when colour could not decide. */
    val skin: Float = -1f,
    /** The score that detection needed (class threshold + size rule); -1 unknown. */
    val threshold: Float = -1f
)

/**
 * Master decision output from PolicyEngine.
 */
data class PolicyDecision(
    val isFullScreenBlocked: Boolean,
    val regionsToMask: List<ResolvedMaskRegion>,
    val triggerCategory: SafetyCategory? = null,
    val highestConfidence: Float = 0f,
    /**
     * 3.3.0: the full cover is up because the analysis itself has been failing for
     * [PolicyEngine.FAIL_CLOSED_BLOCK_MS], not because something was found. Not counted as covered
     * content and never reported to the parent as an explicit image.
     */
    val failClosed: Boolean = false
)

class PolicyEngine(
    var currentProfile: ParentalProfile = ParentalProfile.STRICT
) {

    private var lastDecision = PolicyDecision(isFullScreenBlocked = false, regionsToMask = emptyList())
    private var lastMaskTimestamp = 0L
    private var lastBlockTimestamp = 0L
    // 3.3.0: when the current run of failed analyses began (0 = the last frame was analysed).
    private var failingSinceMs = 0L
    /** [FAIL_CLOSED_BLOCK_MS]; tests shorten it. */
    internal var failClosedAfterMs = FAIL_CLOSED_BLOCK_MS

    companion object {
        // Grace windows: how long masks / full-screen blocks stay latched when detections
        // stop or inference fails. Long enough to cover model dropouts, short enough to
        // release shortly after content is genuinely gone.
        private const val MASK_GRACE_MS = 1000L
        private const val BLOCK_GRACE_MS = 1000L
        private const val INFERENCE_FAILURE_GRACE_MS = 5000L

        /**
         * 3.3.0 (fail closed): when no frame could be analysed for this long (model gone and not
         * reloading, a stuck run, repeated ONNX errors) the whole screen is covered until a frame
         * is analysed again. Before, the last decision was held forever, so a screen with nothing
         * masked at the moment of the failure stayed open while the engine was blind.
         */
        const val FAIL_CLOSED_BLOCK_MS = 8_000L

        private val FAIL_CLOSED_DECISION = PolicyDecision(
            isFullScreenBlocked = true,
            regionsToMask = emptyList(),
            failClosed = true
        )

        /**
         * 2.7.0: when the plates would cover more than this share of the screen, one calm full
         * cover replaces the patchwork (only with 3+ plates or explicit content, see [isDense]).
         */
        const val DENSE_COVERAGE = 0.50f

        /**
         * Whether masks of these pixel [areas] make the screen "mostly covered". [explicit]: one of
         * them is explicit content. Pure (plain numbers), so it is unit-tested without Android.
         */
        fun isDense(areas: List<Long>, screenArea: Long, explicit: Boolean): Boolean {
            if (screenArea <= 0 || areas.isEmpty()) return false
            if (areas.size < 3 && !explicit) return false
            return areas.sum().toFloat() / screenArea > DENSE_COVERAGE
        }

        /**
         * 2.8.0: the merge gap (12 dp) as a share of the screen's shorter side, so the policy stays
         * free of a Context/density read. ~32 px on a 1080-wide phone, i.e. the 12 dp of a 2.75x screen.
         */
        const val MERGE_GAP_SHARE = 0.03f

        /** Extra margin around a box (share of its side, min, max): bare genitalia/anus get more. */
        fun padding(classId: Int, nudity: Boolean): Triple<Float, Float, Float> = when {
            com.childsafety.engine.ai.MaskRules.isExplicitExposed(classId) -> Triple(0.25f, 0.03f, 0.10f)
            nudity -> Triple(0.20f, 0.02f, 0.08f)
            else -> Triple(0.12f, 0.02f, 0.06f)
        }
    }

    fun hasActiveMasks(): Boolean = lastDecision.regionsToMask.isNotEmpty() || lastDecision.isFullScreenBlocked

    /**
     * Evaluates AI cascade results against current parental policy rules.
     * Incorporates an Unbreakable Safety Latch to prevent temporal oscillation / flickering.
     */
    fun evaluate(
        evaluation: CascadeEvaluationResult,
        screenWidth: Int,
        screenHeight: Int,
        /**
         * Where the screen sits in the captured frame (after 3.2.0). The detections are
         * frame-normalized; with a mapping they are first moved onto the real display, and
         * [screenWidth] x [screenHeight] must then be the real display size in its current rotation
         * (the plates use absolute display coordinates). Null = the frame is the screen (as before).
         */
        mapping: CaptureMapping? = null
    ): PolicyDecision {
        if (evaluation.frameSkippedDueToNoChange) {
            return lastDecision
        }

        val now0 = System.currentTimeMillis()

        // Fail-closed: when the AI itself failed (model missing, ONNX error), do NOT
        // evaluate this frame as safe. Hold the previous decision; if nothing is masked
        // yet, fall back to masking whatever the last good frame detected.
        if (evaluation.inferenceFailed) {
            if (failingSinceMs == 0L) failingSinceMs = now0
            if (now0 - failingSinceMs >= failClosedAfterMs) {
                lastBlockTimestamp = now0
                lastDecision = FAIL_CLOSED_DECISION
                return FAIL_CLOSED_DECISION
            }
            if (lastDecision.regionsToMask.isEmpty() && lastDecision.isFullScreenBlocked.not() && evaluation.detections.isNotEmpty()) {
                // Nothing active yet, but we have stale detections from the failed run:
                // re-evaluate them through the normal path so protection is not lost.
                val salvaged = evaluation.copy(inferenceFailed = false)
                // The salvage is not an analysed frame: the failure clock keeps running.
                val since = failingSinceMs
                val decision = evaluate(salvaged, screenWidth, screenHeight, mapping)
                failingSinceMs = since
                return decision
            }
            if ((now0 - lastMaskTimestamp) < INFERENCE_FAILURE_GRACE_MS) {
                return lastDecision
            }
            // Prolonged failure: if we ever had detections, keep them latched indefinitely
            // rather than exposing content. Only clear when a healthy frame says it's safe.
            return lastDecision
        }
        failingSinceMs = 0L

        // 1. Check if Tiny Classifier alone triggers emergency full-screen block
        evaluation.classification?.let { cls ->
            for ((category, prob) in cls.categoryProbabilities) {
                val rule = currentProfile.rules[category] ?: continue
                if (prob >= rule.threshold && rule.action == MaskAction.BLOCK_FULLSCREEN) {
                    lastBlockTimestamp = now0
                    val blockDecision = PolicyDecision(
                        isFullScreenBlocked = true,
                        regionsToMask = emptyList(),
                        triggerCategory = category,
                        highestConfidence = prob
                    )
                    lastDecision = blockDecision
                    return blockDecision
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
                    lastBlockTimestamp = now
                    val fullDecision = PolicyDecision(
                        isFullScreenBlocked = true,
                        regionsToMask = emptyList(),
                        triggerCategory = detection.category,
                        highestConfidence = detection.confidence
                    )
                    lastDecision = fullDecision
                    return fullDecision
                }

                val frameBox = detection.boundingBox
                val box = if (mapping == null) frameBox else RectF(
                    mapping.displayX(frameBox.left), mapping.displayY(frameBox.top),
                    mapping.displayX(frameBox.right), mapping.displayY(frameBox.bottom)
                )
                // 2.7.0: bare genitalia/anus get a wider margin (25 %, up to 10 % of the screen),
                // so an edge never shows next to the plate while the content moves.
                val nudity = detection.category == SafetyCategory.NUDITY || detection.category == SafetyCategory.EXPLICIT_SEXUAL
                val (share, minPad, maxPad) = padding(detection.classId, nudity)
                val padX = (box.width() * share).coerceIn(minPad, maxPad)
                val padY = (box.height() * share).coerceIn(minPad, maxPad)
                val expandedBox = RectF(
                    (box.left - padX).coerceIn(0f, 1f),
                    (box.top - padY).coerceIn(0f, 1f),
                    (box.right + padX).coerceIn(0f, 1f),
                    (box.bottom + padY).coerceIn(0f, 1f)
                )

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
                        confidence = detection.confidence,
                        classId = detection.classId,
                        skin = detection.skin,
                        threshold = detection.threshold
                    )
                )
            }

            // Deterministic spatial sorting before deduplication ensures identical merge behavior every single frame
            candidateRegions.sortWith(compareBy({ it.screenBounds.top }, { it.screenBounds.left }))

            // Clean Deduplication: Only merge masks that physically overlap on the same anatomical feature
            // Keeps distinct items (e.g. bikini top, belly, bikini bottom) separated into multiple crisp boxes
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
                    iou > 0.35f || overlapRatio > 0.55f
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
                        confidence = maxOf(existing.confidence, region.confidence),
                        // The label follows the strongest detection: its class, skin and threshold.
                        classId = if (region.confidence > existing.confidence) region.classId else existing.classId,
                        skin = if (region.confidence > existing.confidence) region.skin else existing.skin,
                        threshold = if (region.confidence > existing.confidence) region.threshold else existing.threshold
                    )
                } else {
                    distinctRegions.add(region)
                }
            }

            // Deterministic spatial sorting (top-to-bottom, left-to-right) prevents index oscillation across frames
            distinctRegions.sortWith(compareBy({ it.screenBounds.top }, { it.screenBounds.left }))

            // 2.8.0 (idea 77): a frame can carry up to 60 detections and every plate is its own
            // window. Neighbouring regions merge here, on this (worker) thread, before any window
            // exists, and never more than MaskMerge.MAX_REGIONS survive.
            val screenArea = screenWidth.toLong() * screenHeight
            val mergedRegions = MaskMerge.merge(
                regions = distinctRegions,
                maxRegions = MaskMerge.MAX_REGIONS,
                gapPx = (minOf(screenWidth, screenHeight) * MERGE_GAP_SHARE).toInt(),
                screenArea = if (screenArea <= Int.MAX_VALUE) screenArea.toInt() else Int.MAX_VALUE
            )

            // 2.7.0: most of the screen covered anyway: one full cover instead of a patchwork.
            // 2.8.0: checked on the merged list as well as on the detections themselves, so the
            // >50 % case keeps turning into the full-screen cover (merging alone would reduce it to
            // one calm plate, which is what a two-detection frame should get).
            val explicit = mergedRegions.any { it.category == SafetyCategory.EXPLICIT_SEXUAL } ||
                distinctRegions.any { it.category == SafetyCategory.EXPLICIT_SEXUAL }
            val mergedAreas = mergedRegions.map { it.screenBounds.width().toLong() * it.screenBounds.height() }
            val dense = isDense(mergedAreas, screenArea, explicit) || isDense(
                distinctRegions.map { it.screenBounds.width().toLong() * it.screenBounds.height() },
                screenArea,
                explicit
            )
            if (dense) {
                lastBlockTimestamp = now
                val fullDecision = PolicyDecision(
                    isFullScreenBlocked = true,
                    regionsToMask = emptyList(),
                    triggerCategory = triggerCategory,
                    highestConfidence = maxConfidence
                )
                lastDecision = fullDecision
                return fullDecision
            }

            val decision = PolicyDecision(
                isFullScreenBlocked = false,
                regionsToMask = mergedRegions,
                triggerCategory = triggerCategory,
                highestConfidence = maxConfidence
            )
            lastDecision = decision
            return decision
        }

        // 3. No sensitive detections found on this frame.
        // UNBREAKABLE ANTI-FLICKER SAFETY LATCH:
        // If masks were active, retain lastDecision for a grace window to guarantee zero flicker.
        if (lastDecision.regionsToMask.isNotEmpty()) {
            val isWithinGracePeriod = (now - lastMaskTimestamp) < MASK_GRACE_MS
            if (isWithinGracePeriod) {
                return lastDecision
            }
        }

        // Full-screen block anti-flicker latch: a single clean frame must not lift an
        // active block instantly; the block persists for the grace window.
        if (lastDecision.isFullScreenBlocked) {
            val isWithinBlockGrace = (now - lastBlockTimestamp) < BLOCK_GRACE_MS
            if (isWithinBlockGrace) {
                return lastDecision
            }
        }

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

