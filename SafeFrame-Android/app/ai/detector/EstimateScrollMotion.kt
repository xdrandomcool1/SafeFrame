package com.childsafety.engine.ai

import android.graphics.Bitmap
import kotlin.math.abs

/**
 * 3.6.2: measures how far the screen content moved as one vertical scroll between two analysed
 * frames (DetectionTuning.motion, kill switch `"motion": 0`).
 *
 * A row profile (mean luma of [COLUMNS] sampled columns per profile row, black samples such as
 * our own plates left out) is compared with the previous frame's by [ScrollEstimator]: a clear,
 * unique best shift is a scroll. Anything else (a video, a page change, a fling faster than a
 * quarter of the screen per frame, a flat screen) measures nothing, and the frame is handled
 * exactly as in 3.6.1.
 *
 * No allocation per frame: the column buffer grows once to the frame height.
 */
class ScrollMotion(val rows: Int = ROWS, private val columns: Int = COLUMNS) {

    private val estimator = ScrollEstimator(rows)
    private val sum = IntArray(rows)
    private val count = IntArray(rows)
    private var column = IntArray(0)
    private var skipTop = IntArray(32)
    private var skipBottom = IntArray(32)
    private var prevAtMs = 0L

    /** Content shift of the last measured frame, frame-normalized (+ = moved down); 0 = none. */
    var lastDy: Float = 0f
        private set

    /** Speed of that shift in frame heights per ms (+ = down); 0 when unknown. */
    var velocityPerMs: Float = 0f
        private set

    fun reset() {
        estimator.reset()
        prevAtMs = 0L
        lastDy = 0f
        velocityPerMs = 0f
    }

    /**
     * Samples [bmp] and compares it with the last measured frame. True when it moved as one scroll.
     * [plateRegions] (normalized l, t, r, b quadruples) are excluded together with dark plate
     * pixels so our own overlays (including labels/watermarks) never bias the vertical shift.
     */
    fun measure(bmp: Bitmap, nowMs: Long, plateRegions: FloatArray? = null): Boolean {
        val w = bmp.width
        val h = bmp.height
        if (h < rows || w < columns) {
            reset()
            return false
        }
        if (column.size < h) column = IntArray(h)
        java.util.Arrays.fill(sum, 0)
        java.util.Arrays.fill(count, 0)
        for (c in 0 until columns) {
            val x = (w * (EDGE + (1f - 2f * EDGE) * (c + 0.5f) / columns)).toInt().coerceIn(0, w - 1)
            val nx = x.toFloat() / w
            var skipCount = 0
            if (plateRegions != null) {
                var k = 0
                while (k + 3 < plateRegions.size) {
                    if (nx >= plateRegions[k] - PLATE_SLACK && nx <= plateRegions[k + 2] + PLATE_SLACK) {
                        if (skipCount >= skipTop.size) {
                            val nextSize = skipTop.size * 2
                            skipTop = skipTop.copyOf(nextSize)
                            skipBottom = skipBottom.copyOf(nextSize)
                        }
                        skipTop[skipCount] = ((plateRegions[k + 1] - PLATE_SLACK) * h).toInt().coerceIn(0, h)
                        skipBottom[skipCount] = ((plateRegions[k + 3] + PLATE_SLACK) * h).toInt().coerceIn(0, h)
                        skipCount++
                    }
                    k += 4
                }
            }
            bmp.getPixels(column, 0, 1, x, 0, 1, h)
            for (y in 0 until h) {
                if (skipCount > 0) {
                    var masked = false
                    for (s in 0 until skipCount) {
                        if (y >= skipTop[s] && y <= skipBottom[s]) {
                            masked = true
                            break
                        }
                    }
                    if (masked) continue
                }
                val p = column[y]
                val v = (((p shr 16) and 0xFF) * 77 + ((p shr 8) and 0xFF) * 150 + (p and 0xFF) * 29) shr 8
                if (v <= SafetyCascadeEngine.PLATE_LUMA) continue
                val ry = y * rows / h
                sum[ry] += v
                count[ry]++
            }
        }
        val profile = estimator.profile
        for (i in 0 until rows) profile[i] = if (count[i] == 0) ScrollEstimator.EMPTY else sum[i] / count[i]
        return measureProfile(nowMs)
    }

    /**
     * Compares [profile] (filled by the caller, e.g. a test) with the previous one. True when it
     * moved as one scroll; [lastDy] and [velocityPerMs] are set.
     */
    fun measureProfile(nowMs: Long): Boolean {
        val shift = estimator.estimate()
        val prevAt = prevAtMs
        prevAtMs = nowMs
        if (shift == 0) {
            lastDy = 0f
            velocityPerMs = 0f
            return false
        }
        // ScrollEstimator: + = content moved up, in profile rows.
        lastDy = -estimator.lastFine / rows
        val dt = nowMs - prevAt
        velocityPerMs = if (prevAt > 0L && dt in 1..MAX_VELOCITY_GAP_MS) lastDy / dt else 0f
        return abs(lastDy) > 0f
    }

    /** Profile of the frame being measured (for [measureProfile]). */
    val profile: IntArray get() = estimator.profile

    companion object {
        /** Profile rows: one row is ~0.4 % of the screen height (~9 px on a 2400 px display). */
        const val ROWS = 256
        /** Sampled columns, spread over the middle 80 % of the width. */
        const val COLUMNS = 16
        private const val EDGE = 0.10f
        /** Slack around active plates so edges/debug text never enter the scroll profile. */
        private const val PLATE_SLACK = 0.008f
        /** Older previous frames give no speed (the shift is still used). */
        const val MAX_VELOCITY_GAP_MS = 400L
    }
}
