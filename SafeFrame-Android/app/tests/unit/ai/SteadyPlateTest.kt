package com.childsafety.engine

import android.graphics.Rect
import android.graphics.RectF
import com.childsafety.engine.ai.DetectedObject
import com.childsafety.engine.ai.PlateMemory
import com.childsafety.engine.ai.SafetyCascadeEngine
import com.childsafety.engine.ai.SkinTone
import com.childsafety.engine.config.SteadyPlateTuning
import com.childsafety.engine.overlay.DebounceFilter
import com.childsafety.engine.overlay.PlateArt
import com.childsafety.engine.overlay.PlateSettle
import com.childsafety.engine.policy.MaskAction
import com.childsafety.engine.policy.ResolvedMaskRegion
import com.childsafety.engine.policy.SafetyCategory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 4.0.1 steady behavior (GEMINI.md §43): reachable only by explicit test injection of the flag. */
class SteadyPlateTest {

    @Before
    fun injectSteadyOn() {
        SteadyPlateTuning.current = SteadyPlateTuning.ALL_ON
    }

    @After
    fun resetSteadyFlag() {
        SteadyPlateTuning.current = SteadyPlateTuning.DEFAULT
    }

    private val black = { _: RectF -> 1f }
    private val open = { _: RectF -> 0f }

    private fun box(l: Float, t: Float, r: Float, b: Float) =
        RectF().also { it.left = l; it.top = t; it.right = r; it.bottom = b }

    private fun det(l: Float, t: Float, r: Float, b: Float, score: Float = 0.8f) =
        DetectedObject(SafetyCategory.NUDITY, score, box(l, t, r, b), 3, threshold = 0.45f)

    /** Ring samples the test sets one by one. */
    private class Ring(val v: IntArray = IntArray(PlateMemory.RING_SAMPLES) { 60 + it * 5 }) : PlateMemory.RingSampler {
        override fun sample(box: RectF, out: IntArray): Boolean { v.copyInto(out); return true }
        fun replaceAll() { for (i in v.indices) v[i] = 250 - v[i] }
    }

    private fun PlateMemory.look(
        now: Long, ring: Ring? = null, found: List<DetectedObject> = emptyList(),
        cut: Boolean = false, video: Boolean = false, share: (RectF) -> Float = black
    ) = merge(found, now, cut, ring = ring, videoOk = video, blackShare = share)

    // --- the expiry timer: the root cause of the blinking on a still screen ---

    @Test
    fun aConfirmedPlateHasNoTimerOnAStillScreen() {
        // No frame arrives while nothing moves; minutes without an update prove nothing.
        assertFalse(PlateSettle.timerExpires(live = true, nowMs = 600_000L, lastSeenMs = 0L, expiryMs = 350L))
        // A plate the last analysis dropped still goes on time, also without a new frame.
        assertFalse(PlateSettle.timerExpires(live = false, nowMs = 350L, lastSeenMs = 0L, expiryMs = 350L))
        assertTrue(PlateSettle.timerExpires(live = false, nowMs = 351L, lastSeenMs = 0L, expiryMs = 350L))
    }

    @Test
    fun theDebounceFilterMarksWhatItOnlyBridges() {
        fun region(l: Int) = ResolvedMaskRegion(
            SafetyCategory.NUDITY, MaskAction.MASK_SOLID_SHIELD,
            Rect().also { it.left = l; it.top = 100; it.right = l + 200; it.bottom = 300 }, 0.9f
        )
        val f = DebounceFilter(400L).also { it.setScreenSize(1080, 2400) }
        assertTrue(f.filter(listOf(region(0), region(700)), 0L).none { it.held })
        val second = f.filter(listOf(region(0)), 100L)
        assertEquals(listOf(false, true), second.map { it.held })
        assertTrue(f.filter(emptyList(), 200L).all { it.held })
        // Seen again: an ordinary region.
        assertTrue(f.filter(listOf(region(0), region(700)), 300L).none { it.held })
    }

    @Test
    fun twoDetectionsNeverShareOneFilterEntry() {
        fun region(l: Int) = ResolvedMaskRegion(
            SafetyCategory.NUDITY, MaskAction.MASK_SOLID_SHIELD,
            Rect().also { it.left = l; it.top = 100; it.right = l + 200; it.bottom = 300 }, 0.9f
        )
        val f = DebounceFilter(400L).also { it.setScreenSize(1080, 2400) }
        f.filter(listOf(region(100)), 0L)
        // Both overlap the one known entry; the second needs its own.
        assertEquals(2, f.filter(listOf(region(130), region(60)), 100L).count { !it.held })
    }

    // --- scroll ---

    @Test
    fun afterAMeasuredScrollThePlateStaysAtItsNewPlace() {
        val m = PlateMemory()
        val ring = Ring()
        m.look(0, ring, listOf(det(0.2f, 0.6f, 0.5f, 0.7f)))
        for (i in 1..20) {
            m.shift(-0.01f)
            assertEquals("scrolling $i", 1, m.look(i * 100L, ring).size)
        }
        // The scroll ended at 2 s; until 4.0.0 the box was dropped MOTION_HOLD_MS after the last look.
        var last = emptyList<DetectedObject>()
        for (t in 2_100L..60_000L step 300L) {
            last = m.look(t, ring)
            assertEquals("still at $t", 1, last.size)
        }
        assertEquals(0.4f, last[0].boundingBox.top, 0.001f)
        // New content there afterwards is still released.
        ring.replaceAll()
        assertEquals(0, m.look(60_300L, ring).size)
    }

    @Test
    fun thePlateMayLagBehindAFastScrollForAMoment() {
        val m = PlateMemory()
        m.look(0, null, listOf(det(0.2f, 0.6f, 0.5f, 0.7f)))
        m.shift(-0.2f)
        assertEquals(1, m.look(100, share = open).size)
        assertEquals(0, m.look(100 + PlateMemory.PLATE_LAG_MS, share = open).size)
    }

    @Test
    fun aScrollThatWasLostFallsBackToTheShortHold() {
        val m = PlateMemory()
        m.look(0, null, listOf(det(0.2f, 0.6f, 0.5f, 0.7f)))
        m.shift(-0.05f)
        assertEquals(1, m.look(100).size)
        m.scrollLost()
        assertEquals(1, m.look(1_000).size)
        assertEquals(0, m.look(PlateMemory.MOTION_HOLD_MS).size)
        // A box that never moved is not touched by it.
        val still = PlateMemory()
        still.look(0, null, listOf(det(0.2f, 0.6f, 0.5f, 0.7f)))
        still.scrollLost()
        assertEquals(1, still.look(10_000).size)
    }

    // --- the ring ---

    @Test
    fun aChangeOnOneSideOfThePlateDoesNotTakeItDown() {
        val m = PlateMemory()
        val ring = Ring()
        m.look(0, ring, listOf(det(0.2f, 0.2f, 0.5f, 0.5f)))
        assertEquals(1, m.look(200, ring).size)
        for (i in 0 until 7) ring.v[i] = 255 // a button lights up along one whole side
        assertTrue(PlateMemory.ringDistance(Ring().v, ring.v) > PlateMemory.RING_TOLERANCE)
        for (t in 400L..90_000L step 200L) assertEquals("at $t", 1, m.look(t, ring).size)
        ring.replaceAll()
        assertEquals(0, m.look(90_200L, ring).size)
    }

    @Test
    fun aSceneCutSparesOnlyThePlateWhoseSurroundingsAreProvablyTheSame() {
        fun held(ring: Ring): PlateMemory = PlateMemory().also {
            it.look(0, ring, listOf(det(0.2f, 0.2f, 0.5f, 0.5f)))
            it.look(200, ring)
        }
        val same = Ring()
        assertEquals("keyboard opened elsewhere", 1, held(same).look(400, same, cut = true).size)

        val other = Ring()
        val m = held(other)
        other.replaceAll()
        assertEquals("a new page", 0, m.look(400, other, cut = true).size)

        // A plain white surrounding looks the same on every page: no proof, so it goes.
        val flat = Ring(IntArray(PlateMemory.RING_SAMPLES) { 250 })
        assertEquals("flat ring", 0, held(flat).look(400, flat, cut = true).size)

        assertEquals("no plate there any more", 0, held(same).look(400, same, cut = true, share = open).size)
    }

    // --- wrong releases ---

    @Test
    fun theSameSpotDoesNotKeepBlinking() {
        val m = PlateMemory()
        val spot = det(0.2f, 0.2f, 0.5f, 0.5f)
        val uncoveredAt = ArrayList<Long>()
        // Unmeasurable motion all the time; the content never goes away. Whenever the memory lets
        // go, the model sees it again 1 s later.
        var t = 0L
        m.look(t, null, listOf(spot))
        while (t < 300_000L) {
            t += 100
            m.markMoved()
            if (m.look(t).isEmpty()) {
                uncoveredAt.add(t)
                t += 1_000
                m.look(t, null, listOf(spot))
            }
        }
        val gaps = uncoveredAt.zipWithNext { a, b -> b - a - 1_000 }
        assertEquals(PlateMemory.MOTION_HOLD_MS, uncoveredAt[0])
        assertEquals(listOf(3_000L, 6_000L, 12_000L, 24_000L, 30_000L), gaps.take(5))
        // 4.0.0 released every 2.5 s here: about 120 times in five minutes.
        assertTrue("released ${uncoveredAt.size} times", uncoveredAt.size <= 14)
    }

    @Test
    fun aRightReleaseLeavesNoTrace() {
        val m = PlateMemory()
        val ring = Ring()
        m.look(0, ring, listOf(det(0.2f, 0.2f, 0.5f, 0.5f)))
        m.look(200, ring)
        ring.replaceAll()
        assertEquals(0, m.look(400, ring).size)
        // Something new at the same place much later is judged afresh.
        m.look(20_000, ring, listOf(det(0.2f, 0.2f, 0.5f, 0.5f)))
        m.look(20_200, ring)
        ring.replaceAll()
        assertEquals(0, m.look(20_400, ring).size)
        // Found again right after the release: now the changed ring alone no longer takes it down.
        m.look(21_500, ring, listOf(det(0.2f, 0.2f, 0.5f, 0.5f)))
        m.look(21_700, ring)
        ring.replaceAll()
        assertEquals(1, m.look(21_900, ring).size)
        assertEquals(0, m.look(21_700 + PlateMemory.RELAPSE_HOLD_MS, ring).size)
    }

    // --- geometry ---

    @Test
    fun aWobblingBoxNeitherMovesNorShrinksThePlate() {
        val m = PlateMemory()
        val first = m.look(0, null, listOf(det(0.20f, 0.20f, 0.50f, 0.50f)))[0].boundingBox
        // The big and the small square report the same object differently in turn.
        val wobble = listOf(det(0.22f, 0.23f, 0.48f, 0.49f), det(0.20f, 0.20f, 0.50f, 0.50f, 0.6f), det(0.21f, 0.20f, 0.46f, 0.48f))
        for (i in 1..30) assertSame(first, m.look(i * 100L, null, listOf(wobble[i % 3]))[0].boundingBox)
    }

    @Test
    fun aBoxThatSticksOutIsAlwaysFullyCoveredAndGrowthIsBounded() {
        val old = box(0.2f, 0.2f, 0.4f, 0.4f)
        val out = box(0.23f, 0.22f, 0.43f, 0.42f)
        val u = PlateMemory.steadyBox(old, out)
        assertEquals(0.2f, u.left, 0f); assertEquals(0.43f, u.right, 0f)
        assertEquals(0.2f, u.top, 0f); assertEquals(0.42f, u.bottom, 0f)
        // Moved on too far: the new box as it is, not an ever larger plate.
        val far = box(0.30f, 0.30f, 0.50f, 0.50f)
        assertSame(far, PlateMemory.steadyBox(old, far))
    }

    // --- the drawing ---

    private fun luma(c: Int) = (77 * ((c shr 16) and 0xFF) + 150 * ((c shr 8) and 0xFF) + 29 * (c and 0xFF)) shr 8

    @Test
    fun thePlateColoursStayPlateDarkAndNeverLookLikeSkin() {
        for (c in intArrayOf(PlateArt.NIGHT, PlateArt.NIGHT_SOFT)) {
            assertTrue("luma ${luma(c)}", luma(c) <= SafetyCascadeEngine.PLATE_LUMA - 3)
        }
        for (c in PlateArt.PALETTE) {
            val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
            assertFalse(SkinTone.isSkin(r, g, b) || SkinTone.isDarkSkin(r, g, b) || SkinTone.isLightSkin(r, g, b))
            assertEquals("opaque", 0xFF, c ushr 24)
        }
    }

    @Test
    fun theDrawingIsSteppedSoSmallSizeChangesDoNotMoveIt() {
        val d = 2.625f
        assertEquals(PlateArt.PLAIN, PlateArt.tierFor(40, 400, d))
        assertEquals(PlateArt.STAR, PlateArt.tierFor(80, 400, d))
        assertEquals(PlateArt.MOON, PlateArt.tierFor(300, 200, d))
        assertEquals(PlateArt.moonRadius(300, d), PlateArt.moonRadius(304, d), 0f)
        assertTrue(PlateArt.moonRadius(1080, d) <= 46.01f * d)
    }
}
