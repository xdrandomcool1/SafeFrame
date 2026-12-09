package com.childsafety.engine.ai

import java.nio.FloatBuffer
import kotlin.math.max

/**
 * 3.2.1: the per-anchor scores `PreciseSpatialDetector.collectLane` needs, read from the model's
 * output row by row.
 *
 * Until 3.2.0 the two collect passes read every score with an absolute `FloatBuffer.get(index)`
 * on the direct output buffer, anchor by anchor: 2 face scores and 7 class scores per anchor,
 * 18 900 bounds-checked native-memory loads per tile, each class row visited 2 100 times with a
 * stride of 8 400 bytes. Here each needed row (2 face rows, the [MaskRules.MASKED_CLASSES] rows) is
 * copied with one bulk `get(float[], off, len)` (a memory copy) into a lane-owned heap array and
 * reduced there in order.
 *
 * The result is the same: the face score is `max` of the two face rows, and the best class is the
 * first of [classes] with the strictly highest score over 0 (the column loop's `s > best` from 0f,
 * class order kept), so ties, zeros and NaN go exactly as before (OutputScanTest). Nothing is
 * allocated: the arrays are the caller's (one set per lane). [out]'s position is used for the bulk
 * gets and set back to 0; the caller holds the lane lock, so nothing else reads it then.
 */
internal object OutputScan {

    /**
     * Fills, for the [n] anchors of a `[4 + classes] x n` output in [out]: [faceBest] with the
     * higher of the rows `4 + faceA` and `4 + faceB`, [best] / [bestCls] with the best of
     * [classes] (score 0 and class -1 when none is over 0). [row] is scratch of at least [n].
     */
    fun scan(
        out: FloatBuffer, n: Int, faceA: Int, faceB: Int, classes: IntArray,
        row: FloatArray, faceBest: FloatArray, best: FloatArray, bestCls: IntArray
    ) {
        readRow(out, 4 + faceA, n, faceBest)
        readRow(out, 4 + faceB, n, row)
        for (i in 0 until n) faceBest[i] = max(faceBest[i], row[i])

        java.util.Arrays.fill(best, 0, n, 0f)
        java.util.Arrays.fill(bestCls, 0, n, -1)
        for (c in classes) {
            readRow(out, 4 + c, n, row)
            for (i in 0 until n) {
                val s = row[i]
                if (s > best[i]) { best[i] = s; bestCls[i] = c }
            }
        }
        out.position(0)
    }

    private fun readRow(out: FloatBuffer, r: Int, n: Int, dst: FloatArray) {
        out.position(r * n)
        out.get(dst, 0, n)
    }
}
