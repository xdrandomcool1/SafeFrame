package com.childsafety.engine.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import com.childsafety.engine.metrics.PerformanceMonitor
import com.childsafety.engine.metrics.StageTimes
import com.childsafety.engine.nativebridge.SafeFrameNative

/**
 * Master AI Cascade Engine orchestrating Tier 0, Tier 1, and Tier 2 models.
 * Implements aggressive short-circuit evaluation for extreme energy efficiency.
 */
class SafetyCascadeEngine(
    context: Context,
    val changeDetector: ChangeDetector = ChangeDetector(),
    val spatialDetector: PreciseSpatialDetector = PreciseSpatialDetector(context)
) {
    init {
        // Tile reuse (after 3.2.0): the detector asks the change detector whether a tile moved
        // since its lane's last model run (TileReuse in DetectionMath.kt).
        spatialDetector.tileChanges = changeDetector
    }

    private var lastInferenceLatencyMs: Long = 5L

    private var lastDetections: List<DetectedObject> = emptyList()
    private var lastClassification: ClassificationResult = ClassificationResult(
        emptyMap(), 0f, com.childsafety.engine.policy.SafetyCategory.SAFE, false, 0
    )
    private var lastRealScanTimestampMs = 0L

    // 3.5.8 / 3.6.3: adaptive motion/video big-shield mode -> 2.5 s stillness -> precise small boxes.
    @Volatile private var scrollModeActive = false
    @Volatile private var lastMotionAtMs = 0L
    private var lastBroadScrollAtMs = 0L
    @Volatile private var activeMovingBlockMask = 0L

    /** 3.6.2: vertical scroll measurement (DetectionTuning.motion). Inference lane only. */
    private val scrollMotion = ScrollMotion()
    /** 3.6.2: when the last measured scroll happened and which way (for the incoming edge). */
    private var lastTranslationAtMs = 0L
    private var lastTranslationDy = 0f
    /** 3.6.2: the last analysed frame that was a scene cut without a measured scroll. */
    private var lastHardCutAtMs = 0L

    /**
     * 2.18.3: masked boxes kept while our own plate hides them from the capture (GEMINI.md §27).
     * Touched only on the single inference lane.
     */
    val memory = PlateMemory()

    /** The frame being merged; set only inside [processFrame] for the samplers below. */
    private var sampleFrame: Bitmap? = null

    /**
     * Our plates on screen (normalized l, t, r, b quadruples), published by the overlay and handed
     * in per frame by [setPlateRegions]; the ring sampler finds a held box's plate here.
     */
    @Volatile private var plateRegions: FloatArray? = null

    // Created once: the per-frame merge passes these without allocating.
    private val blackSampler: (RectF) -> Float = { box -> sampleFrame?.let { blackShare(it, box) } ?: 0f }
    private val ringSampler = PlateMemory.RingSampler { box, out ->
        val frame = sampleFrame
        frame != null && ringSignature(frame, box, plateRegions, out)
    }
    private val plateLookup = PlateMemory.PlateLookup { box, out ->
        val regions = plateRegions
        val k = plateFor(regions, box)
        if (regions != null && k >= 0) {
            out[0] = regions[k]
            out[1] = regions[k + 1]
            out[2] = regions[k + 2]
            out[3] = regions[k + 3]
            true
        } else {
            false
        }
    }

    companion object {
        // Belt-and-braces: even when the change detector reports a static screen, force a
        // full AI scan at this interval so a stuck "unchanged" state can never leave the
        // engine blind indefinitely.
        // 2.8.0: 4 s. A static screen still gets a full rescan, just half as often; the plate
        // persistence and the 10 s box-level dedupe in the relay keep this invisible to the parent.
        private const val FORCED_RESCAN_INTERVAL_MS = 4000L

        // Frame-rate policy (3.6.0): with 1 square (320x320) per slot instead of 2 parallel tiles,
        // the per-slot cost is halved, allowing higher FPS and much faster reaction within the same
        // CPU/thermal budget (10 FPS default = 10 runs/s, 15 FPS motion boost = 15 runs/s vs 3.4.0's
        // 16 runs/s; still screen runs 0 inferences/s once the 3-square sweep completes).
        const val FPS_STILL = 4
        const val FPS_DEFAULT = 10
        const val FPS_MOTION_BOOST = 15

        /**
         * [boostAllowed] (2.7.0): false in battery saver mode or on a low battery that is not
         * charging (PerformanceMonitor.boostAllowed); only the 8 FPS boost depends on it.
         */
        fun recommendedFps(consecutiveStaticFrames: Int, boostAllowed: Boolean = true): Int = when {
            consecutiveStaticFrames > 10 -> FPS_STILL
            consecutiveStaticFrames > 3 -> FPS_DEFAULT
            !boostAllowed -> FPS_DEFAULT
            else -> FPS_MOTION_BOOST
        }

        private val NO_CLASSIFICATION = ClassificationResult(
            emptyMap(), 0f, com.childsafety.engine.policy.SafetyCategory.SAFE, false, 0
        )

        /** A sample this dark is our black plate (or a black bar), not content. */
        const val PLATE_LUMA = 16

        /** Gap between a plate's edge and its ring, as a share of the frame side. */
        const val RING_GAP = 0.012f

        /**
         * 3.5.7: share of open blocks changing *strongly* (>= skipThreshold) that counts as a
         * fast swipe / scene cut even when system chrome + plates cover half the display.
         */
        const val SCENE_CUT_STRONG_SHARE = 0.35f

        /**
         * 3.6.3: how long fast big-shield mode stays latched after the last moving frame (video,
         * scroll, or small movement) before refining down into the crisp small stacked boxes.
         */
        const val SCROLL_HOLD_MS = 2_500L

        /**
         * 3.6.3: how long the incoming-edge scroll lane priority stays active after a measured
         * vertical scroll (shorter than [SCROLL_HOLD_MS] so stillness/videos sweep all 3 big squares).
         */
        const val INCOMING_EDGE_HOLD_MS = 400L

        /**
         * 3.6.3: small video movements (even below ChangeDetector.skipThreshold) that cover at
         * least this share of open blocks with score >= [SMALL_MOTION_MIN_SCORE] immediately engage
         * fast big-shield coverage without firing on +1 luma jitter or lifted-plate rims.
         */
        const val SMALL_MOTION_SHARE = 0.03f
        const val SMALL_MOTION_MIN_SCORE = 1.4f

        /**
         * 3.6.3: whether a non-blank frame has enough real content motion (broad scroll, localized
         * strong movement, or small video movement) to use fast big black shields instead of
         * waiting to place small precise boxes. Pure.
         */
        fun hasMotionForBigShield(
            broadScroll: Boolean,
            strongBlockMask: Long,
            changedShare: Float,
            score: Float
        ): Boolean = broadScroll ||
            strongBlockMask != 0L ||
            (changedShare >= SMALL_MOTION_SHARE && score >= SMALL_MOTION_MIN_SCORE)

        /**
         * 3.6.2: how far ahead in time a plate is grown in the scroll direction, on top of the
         * frame's own processing time: one frame interval at 10 FPS plus the overlay's draw.
         */
        const val LEAD_AHEAD_MS = 150L

        /** 3.6.2: the lead never grows a plate by more than this share of the frame height. */
        const val MAX_LEAD = 0.12f

        /** 3.6.2: two scene cuts this close together are one continuous motion (a video). */
        const val CONTINUOUS_CUT_MS = 400L

        /**
         * 3.6.2: the plate grown ahead for a scroll of [velocityPerMs] (frame heights per ms, + =
         * down) seen [elapsedMs] after the frame was taken. 0 without a speed. Pure.
         */
        fun motionLead(velocityPerMs: Float, elapsedMs: Long): Float {
            if (velocityPerMs == 0f || velocityPerMs.isNaN()) return 0f
            return (velocityPerMs * (elapsedMs.coerceAtLeast(0L) + LEAD_AHEAD_MS)).coerceIn(-MAX_LEAD, MAX_LEAD)
        }

        /**
         * 3.6.2: the big square where new content comes in during a scroll of [dy] (+ = content
         * moving down, new content at the top): 0 (top) or 2 (bottom); -1 for no scroll or a
         * landscape frame (its big squares are side by side).
         */
        fun incomingEdge(dy: Float, portrait: Boolean): Int = when {
            !portrait || dy == 0f -> -1
            dy < 0f -> 2
            else -> 0
        }

        private fun luma(px: Int): Int =
            (77 * ((px shr 16) and 0xFF) + 150 * ((px shr 8) and 0xFF) + 29 * (px and 0xFF)) shr 8

        /** Share of near-black samples on a 6x6 grid inside the frame-normalized [box]. */
        fun blackShare(bmp: Bitmap, box: RectF): Float {
            if (SafeFrameNative.enabled) {
                val r = SafeFrameNative.nativeBlackShareBitmap(bmp, box.left, box.top, box.right, box.bottom)
                if (r >= 0f) return r
            }
            val w = bmp.width
            val h = bmp.height
            if (w <= 1 || h <= 1) return 0f
            val x0 = (box.left * w).toInt().coerceIn(0, w - 1)
            val x1 = (box.right * w).toInt().coerceIn(x0 + 1, w)
            val y0 = (box.top * h).toInt().coerceIn(0, h - 1)
            val y1 = (box.bottom * h).toInt().coerceIn(y0 + 1, h)
            var black = 0
            for (j in 0 until 6) {
                val y = y0 + ((2 * j + 1) * (y1 - y0)) / 12
                for (i in 0 until 6) {
                    if (luma(bmp.getPixel(x0 + ((2 * i + 1) * (x1 - x0)) / 12, y)) <= PLATE_LUMA) black++
                }
            }
            return black / 36f
        }

        /** Slack around active plates so a stacked neighbour's edge/watermark never poisons a ring. */
        private const val PLATE_EDGE_SLACK = 0.008f

        private fun insideAnyPlate(regions: FloatArray?, x: Float, y: Float): Boolean {
            if (regions == null) return false
            var k = 0
            while (k + 3 < regions.size) {
                if (x >= regions[k] - PLATE_EDGE_SLACK && x <= regions[k + 2] + PLATE_EDGE_SLACK &&
                    y >= regions[k + 1] - PLATE_EDGE_SLACK && y <= regions[k + 3] + PLATE_EDGE_SLACK
                ) return true
                k += 4
            }
            return false
        }

        /** Luma at a frame-normalized point; -1 off the frame, inside any plate, or when black. */
        private fun ringSample(bmp: Bitmap, x: Float, y: Float, regions: FloatArray?): Int {
            if (x < 0f || y < 0f || x >= 1f || y >= 1f) return -1
            if (insideAnyPlate(regions, x, y)) return -1
            val w = bmp.width
            val h = bmp.height
            val v = luma(bmp.getPixel((x * w).toInt().coerceIn(0, w - 1), (y * h).toInt().coerceIn(0, h - 1)))
            return if (v <= PLATE_LUMA) -1 else v
        }

        /**
         * Index of the plate in [regions] (normalized l, t, r, b quadruples) that holds the centre
         * of [box], preferring the plate with the highest IoU with [box] (tightest match, smaller
         * area as tie-breaker) so a smaller stacked neighbour plate never hijacks [box]'s ring
         * signature. Returns -1 when no plate holds the centre. Pure.
         */
        fun plateFor(regions: FloatArray?, box: RectF): Int {
            if (regions == null) return -1
            val cx = (box.left + box.right) / 2f
            val cy = (box.top + box.bottom) / 2f
            var best = -1
            var bestIou = -1f
            var bestArea = Float.MAX_VALUE
            var k = 0
            while (k + 3 < regions.size) {
                val rl = regions[k]; val rt = regions[k + 1]
                val rr = regions[k + 2]; val rb = regions[k + 3]
                if (cx >= rl && cx <= rr && cy >= rt && cy <= rb) {
                    val v = DetectionMath.iou(rl, rt, rr, rb, box.left, box.top, box.right, box.bottom)
                    val area = (rr - rl) * (rb - rt)
                    if (v > bestIou + 1e-6f || (kotlin.math.abs(v - bestIou) <= 1e-6f && area < bestArea)) {
                        bestIou = v
                        bestArea = area
                        best = k
                    }
                }
                k += 4
            }
            return best
        }

        /**
         * Ring signature of the plate over [box] (PlateMemory.RingSampler): [out] gets the luma of
         * 7 + 7 samples along the top and bottom and 5 + 5 along the sides of the plate grown by
         * [RING_GAP]; -1 for a sample off the frame, inside any stacked neighbour plate, or black.
         * False when no plate holds the box.
         */
        fun ringSignature(bmp: Bitmap, box: RectF, regions: FloatArray?, out: IntArray): Boolean {
            if (regions == null) return false
            if (SafeFrameNative.enabled) {
                val res = SafeFrameNative.nativeRingSignatureBitmap(
                    bmp, box.left, box.top, box.right, box.bottom, regions, out
                )
                if (res >= 0) return res == 1
            }
            val k = plateFor(regions, box)
            if (k < 0) return false
            val l = regions[k] - RING_GAP
            val t = regions[k + 1] - RING_GAP
            val r = regions[k + 2] + RING_GAP
            val b = regions[k + 3] + RING_GAP
            var n = 0
            for (i in 0 until 7) {
                if (n + 1 >= out.size) break
                val x = l + (r - l) * (i + 0.5f) / 7f
                out[n++] = ringSample(bmp, x, t, regions)
                out[n++] = ringSample(bmp, x, b, regions)
            }
            for (i in 0 until 5) {
                if (n + 1 >= out.size) break
                val y = t + (b - t) * (i + 0.5f) / 5f
                out[n++] = ringSample(bmp, l, y, regions)
                out[n++] = ringSample(bmp, r, y, regions)
            }
            while (n < out.size) out[n++] = -1
            return true
        }
    }

    /** Loads the model and runs warm-up inferences. Call once off the main thread. */
    fun warmUp(): Boolean {
        val ok = spatialDetector.ensureLoaded()
        PerformanceMonitor.setActiveModel(spatialDetector.activeModelName, spatialDetector.warmupMs)
        return ok
    }

    /**
     * 2.7.0: another app came to the front. The next frame is analysed at once (no "unchanged"
     * short-cut from the old app) and the previous app's boxes cannot confirm anything.
     */
    fun onAppChanged() {
        changeDetector.reset()
        spatialDetector.resetTemporal()
        memory.clear()
        lastRealScanTimestampMs = 0L
        scrollModeActive = false
        lastMotionAtMs = 0L
        lastBroadScrollAtMs = 0L
        activeMovingBlockMask = 0L
        scrollMotion.reset()
        lastTranslationAtMs = 0L
        lastTranslationDy = 0f
        lastHardCutAtMs = 0L
        spatialDetector.incomingEdge = -1
    }

    /**
     * 3.6.0 / 3.6.3: one or more black plates just lifted off the screen. Re-anchor surviving
     * plates' rings (so a lifted neighbor plate never triggers a false ring-change flash) and
     * force an immediate fresh sweep on the newly uncovered area.
     */
    fun onPlateRemoved() {
        changeDetector.invalidateLanes()
        memory.invalidateRings()
        spatialDetector.markScreenChanged()
        lastRealScanTimestampMs = 0L
    }

    /**
     * 2.18.3: our plates on screen (normalized l, t, r, b), or null when the plate memory is off.
     * The change detector leaves them out (our own plate appearing is not a change) and the ring
     * sampler measures around them. Called on the capture thread before the frame is queued.
     */
    fun setPlateRegions(regions: FloatArray?) {
        plateRegions = regions
        changeDetector.setExemptRegions(regions)
    }

    /**
     * Evaluates a frame through the fast AI cascade. [mapping]: where the screen sits in this frame
     * (null = the whole frame); a rotated screen is analysed on its own band (CaptureMapping).
     */
    fun processFrame(frameBitmap: Bitmap, mapping: CaptureMapping? = null): CascadeEvaluationResult {
        val totalStartTime = System.nanoTime()

        // TIER 0: Temporal Change Tracking for metrics and adaptive FPS (< 0.2 ms)
        // 2.8.0: two thresholds. `hasChanged` (0.8) still decides the static counter and the FPS, but
        // reusing the cached detections now needs a much stronger change (skipThreshold, 2.5):
        // a video player used to re-run the model on every frame because one block moved a little.
        changeDetector.hasChanged(frameBitmap)
        val changeScore = changeDetector.lastScore
        val nowMs = System.currentTimeMillis()
        // 3.5.0: on the grid path a strong change makes every part of the screen due again.
        if (changeDetector.lastFrameChangedStrongly) spatialDetector.markScreenChanged()

        // 3.6.2 / 3.6.3: measure vertical scroll excluding our own plates, and ONLY translate
        // kept boxes when the frame moved as a broad scroll (a localized panning video must never
        // slide boxes off-target across the screen).
        val motionOn = DetectionTuning.current.motionOn
        var translationDy = 0f
        var velocityPerMs = 0f
        if (!motionOn || changeDetector.lastFrameBlank) {
            scrollMotion.reset()
        } else if (changeDetector.lastChangedShare > 0f) {
            val measured = scrollMotion.measure(frameBitmap, nowMs, plateRegions)
            if (measured && changeDetector.lastFrameBroadScroll) {
                translationDy = scrollMotion.lastDy
                velocityPerMs = scrollMotion.velocityPerMs
                lastTranslationAtMs = nowMs
                lastTranslationDy = translationDy
            }
        }

        // 3.6.3: fast video & small-movement big-shield mode -> 2.5 s stillness -> precise small boxes.
        // Any real motion (broad scroll, localized video, or even small subtle video movement)
        // immediately engages fast 3-big-square big shields; once completely motionless for
        // SCROLL_HOLD_MS (2.5 s), mode refines cleanly and sweeps all 8 small high-res squares.
        val smallMotion = !changeDetector.lastFrameBlank &&
            changeDetector.lastChangedShare >= SMALL_MOTION_SHARE &&
            changeScore >= SMALL_MOTION_MIN_SCORE
        val anyMotion = !changeDetector.lastFrameBlank && hasMotionForBigShield(
            broadScroll = changeDetector.lastFrameBroadScroll,
            strongBlockMask = changeDetector.lastStrongBlockMask,
            changedShare = changeDetector.lastChangedShare,
            score = changeScore
        )
        val prevMotionAtMs = lastMotionAtMs
        val continuousMotion = anyMotion && motionOn && prevMotionAtMs != 0L && nowMs - prevMotionAtMs <= CONTINUOUS_CUT_MS
        if (smallMotion && !changeDetector.lastFrameChangedStrongly) {
            spatialDetector.markBigSquaresDirty()
        }

        var modeRefined = false
        if (changeDetector.lastFrameBlank) {
            scrollModeActive = false
            activeMovingBlockMask = 0L
        } else if (anyMotion) {
            scrollModeActive = true
            lastMotionAtMs = nowMs
            if (changeDetector.lastFrameBroadScroll) lastBroadScrollAtMs = nowMs
            activeMovingBlockMask = -1L
        } else if (scrollModeActive && nowMs - lastMotionAtMs >= SCROLL_HOLD_MS) {
            scrollModeActive = false
            activeMovingBlockMask = 0L
            modeRefined = true
            spatialDetector.markSmallSquaresDirty()
        }

        // 3.6.2 / 3.6.3: only prioritise the incoming scroll edge during an active broad scroll.
        spatialDetector.incomingEdge = if (motionOn && scrollModeActive &&
            nowMs - lastTranslationAtMs < INCOMING_EDGE_HOLD_MS &&
            nowMs - lastBroadScrollAtMs < INCOMING_EDGE_HOLD_MS
        ) {
            incomingEdge(lastTranslationDy, frameBitmap.height >= frameBitmap.width)
        } else {
            -1
        }

        val activeSweepPending = if (scrollModeActive) spatialDetector.bigSweepPending else spatialDetector.sweepPending

        // 2.18.3: a weak box waiting for its second look gets it on the next frame, not after the
        // forced rescan (on a still screen the cached result would otherwise hide it for 4 s).
        // 3.5.0: likewise while the grid has not yet looked at every part of a changed screen.
        // 3.6.2 / 3.6.3: a measured scroll or small video movement is always analysed at once.
        if (!modeRefined && !changeDetector.lastFrameChangedStrongly && !smallMotion &&
            !spatialDetector.pendingConfirmation && !activeSweepPending && translationDy == 0f
        ) {
            if (nowMs - lastRealScanTimestampMs < FORCED_RESCAN_INTERVAL_MS) {
                // Short-circuit: The screen hasn't changed, return cached results instantly
                return CascadeEvaluationResult(
                    frameSkippedDueToNoChange = true,
                    changeScore = changeScore,
                    classification = lastClassification,
                    detections = lastDetections,
                    totalLatencyMs = 0,
                    scrollMode = scrollModeActive,
                    movingBlockMask = if (scrollModeActive) -1L else activeMovingBlockMask
                )
            }
            // Static for too long: fall through to a forced full scan below
        }

        // 2.7.0: a frame that would be analysed is one flat colour (screen going dark, a loading page):
        // nothing for the model to find, so it is not run; the result is the same as a clean frame.
        if (changeDetector.lastFrameBlank) {
            memory.clear()
            spatialDetector.onBlankFrame()
            lastDetections = emptyList()
            lastClassification = NO_CLASSIFICATION
            lastRealScanTimestampMs = System.currentTimeMillis()
            return CascadeEvaluationResult(
                frameSkippedDueToNoChange = false,
                changeScore = changeScore,
                classification = NO_CLASSIFICATION,
                detections = emptyList(),
                totalLatencyMs = (System.nanoTime() - totalStartTime) / 1_000_000,
                sceneCut = true
            )
        }

        // TIER 2: Fast On-Device AI Spatial Detection (NudeNet YOLOv8, ~25ms latency)
        val sceneCut = changeDetector.lastChangedShare >= PlateMemory.SCENE_CUT_SHARE ||
            changeDetector.lastStrongChangedShare >= SCENE_CUT_STRONG_SHARE
        // 3.6.2: a measured scroll is not a new scene for the grid and the plate memory: the boxes
        // they keep move with the content instead of being dropped (the squares not analysed in
        // this slot keep covering what they saw). The policy and the overlay still get sceneCut,
        // so plates left behind by the scroll go at once instead of lingering.
        val translated = translationDy != 0f
        val hardCut = sceneCut && !translated
        // 3.6.2 / 3.6.3: a cut right after another one is continuous video motion, not a new page.
        // Compute this BEFORE onSceneCut so a first hard cut (photo/page switch) clears the board
        // immediately (zero ghost plates at wrong spots) while busy videos keep boxes briefly.
        val continuousCut = hardCut && motionOn && lastHardCutAtMs != 0L && nowMs - lastHardCutAtMs <= CONTINUOUS_CUT_MS
        if (hardCut) lastHardCutAtMs = nowMs
        if (translated) {
            spatialDetector.onTranslation(translationDy, nowMs)
            memory.shift(translationDy)
        } else if (sceneCut) {
            spatialDetector.onSceneCut(keepBriefly = continuousCut)
        }
        // Continuous video motion (cut-after-cut OR frame-after-frame localized/small video motion)
        // holds active plates under black up to MOTION_HOLD_MS instead of letting the moving video
        // background break the ring and flicker the shield.
        if (continuousCut || (continuousMotion && !hardCut && !translated)) {
            memory.markMoved()
        }
        val spatialResult = spatialDetector.detect(frameBitmap, mapping, scrollMode = scrollModeActive)
        // 2.18.3: boxes the model cannot see because our plate covers them stay masked while the
        // plate is on them, the content around it is unchanged and the hold time has not passed
        // (PlateMemory). A failed run leaves the memory alone (the last detections are kept).
        val tuning = DetectionTuning.current
        val memoryStart = System.nanoTime()
        val detections = when {
            spatialResult.inferenceFailed -> spatialResult.detections
            tuning.holdMaxMs <= 0L -> {
                memory.clear()
                spatialResult.detections
            }
            else -> {
                sampleFrame = frameBitmap
                try {
                    memory.merge(
                        spatialResult.detections, System.currentTimeMillis(), hardCut && !continuousCut,
                        holdMaxMs = tuning.holdMaxMs, ringTolerance = tuning.ringTolerance,
                        ring = ringSampler, plateLookup = plateLookup, blackShare = blackSampler
                    )
                } finally {
                    sampleFrame = null
                }
            }
        }

        // 3.4.0 (#2): the post stage = the detector's merge/NMS/mask rules + the plate memory.
        val detectorPost = spatialDetector.lastPostNanos
        if (!spatialResult.inferenceFailed && detectorPost >= 0L) {
            StageTimes.live.record(StageTimes.POST, detectorPost + (System.nanoTime() - memoryStart))
        }

        val maxSuspicious = detections.maxByOrNull { it.confidence }
        // Most analysed frames end with no detection: skip the map allocation entirely then.
        val categoryProbabilities =
            if (detections.isEmpty()) emptyMap() else detections.associate { it.category to it.confidence }
        val classification = ClassificationResult(
            categoryProbabilities = categoryProbabilities,
            maxSuspiciousProbability = maxSuspicious?.confidence ?: 0f,
            primaryCategory = maxSuspicious?.category ?: com.childsafety.engine.policy.SafetyCategory.SAFE,
            requiresDeepScan = detections.isNotEmpty(),
            latencyMs = spatialResult.latencyMs
        )

        // Fail-closed: on inference failure do NOT overwrite the last good detections,
        // so the policy layer keeps masking instead of treating the frame as clean.
        if (!spatialResult.inferenceFailed) {
            lastDetections = detections
            lastClassification = classification
            lastRealScanTimestampMs = System.currentTimeMillis()
        }

        val totalLatency = (System.nanoTime() - totalStartTime) / 1_000_000
        lastInferenceLatencyMs = totalLatency

        return CascadeEvaluationResult(
            frameSkippedDueToNoChange = false,
            changeScore = changeScore,
            classification = classification,
            detections = detections,
            totalLatencyMs = totalLatency,
            inferenceFailed = spatialResult.inferenceFailed,
            sceneCut = sceneCut,
            scrollMode = scrollModeActive,
            movingBlockMask = if (scrollModeActive) -1L else activeMovingBlockMask,
            modeRefined = modeRefined,
            motionLeadY = if (translated) motionLead(velocityPerMs, totalLatency) else 0f
        )
    }

    /**
     * 3.5.8: during active scrolling only the 3 big squares need immediate follow-ups; once settled
     * into precision mode all 11 squares (including the 8 small high-res squares) finish sweeping.
     */
    val sweepPending: Boolean
        get() = if (scrollModeActive) spatialDetector.bigSweepPending else spatialDetector.sweepPending

    /** 3.5.8: scroll or video motion is latched and must run a settle refinement into small boxes. */
    val scrollRefinePending: Boolean
        get() = scrollModeActive || activeMovingBlockMask != 0L

    /**
     * 3.6.3: milliseconds remaining until the 2.5 s stillness hold ([SCROLL_HOLD_MS]) elapses and
     * big shields refine down into crisp small stacked boxes.
     */
    fun refineDelayMs(nowMs: Long = System.currentTimeMillis()): Long {
        if (!scrollRefinePending) return 0L
        val remaining = SCROLL_HOLD_MS - (nowMs - lastMotionAtMs)
        return (remaining + 20L).coerceIn(20L, SCROLL_HOLD_MS + 20L)
    }

    /** 3.6.0: either unscanned squares remain or a weak box is waiting for its second look. */
    val needsFollowUp: Boolean get() = sweepPending || spatialDetector.pendingConfirmation

    /**
     * Still/reading (>10 static frames): 4 FPS (0 model runs once the 3-square sweep finishes).
     * Settling / battery saver: 10 FPS. Active motion: 15 FPS unless battery saver or low battery
     * without charging. A single changed frame resets the static counter immediately.
     */
    fun computeRecommendedFps(): Int = recommendedFps(
        changeDetector.getConsecutiveStaticFrames(),
        PerformanceMonitor.boostAllowed()
    )

    /**
     * Releases the per-detector resources. From 2.8.0 this does NOT free the ONNX session: it
     * belongs to the process-wide [ModelRuntime], so the next MediaProjectionService start reuses
     * the loaded model instead of re-reading the asset and re-running graph optimization
     * (GEMINI.md §3A). Only [ModelRuntime.shutdown] / [ModelRuntime.invalidate] free it.
     */
    fun close() {
        spatialDetector.close()
        changeDetector.close()
    }
}
