package com.childsafety.engine

import com.childsafety.engine.ai.ChangeDetector
import com.childsafety.engine.ai.TileReuse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tile reuse (after 3.2.0): per-lane keyframes in ChangeDetector and the pure TileReuse rule. */
class TileReuseTest {

    private val w = 64
    private val h = 36

    private fun frame(fill: (Int, Int) -> Int) = IntArray(w * h) { i -> fill(i % w, i / w) }

    private fun grey(v: Int) = (0xFF shl 24) or (v shl 16) or (v shl 8) or v

    private val content = frame { x, y -> grey(60 + (x * 7 + y * 13) % 120) }

    /** [content] with the top half (rows 0..17) replaced: a video playing in the upper tile. */
    private fun topMoved(shift: Int) = frame { x, y -> if (y < h / 2) grey(60 + (x * 7 + y * 13 + shift) % 120) else content[y * w + x] }

    // Two tall tiles of a portrait frame, frame-normalized (55 % of the height each).
    private val top = floatArrayOf(0f, 0f, 1f, 0.55f)
    private val bottom = floatArrayOf(0f, 0.45f, 1f, 1f)

    private fun ChangeDetector.changed(lane: Int, r: FloatArray) = changedSince(lane, r[0], r[1], r[2], r[3])

    @Test
    fun withoutAKeyframeEveryTileCountsAsChanged() {
        val d = ChangeDetector()
        assertTrue(d.changed(0, top))
        d.evaluatePixels(content)
        assertTrue(d.changed(0, top))
        assertTrue(d.changed(1, bottom))
    }

    @Test
    fun aStillTileIsUnchangedSinceItsLaneRan() {
        val d = ChangeDetector()
        d.evaluatePixels(content)
        d.markAnalysed(0); d.markAnalysed(1)
        d.evaluatePixels(content)
        assertFalse(d.changed(0, top))
        assertFalse(d.changed(1, bottom))
    }

    @Test
    fun onlyTheTileThatMovedIsChanged() {
        val d = ChangeDetector()
        d.evaluatePixels(content)
        d.markAnalysed(0); d.markAnalysed(1)
        d.evaluatePixels(topMoved(37))
        assertTrue(d.changed(0, top))
        // The bottom tile overlaps the moving half by 10 % of the height: that overlap is moving too.
        assertTrue(d.changed(1, bottom))
        // A tile wholly below the moving half is unchanged.
        assertFalse(d.changedSince(1, 0f, 0.6f, 1f, 1f))
    }

    @Test
    fun slowDriftIsMeasuredAgainstTheKeyframeNotTheLastFrame() {
        val d = ChangeDetector()
        d.evaluatePixels(content)
        d.markAnalysed(0)
        // Frame to frame each step is tiny, but it adds up against the keyframe.
        var drifted = content
        var everChanged = false
        for (step in 1..40) {
            drifted = frame { x, y -> grey(((content[y * w + x] and 0xFF) + step).coerceAtMost(255)) }
            d.evaluatePixels(drifted)
            if (d.changed(0, top)) { everChanged = true; break }
        }
        assertTrue(everChanged)
    }

    @Test
    fun markingALaneTakesTheLastScoredFrameAndResetForgetsIt() {
        val d = ChangeDetector()
        d.evaluatePixels(content)
        d.markAnalysed(0)
        d.evaluatePixels(topMoved(37))
        d.markAnalysed(0)
        assertFalse(d.changed(0, top))
        d.invalidateLanes()
        assertTrue(d.changed(0, top))
        d.markAnalysed(0)
        d.reset()
        assertTrue(d.changed(0, top))
    }

    @Test
    fun aTileWhollyUnderOurPlateIsNeverCalledUnchanged() {
        val d = ChangeDetector()
        d.setExemptRegions(floatArrayOf(0f, 0f, 1f, 1f))
        d.evaluatePixels(content)
        d.markAnalysed(0)
        d.evaluatePixels(content)
        assertTrue(d.changed(0, top))
    }

    @Test
    fun badLaneOrEmptyRegionRunsTheModel() {
        val d = ChangeDetector()
        d.evaluatePixels(content)
        d.markAnalysed(0)
        d.evaluatePixels(content)
        assertTrue(d.changedSince(99, 0f, 0f, 1f, 1f))
        // A region outside the frame has nothing to compare: it never counts as unchanged.
        assertTrue(d.changedSince(0, 1.5f, 0f, 2f, 1f))
        // A still region of the frame is unchanged.
        assertFalse(d.changedSince(0, 0.25f, 0.25f, 0.75f, 0.75f))
    }

    @Test
    fun allElevenMultiScaleSquaresHaveIndependentKeyframes() {
        val d = ChangeDetector()
        d.evaluatePixels(content)
        for (r in 0 until ChangeDetector.LANES) d.markAnalysed(r)
        d.evaluatePixels(topMoved(37))
        // Only the top half moved: big top (0) & small top-left (3) changed; big bottom (2) & small bottom-right (10) did not.
        assertTrue(d.changedSince(0, 0f, 0f, 1f, 0.45f))
        assertTrue(d.changedSince(3, 0f, 0f, 0.6f, 0.27f))
        assertFalse(d.changedSince(2, 0f, 0.55f, 1f, 1f))
        assertFalse(d.changedSince(10, 0.4f, 0.73f, 1f, 1f))
    }

    @Test
    fun pickKeepsAtMostOneUnchangedLane() {
        // Only the bottom tile still: keep lane 1, run lane 0.
        assertEquals(1, TileReuse.pick(2, false, true, true, true, false))
        assertEquals(0, TileReuse.pick(2, false, true, false, true, true))
        // Both still: run both (a frame that reached the model always runs it).
        assertEquals(-1, TileReuse.pick(2, false, true, false, true, false))
        // Both moved, or no valid cache: run both.
        assertEquals(-1, TileReuse.pick(2, false, true, true, true, true))
        assertEquals(-1, TileReuse.pick(2, false, false, false, true, true))
    }

    @Test
    fun pickNeverReusesOnOneTileOrWhileAWeakBoxWaits() {
        assertEquals(-1, TileReuse.pick(1, false, true, false, false, true))
        assertEquals(-1, TileReuse.pick(2, true, true, true, true, false))
    }
}
