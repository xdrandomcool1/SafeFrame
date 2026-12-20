package com.childsafety.engine

import android.graphics.Rect
import android.graphics.RectF
import com.childsafety.engine.ai.DetectedObject
import com.childsafety.engine.ai.PlateMemory
import com.childsafety.engine.config.SteadyPlateTuning
import com.childsafety.engine.overlay.DebounceFilter
import com.childsafety.engine.policy.MaskAction
import com.childsafety.engine.policy.ResolvedMaskRegion
import com.childsafety.engine.policy.SafetyCategory
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Focused proof of the default-OFF steady/friendly-plate gate ([SteadyPlateTuning], local/test-only
 * injection, never remote): production default is OFF, OFF is the exact legacy 8d0900d behavior,
 * ON is reachable only by explicit test injection, and the DebounceFilter hash-set bug fix stays
 * unconditional in both modes.
 */
class SteadyPlateFlagTest {

    @Before
    @After
    fun resetFlag() {
        SteadyPlateTuning.current = SteadyPlateTuning.DEFAULT
    }

    private val black = { _: RectF -> 1f }

    private fun box(l: Float, t: Float, r: Float, b: Float) =
        RectF().also { it.left = l; it.top = t; it.right = r; it.bottom = b }

    private fun det(l: Float, t: Float, r: Float, b: Float) =
        DetectedObject(SafetyCategory.NUDITY, 0.8f, box(l, t, r, b), 3, threshold = 0.45f)

    /** A textured ring (max-min luma 115 >= RING_MIN_TEXTURE) shifted by [offset] per sample. */
    private class Ring(val v: IntArray) : PlateMemory.RingSampler {
        override fun sample(box: RectF, out: IntArray): Boolean { v.copyInto(out); return true }
    }

    private fun ring(offset: Int) = Ring(IntArray(PlateMemory.RING_SAMPLES) { 60 + it * 5 + offset })

    private fun region(l: Int) = ResolvedMaskRegion(
        SafetyCategory.NUDITY, MaskAction.MASK_SOLID_SHIELD,
        Rect().also { it.left = l; it.top = 100; it.right = l + 200; it.bottom = 300 }, 0.9f
    )

    @Test
    fun productionDefaultIsOff() {
        assertEquals(SteadyPlateTuning.DEFAULT, SteadyPlateTuning.current)
        assertFalse(SteadyPlateTuning.current.anyEnabled)
        assertFalse(SteadyPlateTuning.current.steadyEnabled)
        assertFalse(SteadyPlateTuning.current.friendlyArtEnabled)
    }

    @Test
    fun legacyConstantsAreRestored() {
        assertEquals(6_000L, PlateMemory.VIDEO_HOLD_MS)        // legacy 3.6.4 video hold
        assertEquals(15_000L, PlateMemory.STEADY_VIDEO_HOLD_MS) // 4.0.1, steady ON only
        assertEquals(1_500L, PlateMemory.MOTION_HOLD_MS)        // strict shifted-box expiry
    }

    @Test
    fun offShiftedBoxExpiresStrictlyAtMotionHoldMsOnHoldsLonger() {
        // OFF (explicit DEFAULT): strict 1.5 s, black plate required — legacy 8d0900d.
        val m = PlateMemory()
        m.merge(listOf(det(0.2f, 0.2f, 0.5f, 0.5f)), 0, false,
            steadyTuning = SteadyPlateTuning.DEFAULT, blackShare = black)
        m.shift(-0.1f, SteadyPlateTuning.DEFAULT)
        assertEquals(1, m.merge(emptyList(), 1_000, false,
            steadyTuning = SteadyPlateTuning.DEFAULT, blackShare = black).size)
        assertEquals(0, m.merge(emptyList(), PlateMemory.MOTION_HOLD_MS, false,
            steadyTuning = SteadyPlateTuning.DEFAULT, blackShare = black).size)
        // ON (explicit injection): the same shifted box is still held 5 s after the model last saw it.
        val m2 = PlateMemory()
        m2.merge(listOf(det(0.2f, 0.2f, 0.5f, 0.5f)), 0, false,
            steadyTuning = SteadyPlateTuning.ALL_ON, blackShare = black)
        m2.shift(-0.1f, SteadyPlateTuning.ALL_ON)
        assertEquals(1, m2.merge(emptyList(), 5_000, false,
            steadyTuning = SteadyPlateTuning.ALL_ON, blackShare = black).size)
    }

    @Test
    fun offSceneCutClearsEverythingOnSparesProvablySameSpot() {
        // A held entry whose textured ring baseline was taken on the first held look.
        fun heldMemory(tuning: SteadyPlateTuning): PlateMemory {
            val m = PlateMemory()
            val r = ring(0)
            m.merge(listOf(det(0.2f, 0.2f, 0.5f, 0.5f)), 0, false,
                ring = r, steadyTuning = tuning, blackShare = black)
            m.merge(emptyList(), 100, false, ring = r, steadyTuning = tuning, blackShare = black)
            return m
        }
        // OFF: a scene cut forgets every remembered box (legacy 8d0900d).
        val off = heldMemory(SteadyPlateTuning.DEFAULT)
        assertEquals(0, off.merge(emptyList(), 200, true, ring = ring(0),
            steadyTuning = SteadyPlateTuning.DEFAULT, blackShare = black).size)
        // ON: the same spot with a textured, unchanged ring survives the cut.
        val on = heldMemory(SteadyPlateTuning.ALL_ON)
        assertEquals(1, on.merge(emptyList(), 200, true, ring = ring(0),
            steadyTuning = SteadyPlateTuning.ALL_ON, blackShare = black).size)
    }

    @Test
    fun offRedetectionReplacesBoxOnKeepsGrowOnlyBox() {
        val fresh = det(0.22f, 0.22f, 0.48f, 0.48f) // inside the old box, IoU ~0.75 >= MATCH_IOU
        // OFF: the fresh detection replaces the remembered box (legacy).
        val m = PlateMemory()
        m.merge(listOf(det(0.2f, 0.2f, 0.5f, 0.5f)), 0, false,
            steadyTuning = SteadyPlateTuning.DEFAULT, blackShare = black)
        val out = m.merge(listOf(fresh), 100, false,
            steadyTuning = SteadyPlateTuning.DEFAULT, blackShare = black)
        assertSame(fresh, out[0])
        // ON: in place the plate only grows — the old, larger box is kept.
        val m2 = PlateMemory()
        m2.merge(listOf(det(0.2f, 0.2f, 0.5f, 0.5f)), 0, false,
            steadyTuning = SteadyPlateTuning.ALL_ON, blackShare = black)
        val out2 = m2.merge(listOf(fresh), 100, false,
            steadyTuning = SteadyPlateTuning.ALL_ON, blackShare = black)
        assertEquals(0.2f, out2[0].boundingBox.left, 0.0001f)
        assertEquals(0.5f, out2[0].boundingBox.right, 0.0001f)
    }

    @Test
    fun offVideoHoldIsSixSecondsOnIsFifteen() {
        // A ring that keeps moving (differs from the baseline and from the previous reading),
        // videoOk = true: the 3.6.4 video-hold path.
        fun movingLook(m: PlateMemory, t: Long, k: Int, tuning: SteadyPlateTuning) =
            m.merge(emptyList(), t, false, ring = ring(k * 40), videoOk = true,
                steadyTuning = tuning, blackShare = black)

        fun heldMemory(tuning: SteadyPlateTuning): PlateMemory {
            val m = PlateMemory()
            m.merge(listOf(det(0.2f, 0.2f, 0.5f, 0.5f)), 0, false, ring = ring(0), videoOk = true,
                steadyTuning = tuning, blackShare = black)
            movingLook(m, 100, 0, tuning) // first held look takes the ring baseline (INCONCLUSIVE)
            return m
        }

        // OFF: legacy 6 s video hold, minOf(VIDEO_HOLD_MS, holdMaxMs).
        val off = heldMemory(SteadyPlateTuning.DEFAULT)
        var t = 200L
        var k = 1
        while (t < 6_000L) {
            assertEquals("held at $t ms", 1, movingLook(off, t, k, SteadyPlateTuning.DEFAULT).size)
            t += 200; k++
        }
        assertEquals(0, movingLook(off, 6_000, k, SteadyPlateTuning.DEFAULT).size)
        // ON: the 15 s steady video hold still holds at 6 s and at 14 s.
        val on = heldMemory(SteadyPlateTuning.ALL_ON)
        assertEquals(1, movingLook(on, 6_000, 1, SteadyPlateTuning.ALL_ON).size)
        assertEquals(1, movingLook(on, 14_000, 2, SteadyPlateTuning.ALL_ON).size)
    }

    @Test
    fun bridgedEntriesAreMarkedHeldUnderBothFlags() {
        // Unconditional since 4.0.3: the mark decides which plate may run out on the expiry timer.
        val f = DebounceFilter(400L).also { it.setScreenSize(1080, 2400) }
        f.filter(listOf(region(0)), 0L)
        val bridged = f.filter(emptyList(), 100L)
        assertTrue(bridged.isNotEmpty())
        assertTrue("OFF marks bridged entries held", bridged.all { it.held })
        // ON (explicit injection): bridged entries are marked held.
        SteadyPlateTuning.current = SteadyPlateTuning.ALL_ON
        val f2 = DebounceFilter(400L).also { it.setScreenSize(1080, 2400) }
        f2.filter(listOf(region(0)), 0L)
        val bridged2 = f2.filter(emptyList(), 100L)
        assertTrue(bridged2.isNotEmpty())
        assertTrue("ON marks bridged entries held", bridged2.all { it.held })
    }

    @Test
    fun onIsReachableOnlyByExplicitInjection() {
        // No production setter exists; ON happens only by assigning current in a test. The default
        // parameter of merge/shift reads current, so the behavior changes with it.
        assertEquals(SteadyPlateTuning.DEFAULT, SteadyPlateTuning.current)
        SteadyPlateTuning.current = SteadyPlateTuning.ALL_ON
        try {
            assertTrue(SteadyPlateTuning.current.anyEnabled)
            val m = PlateMemory()
            m.merge(listOf(det(0.2f, 0.2f, 0.5f, 0.5f)), 0, false, blackShare = black)
            m.shift(-0.1f)
            assertEquals(1, m.merge(emptyList(), 5_000, false, blackShare = black).size)
        } finally {
            SteadyPlateTuning.current = SteadyPlateTuning.DEFAULT
        }
        assertEquals(SteadyPlateTuning.DEFAULT, SteadyPlateTuning.current)
    }

    @Test
    fun debounceFilterRegressionStaysFixedUnderBothFlags() {
        // The mutable-data-class-in-a-hash-set bug fix is unconditional: two overlapping detections
        // never share one entry, with the flag OFF and ON.
        for (tuning in listOf(SteadyPlateTuning.DEFAULT, SteadyPlateTuning.ALL_ON)) {
            SteadyPlateTuning.current = tuning
            val f = DebounceFilter(400L).also { it.setScreenSize(1080, 2400) }
            f.filter(listOf(region(100)), 0L)
            // Both overlap the one known entry; the second needs its own.
            assertEquals("two detections keep two entries (flag=$tuning)",
                2, f.filter(listOf(region(130), region(60)), 100L).count { !it.held })
        }
    }
}
