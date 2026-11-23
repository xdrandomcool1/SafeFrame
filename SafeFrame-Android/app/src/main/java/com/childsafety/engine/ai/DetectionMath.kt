package com.childsafety.engine.ai

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Fixed square letterbox geometry: the source frame is scaled uniformly to fit
 * [size]x[size] and centered, the remainder is padding.
 * Pure arithmetic so it is unit-testable without Android stubs.
 */
class LetterboxGeometry(val srcWidth: Int, val srcHeight: Int, val size: Int) {
    val drawWidth: Int
    val drawHeight: Int
    val padX: Int
    val padY: Int

    init {
        val scale = min(size.toFloat() / srcWidth, size.toFloat() / srcHeight)
        drawWidth = (srcWidth * scale).roundToInt().coerceIn(1, size)
        drawHeight = (srcHeight * scale).roundToInt().coerceIn(1, size)
        padX = (size - drawWidth) / 2
        padY = (size - drawHeight) / 2
    }

    /** Model-space x (pixels in the letterboxed input) to source-normalized [0..1]. */
    fun toNormX(modelX: Float): Float = ((modelX - padX) / drawWidth).coerceIn(0f, 1f)

    /** Model-space y (pixels in the letterboxed input) to source-normalized [0..1]. */
    fun toNormY(modelY: Float): Float = ((modelY - padY) / drawHeight).coerceIn(0f, 1f)

    fun matches(w: Int, h: Int): Boolean = w == srcWidth && h == srcHeight
}

/**
 * A phone screen is about 9:20: letterboxed whole into 320x320 the content is only ~144 px wide.
 * A frame whose long side is at least [MIN_ASPECT] times the short one is analysed as two
 * overlapping tiles along the long side, each [TILE_SPAN] of it (10% overlap so nothing is cut
 * in half at the seam), so each model input gets ~262 px instead of ~144. Pure arithmetic.
 */
object FrameTiling {
    const val MIN_ASPECT = 1.4f
    const val TILE_SPAN = 0.55f

    fun tileCount(width: Int, height: Int): Int {
        val long = max(width, height).toFloat()
        val short = min(width, height).toFloat().coerceAtLeast(1f)
        return if (long / short >= MIN_ASPECT) 2 else 1
    }

    /** Tile length in pixels along the long side (both tiles share it, so the geometry is reused). */
    fun tileLength(longSide: Int): Int = (longSide * TILE_SPAN).roundToInt().coerceIn(1, longSide)
}

/**
 * Allocation-free box math on primitive arrays for the detector hot path.
 */
object DetectionMath {

    fun iou(
        l1: Float, t1: Float, r1: Float, b1: Float,
        l2: Float, t2: Float, r2: Float, b2: Float
    ): Float {
        val inter = max(0f, min(r1, r2) - max(l1, l2)) * max(0f, min(b1, b2) - max(t1, t2))
        val union = max(0f, r1 - l1) * max(0f, b1 - t1) + max(0f, r2 - l2) * max(0f, b2 - t2) - inter
        return if (union <= 0f) 0f else inter / union
    }

    /**
     * Greedy NMS over the first [count] candidates. Writes surviving indices into [keepOut]
     * ordered by descending score and returns how many were kept (at most [maxKeep]).
     * [order] is caller-owned scratch of at least [count] entries.
     */
    fun greedyNms(
        score: FloatArray, l: FloatArray, t: FloatArray, r: FloatArray, b: FloatArray,
        count: Int, iouThreshold: Float, order: IntArray, keepOut: IntArray, maxKeep: Int
    ): Int {
        // Insertion sort by score: candidate counts are small (typically < 50).
        for (i in 0 until count) {
            var j = i
            while (j > 0 && score[order[j - 1]] < score[i]) {
                order[j] = order[j - 1]
                j--
            }
            order[j] = i
        }

        var kept = 0
        for (oi in 0 until count) {
            val c = order[oi]
            var suppressed = false
            for (k in 0 until kept) {
                val s = keepOut[k]
                if (iou(l[s], t[s], r[s], b[s], l[c], t[c], r[c], b[c]) > iouThreshold) {
                    suppressed = true
                    break
                }
            }
            if (!suppressed) {
                keepOut[kept++] = c
                if (kept >= maxKeep) break
            }
        }
        return kept
    }
}
