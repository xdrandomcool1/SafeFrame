package com.childsafety.engine.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF
import com.childsafety.engine.metrics.PerformanceMonitor

/**
 * Master AI Cascade Engine orchestrating Tier 0, Tier 1, and Tier 2 models.
 * Implements aggressive short-circuit evaluation for extreme energy efficiency.
 */
class SafetyCascadeEngine(
    context: Context,
    val changeDetector: ChangeDetector = ChangeDetector(),
    val spatialDetector: PreciseSpatialDetector = PreciseSpatialDetector(context)
) {
    private var lastInferenceLatencyMs: Long = 5L

    private var lastDetections: List<DetectedObject> = emptyList()
    private var lastClassification: ClassificationResult = ClassificationResult(
        emptyMap(), 0f, com.childsafety.engine.policy.SafetyCategory.SAFE, false, 0
    )
    private var lastRealScanTimestampMs = 0L

    /** Content crop against letterbox bars, on the change detector's low-res grid (2.6.0). */
    private val crop = ContentCrop(changeDetector.lowResWidth, changeDetector.lowResHeight)
    private val cropRect = Rect()

    /** Masked boxes kept while our own plate hides them from the capture (2.6.0). */
    val memory = PlateMemory()
    /** Scroll position (capture px, content moved down) the memory boxes are aligned to. */
    private var memoryScrollPx = 0
    /** Scroll position of the last analysed frame (scene-cut test). */
    private var lastAnalysedScrollPx = 0

    companion object {
        // Belt-and-braces: even when the change detector reports a static screen, force a
        // full AI scan at this interval so a stuck "unchanged" state can never leave the
        // engine blind indefinitely.
        private const val FORCED_RESCAN_INTERVAL_MS = 2000L

        // Frame-rate policy (see GEMINI.md section 3C)
        const val FPS_STILL = 2
        const val FPS_DEFAULT = 5
        const val FPS_MOTION_BOOST = 8
        // Motion boost is only allowed while the battery is at or below this temperature
        const val BOOST_MAX_BATTERY_TEMP_C = 35f

        fun recommendedFps(consecutiveStaticFrames: Int, batteryTempC: Float, thermalHeadroom: Float = Float.NaN): Int = when {
            consecutiveStaticFrames > 10 -> FPS_STILL
            consecutiveStaticFrames > 3 -> FPS_DEFAULT
            // Android forecasts heat (2.6.0): no boost while the headroom is not comfortably low.
            !thermalHeadroom.isNaN() && thermalHeadroom >= ThermalGuard.COOL_HEADROOM -> FPS_DEFAULT
            // Unknown temperature (0 before the first sample) never boosts
            batteryTempC in 1f..BOOST_MAX_BATTERY_TEMP_C -> FPS_MOTION_BOOST
            else -> FPS_DEFAULT
        }

        /** A sample this dark is our black plate (or a black bar), not content. */
        const val PLATE_LUMA = 8

        /** Share of near-black samples on a 6x6 grid inside the frame-normalized [box]. */
        fun blackShare(bmp: Bitmap, box: RectF): Float {
            val w = bmp.width
            val h = bmp.height
            val x0 = (box.left * w).toInt().coerceIn(0, w - 1)
            val x1 = (box.right * w).toInt().coerceIn(x0 + 1, w)
            val y0 = (box.top * h).toInt().coerceIn(0, h - 1)
            val y1 = (box.bottom * h).toInt().coerceIn(y0 + 1, h)
            var black = 0
            for (j in 0 until 6) {
                val y = y0 + ((2 * j + 1) * (y1 - y0)) / 12
                for (i in 0 until 6) {
                    val px = bmp.getPixel(x0 + ((2 * i + 1) * (x1 - x0)) / 12, y)
                    val luma = (77 * ((px shr 16) and 0xFF) + 150 * ((px shr 8) and 0xFF) + 29 * (px and 0xFF)) shr 8
                    if (luma <= PLATE_LUMA) black++
                }
            }
            return black / 36f
        }
    }

    /** Loads the model and runs warm-up inferences. Call once off the main thread. */
    fun warmUp(): Boolean {
        val ok = spatialDetector.ensureLoaded()
        val provider = if (spatialDetector.activeProvider == EngineChoice.Provider.XNNPACK) " · XNNPACK" else ""
        PerformanceMonitor.setActiveModel(spatialDetector.activeModelName + provider)
        return ok
    }

    /** Forget everything tied to the screen content (another app came to the front). */
    fun resetContent() {
        memory.clear()
        spatialDetector.invalidateTiles()
        crop.reset()
        changeDetector.reset()
    }

    /**
     * Evaluates a frame through the fast AI cascade. [scrollPx] is the content's scroll position
     * when the frame was captured (capture px, content moved down; ScrollEstimator), so the plate
     * memory follows the content.
     */
    fun processFrame(frameBitmap: Bitmap, scrollPx: Int = 0): CascadeEvaluationResult {
        val totalStartTime = System.nanoTime()

        // Plate memory follows the content to where it was on this frame.
        if (scrollPx != memoryScrollPx) {
            memory.shift((scrollPx - memoryScrollPx).toFloat() / frameBitmap.height)
            memoryScrollPx = scrollPx
        }

        // TIER 0: Temporal Change Tracking for metrics and adaptive FPS (< 0.2 ms)
        val hasChanged = changeDetector.hasChanged(frameBitmap)
        val changeScore = changeDetector.lastScore
        val nowMs = System.currentTimeMillis()
        val forcedDue = nowMs - lastRealScanTimestampMs >= FORCED_RESCAN_INTERVAL_MS

        if (!hasChanged) {
            if (!forcedDue) {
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

        // A scene cut (most of the screen new, not a scroll) ends the plate memory.
        val scrolled = kotlin.math.abs(scrollPx - lastAnalysedScrollPx) >= 4
        val sceneCut = !scrolled && changeDetector.changedShare >= PlateMemory.SCENE_CUT_SHARE
        lastAnalysedScrollPx = scrollPx
        val tuning = DetectionTuning.current

        // No skin on a colourful frame: no mask could survive the skin rule (SkinGate).
        if (!forcedDue && SkinGate.skip(changeDetector.skinShare, changeDetector.grayShare)) {
            // The change detector now compares against this frame, not the one the tiles were
            // analysed on: a tile that changed here must not look unchanged next time.
            spatialDetector.invalidateTiles()
            val held = memory.merge(emptyList(), nowMs, sceneCut, tuning.confirmFrames) { blackShare(frameBitmap, it) }
            lastDetections = held
            return CascadeEvaluationResult(
                changeScore = changeScore,
                classification = classify(held, 0),
                detections = held,
                totalLatencyMs = (System.nanoTime() - totalStartTime) / 1_000_000,
                frameSkippedNoSkin = true
            )
        }

        // Letterbox bars: analyse only the content (ContentCrop).
        crop.update(changeDetector.rowMaxLuma, changeDetector.colMaxLuma)
        val region = if (crop.isFull) null else {
            val w = frameBitmap.width
            val h = frameBitmap.height
            cropRect.set(
                crop.left * w / changeDetector.lowResWidth, crop.top * h / changeDetector.lowResHeight,
                crop.right * w / changeDetector.lowResWidth, crop.bottom * h / changeDetector.lowResHeight
            )
            cropRect
        }

        // TIER 2: Fast On-Device AI Spatial Detection (NudeNet YOLOv8, ~25ms latency)
        val spatialResult = spatialDetector.detect(frameBitmap, region, if (forcedDue) null else changeDetector)

        // Fail-closed: on inference failure do NOT overwrite the last good detections,
        // so the policy layer keeps masking instead of treating the frame as clean.
        val detections = if (spatialResult.inferenceFailed) spatialResult.detections
        else memory.merge(spatialResult.detections, nowMs, sceneCut, tuning.confirmFrames) { blackShare(frameBitmap, it) }
        val classification = classify(detections, spatialResult.latencyMs)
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

    private fun classify(detections: List<DetectedObject>, latencyMs: Long): ClassificationResult {
        val maxSuspicious = detections.maxByOrNull { it.confidence }
        return ClassificationResult(
            categoryProbabilities = detections.associate { it.category to it.confidence },
            maxSuspiciousProbability = maxSuspicious?.confidence ?: 0f,
            primaryCategory = maxSuspicious?.category ?: com.childsafety.engine.policy.SafetyCategory.SAFE,
            requiresDeepScan = detections.isNotEmpty(),
            latencyMs = latencyMs
        )
    }

    /**
     * Still/reading (>10 static frames, ~2 s): 2 FPS. Settling: 5 FPS. Real motion: 5 FPS,
     * boosted to 8 FPS only while the battery stays at or below 35 °C. A single changed frame
     * resets the static counter, so the next frame is already back at the higher rate.
     */
    fun computeRecommendedFps(): Int = PerformanceMonitor.metrics.value.let {
        recommendedFps(changeDetector.getConsecutiveStaticFrames(), it.batteryTempC, it.thermalHeadroom)
    }

    fun close() {
        spatialDetector.close()
    }
}
