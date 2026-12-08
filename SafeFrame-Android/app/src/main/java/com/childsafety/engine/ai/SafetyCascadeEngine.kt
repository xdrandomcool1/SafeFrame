package com.childsafety.engine.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import com.childsafety.engine.metrics.PerformanceMonitor
import com.childsafety.engine.metrics.StageTimes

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

    companion object {
        // Belt-and-braces: even when the change detector reports a static screen, force a
        // full AI scan at this interval so a stuck "unchanged" state can never leave the
        // engine blind indefinitely.
        // 2.8.0: 4 s. A static screen still gets a full rescan, just half as often; the plate
        // persistence and the 10 s box-level dedupe in the relay keep this invisible to the parent.
        private const val FORCED_RESCAN_INTERVAL_MS = 4000L

        // Frame-rate policy (see GEMINI.md section 3C). 2.12.0: the battery temperature no
        // longer gates the boost (the thermal guard was removed; owner decision).
        const val FPS_STILL = 2
        const val FPS_DEFAULT = 5
        const val FPS_MOTION_BOOST = 8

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
        const val PLATE_LUMA = 8

        /** Gap between a plate's edge and its ring, as a share of the frame side. */
        const val RING_GAP = 0.012f

        private fun luma(px: Int): Int =
            (77 * ((px shr 16) and 0xFF) + 150 * ((px shr 8) and 0xFF) + 29 * (px and 0xFF)) shr 8

        /** Share of near-black samples on a 6x6 grid inside the frame-normalized [box]. */
        fun blackShare(bmp: Bitmap, box: RectF): Float {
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

        /** Luma at a frame-normalized point; -1 off the frame or when black. */
        private fun ringSample(bmp: Bitmap, x: Float, y: Float): Int {
            if (x < 0f || y < 0f || x >= 1f || y >= 1f) return -1
            val w = bmp.width
            val h = bmp.height
            val v = luma(bmp.getPixel((x * w).toInt().coerceIn(0, w - 1), (y * h).toInt().coerceIn(0, h - 1)))
            return if (v <= PLATE_LUMA) -1 else v
        }

        /**
         * Index of the plate in [regions] (normalized l, t, r, b quadruples) that holds the centre
         * of [box] (the smallest one if several do), or -1. Pure.
         */
        fun plateFor(regions: FloatArray?, box: RectF): Int {
            if (regions == null) return -1
            val cx = (box.left + box.right) / 2f
            val cy = (box.top + box.bottom) / 2f
            var best = -1
            var bestArea = Float.MAX_VALUE
            var k = 0
            while (k + 3 < regions.size) {
                if (cx >= regions[k] && cx <= regions[k + 2] && cy >= regions[k + 1] && cy <= regions[k + 3]) {
                    val area = (regions[k + 2] - regions[k]) * (regions[k + 3] - regions[k + 1])
                    if (area < bestArea) { bestArea = area; best = k }
                }
                k += 4
            }
            return best
        }

        /**
         * Ring signature of the plate over [box] (PlateMemory.RingSampler): [out] gets the luma of
         * 7 + 7 samples along the top and bottom and 5 + 5 along the sides of the plate grown by
         * [RING_GAP]; -1 for a sample off the frame or black (another plate, a black bar). False
         * when no plate holds the box.
         */
        fun ringSignature(bmp: Bitmap, box: RectF, regions: FloatArray?, out: IntArray): Boolean {
            val k = plateFor(regions, box)
            if (k < 0 || regions == null) return false
            val l = regions[k] - RING_GAP
            val t = regions[k + 1] - RING_GAP
            val r = regions[k + 2] + RING_GAP
            val b = regions[k + 3] + RING_GAP
            var n = 0
            for (i in 0 until 7) {
                if (n + 1 >= out.size) break
                val x = l + (r - l) * (i + 0.5f) / 7f
                out[n++] = ringSample(bmp, x, t)
                out[n++] = ringSample(bmp, x, b)
            }
            for (i in 0 until 5) {
                if (n + 1 >= out.size) break
                val y = t + (b - t) * (i + 0.5f) / 5f
                out[n++] = ringSample(bmp, l, y)
                out[n++] = ringSample(bmp, r, y)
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
        // 3.5.0: on the grid path a strong change makes every part of the screen due again.
        if (changeDetector.lastFrameChangedStrongly) spatialDetector.markScreenChanged()

        // 2.18.3: a weak box waiting for its second look gets it on the next frame, not after the
        // forced rescan (on a still screen the cached result would otherwise hide it for 4 s).
        // 3.5.0: likewise while the grid has not yet looked at every part of a changed screen
        // (one region per slot: a still screen would otherwise get one region every 4 s).
        if (!changeDetector.lastFrameChangedStrongly && !spatialDetector.pendingConfirmation &&
            !spatialDetector.sweepPending
        ) {
            val nowMs = System.currentTimeMillis()
            if (nowMs - lastRealScanTimestampMs < FORCED_RESCAN_INTERVAL_MS) {
                // Short-circuit: The screen hasn't changed, return cached results instantly
                return CascadeEvaluationResult(
                    frameSkippedDueToNoChange = true,
                    changeScore = changeScore,
                    classification = lastClassification,
                    detections = lastDetections,
                    totalLatencyMs = 0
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
                totalLatencyMs = (System.nanoTime() - totalStartTime) / 1_000_000
            )
        }

        // TIER 2: Fast On-Device AI Spatial Detection (NudeNet YOLOv8, ~25ms latency)
        val spatialResult = spatialDetector.detect(frameBitmap, mapping)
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
                val sceneCut = changeDetector.lastChangedShare >= PlateMemory.SCENE_CUT_SHARE
                sampleFrame = frameBitmap
                try {
                    memory.merge(
                        spatialResult.detections, System.currentTimeMillis(), sceneCut,
                        holdMaxMs = tuning.holdMaxMs, ringTolerance = tuning.ringTolerance,
                        ring = ringSampler, blackShare = blackSampler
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
            inferenceFailed = spatialResult.inferenceFailed
        )
    }

    /**
     * Still/reading (>10 static frames, ~2 s): 2 FPS. Settling: 5 FPS. Real motion: 5 FPS,
     * boosted to 8 FPS unless the battery is low and not charging or battery saver is on
     * (2.12.0: the battery temperature no longer gates it). A single changed frame resets the
     * static counter, so the next frame is already back at the higher rate.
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
    }
}
