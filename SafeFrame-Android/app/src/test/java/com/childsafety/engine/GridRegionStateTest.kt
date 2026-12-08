package com.childsafety.engine

import com.childsafety.engine.ai.DetectionTuning
import com.childsafety.engine.ai.GridGeometry
import com.childsafety.engine.ai.GridRegions
import com.childsafety.engine.ai.GridScheduler
import com.childsafety.engine.ai.GridSweep
import com.childsafety.engine.ai.MaskRules
import com.childsafety.engine.ai.RegionBoard
import com.childsafety.engine.ai.RegionHotScore
import com.childsafety.engine.ai.RegionTemporal
import com.childsafety.engine.ai.TemporalConfirm
import com.childsafety.engine.config.RemoteConfig
import com.childsafety.engine.metrics.PerformanceMonitor
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 3.5.0 (ticket B): the pure state the detector's grid path is built on — where a region lies,
 * which boxes a region keeps between its runs, the temporal check per region, the coverage that
 * keeps a changed still screen analysed — and the `scheduler` switch.
 */
class GridRegionStateTest {

    private fun bounds(region: Int, x: Int, y: Int, w: Int, h: Int): IntArray =
        IntArray(4).also { GridGeometry.bounds(region, x, y, w, h, it) }

    // --- GridGeometry ---

    @Test
    fun portraitCellsAndBigTilesTileTheScreen() {
        assertArrayEquals(intArrayOf(0, 0, 180, 200), bounds(GridRegions.cell(0, 0), 0, 0, 360, 800))
        assertArrayEquals(intArrayOf(0, 600, 180, 800), bounds(GridRegions.cell(0, 3), 0, 0, 360, 800))
        assertArrayEquals(intArrayOf(180, 200, 360, 400), bounds(GridRegions.cell(1, 1), 0, 0, 360, 800))
        assertArrayEquals(intArrayOf(0, 0, 360, 400), bounds(GridRegions.big(0), 0, 0, 360, 800))
        assertArrayEquals(intArrayOf(0, 200, 360, 600), bounds(GridRegions.big(1), 0, 0, 360, 800))
        assertArrayEquals(intArrayOf(0, 400, 360, 800), bounds(GridRegions.big(2), 0, 0, 360, 800))
    }

    @Test
    fun theAnalysedAreaOffsetIsKept() {
        // A cropped band (CaptureMapping): the region is relative to the band, in frame pixels.
        assertArrayEquals(intArrayOf(10, 20 + 200, 10 + 170, 20 + 400), bounds(GridRegions.cell(0, 1), 10, 20, 340, 800))
    }

    @Test
    fun landscapeTurnsTheGridSoCellsStaySquareish() {
        // 800 x 360: rows run left to right, columns top to bottom.
        assertArrayEquals(intArrayOf(0, 0, 200, 180), bounds(GridRegions.cell(0, 0), 0, 0, 800, 360))
        assertArrayEquals(intArrayOf(600, 180, 800, 360), bounds(GridRegions.cell(1, 3), 0, 0, 800, 360))
        assertArrayEquals(intArrayOf(200, 0, 600, 360), bounds(GridRegions.big(1), 0, 0, 800, 360))
    }

    @Test
    fun everyRegionOfALayoutHasTheCellsAspect() {
        for ((w, h) in listOf(360 to 800, 720 to 1600, 800 to 360, 1080 to 2400)) {
            val c = bounds(0, 0, 0, w, h)
            val cellAspect = (c[2] - c[0]).toFloat() / (c[3] - c[1])
            for (r in 0 until GridRegions.COUNT) {
                val b = bounds(r, 0, 0, w, h)
                assertEquals("$w x $h ${GridRegions.name(r)}", cellAspect, (b[2] - b[0]).toFloat() / (b[3] - b[1]), 0.02f)
            }
        }
    }

    // --- RegionBoard: state per region, not per frame ---

    private fun collect(board: RegionBoard<String>, fresh: Int): List<String> =
        ArrayList<String>().also { board.collect(fresh, it) }

    @Test
    fun aRegionKeepsItsBoxesWhileOtherRegionsRun() {
        val board = RegionBoard<String>(8)
        board.begin(0, 0f, 0f, 0.5f, 0.25f)
        board.add(0, 0.1f, 0.05f, 0.3f, 0.2f, 1, "breast@c1r1")
        // The next slots analyse other cells and find nothing: c1r1's box stays in every frame.
        for (cell in 1 until GridRegions.CELLS) {
            board.begin(cell, GridRegions.left(cell), GridRegions.top(cell), GridRegions.right(cell), GridRegions.bottom(cell))
            assertEquals(listOf("breast@c1r1"), collect(board, cell))
        }
    }

    @Test
    fun theRegionsOwnNextRunReplacesItsBoxes() {
        val board = RegionBoard<String>(8)
        board.begin(0, 0f, 0f, 0.5f, 0.25f)
        board.add(0, 0.1f, 0.05f, 0.3f, 0.2f, 1, "old")
        board.begin(0, 0f, 0f, 0.5f, 0.25f)
        assertEquals(emptyList<String>(), collect(board, 0))
        board.add(0, 0.2f, 0.1f, 0.4f, 0.2f, 2, "new")
        assertEquals(listOf("new"), collect(board, 0))
    }

    @Test
    fun aBigTileRunReplacesTheBoxesOfItsCellsButNotOneThatReachesOut() {
        val board = RegionBoard<String>(8)
        val c1r1 = GridRegions.cell(0, 0)
        val c2r2 = GridRegions.cell(1, 1)
        val c1r3 = GridRegions.cell(0, 2)
        board.begin(c1r1, 0f, 0f, 0.5f, 0.25f); board.add(c1r1, 0.1f, 0.05f, 0.3f, 0.2f, 1, "inside")
        board.begin(c2r2, 0.5f, 0.25f, 1f, 0.5f); board.add(c2r2, 0.6f, 0.4f, 0.9f, 0.55f, 2, "reaches row 3")
        board.begin(c1r3, 0f, 0.5f, 0.5f, 0.75f); board.add(c1r3, 0.1f, 0.6f, 0.3f, 0.7f, 1, "row 3")
        // Big tile rows 1-2 = top half: the box wholly inside it goes, the others stay.
        board.begin(GridRegions.big(0), 0f, 0f, 1f, 0.5f)
        assertEquals(listOf("row 3", "reaches row 3"), collect(board, GridRegions.big(0)))
        assertEquals(0, board.count(c1r1))
    }

    @Test
    fun aCellRunReplacesTheBigTilesBoxesInsideThatCell() {
        val board = RegionBoard<String>(8)
        val big = GridRegions.big(0)
        board.begin(big, 0f, 0f, 1f, 0.5f)
        board.add(big, 0.1f, 0.05f, 0.3f, 0.2f, 1, "in c1r1")
        board.add(big, 0.4f, 0.1f, 0.7f, 0.3f, 1, "across the column seam")
        board.begin(GridRegions.cell(0, 0), 0f, 0f, 0.5f, 0.25f)
        assertEquals(listOf("across the column seam"), collect(board, GridRegions.cell(0, 0)))
    }

    @Test
    fun freshBoxesComeFirstAndDuplicatesOfOneObjectCollapse() {
        val board = RegionBoard<String>(8)
        val big = GridRegions.big(0)
        board.begin(big, 0f, 0f, 1f, 0.5f)
        board.add(big, 0.40f, 0.10f, 0.70f, 0.30f, 1, "big: breast")
        board.add(big, 0.40f, 0.10f, 0.70f, 0.30f, 2, "big: buttocks, same place")
        // The cell c2r1 sees the same breast a little shifted (not wholly inside: it is kept).
        val c2r1 = GridRegions.cell(1, 0)
        board.begin(c2r1, 0.5f, 0f, 1f, 0.25f)
        board.add(c2r1, 0.42f, 0.11f, 0.71f, 0.30f, 1, "cell: breast")
        assertEquals(listOf("cell: breast", "big: buttocks, same place"), collect(board, c2r1))
    }

    @Test
    fun aFullRegionRefusesMoreAndClearForgetsAll() {
        val board = RegionBoard<String>(2)
        board.begin(3, 0f, 0.75f, 0.5f, 1f)
        assertTrue(board.add(3, 0.1f, 0.8f, 0.2f, 0.9f, 1, "a"))
        assertTrue(board.add(3, 0.3f, 0.8f, 0.4f, 0.9f, 1, "b"))
        assertFalse(board.add(3, 0.1f, 0.9f, 0.2f, 1f, 1, "c"))
        assertEquals(2, board.total())
        board.clear()
        assertEquals(0, board.total())
    }

    // --- RegionTemporal: "2 of the last 3" per region ---

    private fun weakWaits(t: TemporalConfirm): Boolean =
        t.mustWait(3, 0.62f, 0.60f, 0.15f, 0.1f, 0.1f, 0.3f, 0.2f, window = 2)

    @Test
    fun aWeakBoxIsConfirmedByItsRegionsEarlierRunWhateverRanInBetween() {
        val rt = RegionTemporal()
        var now = 1_000L
        val c1r1 = rt.of(0)
        c1r1.begin(now)
        assertTrue(weakWaits(c1r1))
        c1r1.add(3, 0.1f, 0.1f, 0.3f, 0.2f)
        c1r1.end()
        // Five other regions run (their histories, not c1r1's, move on).
        for (r in 1..5) {
            now += 200
            rt.of(r).begin(now)
            rt.of(r).end()
        }
        now += 200
        c1r1.begin(now)
        assertFalse(weakWaits(c1r1))
    }

    @Test
    fun anotherRegionsHistoryDoesNotConfirm() {
        val rt = RegionTemporal()
        rt.of(0).begin(1_000L); rt.of(0).add(3, 0.1f, 0.1f, 0.3f, 0.2f); rt.of(0).end()
        rt.of(GridRegions.big(0)).begin(1_200L)
        assertTrue(weakWaits(rt.of(GridRegions.big(0))))
    }

    @Test
    fun theRunBeforeTheLastStillConfirmsAndResetForgets() {
        val rt = RegionTemporal()
        val t = rt.of(5)
        t.begin(1_000L); t.add(3, 0.1f, 0.1f, 0.3f, 0.2f); t.end()
        t.begin(1_400L); t.end() // missed once (scroll, a plate)
        t.begin(1_800L)
        assertFalse(weakWaits(t))
        t.end()
        rt.reset()
        t.begin(2_000L)
        assertTrue(weakWaits(t))
    }

    // --- GridSweep: coverage and sweep time ---

    @Test
    fun aChangedScreenStaysPendingUntilEveryRegionWasLookedAt() {
        val s = GridSweep()
        assertTrue(s.pending)
        // Ticket E: the 8 cells alone no longer clear it (a box across a cell seam is whole only in
        // a big tile) ...
        for (cell in 0 until GridRegions.CELLS) {
            s.analysed(cell, cell * 200L)
            assertTrue(s.pending)
        }
        s.analysed(GridRegions.big(0), 1_600L)
        s.analysed(GridRegions.big(1), 1_800L)
        assertTrue(s.pending)
        s.analysed(GridRegions.big(2), 2_000L)
        assertFalse(s.pending)
        s.markChanged()
        assertTrue(s.pending)
        assertEquals(GridRegions.ALL_MASK, s.dirtyRegions)
    }

    @Test
    fun aBigTileClearsOnlyItself() {
        val s = GridSweep()
        // ... and the big tiles alone no longer clear their cells (a box whole only in a cell).
        for (big in 0 until GridRegions.BIG_TILES) s.analysed(GridRegions.big(big), big * 200L)
        assertTrue(s.pending)
        assertEquals((1 shl GridRegions.CELLS) - 1, s.dirtyRegions)
    }

    /**
     * The cascade's loop on a still screen after a cut: while [GridSweep.pending] every frame is
     * analysed (no 4 s rescan), one scheduler slot each. In search mode every region is analysed
     * within one sweep (11 slots) wherever in the order the cut lands; in tracking and big-tile mode
     * within the mode's longest revisit ([GridScheduler.revisitSlots]).
     */
    @Test
    fun afterACutEveryRegionIsAnalysedWithinOneSweepWhateverSlotItLandsOn() {
        fun slotsUntilSwept(scheduler: GridScheduler, sweep: GridSweep, hot: Int): Int {
            sweep.markChanged()
            var seen = 0
            var slots = 0
            while (sweep.pending) {
                val r = scheduler.next()
                sweep.analysed(r, slots * 200L)
                scheduler.onResult(r, if (hot and (1 shl r) != 0) 0.9f else 0f)
                seen = seen or (1 shl r)
                slots++
                assertTrue("no end after $slots slots", slots < 1_000)
            }
            assertEquals(GridRegions.ALL_MASK, seen)
            return slots
        }

        for (cutAt in 0 until 2 * GridRegions.COUNT) {
            val scheduler = GridScheduler { 0L }
            val sweep = GridSweep()
            repeat(cutAt) { sweep.analysed(scheduler.next(), 0L) }
            assertEquals("search, cut at slot $cutAt", GridRegions.COUNT, slotsUntilSwept(scheduler, sweep, 0))
        }
        for (hot in listOf(0b1, 0b1000_0001, 0b0110_0110, 0b1111_1110)) {
            for (cutAt in 0 until 40) {
                val scheduler = GridScheduler { 0L }
                val sweep = GridSweep()
                for (c in 0 until GridRegions.CELLS) if (hot and (1 shl c) != 0) scheduler.onResult(c, 0.9f)
                repeat(cutAt) {
                    val r = scheduler.next()
                    scheduler.onResult(r, if (hot and (1 shl r) != 0) 0.9f else 0f)
                }
                val bound = (0 until GridRegions.COUNT).maxOf { scheduler.revisitSlots(it) }
                val slots = slotsUntilSwept(scheduler, sweep, hot)
                assertTrue("tracking hot=$hot cut at $cutAt: $slots > $bound", slots <= bound)
            }
        }
        for (cutAt in 0 until 40) {
            val scheduler = GridScheduler { 0L }
            val sweep = GridSweep()
            scheduler.onResult(GridRegions.big(1), 0.9f)
            repeat(cutAt) { scheduler.next() }
            val slots = slotsUntilSwept(scheduler, sweep, GridRegions.BIG_MASK)
            assertEquals(GridScheduler.MODE_BIG, scheduler.mode)
            assertTrue("big, cut at $cutAt: $slots", slots <= GridRegions.CELLS * GridScheduler.BIG_CELL_EVERY_SLOTS)
        }
    }

    @Test
    fun sweepTimeIsMeasuredOverAllElevenRegions() {
        val s = GridSweep()
        assertEquals(-1L, s.lastSweepMs)
        for (r in 0 until GridRegions.COUNT) s.analysed(r, 10_000L + r * 200L)
        assertEquals(2_000L, s.lastSweepMs)
        // The next sweep starts at the last region of the previous one.
        for (r in 0 until GridRegions.COUNT) s.analysed(r, 12_200L + r * 200L)
        assertEquals(2_200L, s.lastSweepMs)
        s.clearDirty()
        assertFalse(s.pending)
        s.reset()
        assertTrue(s.pending)
    }

    // --- The slot loop the detector runs, on the pure parts ---

    @Test
    fun aBoxInOneCellIsFoundWithinASweepAndStaysMaskedWhileOtherRegionsRun() {
        var now = 0L
        val scheduler = GridScheduler { now }
        val board = RegionBoard<String>(8)
        val target = GridRegions.cell(1, 2) // c2r3
        val frames = ArrayList<List<String>>()
        for (slot in 0 until 16) {
            val region = scheduler.next()
            board.begin(region, GridRegions.left(region), GridRegions.top(region), GridRegions.right(region), GridRegions.bottom(region))
            var best = 0f
            // The fake model finds the box in every region that holds all of it (c2r3, big 2-3, big 3-4).
            if (GridRegions.left(region) <= 0.6f && GridRegions.top(region) <= 0.55f &&
                GridRegions.right(region) >= 0.9f && GridRegions.bottom(region) >= 0.7f
            ) {
                board.add(region, 0.6f, 0.55f, 0.9f, 0.7f, 1, "box")
                best = 0.8f
            }
            scheduler.onResult(region, best)
            frames += collect(board, region)
            now += 200L
        }
        // Search order: c1r1..c1r4, c2r1, c2r2, c2r3 -> found on slot 6 (1.2 s at 5 FPS).
        assertTrue(frames.take(6).all { it.isEmpty() })
        assertTrue(frames.drop(6).all { it == listOf("box") })
        assertTrue(scheduler.mode != GridScheduler.MODE_SEARCH)
    }

    // --- The remote switch ---

    @Test
    fun schedulerDefaultsToTheTilePath() {
        // Ticket E (owner's decision 2026-12-08): 3.5.0 ships with the 3.4.0 path on.
        assertEquals(DetectionTuning.SCHEDULER_TILES, DetectionTuning.DEFAULT.scheduler)
        assertEquals(DetectionTuning.SCHEDULER_TILES, RemoteConfig.parse(JSONObject("{}")).scheduler)
        assertFalse(DetectionTuning.DEFAULT.usesGrid(live = true))
        // "scheduler": 0 is the default itself.
        assertEquals(DetectionTuning.DEFAULT, RemoteConfig.parse(JSONObject("""{"scheduler":0}""")))
    }

    @Test
    fun schedulerOneTurnsTheGridOnAndChangesNothingElse() {
        val t = RemoteConfig.parse(JSONObject("""{"scheduler":1}"""))
        assertEquals(DetectionTuning.SCHEDULER_GRID, t.scheduler)
        assertTrue(t.usesGrid(live = true))
        // Every other value (tiles, skin rule, confirm window, thresholds...) is the default.
        assertEquals(DetectionTuning.DEFAULT.copy(scheduler = DetectionTuning.SCHEDULER_GRID), t)
        assertEquals(2, t.tiles)
    }

    @Test
    fun anythingElseIsClampedToTheTilePath() {
        for (json in listOf(
            """{"scheduler":2}""", """{"scheduler":-1}""", """{"scheduler":"x"}""", """{"scheduler":null}""",
            """{"scheduler":true}"""
        )) {
            assertEquals(json, DetectionTuning.SCHEDULER_TILES, RemoteConfig.parse(JSONObject(json)).scheduler)
        }
        assertEquals(DetectionTuning.SCHEDULER_TILES, DetectionTuning(scheduler = 7).clamped().scheduler)
        assertEquals(DetectionTuning.SCHEDULER_GRID, DetectionTuning(scheduler = 1).clamped().scheduler)
    }

    // --- Ticket E: the score the scheduler gets is the post-filter one ---

    @Test
    fun onlyACandidateTheMaskRulesWouldMaskMakesARegionHot() {
        val tuning = DetectionTuning.DEFAULT
        val th = MaskRules.floorThreshold(0.32f) // exposed breast, raised to the 0.60 floor
        val hot = RegionHotScore()
        // Raw 0.90, but a skin-coloured share of 20 %: the skin filter drops it.
        val shirt = MaskRules.decide(3, 0.90f, 0.02f, 0.20f, th, tuning)
        assertEquals(MaskRules.SKIP_SKIN, shirt)
        hot.offer(shirt, 0.90f)
        // Raw 0.75 on a tiny box (0.05 % of the screen): the size rule asks for 0.80.
        val icon = MaskRules.decide(3, 0.75f, 0.0005f, 0.90f, th, tuning)
        assertEquals(MaskRules.SKIP_SIZE, icon)
        hot.offer(icon, 0.75f)
        hot.offer(MaskRules.BELOW, 0.55f)
        assertTrue(hot.best < GridScheduler.HOT_SCORE)
        assertEquals(0f, hot.best)
        // Such a region would have entered tracking with the raw score; now search goes on.
        val scheduler = GridScheduler { 0L }
        scheduler.onResult(GridRegions.cell(0, 1), hot.best)
        assertEquals(GridScheduler.MODE_SEARCH, scheduler.mode)
        // A weak box the rules mask (it still waits for its temporal confirmation) does count.
        val weak = MaskRules.decide(3, 0.65f, 0.02f, 0.90f, th, tuning)
        assertEquals(MaskRules.MASK, weak)
        hot.offer(weak, 0.65f)
        assertEquals(0.65f, hot.best)
        scheduler.onResult(GridRegions.cell(0, 1), hot.best)
        assertEquals(GridScheduler.MODE_TRACK, scheduler.mode)
        hot.reset()
        assertEquals(0f, hot.best)
    }

    // --- Ticket E: the confirm window follows the region's revisit ---

    @Test
    fun theConfirmWindowIsTheRevisitTimeWithinItsLimits() {
        assertEquals(TemporalConfirm.MAX_GAP_MS, RegionTemporal.gapFor(0, 0L))
        assertEquals(TemporalConfirm.MAX_GAP_MS, RegionTemporal.gapFor(11, 200L)) // search at 5 FPS: 2.4 s
        assertEquals(5_800L, RegionTemporal.gapFor(28, 200L))
        assertEquals(14_500L, RegionTemporal.gapFor(28, 500L))
        // A 4 s still-screen rescan counts as the slowest scan pace (2 s).
        assertEquals(RegionTemporal.gapFor(5, 2_000L), RegionTemporal.gapFor(5, 4_000L))
        // A cell in big-tile mode at that pace: 33 slots of 2 s.
        assertEquals(66_000L, RegionTemporal.gapFor(32, 2_000L))
        val rt = RegionTemporal()
        rt.expect(3, 28, 500L)
        assertEquals(14_500L, rt.maxGapMs(3))
        rt.reset()
        assertEquals(TemporalConfirm.MAX_GAP_MS, rt.maxGapMs(3))
    }

    /**
     * Ticket E: while tracking, a quiet region comes back after up to 28 slots (5.6 s at 5 FPS, 14 s
     * at 2 FPS), past the 3.4.0 4.5 s, so its weak box was never confirmed. With the window tied to
     * the revisit, every region's weak box is confirmed by its next run, in every mode and pace,
     * exactly as the detector drives it (begin, mustWait, add, end, onResult, expect).
     */
    @Test
    fun aWeakBoxInAnyRegionIsConfirmedByItsNextRunInEveryModeAndPace() {
        val hotSets = listOf(-1, 0, 0b1, 0b1000_0001, 0b0110_0110)
        for (slotMs in listOf(125L, 200L, 500L, 1_000L, 2_000L)) {
            for (set in hotSets) {
                var now = 1_000_000L
                val scheduler = GridScheduler { now }
                when {
                    set == -1 -> scheduler.onResult(GridRegions.big(0), 0.9f) // big-tile mode
                    set > 0 -> for (c in 0 until GridRegions.CELLS) if (set and (1 shl c) != 0) scheduler.onResult(c, 0.9f)
                }
                val rt = RegionTemporal()
                val runs = IntArray(GridRegions.COUNT)
                var longest = 0L
                val lastAt = LongArray(GridRegions.COUNT) { -1L }
                for (slot in 0 until 300) {
                    val r = scheduler.next()
                    val t = rt.begin(r, now)
                    // The weak box in the middle of the region (frame-normalized), every run.
                    val l = GridRegions.left(r) + 0.1f; val tp = GridRegions.top(r) + 0.05f
                    val rr = l + 0.2f; val b = tp + 0.1f
                    val waits = t.mustWait(3, 0.62f, 0.60f, 0.15f, l, tp, rr, b, window = 2)
                    val tag = "slotMs=$slotMs hot=$set ${GridRegions.name(r)} run ${runs[r]}"
                    assertEquals(tag, runs[r] == 0, waits)
                    t.add(3, l, tp, rr, b)
                    t.end()
                    if (lastAt[r] >= 0) longest = maxOf(longest, now - lastAt[r])
                    lastAt[r] = now
                    runs[r]++
                    // Hot cells keep hitting; elsewhere the box is the weak one, scored like the
                    // detector would only for the tracked set (the others stay quiet to hold the mode).
                    val inSet = if (set == -1) GridRegions.isBig(r) else set > 0 && (set and (1 shl r)) != 0
                    scheduler.onResult(r, if (inSet) 0.9f else 0f)
                    rt.expect(r, scheduler.revisitSlots(r), slotMs)
                    now += slotMs
                }
                for (r in 0 until GridRegions.COUNT) assertTrue("${GridRegions.name(r)} ran", runs[r] >= 2)
                if (slotMs >= 500L && set > 0) {
                    assertTrue("hot=$set at $slotMs ms: longest gap $longest", longest > TemporalConfirm.MAX_GAP_MS)
                }
            }
        }
    }

    @Test
    fun aRunOutsideTheWindowDoesNotConfirm() {
        val rt = RegionTemporal()
        val r = GridRegions.cell(1, 3)
        rt.begin(r, 0L).also { it.add(3, 0.6f, 0.8f, 0.8f, 0.9f); it.end() }
        rt.expect(r, 10, 200L) // window: max(11 x 200, 4.5 s) = 4.5 s
        assertTrue(rt.begin(r, 4_501L).mustWait(3, 0.62f, 0.60f, 0.15f, 0.6f, 0.8f, 0.8f, 0.9f, window = 2))
        rt.of(r).end()
        val r2 = GridRegions.cell(0, 3)
        rt.begin(r2, 0L).also { it.add(3, 0.1f, 0.8f, 0.3f, 0.9f); it.end() }
        rt.expect(r2, 28, 500L) // 14.5 s
        assertFalse(rt.begin(r2, 14_000L).mustWait(3, 0.62f, 0.60f, 0.15f, 0.1f, 0.8f, 0.3f, 0.9f, window = 2))
    }

    @Test
    fun theProofRoomNeverTakesTheGrid() {
        assertFalse(DetectionTuning.DEFAULT.usesGrid(live = false))
    }

    // --- [PerfMetrics] ---

    @Test
    fun perfMetricsShowTheSchedulerState() {
        assertEquals("Rács: ki", PerformanceMonitor.schedulerSegment(PerformanceMonitor.SCHEDULER_OFF, 0, -1L))
        assertEquals("Rács: keres, forró 0, kör -", PerformanceMonitor.schedulerSegment(GridScheduler.MODE_SEARCH, 0, -1L))
        assertEquals("Rács: követ, forró 3, kör 2200ms", PerformanceMonitor.schedulerSegment(GridScheduler.MODE_TRACK, 3, 2_200L))
        assertEquals("Rács: nagy, forró 0, kör 600ms", PerformanceMonitor.schedulerSegment(GridScheduler.MODE_BIG, 0, 600L))
    }
}
