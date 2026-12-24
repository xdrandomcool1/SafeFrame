package com.childsafety.engine.ai

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max

/**
 * 4.3.5: how much skin-coloured picture each of the 11 squares holds, so the sweep of a changed
 * screen starts where a mask could be needed ([GridScheduler.nextPair]). It only changes the order:
 * every square is still analysed.
 *
 * Samples every 8th pixel of every 8th row. A sample counts when its colour is skin, dark to light,
 * and its brightness differs from the one beside or below it, so a flat cream or brown background
 * does not win.
 *
 * Kill switch: `"skinFirst": 0` in the relay's config.json. No allocation after the first frame of
 * a size.
 */
class SkinFirstOrder {
    companion object {
        const val STEP = 8
        /** Smallest luma step that counts as a difference (one level is dithering). */
        private const val MIN_STEP = 2

        private fun differs(a: Int, b: Int): Boolean = a != b && abs(luma(a) - luma(b)) >= MIN_STEP

        private fun luma(px: Int): Int = SkinTone.luma((px shr 16) and 0xFF, (px shr 8) and 0xFF, px and 0xFF)

        fun isSkinColour(px: Int): Boolean {
            val r = (px shr 16) and 0xFF
            val g = (px shr 8) and 0xFF
            val b = px and 0xFF
            return SkinTone.isChromaticSkin(r, g, b) || SkinTone.isDarkSkin(r, g, b) || SkinTone.isLightSkin(r, g, b)
        }
    }

    /** Reads [width] ARGB pixels of row [y], from column [x], into `out[0 until width]`. */
    fun interface RowReader {
        fun read(x: Int, y: Int, width: Int, out: IntArray)
    }

    /** Skin samples per square, by [GridRegions] number, after [measure]. */
    val counts = IntArray(GridRegions.COUNT)

    private var row = IntArray(0)
    private var above = IntArray(0)
    private var hits = IntArray(0)
    private var width = 0
    private val box = IntArray(4)

    private var bitmap: Bitmap? = null
    private val bitmapRows = RowReader { x, y, w, out -> bitmap!!.getPixels(out, 0, w, x, y, w, 1) }

    /** Measures the screen part `[rx, ry, rw, rh]` of [frame] and fills [counts]. */
    fun measure(frame: Bitmap, rx: Int, ry: Int, rw: Int, rh: Int): IntArray {
        bitmap = frame
        try {
            return measure(bitmapRows, rx, ry, rw, rh)
        } finally {
            bitmap = null
        }
    }

    internal fun measure(rowsOf: RowReader, rx: Int, ry: Int, rw: Int, rh: Int): IntArray {
        val cols = max(1, rw / STEP)
        val rows = max(1, rh / STEP)
        width = rw
        if (row.size < rw) row = IntArray(rw)
        if (above.size < cols) above = IntArray(cols)
        if (hits.size < cols * rows) hits = IntArray(cols * rows)
        hits.fill(0, 0, cols * rows)
        for (j in 0 until rows) {
            rowsOf.read(rx, ry + (j * STEP + STEP / 2).coerceAtMost(rh - 1), rw, row)
            sampleRow(j, cols)
        }
        sum(cols, rows, rx, ry, rw, rh)
        return counts
    }

    /** Marks the samples of the pixels now in [row]; a change downwards marks the sample above. */
    private fun sampleRow(j: Int, cols: Int) {
        for (i in 0 until cols) {
            val px = row[(i * STEP + STEP / 2).coerceAtMost(width - 1)]
            val beside = if (i + 1 < cols) row[((i + 1) * STEP + STEP / 2).coerceAtMost(width - 1)] else px
            if (differs(px, beside) && isSkinColour(px)) hits[j * cols + i] = 1
            if (j > 0 && differs(above[i], px) && isSkinColour(above[i])) hits[(j - 1) * cols + i] = 1
            above[i] = px
        }
    }

    private fun sum(cols: Int, rows: Int, rx: Int, ry: Int, rw: Int, rh: Int) {
        for (region in 0 until GridRegions.COUNT) {
            GridGeometry.bounds(region, rx, ry, rw, rh, box)
            val x0 = (box[0] - rx) / STEP
            val y0 = (box[1] - ry) / STEP
            val x1 = ((box[2] - rx + STEP - 1) / STEP).coerceAtMost(cols)
            val y1 = ((box[3] - ry + STEP - 1) / STEP).coerceAtMost(rows)
            var n = 0
            for (y in y0 until y1) for (x in x0 until x1) n += hits[y * cols + x]
            counts[region] = n
        }
    }
}
