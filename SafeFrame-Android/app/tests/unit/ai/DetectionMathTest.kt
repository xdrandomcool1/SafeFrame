package com.childsafety.engine

import com.childsafety.engine.ai.ChangeDetector
import com.childsafety.engine.ai.DetectionMath
import com.childsafety.engine.ai.LetterboxGeometry
import com.childsafety.engine.ai.SafetyCascadeEngine
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DetectionMathTest {

    @Test
    fun letterboxPortraitIsPaddedHorizontally() {
        // 540x1200 half-res capture of a 1080x2400 screen
        val g = LetterboxGeometry(540, 1200, 320)
        assertEquals(320, g.drawHeight)
        assertEquals(144, g.drawWidth)
        assertEquals(88, g.padX)
        assertEquals(0, g.padY)
        // Content edges map to 0 and 1, padding clamps
        assertEquals(0f, g.toNormX(88f), 1e-6f)
        assertEquals(1f, g.toNormX(232f), 1e-6f)
        assertEquals(0.5f, g.toNormX(160f), 1e-6f)
        assertEquals(0f, g.toNormX(10f), 0f)
        assertEquals(1f, g.toNormY(400f), 0f)
    }

    @Test
    fun letterboxLandscapeIsPaddedVertically() {
        val g = LetterboxGeometry(1200, 540, 320)
        assertEquals(320, g.drawWidth)
        assertEquals(144, g.drawHeight)
        assertEquals(0, g.padX)
        assertEquals(88, g.padY)
        assertTrue(g.matches(1200, 540))
        assertFalse(g.matches(540, 1200))
    }

    @Test
    fun iouBasics() {
        assertEquals(1f, DetectionMath.iou(0f, 0f, 1f, 1f, 0f, 0f, 1f, 1f), 1e-6f)
        assertEquals(0f, DetectionMath.iou(0f, 0f, 1f, 1f, 2f, 2f, 3f, 3f), 0f)
        // Half overlap: inter 0.5, union 1.5
        assertEquals(1f / 3f, DetectionMath.iou(0f, 0f, 1f, 1f, 0.5f, 0f, 1.5f, 1f), 1e-6f)
        // Degenerate boxes never divide by zero
        assertEquals(0f, DetectionMath.iou(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f), 0f)
    }

    @Test
    fun nmsKeepsHighestAndDropsOverlaps() {
        val score = floatArrayOf(0.4f, 0.9f, 0.85f, 0.6f)
        val l = floatArrayOf(0.0f, 0.0f, 0.02f, 0.6f)
        val t = floatArrayOf(0.0f, 0.0f, 0.02f, 0.6f)
        val r = floatArrayOf(0.3f, 0.3f, 0.32f, 0.9f)
        val b = floatArrayOf(0.3f, 0.3f, 0.32f, 0.9f)
        val order = IntArray(4)
        val keep = IntArray(4)
        val kept = DetectionMath.greedyNms(score, l, t, r, b, 4, 0.45f, order, keep, 4)
        // 1 (0.9) wins its cluster, 2 and 0 are suppressed, 3 is separate
        assertEquals(2, kept)
        assertArrayEquals(intArrayOf(1, 3), keep.copyOf(kept))
    }

    @Test
    fun nmsRespectsMaxKeep() {
        val n = 5
        val score = FloatArray(n) { 1f - it * 0.1f }
        val l = FloatArray(n) { it * 0.2f }
        val t = FloatArray(n) { 0f }
        val r = FloatArray(n) { it * 0.2f + 0.1f }
        val b = FloatArray(n) { 0.1f }
        val keep = IntArray(n)
        assertEquals(3, DetectionMath.greedyNms(score, l, t, r, b, n, 0.45f, IntArray(n), keep, 3))
        assertArrayEquals(intArrayOf(0, 1, 2), keep.copyOf(3))
    }

    @Test
    fun changeDetectorFlagsLocalizedChange() {
        val w = 64
        val h = 36
        val detector = ChangeDetector(lowResWidth = w, lowResHeight = h, changeThreshold = 0.8f)
        val frame = IntArray(w * h) { 0xFF808080.toInt() }

        assertTrue(detector.evaluatePixels(frame.copyOf())) // first frame always forces analysis
        assertFalse("no baseline means no broad scroll", detector.lastFrameBroadScroll)
        assertEquals(0f, detector.lastChangedShare, 0f)
        assertEquals(0f, detector.lastStrongChangedShare, 0f)
        assertEquals(0, detector.lastStrongChangedRows)
        assertEquals(0L, detector.lastStrongBlockMask)
        assertFalse(detector.evaluatePixels(frame.copyOf()))
        assertEquals(1, detector.getConsecutiveStaticFrames())

        // Change one 8x4 corner block only: global mean barely moves, the block must trigger
        val changed = frame.copyOf()
        for (y in 0 until 4) for (x in 0 until 8) changed[y * w + x] = 0xFFFFFFFF.toInt()
        assertTrue(detector.evaluatePixels(changed))
        assertTrue(detector.lastScore > 50f)
        assertEquals(0, detector.getConsecutiveStaticFrames())
    }

    @Test
    fun secondGenuinelyBroadFrameStillFlagsMotion() {
        val w = 64
        val h = 36
        val detector = ChangeDetector(lowResWidth = w, lowResHeight = h, changeThreshold = 0.8f)
        val first = IntArray(w * h) { 0xFF808080.toInt() }
        val second = IntArray(w * h) { 0xFFFFFFFF.toInt() }
        assertTrue(detector.evaluatePixels(first))
        assertFalse(detector.lastFrameBroadScroll)
        assertTrue(detector.evaluatePixels(second))
        assertTrue(detector.lastFrameBroadScroll)
        assertTrue(detector.lastChangedShare > 0f)
        assertTrue(detector.lastStrongChangedShare > 0f)
    }

    @Test
    fun fpsPolicyBoostsOnMotion() {
        // Still/reading
        assertEquals(4, SafetyCascadeEngine.recommendedFps(11))
        // Settling
        assertEquals(10, SafetyCascadeEngine.recommendedFps(5))
        // Motion: always boosts — 2.12.0 removed the battery-temperature gate
        assertEquals(15, SafetyCascadeEngine.recommendedFps(0))
        // Battery saver / low battery keeps the default rate
        assertEquals(10, SafetyCascadeEngine.recommendedFps(0, boostAllowed = false))
    }
}
