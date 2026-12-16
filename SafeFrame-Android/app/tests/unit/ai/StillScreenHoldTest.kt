package com.childsafety.engine

import android.graphics.RectF
import com.childsafety.engine.ai.ChangeDetector
import com.childsafety.engine.ai.DetectedObject
import com.childsafety.engine.ai.DetectionTuning
import com.childsafety.engine.ai.PlateMemory
import com.childsafety.engine.ai.SafetyCascadeEngine
import com.childsafety.engine.config.RemoteConfig
import com.childsafety.engine.policy.SafetyCategory
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.18.3: the plate stays where it was put while the screen stands still (GEMINI.md §27). */
class StillScreenHoldTest {

    private fun box(l: Float, t: Float, r: Float, b: Float) = RectF().also { it.left = l; it.top = t; it.right = r; it.bottom = b }

    private fun det(l: Float, t: Float, r: Float, b: Float) =
        DetectedObject(SafetyCategory.NUDITY, 0.7f, box(l, t, r, b), 3, skin = 0.5f, threshold = 0.32f)

    private val black = { _: RectF -> 1f }

    /** A ring that reads [values] (one luma for every sample, or -1 = unusable). */
    private class FakeRing(var value: Int, var hasPlate: Boolean = true) : PlateMemory.RingSampler {
        var calls = 0
        override fun sample(box: RectF, out: IntArray): Boolean {
            calls++
            if (!hasPlate) return false
            out.fill(value)
            return true
        }
    }

    // --- PlateMemory with the ring rule ---

    @Test
    fun heldWhileTheRingAroundThePlateIsUnchanged() {
        val m = PlateMemory()
        val ring = FakeRing(120)
        assertEquals(1, m.merge(listOf(det(0.2f, 0.2f, 0.5f, 0.5f)), 0, false, ring = ring, blackShare = black).size)
        // First held analysis takes the signature, later ones compare against it.
        for (t in 1..20) {
            assertEquals(1, m.merge(emptyList(), t * 1_000L, false, ring = ring, blackShare = black).size)
        }
        ring.value = 124 // within the default tolerance
        assertEquals(1, m.merge(emptyList(), 21_000, false, ring = ring, blackShare = black).size)
        // As long as the ring is readable and unchanged, the plate stays well past HOLD_MAX_MS
        // (never vanishes on a still screen), and still drops at once when content changes.
        assertEquals(1, m.merge(emptyList(), 300_000, false, ring = ring, blackShare = black).size)
        ring.value = 50
        assertEquals(0, m.merge(emptyList(), 300_200, false, ring = ring, blackShare = black).size)
    }

    @Test
    fun releasedAtOnceWhenTheContentAroundThePlateChanges() {
        val m = PlateMemory()
        val ring = FakeRing(120)
        m.merge(listOf(det(0.2f, 0.2f, 0.5f, 0.5f)), 0, false, ring = ring, blackShare = black)
        assertEquals(1, m.merge(emptyList(), 200, false, ring = ring, blackShare = black).size)
        ring.value = 60 // a carousel swapped the picture, or the page scrolled a little
        assertEquals(0, m.merge(emptyList(), 400, false, ring = ring, blackShare = black).size)
        assertEquals(0, m.size)
    }

    @Test
    fun anUnreadableRingDecidesNothingAndTheHoldTimeStillEnds() {
        val m = PlateMemory()
        val ring = FakeRing(-1) // all black around the plate (other plates, black bars)
        m.merge(listOf(det(0.2f, 0.2f, 0.5f, 0.5f)), 0, false, ring = ring, blackShare = black)
        assertEquals(1, m.merge(emptyList(), 200, false, ring = ring, blackShare = black).size)
        assertEquals(1, m.merge(emptyList(), 10_000, false, ring = ring, blackShare = black).size)
        assertEquals(0, m.merge(emptyList(), PlateMemory.HOLD_MAX_MS, false, ring = ring, blackShare = black).size)
    }

    @Test
    fun noPlateFoundForTheBoxKeepsTheBlackRuleInCharge() {
        val m = PlateMemory()
        val ring = FakeRing(120, hasPlate = false)
        m.merge(listOf(det(0.2f, 0.2f, 0.5f, 0.5f)), 0, false, ring = ring, blackShare = black)
        assertEquals(1, m.merge(emptyList(), 200, false, ring = ring, blackShare = black).size)
        // The plate is gone from the frame (content visible): released by the black test.
        assertEquals(0, m.merge(emptyList(), 400, false, ring = ring) { 0f }.size)
    }

    @Test
    fun theHoldTimeIsTunable() {
        val m = PlateMemory()
        m.merge(listOf(det(0.2f, 0.2f, 0.5f, 0.5f)), 0, false, holdMaxMs = 5_000, blackShare = black)
        assertEquals(1, m.merge(emptyList(), 4_999, false, holdMaxMs = 5_000, blackShare = black).size)
        assertEquals(0, m.merge(emptyList(), 5_000, false, holdMaxMs = 5_000, blackShare = black).size)
    }

    @Test
    fun aRefreshedBoxTakesANewRingSignature() {
        val m = PlateMemory()
        val ring = FakeRing(120)
        m.merge(listOf(det(0.2f, 0.2f, 0.5f, 0.5f)), 0, false, ring = ring, blackShare = black)
        m.merge(emptyList(), 200, false, ring = ring, blackShare = black)
        // The model sees it again (the plate was moved off for a moment): the old ring is dropped.
        ring.value = 30
        m.merge(listOf(det(0.2f, 0.2f, 0.5f, 0.5f)), 400, false, ring = ring, blackShare = black)
        assertEquals(1, m.merge(emptyList(), 600, false, ring = ring, blackShare = black).size)
        assertEquals(1, m.merge(emptyList(), 800, false, ring = ring, blackShare = black).size)
    }

    @Test
    fun aCleanScreenAllocatesNothing() {
        val m = PlateMemory()
        val none = emptyList<DetectedObject>()
        assertSame(none, m.merge(none, 0, false, ring = FakeRing(120), blackShare = black))
    }

    @Test
    fun brandNewUnrenderedPlateSurvivesAppearGraceThenDropsOnceSeenBlackAndRemoved() {
        val m = PlateMemory()
        val b = det(0.2f, 0.2f, 0.4f, 0.4f)
        assertEquals(1, m.merge(listOf(b), 0, false, blackShare = { 0f }).size)
        // Next slot before WindowManager.addView composites into VirtualDisplay: held during appear grace.
        assertEquals(1, m.merge(emptyList(), 80, false, blackShare = { 0f }).size)
        // Past APPEAR_GRACE_MS without ever turning black: released so no ghost lingers.
        assertEquals(0, m.merge(emptyList(), PlateMemory.APPEAR_GRACE_MS, false, blackShare = { 0f }).size)

        // Once observed black, disappearing drops immediately (no appear-grace hold).
        assertEquals(1, m.merge(listOf(b), 1_000, false, blackShare = black).size)
        assertEquals(1, m.merge(emptyList(), 1_050, false, blackShare = black).size)
        assertEquals(0, m.merge(emptyList(), 1_080, false, blackShare = { 0f }).size)
    }

    @Test
    fun resizingOrSettlingPlateReanchorsRingInsteadOfFlashingOff() {
        val m = PlateMemory()
        val ring = FakeRing(120)
        var plateRect = floatArrayOf(0.10f, 0.10f, 0.60f, 0.60f)
        val lookup = PlateMemory.PlateLookup { _, out ->
            plateRect.copyInto(out, 0, 0, 4)
            true
        }
        val b = det(0.24f, 0.24f, 0.46f, 0.46f)
        assertEquals(1, m.merge(listOf(b), 0, false, ring = ring, plateLookup = lookup, blackShare = black).size)
        // Big shield baseline captured and verified still.
        assertEquals(1, m.merge(emptyList(), 200, false, ring = ring, plateLookup = lookup, blackShare = black).size)
        assertEquals(1, m.merge(emptyList(), 400, false, ring = ring, plateLookup = lookup, blackShare = black).size)

        // Big shield refines down to crisp small plate: ring samples a new screen edge (luma 40 vs 120).
        // Must re-anchor cleanly instead of declaring RING_CHANGED and flashing the small plate off!
        plateRect = floatArrayOf(0.22f, 0.22f, 0.48f, 0.48f)
        ring.value = 40
        assertEquals(1, m.merge(emptyList(), 2_600, false, ring = ring, plateLookup = lookup, blackShare = black).size)
        // Subsequent still frames verify still around the small plate.
        assertEquals(1, m.merge(emptyList(), 2_800, false, ring = ring, plateLookup = lookup, blackShare = black).size)
        // Genuine content change while the small plate did NOT move still releases at once.
        ring.value = 190
        assertEquals(0, m.merge(emptyList(), 3_000, false, ring = ring, plateLookup = lookup, blackShare = black).size)
    }

    @Test
    fun invalidateRingsPreventsFalseDropWhenNeighborPlateLifts() {
        val m = PlateMemory()
        val ring = FakeRing(120)
        val b = det(0.2f, 0.2f, 0.4f, 0.4f)
        m.merge(listOf(b), 0, false, ring = ring, blackShare = black)
        assertEquals(1, m.merge(emptyList(), 200, false, ring = ring, blackShare = black).size)
        // A neighbor/superseded plate lifts: invalidateRings lets surviving plates re-anchor cleanly.
        m.invalidateRings()
        ring.value = 55
        assertEquals(1, m.merge(emptyList(), 400, false, ring = ring, blackShare = black).size)
        assertEquals(1, m.merge(emptyList(), 600, false, ring = ring, blackShare = black).size)
        // Genuine content change afterwards still drops at once.
        ring.value = 200
        assertEquals(0, m.merge(emptyList(), 800, false, ring = ring, blackShare = black).size)
    }

    @Test
    fun ringDistanceUsesOnlySamplesBothHave() {
        val a = IntArray(PlateMemory.RING_SAMPLES) { 100 }
        val b = IntArray(PlateMemory.RING_SAMPLES) { 110 }
        assertEquals(10f, PlateMemory.ringDistance(a, b), 0f)
        for (i in 0 until PlateMemory.RING_SAMPLES - 3) b[i] = -1
        assertEquals(-1f, PlateMemory.ringDistance(a, b), 0f)
    }

    // --- plate lookup for the ring ---

    @Test
    fun theRingIsTakenAroundThePlateThatHoldsTheBox() {
        val regions = floatArrayOf(0.1f, 0.1f, 0.6f, 0.6f, 0.15f, 0.15f, 0.55f, 0.55f, 0.7f, 0.7f, 0.9f, 0.9f)
        // Both of the first two hold the centre: the smaller (tighter) plate wins.
        assertEquals(4, SafetyCascadeEngine.plateFor(regions, box(0.2f, 0.2f, 0.5f, 0.5f)))
        assertEquals(8, SafetyCascadeEngine.plateFor(regions, box(0.75f, 0.75f, 0.85f, 0.85f)))
        assertEquals(-1, SafetyCascadeEngine.plateFor(regions, box(0.0f, 0.8f, 0.05f, 0.9f)))
        assertEquals(-1, SafetyCascadeEngine.plateFor(null, box(0.2f, 0.2f, 0.5f, 0.5f)))
    }

    // --- change detector: our own plate is not a change ---

    private val w = 64
    private val h = 36

    private fun frame(fill: (Int, Int) -> Int) = IntArray(w * h) { i -> fill(i % w, i / w) }

    private fun grey(v: Int) = (0xFF shl 24) or (v shl 16) or (v shl 8) or v

    private val content = frame { x, y -> grey(60 + (x * 7 + y * 13) % 120) }

    /** [content] with a black plate over x 16..39, y 8..23 (low-res pixels). */
    private val plated = frame { x, y -> if (x in 16..39 && y in 8..23) grey(0) else content[y * w + x] }

    private val plate = floatArrayOf(16f / w, 8f / h, 40f / w, 24f / h)

    @Test
    fun ourPlateAppearingIsNotAChangeButItsGoingAwayIs() {
        val d = ChangeDetector()
        d.evaluatePixels(content)
        d.setExemptRegions(plate)
        assertFalse(d.evaluatePixels(plated))
        assertFalse(d.lastFrameChangedStrongly)
        assertEquals(0f, d.lastChangedShare, 0f)
        // The plate comes down: those pixels are no longer exempt, the content under it reappears.
        d.setExemptRegions(null)
        assertTrue(d.evaluatePixels(content))
        assertTrue(d.lastFrameChangedStrongly)
    }

    @Test
    fun withoutPlatesAPlateAppearingWasAChange() {
        val d = ChangeDetector()
        d.evaluatePixels(content)
        assertTrue(d.evaluatePixels(plated))
        assertTrue(d.lastFrameChangedStrongly)
    }

    @Test
    fun aChangeNextToThePlateStillCounts() {
        val d = ChangeDetector()
        d.setExemptRegions(plate)
        d.evaluatePixels(plated)
        // A small change right of the plate (outside the one-pixel slack).
        val moved = plated.copyOf()
        for (y in 10..14) for (x in 44..47) moved[y * w + x] = grey(250)
        assertTrue(d.evaluatePixels(moved))
        assertTrue(d.lastFrameChangedStrongly)
    }

    @Test
    fun mostOfTheScreenChangingIsASceneCut() {
        val d = ChangeDetector()
        d.evaluatePixels(content)
        d.evaluatePixels(frame { x, y -> grey(200 - (x * 5 + y * 3) % 90) })
        assertTrue(d.lastChangedShare >= PlateMemory.SCENE_CUT_SHARE)
        d.evaluatePixels(frame { x, y -> grey(200 - (x * 5 + y * 3) % 90) })
        assertEquals(0f, d.lastChangedShare, 0f)
    }

    // --- tuning ---

    @Test
    fun holdTuningIsClampedAndParsed() {
        assertEquals(PlateMemory.HOLD_MAX_MS, DetectionTuning.DEFAULT.holdMaxMs)
        val wild = DetectionTuning(holdMaxMs = 10_000_000L, ringTolerance = 500).clamped()
        assertEquals(DetectionTuning.MAX_HOLD_MS, wild.holdMaxMs)
        assertEquals(DetectionTuning.MAX_RING_TOLERANCE, wild.ringTolerance)
        val low = DetectionTuning(holdMaxMs = -5L, ringTolerance = 0).clamped()
        assertEquals(0L, low.holdMaxMs)
        assertEquals(DetectionTuning.MIN_RING_TOLERANCE, low.ringTolerance)

        val off = RemoteConfig.parse(JSONObject("""{"holdMaxMs":0,"ringTolerance":12}"""))
        assertEquals(0L, off.holdMaxMs)
        assertEquals(12, off.ringTolerance)
        assertEquals(DetectionTuning.DEFAULT, RemoteConfig.parse(JSONObject("""{"holdMaxMs":"long"}""")))
    }
}
