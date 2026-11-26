package com.childsafety.engine

import com.childsafety.engine.ai.BoxSmoothing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Box smoothing (2.10.0): the mask box follows the detection instead of snapping every frame, and a
 * cut (a new app, a scroll jump) resets instead of gliding across the screen.
 *
 * Every test settles a class first with [settle], so the assertions never depend on what a
 * smoother's very first call does with an empty state — only on the steady-state behaviour.
 */
class BoxSmoothingTest {

    private val alpha = 0.35f

    private fun smoother() = BoxSmoothing(alpha = alpha)

    /** Feeds the same box enough times to converge (0.65^60 is far below a pixel). */
    private fun settle(s: BoxSmoothing, cls: Int, l: Float, t: Float, r: Float, b: Float): FloatArray {
        val out = FloatArray(4)
        repeat(60) { s.smooth(cls, l, t, r, b, out) }
        return out
    }

    @Test
    fun aSteadyBoxConvergesToItself() {
        val s = smoother()
        val out = settle(s, 16, 0.10f, 0.20f, 0.30f, 0.40f)
        assertEquals(0.10f, out[0], 1e-4f)
        assertEquals(0.20f, out[1], 1e-4f)
        assertEquals(0.30f, out[2], 1e-4f)
        assertEquals(0.40f, out[3], 1e-4f)
        // One more frame of the same box changes nothing.
        s.smooth(16, 0.10f, 0.20f, 0.30f, 0.40f, out)
        assertEquals(0.10f, out[0], 1e-4f)
    }

    @Test
    fun aMovingBoxMovesPartially() {
        val s = smoother()
        settle(s, 16, 0.10f, 0.10f, 0.30f, 0.30f)
        val out = FloatArray(4)
        // A small move (well under the reset threshold): the box glides.
        s.smooth(16, 0.16f, 0.12f, 0.36f, 0.32f, out)
        assertTrue("left ${out[0]} must stay between 0.10 and 0.16", out[0] > 0.10f && out[0] < 0.16f)
        assertTrue("top ${out[1]} must stay between 0.10 and 0.12", out[1] > 0.10f && out[1] < 0.12f)
        assertTrue("right ${out[2]} must stay between 0.30 and 0.36", out[2] > 0.30f && out[2] < 0.36f)
        assertTrue("bottom ${out[3]} must stay between 0.30 and 0.32", out[3] > 0.30f && out[3] < 0.32f)
    }

    @Test
    fun aJumpAcrossTheScreenResetsInsteadOfGliding() {
        val s = smoother()
        settle(s, 16, 0.05f, 0.05f, 0.25f, 0.25f)
        val out = FloatArray(4)
        // 60% of the screen in one frame: a cut, not motion.
        s.smooth(16, 0.65f, 0.65f, 0.85f, 0.85f, out)
        assertEquals(0.65f, out[0], 1e-4f)
        assertEquals(0.65f, out[1], 1e-4f)
        assertEquals(0.85f, out[2], 1e-4f)
        assertEquals(0.85f, out[3], 1e-4f)
    }

    @Test
    fun theCallersArrayIsWrittenInPlace() {
        val s = smoother()
        val out = FloatArray(4) { -1f }
        val ref = out
        // The settled values are written into the array the caller passed, never a new one.
        repeat(60) { s.smooth(16, 0.20f, 0.20f, 0.40f, 0.40f, out) }
        assertSame("smooth must fill the caller's array", ref, out)
        assertEquals(0.20f, out[0], 1e-4f)
        assertEquals(0.40f, out[3], 1e-4f)
        assertTrue("the sentinel must be gone", out[0] != -1f)
    }

    @Test
    fun resetForgetsThePreviousBox() {
        val s = smoother()
        settle(s, 16, 0.80f, 0.80f, 0.95f, 0.95f)
        s.reset()
        val out = FloatArray(4)
        s.smooth(16, 0.20f, 0.20f, 0.35f, 0.35f, out)
        // Nothing glides for the first time after a reset: the box is taken as it is. A survivor of
        // the old state would blend to 0.80 + 0.35 * (0.20 - 0.80) = 0.59 instead.
        assertEquals("first value after reset", 0.20f, out[0], 1e-4f)
        assertEquals(0.20f, out[1], 1e-4f)
        assertEquals(0.35f, out[2], 1e-4f)
        assertEquals(0.35f, out[3], 1e-4f)
        // And it still settles on the new box.
        settle(s, 16, 0.20f, 0.20f, 0.35f, 0.35f)
        s.smooth(16, 0.20f, 0.20f, 0.35f, 0.35f, out)
        assertEquals(0.20f, out[0], 1e-4f)
    }

    @Test
    fun classesDoNotShareState() {
        val s = smoother()
        settle(s, 3, 0.10f, 0.10f, 0.30f, 0.30f)
        settle(s, 16, 0.10f, 0.10f, 0.30f, 0.30f)

        // Move class 3 far away; class 16 must not have moved with it.
        settle(s, 3, 0.60f, 0.60f, 0.80f, 0.80f)
        val out = FloatArray(4)
        s.smooth(16, 0.10f, 0.10f, 0.30f, 0.30f, out)
        assertEquals("class 16 follows class 3", 0.10f, out[0], 1e-4f)
        assertEquals(0.30f, out[2], 1e-4f)

        // And class 3 did move: its own state is not class 16's.
        s.smooth(3, 0.60f, 0.60f, 0.80f, 0.80f, out)
        assertEquals(0.60f, out[0], 1e-4f)
    }
}
