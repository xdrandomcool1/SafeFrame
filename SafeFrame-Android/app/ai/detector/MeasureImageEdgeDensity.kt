package com.childsafety.engine.ai

import com.childsafety.engine.nativebridge.SafeFrameNative
import kotlin.math.abs

/**
 * Edge density of a box (2.8.0, idea 69): the share of sampled cells that sit on a sharp luma
 * gradient. Text, icons and UI controls are full of them; skin is smooth shading, so its share is
 * low. The detection log of 2026-11-23 (GEMINI.md §11) showed text on Instagram among the false
 * masks, and 99% of those boxes were under 1% of the screen — exactly the size where text lives.
 *
 * A Sobel-style central difference on the integer BT.601 luma ([SkinTone.luma]), 1 pixel apart,
 * evaluated on a [GRID] x [GRID] grid of cell centres. No arrays, no allocation: the 64 cells cost
 * at most 320 pixel reads, far less than one inference.
 *
 * Measured on drawn 40x40 boxes: 2-3 px strokes and text rows give 0.75..1.0, a smooth skin
 * gradient and skin with soft folds give 0.0. A pattern with a 1-pixel period is invisible to a
 * central difference (both neighbours have the same colour); real anti-aliased text on a phone
 * capture is not that fine, and the box has to be small for the rule to apply anyway.
 *
 * The caller clamps the box to the image and passes the same region it gave [SkinTone.ratio], so
 * both measures describe the same pixels.
 */
object EdgeDensity {
    /** Cells per side of the sampling grid (8 x 8 = 64 cells). */
    const val GRID = 8

    /**
     * Gradient magnitude (`|dx| + |dy|` in luma units over one pixel) from which a cell counts as
     * an edge. Anti-aliased text and icon borders jump 60..200 luma between neighbouring pixels;
     * skin shading stays under ~10, so 40 separates them with room on both sides.
     */
    const val THRESHOLD = 40

    /**
     * Share (0..1) of the [GRID] x [GRID] cells of [x0, x1) x [y0, y1) that are on an edge.
     * -1 for an empty box (no information, the caller keeps today's decision), matching
     * [SkinTone.ratio].
     */
    fun ratio(pixels: IntArray, stride: Int, x0: Int, y0: Int, x1: Int, y1: Int): Float {
        if (SafeFrameNative.enabled) {
            // 3.6.0: NaN = the native call failed: Kotlin path.
            val r = SafeFrameNative.nativeEdgeDensity(pixels, stride, x0, y0, x1, y1)
            if (!r.isNaN()) return r
        }
        val w = x1 - x0
        val h = y1 - y0
        if (w <= 0 || h <= 0) return -1f
        // Neighbours stay inside the box: a 1-pixel box has no gradient rather than reading a
        // pixel outside it (that would sample the background).
        val maxX = x1 - 1
        val maxY = y1 - 1
        var edges = 0
        for (j in 0 until GRID) {
            val y = y0 + ((2 * j + 1) * h) / (2 * GRID)
            val up = if (y > y0) y - 1 else y
            val down = if (y < maxY) y + 1 else y
            for (i in 0 until GRID) {
                val x = x0 + ((2 * i + 1) * w) / (2 * GRID)
                val left = if (x > x0) x - 1 else x
                val right = if (x < maxX) x + 1 else x
                val gx = lumaAt(pixels, stride, right, y) - lumaAt(pixels, stride, left, y)
                val gy = lumaAt(pixels, stride, x, down) - lumaAt(pixels, stride, x, up)
                if (abs(gx) + abs(gy) >= THRESHOLD) edges++
            }
        }
        return edges.toFloat() / (GRID * GRID)
    }

    /** Integer BT.601 luma of one ARGB pixel; shared with [SkinTone] so both rules see one scale. */
    private fun lumaAt(pixels: IntArray, stride: Int, x: Int, y: Int): Int {
        val px = pixels[y * stride + x]
        return SkinTone.luma((px shr 16) and 0xFF, (px shr 8) and 0xFF, px and 0xFF)
    }
}
