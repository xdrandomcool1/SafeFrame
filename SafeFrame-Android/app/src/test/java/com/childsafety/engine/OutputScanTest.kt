package com.childsafety.engine

import com.childsafety.engine.ai.MaskRules
import com.childsafety.engine.ai.OutputScan
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.random.Random

/**
 * 3.2.1: [OutputScan] gives exactly what the per-anchor absolute reads of 3.2.0's collectLane gave
 * (face score, best class and its score), on random outputs with ties, zeros, negatives and NaN.
 */
class OutputScanTest {

    private val n = 2100
    private val rows = 4 + 18

    private fun output(seed: Int): FloatBuffer {
        val rnd = Random(seed)
        val fb = ByteBuffer.allocateDirect(rows * n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (i in 0 until rows * n) {
            val v = when (rnd.nextInt(20)) {
                0 -> 0f
                1 -> -rnd.nextFloat()
                2 -> Float.NaN
                3 -> 0.5f // ties across classes
                else -> rnd.nextFloat()
            }
            fb.put(i, v)
        }
        return fb
    }

    /** The 3.2.0 collectLane reads, column by column. */
    private fun reference(out: FloatBuffer, face: FloatArray, best: FloatArray, cls: IntArray) {
        for (col in 0 until n) {
            face[col] = max(out.get((4 + 1) * n + col), out.get((4 + 12) * n + col))
            var b = 0f
            var c = -1
            for (k in MaskRules.MASKED_CLASSES) {
                val s = out.get((4 + k) * n + col)
                if (s > b) { b = s; c = k }
            }
            best[col] = b; cls[col] = c
        }
    }

    @Test
    fun sameScoresAsTheColumnReads() {
        val row = FloatArray(n)
        val face = FloatArray(n); val best = FloatArray(n); val cls = IntArray(n)
        val rFace = FloatArray(n); val rBest = FloatArray(n); val rCls = IntArray(n)
        for (seed in 1..20) {
            val out = output(seed)
            reference(out, rFace, rBest, rCls)
            // Stale values from the previous seed must not leak through.
            OutputScan.scan(out, n, 1, 12, MaskRules.MASKED_CLASSES, row, face, best, cls)
            for (i in 0 until n) {
                assertEquals("face $seed/$i", rFace[i].toRawBits(), face[i].toRawBits())
                assertEquals("best $seed/$i", rBest[i].toRawBits(), best[i].toRawBits())
                assertEquals("cls $seed/$i", rCls[i], cls[i])
            }
            assertEquals(0, out.position())
        }
    }

    /** PC-side timing only (JVM, not ART): printed, never asserted. */
    @Test
    fun timingOnThePc() {
        val out = output(7)
        val row = FloatArray(n)
        val face = FloatArray(n); val best = FloatArray(n); val cls = IntArray(n)
        repeat(2000) {
            reference(out, face, best, cls)
            OutputScan.scan(out, n, 1, 12, MaskRules.MASKED_CLASSES, row, face, best, cls)
        }
        val runs = 3000
        var t0 = System.nanoTime()
        repeat(runs) { reference(out, face, best, cls) }
        val ref = (System.nanoTime() - t0) / runs
        t0 = System.nanoTime()
        repeat(runs) { OutputScan.scan(out, n, 1, 12, MaskRules.MASKED_CLASSES, row, face, best, cls) }
        val bulk = (System.nanoTime() - t0) / runs
        println("[OutputScan] PC JVM per tile: column reads ${ref / 1000.0} us, row bulk ${bulk / 1000.0} us")
    }
}
