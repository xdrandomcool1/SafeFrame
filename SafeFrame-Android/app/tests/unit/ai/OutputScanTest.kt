package com.childsafety.engine.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.random.Random

/** [OutputScan] must be bit-identical to the fallback's former anchor-by-anchor direct reads. */
class OutputScanTest {
    private val n = ModelRuntime.NUM_ANCHORS
    private val rows = ModelRuntime.NUM_CHANNELS

    private fun output(seed: Int): FloatBuffer {
        val random = Random(seed)
        val out = ByteBuffer.allocateDirect(rows * n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (i in 0 until rows * n) {
            val value = when (random.nextInt(24)) {
                0 -> 0f
                1 -> -random.nextFloat()
                2 -> Float.NaN
                3 -> 0.5f // ties within one row and across classes
                4 -> Float.POSITIVE_INFINITY
                else -> random.nextFloat()
            }
            out.put(i, value)
        }
        return out
    }

    private fun referenceFaces(out: FloatBuffer, best: FloatArray) {
        for (col in 0 until n) {
            best[col] = max(out.get((4 + 1) * n + col), out.get((4 + 12) * n + col))
        }
    }

    private fun referenceClasses(out: FloatBuffer, best: FloatArray, bestClass: IntArray) {
        for (col in 0 until n) {
            var bestScore = 0f
            var cls = -1
            for (c in MaskRules.DETECTED_CLASSES) {
                val score = out.get((4 + c) * n + col)
                if (score > bestScore) {
                    bestScore = score
                    cls = c
                }
            }
            best[col] = bestScore
            bestClass[col] = cls
        }
    }

    @Test
    fun faceAndClassScoresMatchTheColumnReadsBitForBit() {
        val row = FloatArray(n)
        val best = FloatArray(n)
        val bestClass = IntArray(n)
        val expectedFace = FloatArray(n)
        val expectedBest = FloatArray(n)
        val expectedClass = IntArray(n)

        for (seed in 1..12) {
            val out = output(seed)
            referenceFaces(out, expectedFace)
            referenceClasses(out, expectedBest, expectedClass)

            // Deliberately dirty every scratch array: no value may leak from the previous tile.
            row.fill(99f)
            best.fill(99f)
            bestClass.fill(99)
            OutputScan.scanFaces(out, n, 1, 12, row, best)
            assertEquals("face buffer position seed=$seed", 0, out.position())
            for (i in 0 until n) {
                assertEquals("face seed=$seed anchor=$i", expectedFace[i].toRawBits(), best[i].toRawBits())
            }

            row.fill(99f)
            best.fill(99f)
            bestClass.fill(99)
            OutputScan.scanClasses(out, n, MaskRules.DETECTED_CLASSES, row, best, bestClass)
            assertEquals("class buffer position seed=$seed", 0, out.position())
            for (i in 0 until n) {
                assertEquals("score seed=$seed anchor=$i", expectedBest[i].toRawBits(), best[i].toRawBits())
                assertEquals("class seed=$seed anchor=$i", expectedClass[i], bestClass[i])
            }
        }
    }

    @Test
    fun classOrderTiesAndEmptyScoresArePreserved() {
        val anchors = 4
        val classes = intArrayOf(0, 2, 3)
        val out = ByteBuffer.allocateDirect(rows * anchors * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        // Anchor 0: class 0 wins a tie because it comes first. Anchor 1: class 2 is strictly higher.
        out.put((4 + 0) * anchors + 0, 0.5f)
        out.put((4 + 2) * anchors + 0, 0.5f)
        out.put((4 + 0) * anchors + 1, 0.6f)
        out.put((4 + 2) * anchors + 1, 0.7f)
        // Anchor 2: NaN never beats the initial zero; a later real score still can.
        out.put((4 + 0) * anchors + 2, Float.NaN)
        out.put((4 + 3) * anchors + 2, 0.4f)
        // Anchor 3 has negative zero / negative scores only: the initial positive zero never loses
        // a strict `>` comparison, so the result is positive zero and class -1, bit for bit.
        out.put((4 + classes[0]) * anchors + 3, -0.0f)
        out.put((4 + classes[1]) * anchors + 3, -1f)
        out.put((4 + classes[2]) * anchors + 3, -0.0f)

        val best = FloatArray(anchors) { 99f }
        val bestClass = IntArray(anchors) { 99 }
        OutputScan.scanClasses(out, anchors, classes, FloatArray(anchors), best, bestClass)

        assertEquals(0.5f, best[0], 0f)
        assertEquals(0, bestClass[0])
        assertEquals(0.7f, best[1], 0f)
        assertEquals(2, bestClass[1])
        assertEquals(0.4f, best[2], 0f)
        assertEquals(3, bestClass[2])
        assertEquals(0f.toRawBits(), best[3].toRawBits())
        assertEquals(-1, bestClass[3])
        assertEquals(0, out.position())
    }

    @Test
    fun faceMaxPreservesSignedZeroRawBits() {
        val anchors = 3
        val out = ByteBuffer.allocateDirect(rows * anchors * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        // max(-0, -0) = -0; max(-0, +0) = +0 regardless of operand order.
        out.put((4 + 1) * anchors + 0, -0.0f)
        out.put((4 + 12) * anchors + 0, -0.0f)
        out.put((4 + 1) * anchors + 1, -0.0f)
        out.put((4 + 12) * anchors + 1, 0.0f)
        out.put((4 + 1) * anchors + 2, 0.0f)
        out.put((4 + 12) * anchors + 2, -0.0f)

        val best = FloatArray(anchors)
        OutputScan.scanFaces(out, anchors, 1, 12, FloatArray(anchors), best)

        assertEquals((-0.0f).toRawBits(), best[0].toRawBits())
        assertEquals(0.0f.toRawBits(), best[1].toRawBits())
        assertEquals(0.0f.toRawBits(), best[2].toRawBits())
    }

    @Test
    fun scansAllocateNothingOnTheHotPath() {
        val bean = try {
            Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)
        } catch (_: Throwable) { return }
        val api = try { Class.forName("com.sun.management.ThreadMXBean") } catch (_: Throwable) { return }
        if (!api.isInstance(bean)) return
        if (api.getMethod("isThreadAllocatedMemorySupported").invoke(bean) != true) return
        api.getMethod("setThreadAllocatedMemoryEnabled", java.lang.Boolean.TYPE).invoke(bean, true)
        val allocated = api.getMethod("getThreadAllocatedBytes", java.lang.Long.TYPE)

        val out = output(99)
        val row = FloatArray(n)
        val best = FloatArray(n)
        val bestClass = IntArray(n)
        repeat(50) {
            OutputScan.scanFaces(out, n, 1, 12, row, best)
            OutputScan.scanClasses(out, n, MaskRules.DETECTED_CLASSES, row, best, bestClass)
        }
        val id = Thread.currentThread().id
        val before = allocated.invoke(bean, id) as Long
        repeat(1_000) {
            OutputScan.scanFaces(out, n, 1, 12, row, best)
            OutputScan.scanClasses(out, n, MaskRules.DETECTED_CLASSES, row, best, bestClass)
        }
        val after = allocated.invoke(bean, id) as Long
        assertTrue("allocated ${after - before} bytes", after - before < 4_096L)
    }
}
