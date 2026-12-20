package com.childsafety.engine.ai

import java.nio.FloatBuffer
import kotlin.math.max

/**
 * Bulk reads of the model score rows used by the Kotlin fallback in
 * [PreciseSpatialDetector.collectLane].
 *
 * The fallback used one absolute direct-[FloatBuffer] get per anchor and class. Besides the bounds
 * checks, that visits every class row with a large stride, which is comparatively expensive on
 * older ART devices. Here each needed row is copied with one bulk get into lane-owned scratch and
 * reduced in anchor order. The native Rust collector is untouched and still runs first.
 *
 * The results are bit-identical to the column reads: faces use [max] of the two rows; classes keep
 * the first strictly highest score over 0 in [classes] order. Ties, zeroes, negatives and NaN thus
 * behave exactly as before. Nothing is allocated by either scan; [out]'s position is restored to 0.
 */
internal object OutputScan {

    /** Fills [best] with the higher of output rows `4 + faceA` and `4 + faceB` for every anchor. */
    fun scanFaces(
        out: FloatBuffer,
        n: Int,
        faceA: Int,
        faceB: Int,
        row: FloatArray,
        best: FloatArray
    ) {
        readRow(out, 4 + faceA, n, best)
        readRow(out, 4 + faceB, n, row)
        for (i in 0 until n) best[i] = max(best[i], row[i])
        out.position(0)
    }

    /**
     * Fills [best] / [bestClass] with the best of output rows `4 + classes` for every anchor.
     * [bestClass] is -1 when no class score is over 0. Scratch arrays are completely overwritten,
     * so values from an earlier tile cannot leak into this one.
     */
    fun scanClasses(
        out: FloatBuffer,
        n: Int,
        classes: IntArray,
        row: FloatArray,
        best: FloatArray,
        bestClass: IntArray
    ) {
        java.util.Arrays.fill(best, 0, n, 0f)
        java.util.Arrays.fill(bestClass, 0, n, -1)
        for (c in classes) {
            readRow(out, 4 + c, n, row)
            for (i in 0 until n) {
                val score = row[i]
                if (score > best[i]) {
                    best[i] = score
                    bestClass[i] = c
                }
            }
        }
        out.position(0)
    }

    private fun readRow(out: FloatBuffer, rowIndex: Int, n: Int, dst: FloatArray) {
        out.position(rowIndex * n)
        out.get(dst, 0, n)
    }
}
