package com.childsafety.engine

import com.childsafety.engine.ai.CaptureMapping
import com.childsafety.engine.ai.DetectionTuning
import com.childsafety.engine.ai.GridGeometry
import com.childsafety.engine.ai.GridRegions
import com.childsafety.engine.ai.GridScheduler
import com.childsafety.engine.ai.GridSweep
import com.childsafety.engine.ai.LetterboxGeometry
import com.childsafety.engine.ai.MaskRules
import com.childsafety.engine.ai.PreciseSpatialDetector
import com.childsafety.engine.ai.RegionBoard
import com.childsafety.engine.ai.RegionHotScore
import com.childsafety.engine.ai.RegionTemporal
import com.childsafety.engine.ai.TemporalConfirm
import com.childsafety.engine.capture.ScreenFrameProcessor
import com.childsafety.engine.config.RemoteConfig
import com.childsafety.engine.metrics.PerformanceMonitor
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Current live analysis path: 640 px capture short side, 3 big + 8 small overlapping true-square
 * regions, per-region board & temporal confirm (with cross-region overlap confirm and FPS-drop
 * floor), full grid sweep, and the `scheduler` switch (default ON, 0 = legacy tile fallback).
 */
class GridRegionStateTest {

    private fun bounds(region: Int, x: Int, y: Int, w: Int, h: Int): IntArray =
        IntArray(4).also { GridGeometry.bounds(region, x, y, w, h, it) }

    // --- Capture size (640 px short side) & 11-square multi-scale GridGeometry ---

    @Test
    fun captureSizeIs640PxShortSideAndFillsFull640PxContentWidth() {
        for ((dw, dh) in listOf(
            1080 to 2400, 1080 to 2340, 1080 to 1920,
            720 to 1600, 1440 to 3200, 1080 to 1080, 240 to 480
        )) {
            val size = ScreenFrameProcessor.captureSizeFor(dw, dh)
            val cw = size[0]
            val ch = size[1]
            assertTrue("capture width >= 640 for $dw x $dh (got $cw)", cw >= 640)
            assertTrue("capture height >= 640 for $dw x $dh (got $ch)", ch >= 640)
            assertEquals("width multiple of 8", 0, cw % 8)
            assertEquals("height multiple of 8", 0, ch % 8)
            val map = CaptureMapping(cw, ch, dw, dh)
            assertEquals("full 640px content width for $dw x $dh", 640, map.contentWidth)
        }
        assertArrayEquals(intArrayOf(640, 1424), ScreenFrameProcessor.captureSizeFor(1080, 2400))
        assertArrayEquals(intArrayOf(640, 1392), ScreenFrameProcessor.captureSizeFor(1080, 2340))
        assertArrayEquals(intArrayOf(640, 1144), ScreenFrameProcessor.captureSizeFor(1080, 1920))
        assertArrayEquals(intArrayOf(1424, 640), ScreenFrameProcessor.captureSizeFor(2400, 1080))
    }

    @Test
    fun portraitDividesIntoThreeBigAndEightSmallOverlappingSquaresWithZeroPadding() {
        val b0 = bounds(0, 0, 0, 640, 1424)
        val b1 = bounds(1, 0, 0, 640, 1424)
        val b2 = bounds(2, 0, 0, 640, 1424)
        assertArrayEquals(intArrayOf(0, 0, 640, 640), b0)
        assertArrayEquals(intArrayOf(0, 392, 640, 1032), b1)
        assertArrayEquals(intArrayOf(0, 784, 640, 1424), b2)
        // Small squares: 2x4 overlapping 384x384 squares (128 px H-overlap, 37 px V-overlap).
        val s0 = bounds(3, 0, 0, 640, 1424)
        val s1 = bounds(4, 0, 0, 640, 1424)
        val s7 = bounds(10, 0, 0, 640, 1424)
        assertArrayEquals(intArrayOf(0, 0, 384, 384), s0)
        assertArrayEquals(intArrayOf(256, 0, 640, 384), s1)
        assertArrayEquals(intArrayOf(256, 1040, 640, 1424), s7)
        // All 11 squares share the exact 320x320 zero-padding letterbox geometry.
        val g = LetterboxGeometry(s0[2] - s0[0], s0[3] - s0[1], 320)
        assertEquals(320, g.drawWidth)
        assertEquals(320, g.drawHeight)
        assertEquals(0, g.padX)
        assertEquals(0, g.padY)
    }

    @Test
    fun analysedAreaOffsetAndLandscapeBandAreKept() {
        assertArrayEquals(intArrayOf(10, 20, 650, 660), bounds(0, 10, 20, 640, 1424))
        assertArrayEquals(intArrayOf(10, 20 + 392, 650, 20 + 1032), bounds(1, 10, 20, 640, 1424))
        assertArrayEquals(intArrayOf(10, 20 + 784, 650, 20 + 1424), bounds(2, 10, 20, 640, 1424))
        // Landscape cropped band: 640x288 -> three 288x288 big squares left, middle, right.
        assertArrayEquals(intArrayOf(0, 568, 288, 856), bounds(0, 0, 568, 640, 288))
        assertArrayEquals(intArrayOf(176, 568, 464, 856), bounds(1, 0, 568, 640, 288))
        assertArrayEquals(intArrayOf(352, 568, 640, 856), bounds(2, 0, 568, 640, 288))
    }

    // --- RegionBoard: state per square + overlap replacement ---

    private fun collect(board: RegionBoard<String>, fresh: Int): List<String> =
        ArrayList<String>().also { board.collect(fresh, it) }

    @Test
    fun aSquareKeepsItsBoxesWhileOtherSquaresRun() {
        val board = RegionBoard<String>(8)
        // Box in top-only part of sq1 (0..0.45).
        board.begin(0, 0f, 0f, 1f, 0.45f)
        board.add(0, 0.2f, 0.05f, 0.6f, 0.20f, 1, "breast@sq1")
        // sq2 (0.275..0.725) and sq3 (0.55..1.0) run and find nothing: sq1's box stays.
        board.begin(1, 0f, 0.275f, 1f, 0.725f)
        assertEquals(listOf("breast@sq1"), collect(board, 1))
        board.begin(2, 0f, 0.55f, 1f, 1f)
        assertEquals(listOf("breast@sq1"), collect(board, 2))
    }

    @Test
    fun overlappingSquarePreservesOtherSquareDetectionsAndDedupes() {
        val board = RegionBoard<String>(8)
        board.begin(0, 0f, 0f, 1f, 0.45f)
        board.add(0, 0.2f, 0.05f, 0.5f, 0.20f, 1, "top only")
        board.add(0, 0.2f, 0.30f, 0.5f, 0.42f, 1, "inside overlap")
        // sq2 runs and misses "inside overlap" (e.g. near sq2's clipped top edge or under a plate):
        // sq1 keeps its own boxes until sq1 itself revisits (2-4 slots) or a scene cut clears all.
        board.begin(1, 0f, 0.275f, 1f, 0.725f)
        assertEquals(listOf("top only", "inside overlap"), collect(board, 1))
        // When sq1 itself runs clean, sq1's boxes clear immediately.
        board.begin(0, 0f, 0f, 1f, 0.45f)
        assertEquals(emptyList<String>(), collect(board, 0))
    }

    @Test
    fun freshBoxesComeFirstAndDuplicatesAcrossOverlapCollapse() {
        val board = RegionBoard<String>(8)
        board.begin(0, 0f, 0f, 1f, 0.45f)
        board.add(0, 0.30f, 0.25f, 0.60f, 0.40f, 1, "sq1: breast")
        board.add(0, 0.30f, 0.25f, 0.60f, 0.40f, 2, "sq1: buttocks")
        // sq2 starts at 0.275, so the sq1 boxes are partly outside sq2 and remain on sq1; sq2 finds
        // the same breast slightly shifted -> deduped against fresh sq2, buttocks stays.
        board.begin(1, 0f, 0.275f, 1f, 0.725f)
        board.add(1, 0.31f, 0.26f, 0.60f, 0.40f, 1, "sq2: breast")
        assertEquals(listOf("sq2: breast", "sq1: buttocks"), collect(board, 1))
    }

    @Test
    fun aFullSquareRefusesMoreAndClearForgetsAll() {
        val board = RegionBoard<String>(2)
        board.begin(2, 0f, 0.55f, 1f, 1f)
        assertTrue(board.add(2, 0.1f, 0.7f, 0.3f, 0.8f, 1, "a"))
        assertTrue(board.add(2, 0.4f, 0.7f, 0.6f, 0.8f, 1, "b"))
        assertFalse(board.add(2, 0.7f, 0.7f, 0.9f, 0.8f, 1, "c"))
        assertEquals(2, board.total())
        board.clear()
        assertEquals(0, board.total())
    }

    // --- RegionTemporal: per-square 2-of-3, cross-square overlap confirm, FPS-drop floor ---

    private fun weakWaits(rt: RegionTemporal, region: Int, now: Long): Boolean =
        rt.mustWait(region, 3, 0.62f, 0.60f, 0.15f, 0.2f, 0.30f, 0.5f, 0.42f, window = 2, now = now)

    @Test
    fun weakBoxConfirmsInSameSquareAndAcrossOverlappingSquareImmediately() {
        val rt = RegionTemporal()
        // First sighting in sq0 at t=1000 -> waits.
        val t0 = rt.begin(0, 1_000L)
        assertTrue(weakWaits(rt, 0, 1_000L))
        t0.add(3, 0.2f, 0.30f, 0.5f, 0.42f)
        t0.end()

        // Next slot (66 ms later): sq1 sees the same box in the overlap -> confirmed at once!
        rt.begin(1, 1_066L)
        assertFalse(weakWaits(rt, 1, 1_066L))
        rt.of(1).end()

        // Too old for cross-square confirm (> CROSS_REGION_GAP_MS) -> does not cross-confirm.
        rt.begin(2, 1_000L + RegionTemporal.CROSS_REGION_GAP_MS + 1)
        assertTrue(weakWaits(rt, 2, 1_000L + RegionTemporal.CROSS_REGION_GAP_MS + 1))
        rt.of(2).end()
    }

    @Test
    fun twoOfLastThreeWorksEvenAcrossSlowRevisitsAndFpsDrops() {
        // Dropping from 15 FPS (66 ms) to 4 FPS (250 ms) or a parent's slower scan floor keeps the
        // confirm window >= MAX_GAP_MS (4.5 s), and prev2 uses 2x the window so A, -, A still
        // confirms even at ScanFrequency.LOW (2 s/slot).
        val rt = RegionTemporal()
        rt.expect(0, revisitSlots = 4, slotMs = 2_000L) // (4+1) * 2000 = 10_000 ms
        assertEquals(10_000L, rt.maxGapMs(0))

        val t0 = rt.begin(0, 0L)
        t0.add(3, 0.1f, 0.1f, 0.3f, 0.2f)
        t0.end()

        // Miss at t=8_000 ms (within 10 s).
        rt.begin(0, 8_000L).end()

        // Second hit at t=16_000 ms (prev2 is 16 s ago <= 2 * 10 s = 20 s): confirmed!
        rt.begin(0, 16_000L)
        assertFalse(rt.mustWait(0, 3, 0.62f, 0.60f, 0.15f, 0.1f, 0.1f, 0.3f, 0.2f, window = 2, now = 16_000L))
        rt.of(0).end()

        // Floor on fast slotMs: even 66 ms slots get at least MAX_GAP_MS (4.5 s).
        assertEquals(TemporalConfirm.MAX_GAP_MS, RegionTemporal.gapFor(4, 66L))
        assertEquals(TemporalConfirm.MAX_GAP_MS, RegionTemporal.gapFor(3, 0L))
        // Capped at MAX_SLOT_MS (2 s).
        assertEquals(RegionTemporal.gapFor(4, 2_000L), RegionTemporal.gapFor(4, 4_000L))
    }

    // --- 3.6.1: confirm-window floor (v3.5.0 "Known open": weak boxes when the rate drops) ---

    /**
     * Drives the real [GridScheduler] and [RegionTemporal] exactly in the order
     * `PreciseSpatialDetector.commitGridLane` does (begin, mustWait, add, end, onResult, expect),
     * with only [target] ever seeing a weak box (no cross-square help). [paces] are the slot
     * intervals; from slot [growAt] on the squares in [laterHot] score hot. [pattern] is whether
     * the target sees its weak box on each of its runs. Returns, per sighting, whether it
     * confirmed (did not have to wait). [fixed] = the 3.6.1 window, else the 3.6.0 one.
     */
    private fun confirmations(
        target: Int, paces: LongArray, growAt: Int, laterHot: Set<Int>,
        pattern: BooleanArray, scanFloorMs: Long, fixed: Boolean
    ): List<Boolean> {
        var now = 1_000L
        val scheduler = GridScheduler { now }
        val rt = RegionTemporal()
        val pair = IntArray(2)
        val sightings = ArrayList<Boolean>()
        var visits = 0
        var last = -1L
        var hot = emptySet<Int>()
        for (i in paces.indices) {
            if (i == growAt) hot = laterHot
            now += paces[i]
            val slotMs = if (last < 0L) 0L else now - last
            last = now
            scheduler.nextPair(GridRegions.ALL_MASK, pair)
            for (r in pair) {
                if (r < 0) continue
                val history = rt.begin(r, now)
                var score = if (r in hot) 0.9f else 0f
                if (r == target) {
                    if (visits >= pattern.size) return sightings
                    val visible = pattern[visits++]
                    if (visible) {
                        sightings.add(!weakWaits(rt, r, now))
                        history.add(3, 0.2f, 0.30f, 0.5f, 0.42f)
                        score = 0.62f
                    }
                }
                history.end()
                scheduler.onResult(r, score)
                if (fixed) {
                    rt.expect(
                        r, maxOf(scheduler.revisitSlots(r), GridScheduler.MAX_HOT_REVISIT_SLOTS),
                        slotMs, RegionTemporal.slowSlotMs(scanFloorMs)
                    )
                } else {
                    rt.expect(r, scheduler.revisitSlots(r), slotMs) // 3.6.0 call
                }
            }
        }
        return sightings
    }

    /** Second sightings that failed to confirm, over targets b2 / s5, hot-set growth and timing. */
    private fun unconfirmedSecondSightings(pattern: BooleanArray, scanFloorMs: Long, fixed: Boolean): Int {
        var failed = 0
        for (target in intArrayOf(1, 7)) {                   // b2 (big) and s5 (small)
            val others = (0 until GridRegions.COUNT).filter { it != target }
            for (grow in 0..9) {                              // 0..9 other squares turn hot
                for (lead in 0..11) {
                    for (plateLift in listOf(false, true)) {   // one immediate 40 ms slot
                        val slow = maxOf(250L, scanFloorMs)
                        val paces = LongArray(lead + 300) { slow }
                        if (plateLift) paces[lead] = 40L
                        val s = confirmations(
                            target, paces, lead + 1, others.take(grow).toSet(), pattern, scanFloorMs, fixed
                        )
                        if (s.size >= 2 && !s[1]) failed++
                    }
                }
            }
        }
        return failed
    }

    private val seenTwice = booleanArrayOf(true, true)
    private val twoOfThree = booleanArrayOf(true, false, true)

    @Test
    fun weakBoxConfirmedAtEveryScanFrequencyWhenTheHotSetGrows() {
        for (floor in longArrayOf(500L, 1_000L, 2_000L)) {   // BALANCED, SAVER, LOW
            for (pattern in listOf(seenTwice, twoOfThree)) {
                assertEquals("floor $floor, 3.6.1", 0, unconfirmedSecondSightings(pattern, floor, fixed = true))
            }
        }
        // The 3.6.0 window (current-mode revisit, last slot floored at 250 ms) failed here.
        var before = 0
        for (floor in longArrayOf(500L, 1_000L, 2_000L)) {
            for (pattern in listOf(seenTwice, twoOfThree)) before += unconfirmedSecondSightings(pattern, floor, fixed = false)
        }
        assertTrue("3.6.0 left weak boxes unconfirmed ($before)", before > 0)
    }

    @Test
    fun weakBoxConfirmedWhenScrollingStopsAndTheRateFalls15To10To4Fps() {
        // The v3.5.0 scenario on today's rates: fast slots while scrolling, then still-screen slots.
        for (target in intArrayOf(1, 7)) {
            val others = (0 until GridRegions.COUNT).filter { it != target }
            for (grow in 0..9) {
                for (fast in 0..20) {
                    val paces = LongArray(fast * 2 + 200) { i ->
                        when {
                            i < fast -> 67L          // 15 FPS boost
                            i < fast * 2 -> 100L     // 10 FPS
                            else -> 250L             // 4 FPS still
                        }
                    }
                    for (pattern in listOf(seenTwice, twoOfThree)) {
                        val s = confirmations(target, paces, fast, others.take(grow).toSet(), pattern, 0L, fixed = true)
                        assertTrue("target $target grow $grow fast $fast", s.size >= 2 && s[1])
                    }
                }
            }
        }
    }

    @Test
    fun windowFloorKeepsRealtimeUnchangedAndCoversTwoSlowRevisits() {
        // REALTIME: the 3.6.1 window is the same 4.5 s as before (no change in what confirms).
        assertEquals(
            TemporalConfirm.MAX_GAP_MS,
            RegionTemporal.gapFor(GridScheduler.MAX_HOT_REVISIT_SLOTS, 67L, RegionTemporal.slowSlotMs(0L))
        )
        assertEquals(250L, RegionTemporal.slowSlotMs(0L))
        assertEquals(2_000L, RegionTemporal.slowSlotMs(5_000L))
        // A 40 ms slot measured at SAVER (1 s floor) still gets 12 slots of 1 s.
        assertEquals(12_000L, RegionTemporal.gapFor(GridScheduler.MAX_HOT_REVISIT_SLOTS, 40L, RegionTemporal.slowSlotMs(1_000L)))
        // "2 of the last 3" at LOW: hit, miss, hit with two full 11-slot revisits of 2 s each.
        val rt = RegionTemporal()
        rt.expect(0, GridScheduler.MAX_HOT_REVISIT_SLOTS, 2_000L, RegionTemporal.slowSlotMs(2_000L))
        val h = rt.begin(0, 0L)
        h.add(3, 0.1f, 0.1f, 0.3f, 0.2f)
        h.end()
        rt.begin(0, 22_000L).end()
        rt.begin(0, 44_000L)
        assertFalse(rt.mustWait(0, 3, 0.62f, 0.60f, 0.15f, 0.1f, 0.1f, 0.3f, 0.2f, window = 2, now = 44_000L))
        rt.of(0).end()
    }

    @Test
    fun strongBoxesNeverWaitWhateverTheWindow() {
        val rt = RegionTemporal()
        rt.begin(0, 0L)
        // score >= threshold + margin: masked at once, no history needed.
        assertFalse(rt.mustWait(0, 3, 0.76f, 0.60f, 0.15f, 0.1f, 0.1f, 0.3f, 0.2f, window = 2, now = 0L))
        // bare genitalia >= 0.80: at once.
        assertFalse(rt.mustWait(0, 4, 0.80f, 0.70f, 0.15f, 0.1f, 0.1f, 0.3f, 0.2f, window = 2, now = 0L))
        rt.of(0).end()
    }

    @Test
    fun aHotSquareRunsAgainWithinMaxHotRevisitSlots() {
        val rnd = java.util.Random(3)
        val pair = IntArray(2)
        var worst = 0
        repeat(2_000) {
            var now = 0L
            val s = GridScheduler { now }
            val target = rnd.nextInt(GridRegions.COUNT)
            val content = BooleanArray(GridRegions.COUNT) { rnd.nextFloat() < 0.3f }
            content[target] = true
            val p = floatArrayOf(0.002f, 0.01f, 0.05f, 0.2f, 0.5f)[rnd.nextInt(5)]
            var last = -1
            for (slot in 0 until 300) {
                now = slot * 100L
                for (r in 0 until GridRegions.COUNT) if (r != target && rnd.nextFloat() < p) content[r] = !content[r]
                s.nextPair(GridRegions.ALL_MASK, pair)
                for (r in pair) {
                    if (r < 0) continue
                    if (r == target) {
                        if (last >= 0 && s.isHot(target)) worst = maxOf(worst, slot - last)
                        last = slot
                    }
                    s.onResult(r, if (content[r]) 0.9f else 0f)
                }
            }
        }
        assertTrue("worst hot revisit $worst", worst <= GridScheduler.MAX_HOT_REVISIT_SLOTS)
    }

    // --- GridSweep: 11-square coverage and dual-lane sweep time ---

    @Test
    fun changedScreenStaysPendingUntilAllElevenSquaresAreCovered() {
        val s = GridSweep()
        assertTrue(s.pending)
        assertTrue(s.isDirty(0))
        for (r in 0 until GridRegions.COUNT - 1) {
            s.analysed(r, 1_000L + r * 30L)
            assertFalse(s.isDirty(r))
            assertTrue(s.pending)
        }
        s.analysed(GridRegions.COUNT - 1, 1_300L)
        assertFalse(s.pending)
        assertEquals(300L, s.lastSweepMs)

        // clearRegion marks unchanged cached squares clean without stalling sweepPending.
        s.markChanged()
        assertEquals(GridRegions.ALL_MASK, s.dirtyRegions)
        for (r in 1 until GridRegions.COUNT) s.clearRegion(r)
        s.analysed(0, 1_400L)
        assertFalse(s.pending)
    }

    @Test
    fun afterACutAllElevenSquaresFinishWithinTenDualLaneSlotsInEveryMode() {
        val pair = IntArray(2)
        for (hotCount in listOf(0, 1, 2, 5, 11)) {
            for (cutAt in 0 until 6) {
                val scheduler = GridScheduler { 0L }
                val sweep = GridSweep()
                for (r in 0 until hotCount) scheduler.onResult(r, 0.9f)
                repeat(cutAt) {
                    scheduler.nextPair(GridRegions.ALL_MASK, pair)
                    for (lane in 0..1) {
                        val r = pair[lane]
                        if (r >= 0) scheduler.onResult(r, if (r < hotCount) 0.9f else 0f)
                    }
                }
                sweep.markChanged()
                var slots = 0
                while (sweep.pending) {
                    // On a static follow-up sweep only still-dirty regions stay eligible (6 slots max!).
                    scheduler.nextPair(sweep.dirtyRegions, pair)
                    for (lane in 0..1) {
                        val r = pair[lane]
                        if (r >= 0) {
                            sweep.analysed(r, slots * 40L)
                            scheduler.onResult(r, if (r < hotCount) 0.9f else 0f)
                        }
                    }
                    slots++
                }
                assertTrue("hotCount=$hotCount cutAt=$cutAt took $slots slots", slots <= 6)
            }
        }
    }

    // --- Remote switch: 3-square path is default ON, 0 is fallback ---

    @Test
    fun schedulerDefaultsToThreeSquarePathAndZeroSwitchesToLegacyTiles() {
        assertEquals(DetectionTuning.SCHEDULER_GRID, DetectionTuning.DEFAULT.scheduler)
        assertTrue(DetectionTuning.DEFAULT.usesGrid())
        assertEquals(DetectionTuning.DEFAULT, RemoteConfig.parse(JSONObject("{}")))
        assertEquals(DetectionTuning.DEFAULT, RemoteConfig.parse(JSONObject("""{"scheduler":1}""")))

        val legacy = RemoteConfig.parse(JSONObject("""{"scheduler":0}"""))
        assertEquals(DetectionTuning.SCHEDULER_TILES, legacy.scheduler)
        assertFalse(legacy.usesGrid())

        // Invalid values clamp back to the default (3-square path).
        for (json in listOf("""{"scheduler":2}""", """{"scheduler":-1}""", """{"scheduler":"x"}""", """{"scheduler":null}""")) {
            assertEquals(json, DetectionTuning.SCHEDULER_GRID, RemoteConfig.parse(JSONObject(json)).scheduler)
        }
    }

    @Test
    fun incomingScrollEdgeAlternatesItsPartner() {
        val smallOnly = (1 shl 0) or (1 shl 5)
        assertEquals(5, PreciseSpatialDetector.incomingEdgePartner(smallOnly, edge = 0, alternate = false))
        assertEquals(5, PreciseSpatialDetector.incomingEdgePartner(smallOnly, edge = 0, alternate = true))

        // 4.0.3: a scroll offers only the 3 big squares, so the partner alternates between the other two.
        assertEquals(setOf(1, 2), setOf(false, true).map {
            PreciseSpatialDetector.incomingEdgePartner(GridRegions.BIG_MASK, edge = 0, alternate = it)
        }.toSet())
        assertEquals(-1, PreciseSpatialDetector.incomingEdgePartner(1 shl 0, edge = 0, alternate = true))
    }

    @Test
    fun onlyACandidateTheMaskRulesWouldMaskMakesASquareHot() {
        val tuning = DetectionTuning.DEFAULT
        val th = MaskRules.floorThreshold(0.32f)
        val hot = RegionHotScore()
        val shirt = MaskRules.decide(3, 0.90f, 0.02f, 0.20f, th, tuning)
        assertEquals(MaskRules.SKIP_SKIN, shirt)
        hot.offer(shirt, 0.90f)
        assertEquals(0f, hot.best)
        val scheduler = GridScheduler { 0L }
        scheduler.onResult(1, hot.best)
        assertEquals(GridScheduler.MODE_SEARCH, scheduler.mode)

        val weak = MaskRules.decide(3, 0.48f, 0.02f, 0.90f, th, tuning)
        assertEquals(MaskRules.MASK, weak)
        hot.offer(weak, 0.48f)
        scheduler.onResult(1, hot.best)
        assertEquals(GridScheduler.MODE_TRACK, scheduler.mode)
        assertTrue(scheduler.isHot(1))
    }

    @Test
    fun perfMetricsShowTheThreeSquareSchedulerState() {
        assertEquals("Rács: ki", PerformanceMonitor.schedulerSegment(PerformanceMonitor.SCHEDULER_OFF, 0, -1L))
        assertEquals("Rács: keres, forró 0, kör -", PerformanceMonitor.schedulerSegment(GridScheduler.MODE_SEARCH, 0, -1L))
        assertEquals("Rács: követ, forró 1, kör 200ms", PerformanceMonitor.schedulerSegment(GridScheduler.MODE_TRACK, 1, 200L))
    }

    @Test
    fun maskMergeAllowsTwelveSeparateBlackPlatesInsteadOfCappingAtThree() {
        assertTrue(com.childsafety.engine.policy.MaskMerge.MAX_REGIONS >= 10)
        // 3 columns x 4 rows of separate 100x100 boxes on a 1080x2400 screen (~4.6% total area).
        val count = 12
        val quads = FloatArray(count * 4)
        var i = 0
        for (row in 0 until 4) {
            for (col in 0 until 3) {
                val l = 60f + col * 340f
                val t = 80f + row * 560f
                quads[i * 4] = l
                quads[i * 4 + 1] = t
                quads[i * 4 + 2] = l + 100f
                quads[i * 4 + 3] = t + 100f
                i++
            }
        }
        val groups = com.childsafety.engine.policy.MaskMerge.groupIndices(
            quads, count, com.childsafety.engine.policy.MaskMerge.MAX_REGIONS, gapPx = 13, screenArea = 1080 * 2400
        )
        assertEquals(12, groups.size)
    }
}
