package com.childsafety.engine.policy

import android.graphics.Rect
import android.graphics.RectF
import com.childsafety.engine.ai.CaptureMapping
import com.childsafety.engine.ai.CascadeEvaluationResult
import com.childsafety.engine.ai.ChangeDetector
import com.childsafety.engine.ai.CoordinateTransformer
import com.childsafety.engine.ai.DetectedObject
import com.childsafety.engine.nativebridge.SafeFrameNative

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
    val threshold: Float = -1f,
    /**
     * 4.0.1: kept only by an anti-flicker grace (the debounce filter or the policy latch), not by
     * the last analysis. The overlay lets such a plate run out on a timer; a plate the last
     * analysis did confirm stays up until a newer analysis says otherwise.
     */
    val held: Boolean = false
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
    // PolicyEngine is confined to the analysis lane, like lastDecision itself. These scratches are
    // overwritten before every use and never escape into a detection or a returned plate.
    private val mappedBoxScratch = RectF()
    private val expandedBoxScratch = RectF()
    private var lastMaskTimestamp = 0L
    private var lastBlockTimestamp = 0L
    // 3.3.0: when the current run of failed analyses began (0 = the last frame was analysed).
    private var failingSinceMs = 0L
    /** [FAIL_CLOSED_BLOCK_MS]; tests shorten it. */
    internal var failClosedAfterMs = FAIL_CLOSED_BLOCK_MS

    companion object {
        // Grace windows: how long masks / full-screen blocks stay latched when detections
        // stop or inference fails. PlateMemory already holds genuine still-screen plates;
        // 450 ms bridges brief dropouts without keeping ghost plates stuck after a scroll.
        private const val MASK_GRACE_MS = 450L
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

        /** Immutable and shared: a clean analysed frame must not allocate another decision. */
        private val SAFE_DECISION = PolicyDecision(
            isFullScreenBlocked = false,
            regionsToMask = emptyList()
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
         * 3.5.6: actual non-overlapping share of the display covered by [regions] (`0f..1f`),
         * sampled on a 16x32 coarse grid (zero allocation). Stacked / overlapping plates never
         * double-count toward the full-screen dense cover threshold.
         */
        private val unionRectScratch = ThreadLocal.withInitial { IntArray(MaskMerge.MAX_REGIONS * 8) }

        internal fun unionCoverage(
            regions: List<ResolvedMaskRegion>,
            screenWidth: Int,
            screenHeight: Int
        ): Float {
            if (regions.isEmpty() || screenWidth <= 0 || screenHeight <= 0) return 0f
            if (SafeFrameNative.enabled) {
                val n = regions.size
                val need = n * 4
                var scratch = unionRectScratch.get()!!
                if (scratch.size < need) {
                    scratch = IntArray(need)
                    unionRectScratch.set(scratch)
                }
                for (i in 0 until n) {
                    val b = regions[i].screenBounds
                    val o = i * 4
                    scratch[o] = b.left
                    scratch[o + 1] = b.top
                    scratch[o + 2] = b.right
                    scratch[o + 3] = b.bottom
                }
                val res = SafeFrameNative.nativeUnionCoverage(scratch, n, screenWidth, screenHeight)
                if (res >= 0f) return res
            }
            val cols = 16
            val rows = 32
            var covered = 0
            for (r in 0 until rows) {
                val y = ((2 * r + 1) * screenHeight) / (2 * rows)
                for (c in 0 until cols) {
                    val x = ((2 * c + 1) * screenWidth) / (2 * cols)
                    for (i in regions.indices) {
                        val b = regions[i].screenBounds
                        if (x >= b.left && x < b.right && y >= b.top && y < b.bottom) {
                            covered++
                            break
                        }
                    }
                }
            }
            return covered.toFloat() / (cols * rows)
        }

        /**
         * Tight merge gap (~13 px on a 1080-wide phone): merges split boxes on the same object
         * while keeping adjacent thumbnails/people as separate crisp black plates.
         */
        const val MERGE_GAP_SHARE = 0.012f

        // --- Big motion shields (3.5.8 - 3.7.12, removed in 3.7.13, back in 4.0.3 at the owner's
        // request): while the content moves, few large merged plates instead of many tight ones, so
        // nothing shows beside a plate between two analysed frames.

        /** At most this many plates for moving content. */
        const val SCROLL_MAX_REGIONS = 6
        /** Merge gap for moving plates (~92 px on a 1080-wide phone). */
        const val SCROLL_MERGE_GAP_SHARE = 0.085f
        /** Extra pixel margin of a moving plate. */
        const val SCROLL_EXTRA_PADDING_PX = 24
        /** Full-cover limit during a scroll, so big shields do not turn into a full cover needlessly. */
        const val SCROLL_DENSE_COVERAGE = 0.72f
        private const val STILL_DENSE_COVERAGE = 0.65f

        /** Moving padding; taller than wide, because the content travels vertically. */
        fun scrollPadX(boxWidth: Float): Float = (boxWidth * 0.32f).coerceIn(0.045f, 0.12f)
        fun scrollPadY(boxHeight: Float): Float = (boxHeight * 0.38f).coerceIn(0.055f, 0.15f)

        /**
         * 3.6.2: [leadY] (frame-normalized, + = down) in display pixels, through [mapping] when
         * the screen is a band of the frame. Pure.
         */
        fun leadPixels(leadY: Float, screenHeight: Int, mapping: CaptureMapping?): Int {
            if (leadY == 0f || leadY.isNaN()) return 0
            val display = if (mapping == null) leadY else leadY * mapping.frameHeight / mapping.contentHeight.coerceAtLeast(1)
            return (display * screenHeight).toInt()
        }

        /** 3.6.2: [region] grown by [leadPx] (+ = downward) on one side, inside the screen. Pure. */
        fun growAhead(region: ResolvedMaskRegion, leadPx: Int, screenHeight: Int): ResolvedMaskRegion {
            val b = region.screenBounds
            val grown = Rect().apply {
                left = b.left
                right = b.right
                top = if (leadPx < 0) (b.top + leadPx).coerceAtLeast(0) else b.top
                bottom = if (leadPx > 0) (b.bottom + leadPx).coerceAtMost(screenHeight) else b.bottom
            }
            return region.copy(screenBounds = grown)
        }

        /** Shared once, instead of a new comparator chain on every analysed frame. */
        private val REGION_ORDER = compareBy<ResolvedMaskRegion>(
            { it.screenBounds.top }, { it.screenBounds.left }
        )

        private fun paddingShare(classId: Int, nudity: Boolean): Float = when {
            com.childsafety.engine.ai.MaskRules.isExplicitExposed(classId) -> 0.14f
            nudity -> 0.10f
            else -> 0.08f
        }

        private fun paddingMin(classId: Int, nudity: Boolean): Float = when {
            com.childsafety.engine.ai.MaskRules.isExplicitExposed(classId) -> 0.006f
            else -> 0.004f
        }

        private fun paddingMax(classId: Int, nudity: Boolean): Float = when {
            com.childsafety.engine.ai.MaskRules.isExplicitExposed(classId) -> 0.045f
            nudity -> 0.035f
            else -> 0.03f
        }

        /**
         * 3.5.5: tight proportional margin around a detected box (share of its side, min, max).
         * Keeps plates dead-centre and crisp even on 1/8-screen thumbnails instead of inflating
         * small detections by hundreds of fixed pixels. The hot loop reads the three primitives
         * directly, so it does not allocate a Triple per detection.
         */
        fun padding(classId: Int, nudity: Boolean): Triple<Float, Float, Float> = Triple(
            paddingShare(classId, nudity), paddingMin(classId, nudity), paddingMax(classId, nudity)
        )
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
        if (evaluation.frameSkippedDueToNoChange && !evaluation.modeRefined) {
            val now = System.currentTimeMillis()
            // 3.5.7: only refresh the anti-flicker grace latch when detections are ACTUALLY still
            // held (e.g. by PlateMemory on a still screen). When the last real scan already dropped
            // the old boxes (detections is empty), do NOT keep extending stale plates for 4-5 s!
            if (lastDecision.isFullScreenBlocked) {
                lastBlockTimestamp = now
                return lastDecision
            }
            if (lastDecision.regionsToMask.isNotEmpty()) {
                if (evaluation.detections.isNotEmpty()) {
                    lastMaskTimestamp = now
                    return lastDecision
                }
                if ((now - lastMaskTimestamp) < MASK_GRACE_MS) {
                    return lastDecision
                }
                lastDecision = SAFE_DECISION
                return SAFE_DECISION
            }
            return lastDecision
        }

        val now0 = System.currentTimeMillis()

        // 3.5.7: on a fast swipe / scene cut, never carry the previous scene's grace latch across
        // into the new scene (old plates must clear immediately so new content is scanned cleanly).
        if (evaluation.sceneCut && !evaluation.inferenceFailed) {
            lastMaskTimestamp = 0L
        }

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

        // 2. Check valid spatial detections without filter()'s per-frame list. The second pass
        // below applies the identical rule, confidence and ALLOW checks in the original order.
        var hasActiveDetections = false
        for (detection in evaluation.detections) {
            val rule = currentProfile.rules[detection.category]
            if (rule != null && detection.confidence >= rule.threshold && rule.action != MaskAction.ALLOW) {
                hasActiveDetections = true
                break
            }
        }

        val now = System.currentTimeMillis()

        // When sensitive objects are detected, immediately calculate and latch the masks
        if (hasActiveDetections) {
            lastMaskTimestamp = now

            // Motionless content gets precise small stacked boxes (up to 28); scrolling or locally
            // moving content gets fewer, larger merged shields (up to SCROLL_MAX_REGIONS).
            val stillCandidates = mutableListOf<ResolvedMaskRegion>()
            val movingCandidates = mutableListOf<ResolvedMaskRegion>()
            var triggerCategory: SafetyCategory? = null
            var maxConfidence = 0f

            for (detection in evaluation.detections) {
                val rule = currentProfile.rules[detection.category] ?: continue
                if (detection.confidence < rule.threshold || rule.action == MaskAction.ALLOW) continue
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
                val box = if (mapping == null) frameBox else mappedBoxScratch.apply {
                    left = mapping.displayX(frameBox.left); top = mapping.displayY(frameBox.top)
                    right = mapping.displayX(frameBox.right); bottom = mapping.displayY(frameBox.bottom)
                }
                val boxW = (box.right - box.left).coerceAtLeast(0f)
                val boxH = (box.bottom - box.top).coerceAtLeast(0f)
                val boxMoving = evaluation.scrollMode || ChangeDetector.isRegionMoving(
                    evaluation.movingBlockMask, frameBox.left, frameBox.top, frameBox.right, frameBox.bottom
                )
                val padX: Float
                val padY: Float
                val extraPx: Int
                if (boxMoving) {
                    padX = scrollPadX(boxW)
                    padY = scrollPadY(boxH)
                    extraPx = maxOf(rule.paddingPx, SCROLL_EXTRA_PADDING_PX)
                } else {
                    val nudity = detection.category == SafetyCategory.NUDITY || detection.category == SafetyCategory.EXPLICIT_SEXUAL
                    val share = paddingShare(detection.classId, nudity)
                    val minPad = paddingMin(detection.classId, nudity)
                    val maxPad = paddingMax(detection.classId, nudity)
                    padX = (boxW * share).coerceIn(minPad, maxPad)
                    padY = (boxH * share).coerceIn(minPad, maxPad)
                    extraPx = rule.paddingPx
                }
                val expandedBox = expandedBoxScratch.apply {
                    left = (box.left - padX).coerceIn(0f, 1f)
                    top = (box.top - padY).coerceIn(0f, 1f)
                    right = (box.right + padX).coerceIn(0f, 1f)
                    bottom = (box.bottom + padY).coerceIn(0f, 1f)
                }

                val screenRect = CoordinateTransformer.mapNormalizedToScreen(
                    normalizedBox = expandedBox,
                    screenWidth = screenWidth,
                    screenHeight = screenHeight,
                    paddingPx = extraPx
                )

                val resolved = ResolvedMaskRegion(
                    category = detection.category,
                    action = rule.action,
                    screenBounds = screenRect,
                    confidence = detection.confidence,
                    classId = detection.classId,
                    skin = detection.skin,
                    threshold = detection.threshold
                )
                if (boxMoving) movingCandidates.add(resolved) else stillCandidates.add(resolved)
            }

            val screenArea = screenWidth.toLong() * screenHeight
            val cappedScreenArea = if (screenArea <= Int.MAX_VALUE) screenArea.toInt() else Int.MAX_VALUE

            // 1) Motionless regions: precise small stacked boxes (3.5.6/3.5.7 mode, up to 28 plates).
            val stillFinal = if (stillCandidates.isEmpty()) {
                emptyList()
            } else {
                stillCandidates.sortWith(REGION_ORDER)
                val distinctStill = mutableListOf<ResolvedMaskRegion>()
                for (region in stillCandidates) {
                    val existingIndex = distinctStill.indexOfFirst { existing ->
                        val iou = computeIoU(existing.screenBounds, region.screenBounds)
                        val interArea = computeIntersectionArea(existing.screenBounds, region.screenBounds)
                        val minArea = minOf(
                            (existing.screenBounds.right - existing.screenBounds.left).coerceAtLeast(0).toLong() *
                                (existing.screenBounds.bottom - existing.screenBounds.top).coerceAtLeast(0),
                            (region.screenBounds.right - region.screenBounds.left).coerceAtLeast(0).toLong() *
                                (region.screenBounds.bottom - region.screenBounds.top).coerceAtLeast(0)
                        )
                        val overlapRatio = if (minArea > 0) interArea.toFloat() / minArea.toFloat() else 0f
                        iou > 0.65f || overlapRatio > 0.80f
                    }

                    if (existingIndex >= 0) {
                        val existing = distinctStill[existingIndex]
                        val mergedBounds = Rect().apply {
                            left = minOf(existing.screenBounds.left, region.screenBounds.left)
                            top = minOf(existing.screenBounds.top, region.screenBounds.top)
                            right = maxOf(existing.screenBounds.right, region.screenBounds.right)
                            bottom = maxOf(existing.screenBounds.bottom, region.screenBounds.bottom)
                        }
                        distinctStill[existingIndex] = existing.copy(
                            screenBounds = mergedBounds,
                            confidence = maxOf(existing.confidence, region.confidence),
                            classId = if (region.confidence > existing.confidence) region.classId else existing.classId,
                            skin = if (region.confidence > existing.confidence) region.skin else existing.skin,
                            threshold = if (region.confidence > existing.confidence) region.threshold else existing.threshold
                        )
                    } else {
                        distinctStill.add(region)
                    }
                }
                distinctStill.sortWith(REGION_ORDER)
                if (distinctStill.size > MaskMerge.MAX_REGIONS) {
                    MaskMerge.merge(
                        regions = distinctStill,
                        maxRegions = MaskMerge.MAX_REGIONS,
                        gapPx = (minOf(screenWidth, screenHeight) * MERGE_GAP_SHARE).toInt(),
                        screenArea = cappedScreenArea
                    )
                } else {
                    distinctStill
                }
            }

            // 2) Scrolling / locally moving regions: fewer, larger merged shields.
            val movingFinal = if (movingCandidates.isEmpty()) {
                emptyList()
            } else {
                movingCandidates.sortWith(REGION_ORDER)
                MaskMerge.merge(
                    regions = movingCandidates,
                    maxRegions = SCROLL_MAX_REGIONS,
                    gapPx = (minOf(screenWidth, screenHeight) * SCROLL_MERGE_GAP_SHARE).toInt(),
                    screenArea = cappedScreenArea
                )
            }

            val finalRegions = when {
                movingFinal.isEmpty() -> stillFinal
                stillFinal.isEmpty() -> movingFinal
                else -> (stillFinal + movingFinal).sortedWith(REGION_ORDER)
            }

            // True union coverage (never double-counts stacked plates): one full-screen cover only
            // above 65 % of the display (72 % during a scroll).
            val explicit = finalRegions.any { it.category == SafetyCategory.EXPLICIT_SEXUAL }
            val unionShare = unionCoverage(finalRegions, screenWidth, screenHeight)
            val denseLimit = if (evaluation.scrollMode) SCROLL_DENSE_COVERAGE else STILL_DENSE_COVERAGE
            val dense = (finalRegions.size >= 3 || explicit) && unionShare > denseLimit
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

            // 3.6.2: during a measured scroll every plate is also grown ahead in the scroll direction
            // (the content keeps moving while the frame is processed, drawn and until the next
            // update). Only added area: the plate still covers everything it covered before. Done
            // after the dense check, so growing ahead never turns plates into a full-screen cover.
            val leadPx = leadPixels(evaluation.motionLeadY, screenHeight, mapping)
            val shownRegions = if (leadPx == 0) finalRegions else finalRegions.map { growAhead(it, leadPx, screenHeight) }

            val decision = PolicyDecision(
                isFullScreenBlocked = false,
                regionsToMask = shownRegions,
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

        lastDecision = SAFE_DECISION
        return SAFE_DECISION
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
        val area1 = (r1.right - r1.left).coerceAtLeast(0).toLong() * (r1.bottom - r1.top).coerceAtLeast(0)
        val area2 = (r2.right - r2.left).coerceAtLeast(0).toLong() * (r2.bottom - r2.top).coerceAtLeast(0)
        val unionArea = area1 + area2 - intersectionArea
        return if (unionArea > 0) intersectionArea.toFloat() / unionArea.toFloat() else 0f
    }
}

