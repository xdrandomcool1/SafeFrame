package com.childsafety.engine

import com.childsafety.engine.ai.GridRegions
import com.childsafety.engine.ai.GridScheduler
import com.childsafety.engine.ai.GridScheduler.Companion.BIG_CELL_EVERY_SLOTS
import com.childsafety.engine.ai.GridScheduler.Companion.COOL_DOWN_ROUNDS
import com.childsafety.engine.ai.GridScheduler.Companion.HOT_EVERY_SLOTS
import com.childsafety.engine.ai.GridScheduler.Companion.IDLE_TO_SEARCH_MS
import com.childsafety.engine.ai.GridScheduler.Companion.MODE_BIG
import com.childsafety.engine.ai.GridScheduler.Companion.MODE_SEARCH
import com.childsafety.engine.ai.GridScheduler.Companion.MODE_TRACK
import com.childsafety.engine.ai.GridScheduler.Companion.NEIGHBOUR_EVERY_ROUNDS
import com.childsafety.engine.ai.GridScheduler.Companion.OTHER_EVERY_ROUNDS
import java.lang.management.ManagementFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GridSchedulerTest {

    private class FakeClock : GridScheduler.Clock {
        var now = 1_800_000_000_000L
        override fun nowMs() = now
    }

    private val clock = FakeClock()
    private val s = GridScheduler(clock)

    private val searchOrder = listOf(
        "c1r1", "c1r2", "c1r3", "c1r4", "c2r1", "c2r2", "c2r3", "c2r4",
        "big1-2", "big2-3", "big3-4"
    )

    private fun region(name: String) = (0 until GridRegions.COUNT).first { GridRegions.name(it) == name }

    /** Runs [n] slots; [score] is reported for each one. Returns the region names in order. */
    private fun run(n: Int, score: (Int) -> Float? = { 0f }): List<String> = List(n) {
        val r = s.next()
        score(r)?.let { v -> s.onResult(r, v) }
        GridRegions.name(r)
    }

    /** Makes [cells] hot from search mode (each reported once at 0.9). */
    private fun heat(vararg cells: String) {
        for (c in cells) s.onResult(region(c), 0.9f)
        assertEquals(MODE_TRACK, s.mode)
    }

    // --- geometry ---

    @Test
    fun regionsAreTheCellsAndBigTilesInScreenFractions() {
        assertEquals(11, GridRegions.COUNT)
        assertEquals(searchOrder, (0 until GridRegions.COUNT).map { GridRegions.name(it) })
        fun rect(name: String) = region(name).let {
            listOf(GridRegions.left(it), GridRegions.top(it), GridRegions.right(it), GridRegions.bottom(it))
        }
        assertEquals(listOf(0f, 0f, 0.5f, 0.25f), rect("c1r1"))
        assertEquals(listOf(0f, 0.75f, 0.5f, 1f), rect("c1r4"))
        assertEquals(listOf(0.5f, 0.25f, 1f, 0.5f), rect("c2r2"))
        assertEquals(listOf(0.5f, 0.75f, 1f, 1f), rect("c2r4"))
        assertEquals(listOf(0f, 0f, 1f, 0.5f), rect("big1-2"))
        assertEquals(listOf(0f, 0.25f, 1f, 0.75f), rect("big2-3"))
        assertEquals(listOf(0f, 0.5f, 1f, 1f), rect("big3-4"))
        assertEquals(region("c2r3"), GridRegions.cell(1, 2))
        assertEquals(region("big2-3"), GridRegions.big(1))
    }

    @Test
    fun neighboursAreTheFourNeighbourhood() {
        fun names(mask: Int) = (0 until GridRegions.COUNT).filter { mask and (1 shl it) != 0 }
            .map { GridRegions.name(it) }.toSet()
        assertEquals(setOf("c1r2", "c2r1"), names(GridRegions.neighbourMask(region("c1r1"))))
        assertEquals(setOf("c1r2", "c1r4", "c2r3"), names(GridRegions.neighbourMask(region("c1r3"))))
        assertEquals(setOf("c2r1", "c2r3", "c1r2"), names(GridRegions.neighbourMask(region("c2r2"))))
    }

    // --- search mode ---

    @Test
    fun searchRunsTheFixedOrderAndRepeats() {
        assertEquals(searchOrder + searchOrder + searchOrder, run(33))
        assertEquals(MODE_SEARCH, s.mode)
    }

    @Test
    fun resultsUnderTheThresholdNeverLeaveSearch() {
        assertEquals(searchOrder + searchOrder, run(22) { 0.5999f })
        assertEquals(MODE_SEARCH, s.mode)
    }

    // --- tracking ---

    @Test
    fun aHotCellStartsTrackingAndRunsEverySecondSlot() {
        assertEquals(listOf("c1r1"), run(1) { 0.6f })
        assertEquals(MODE_TRACK, s.mode)
        assertTrue(s.isHot(region("c1r1")))
        // The hot cell stays hot; everything else is clean. Every 2nd slot is the hot cell; the
        // background rounds hold one neighbour (of c1r2, c2r1) and two others (of 5 cells + 3 big
        // tiles) each.
        val slots = run(26) { r -> if (GridRegions.name(r) == "c1r1") 0.9f else 0f }
        assertEquals(
            listOf(
                "c1r1", "c1r2", "c1r1", "c1r3", "c1r1", "c1r4",
                "c1r1", "c2r1", "c1r1", "c2r2", "c1r1", "c2r3",
                "c1r1", "c1r2", "c1r1", "c2r4", "c1r1", "big1-2",
                "c1r1", "c2r1", "c1r1", "big2-3", "c1r1", "big3-4",
                "c1r1", "c1r2"
            ),
            slots
        )
    }

    @Test
    fun hotCellsTakeTurnsInEverySecondSlot() {
        assertEquals(2, HOT_EVERY_SLOTS)
        val hot = listOf("c1r1", "c1r3", "c1r4", "c2r2", "c2r4")
        heat("c2r4", "c1r3", "c1r1", "c2r2", "c1r4")
        assertEquals(hot.toSet(), (0 until GridRegions.CELLS).filter { s.isHot(it) }.map { GridRegions.name(it) }.toSet())
        val slots = run(100) { r -> if (GridRegions.name(r) in hot) 0.9f else 0f }
        // Hot slots: the hot cells in region order, over and over. Background slots: never a hot cell.
        assertEquals(List(50) { hot[it % hot.size] }, slots.filterIndexed { i, _ -> i % 2 == 0 })
        assertTrue(slots.filterIndexed { i, _ -> i % 2 == 1 }.none { it in hot })
    }

    @Test
    fun aCellHitWhileTrackingAddsAHotCell() {
        heat("c1r1")
        // c1r2 (a neighbour) is the first background slot and hits.
        assertEquals(listOf("c1r1", "c1r2"), run(2) { 0.9f })
        assertTrue(s.isHot(region("c1r2")))
        // The hot slots now alternate between the two.
        val slots = run(8) { r -> if (s.isHot(r)) 0.9f else 0f }
        assertEquals(listOf("c1r2", "c1r1", "c1r2", "c1r1"), slots.filterIndexed { i, _ -> i % 2 == 0 })
    }

    /**
     * For every possible set of hot cells (all 255), held steady for 40 background rounds: the hot
     * cells take every 2nd slot in turn, each direct neighbour runs exactly once every
     * [NEIGHBOUR_EVERY_ROUNDS] rounds and every other region (big tiles included) exactly once every
     * [OTHER_EVERY_ROUNDS] rounds. Nothing starves, and nothing runs more often than its rate.
     */
    @Test
    fun ratesHoldForEveryHotSetAndNothingStarves() {
        val rounds = 40
        for (set in 1 until (1 shl GridRegions.CELLS)) {
            val sch = GridScheduler(clock)
            val hot = (0 until GridRegions.CELLS).filter { set and (1 shl it) != 0 }
            for (c in hot) sch.onResult(c, 0.9f)
            var neighbours = 0
            for (c in hot) neighbours = neighbours or GridRegions.neighbourMask(c)
            neighbours = neighbours and set.inv()
            // Background round in which each region ran; slot numbers of each hot cell.
            val seen = Array(GridRegions.COUNT) { mutableListOf<Int>() }
            var slot = 0
            while (true) {
                val r = sch.next()
                if (sch.roundsBuilt > rounds) break
                if (set and (1 shl r) != 0) {
                    assertEquals("hot cell in a background slot", 0, slot % HOT_EVERY_SLOTS)
                    seen[r].add(slot)
                } else {
                    assertEquals("background region in a hot slot", 1, slot % HOT_EVERY_SLOTS)
                    seen[r].add(sch.roundsBuilt - 1)
                }
                sch.onResult(r, if (set and (1 shl r) != 0) 0.9f else 0f)
                slot++
            }
            for (r in 0 until GridRegions.COUNT) {
                val tag = "hot=${hot.map { GridRegions.name(it) }} region=${GridRegions.name(r)}"
                val runs = seen[r]
                assertTrue("$tag never ran", runs.isNotEmpty())
                if (set and (1 shl r) != 0) {
                    // Hot: exactly every (hot cells x HOT_EVERY_SLOTS) slots.
                    for (k in 1 until runs.size) {
                        assertEquals(tag, hot.size * HOT_EVERY_SLOTS, runs[k] - runs[k - 1])
                    }
                    continue
                }
                val every = if (neighbours and (1 shl r) != 0) NEIGHBOUR_EVERY_ROUNDS else OTHER_EVERY_ROUNDS
                assertTrue("$tag first run too late", runs.first() < every)
                for (k in 1 until runs.size) assertEquals("$tag gap", every, runs[k] - runs[k - 1])
                assertEquals(tag, rounds / every, runs.size)
            }
        }
    }

    // --- big-tile mode ---

    @Test
    fun aBigTileHitAlternatesTheBigTilesWithACellEveryFourthSlot() {
        assertEquals(4, BIG_CELL_EVERY_SLOTS)
        // Search reaches big2-3 at slot 10 and it hits.
        run(10) { r -> if (GridRegions.name(r) == "big2-3") 0.7f else 0f }
        assertEquals(MODE_BIG, s.mode)
        assertEquals(
            listOf("big3-4", "big1-2", "big2-3", "c1r1", "big3-4", "big1-2", "big2-3"),
            run(7) { 0f }
        )
        // A cell result (here a stray one) changes nothing in big-tile mode.
        s.onResult(region("c1r1"), 0.95f)
        assertEquals(MODE_BIG, s.mode)
        assertEquals(0, s.hotMask)
        assertEquals(listOf("c1r2", "big3-4", "big1-2", "big2-3", "c1r3"), run(5) { 0f })
    }

    /**
     * Ticket E: big-tile mode used to run only the big tiles, so a box whole in one cell only waited
     * up to 61.6 s, and for ever while big-tile hits went on. With a cell slot every 4th slot, held
     * for 400 slots of continuous big-tile hits: every cell runs exactly every 32 slots (first within
     * 32), every big tile exactly every 4, and the mode never ends.
     */
    @Test
    fun bigTileModeBoundsEveryCellsWaitWhileBigHitsGoOn() {
        s.onResult(region("big1-2"), 0.9f)
        val runs = Array(GridRegions.COUNT) { mutableListOf<Int>() }
        for (slot in 0 until 400) {
            val r = s.next()
            runs[r] += slot
            s.onResult(r, if (GridRegions.isBig(r)) 0.9f else 0f)
            clock.now += 200
            assertEquals(MODE_BIG, s.mode)
        }
        val cellGap = GridRegions.CELLS * BIG_CELL_EVERY_SLOTS
        assertEquals(32, cellGap)
        for (r in 0 until GridRegions.COUNT) {
            val tag = GridRegions.name(r)
            val every = if (GridRegions.isBig(r)) BIG_CELL_EVERY_SLOTS else cellGap
            assertTrue("$tag first run at ${runs[r].first()}", runs[r].first() < every)
            for (k in 1 until runs[r].size) assertEquals(tag, every, runs[r][k] - runs[r][k - 1])
            assertEquals(tag, every, s.revisitSlots(r))
        }
    }

    // --- revisit bound (the temporal confirm window is sized with it) ---

    /** The largest gap, in slots, between two runs of each region over [slots] slots. */
    private fun maxGaps(sch: GridScheduler, slots: Int, score: (Int) -> Float): IntArray {
        val last = IntArray(GridRegions.COUNT) { -1 }
        val gap = IntArray(GridRegions.COUNT)
        for (slot in 0 until slots) {
            val r = sch.next()
            if (last[r] >= 0) gap[r] = maxOf(gap[r], slot - last[r])
            last[r] = slot
            sch.onResult(r, score(r))
        }
        return gap
    }

    @Test
    fun revisitSlotsBoundsEveryRegionsGapInEveryMode() {
        // Search: one sweep, exactly.
        assertEquals(List(GridRegions.COUNT) { GridRegions.COUNT }, maxGaps(s, 110) { 0f }.toList())
        for (r in 0 until GridRegions.COUNT) assertEquals(GridRegions.COUNT, s.revisitSlots(r))
        assertEquals(0, s.revisitSlots(-1))
        assertEquals(0, s.revisitSlots(GridRegions.COUNT))
        // Tracking: every possible hot set, held steady.
        var worstQuiet = 0
        for (set in 1 until (1 shl GridRegions.CELLS)) {
            val sch = GridScheduler(clock)
            for (c in 0 until GridRegions.CELLS) if (set and (1 shl c) != 0) sch.onResult(c, 0.9f)
            val bound = IntArray(GridRegions.COUNT) { sch.revisitSlots(it) }
            val gaps = maxGaps(sch, 400) { r -> if (set and (1 shl r) != 0) 0.9f else 0f }
            for (r in 0 until GridRegions.COUNT) {
                assertTrue("hot=$set ${GridRegions.name(r)}: gap ${gaps[r]} > bound ${bound[r]}", gaps[r] <= bound[r])
                assertEquals(bound[r], sch.revisitSlots(r))
                if (set and (1 shl r) == 0) worstQuiet = maxOf(worstQuiet, gaps[r])
            }
        }
        // The QA run of #13 measured 26 slots for a quiet region with one hot cell; over every hot
        // set it is 28 (5.6 s at 5 FPS, 14 s at 2 FPS), well past the 3.4.0 4.5 s confirm gap.
        assertEquals(28, worstQuiet)
        // Tracking with no hot cell left: one tier, every background slot.
        heat("c1r1")
        while (s.isHot(region("c1r1"))) run(1)
        run(3 * GridRegions.COUNT)
        val gaps = maxGaps(s, 200) { 0f }
        for (r in 0 until GridRegions.COUNT) assertTrue(GridRegions.name(r), gaps[r] <= s.revisitSlots(r))
    }

    @Test
    fun aBigTileHitWhileTrackingKeepsTracking() {
        heat("c1r1", "c2r3")
        val mask = s.hotMask
        clock.now += 50_000
        s.onResult(region("big3-4"), 0.6f)
        assertEquals(MODE_TRACK, s.mode)
        assertEquals(mask, s.hotMask)
        assertEquals(listOf("c1r1", "c2r3"), run(4).filterIndexed { i, _ -> i % 2 == 0 })
        // ... but it was a hit: the minute starts again from it.
        clock.now += IDLE_TO_SEARCH_MS - 1
        run(1, score = { null })
        assertEquals(MODE_TRACK, s.mode)
    }

    // --- 1-minute fallback (injected clock) ---

    @Test
    fun aMinuteWithoutAHitReturnsFromBigTilesToSearchAtC1R1() {
        s.onResult(region("big1-2"), 0.8f)
        clock.now += IDLE_TO_SEARCH_MS - 1
        assertEquals(listOf("big2-3"), run(1) { 0f })
        assertEquals(MODE_BIG, s.mode)
        clock.now += 1
        assertEquals(searchOrder, run(11) { 0f })
        assertEquals(MODE_SEARCH, s.mode)
    }

    @Test
    fun aHitRestartsTheMinute() {
        s.onResult(region("big1-2"), 0.8f)
        clock.now += 40_000
        s.onResult(region("big3-4"), 0.61f)
        clock.now += 40_000
        s.next()
        assertEquals(MODE_BIG, s.mode)
        clock.now += 20_000
        assertEquals("c1r1", GridRegions.name(s.next()))
        assertEquals(MODE_SEARCH, s.mode)
    }

    @Test
    fun aMinuteWithoutResultsEndsTrackingToo() {
        heat("c2r2")
        // The caller reported nothing at all (e.g. the frames were skipped): no cool-down, but the
        // minute still runs out.
        assertEquals("c2r2", GridRegions.name(s.next()))
        clock.now += IDLE_TO_SEARCH_MS
        assertEquals(searchOrder.take(3), run(3, score = { null }))
        assertEquals(0, s.hotMask)
    }

    @Test
    fun searchModeKeepsItsPlaceAfterAQuietMinute() {
        run(5)
        clock.now += 5 * IDLE_TO_SEARCH_MS
        assertEquals(searchOrder.drop(5), run(6))
    }

    @Test
    fun onlyTheInjectedClockCounts() {
        // Real time passes; the fake clock does not move: the mode holds.
        s.onResult(region("big2-3"), 0.9f)
        Thread.sleep(5)
        repeat(1000) { s.next() }
        assertEquals(MODE_BIG, s.mode)
    }

    // --- cool-down ---

    @Test
    fun aHotCellCoolsDownAfterTenMissesInARow() {
        heat("c2r2")
        val c = region("c2r2")
        repeat(COOL_DOWN_ROUNDS - 1) { s.onResult(c, 0.3f) }
        assertTrue(s.isHot(c))
        // A hit resets the streak.
        s.onResult(c, 0.65f)
        repeat(COOL_DOWN_ROUNDS - 1) { s.onResult(c, 0f) }
        assertTrue(s.isHot(c))
        s.onResult(c, 0f)
        assertFalse(s.isHot(c))
        // That was the last hot cell, but the minute has not run out: still tracking.
        assertEquals(MODE_TRACK, s.mode)
        assertEquals(0, s.hotMask)
    }

    @Test
    fun withNoHotCellLeftTrackingRunsTheBackgroundUntilTheMinuteEnds() {
        heat("c1r1")
        // c1r1 cools down; nothing else hits.
        while (s.isHot(region("c1r1"))) run(1)
        assertEquals(MODE_TRACK, s.mode)
        // Every slot is a background slot now, all 11 regions in one tier. Once the round built
        // under the old tiers is used up, the regions follow each other in turn.
        run(GridRegions.COUNT)
        val slots = run(44)
        for (name in searchOrder) assertEquals(name, 4, slots.count { it == name })
        // A cell hit makes a hot cell again, without a detour through search.
        s.onResult(region("c2r2"), 0.9f)
        assertEquals(MODE_TRACK, s.mode)
        assertTrue(s.isHot(region("c2r2")))
        assertTrue(run(2).contains("c2r2"))
        // A minute after that hit with nothing new: search at c1r1.
        clock.now += IDLE_TO_SEARCH_MS
        assertEquals(searchOrder, run(11))
        assertEquals(MODE_SEARCH, s.mode)
    }

    @Test
    fun oneCellCoolingKeepsTheOthersTracked() {
        heat("c1r1", "c2r4")
        // Scheduled play: c1r1 keeps hitting, c2r4 goes quiet.
        run(200) { r -> if (GridRegions.name(r) == "c1r1") 0.9f else 0f }
        assertEquals(MODE_TRACK, s.mode)
        assertTrue(s.isHot(region("c1r1")))
        assertFalse(s.isHot(region("c2r4")))
    }

    @Test
    fun scheduledCoolDownTakesTenRounds() {
        heat("c1r1")
        val c = region("c1r1")
        var slots = 0
        var visits = 0
        while (s.isHot(c)) {
            val r = s.next()
            if (r == c) visits++
            s.onResult(r, 0f)
            slots++
        }
        assertEquals(COOL_DOWN_ROUNDS, visits)
        // As the only hot cell it had every 2nd slot.
        assertEquals((COOL_DOWN_ROUNDS - 1) * HOT_EVERY_SLOTS + 1, slots)
        assertEquals(MODE_TRACK, s.mode)
    }

    // --- robustness and cost ---

    @Test
    fun unknownRegionsAndNaNChangeNothing() {
        s.onResult(-1, 0.9f)
        s.onResult(GridRegions.COUNT, 0.9f)
        s.onResult(region("c1r1"), Float.NaN)
        assertEquals(MODE_SEARCH, s.mode)
        assertEquals(searchOrder, run(11))
    }

    @Test
    fun resetGoesBackToSearchAtC1R1() {
        heat("c1r3")
        run(3)
        s.reset()
        assertEquals(MODE_SEARCH, s.mode)
        assertEquals(searchOrder, run(11))
    }

    @Test
    fun nextAndOnResultDoNotAllocate() {
        val bean = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean ?: return
        if (!bean.isThreadAllocatedMemorySupported) return
        bean.isThreadAllocatedMemoryEnabled = true
        val big = region("big2-3")
        fun churn(slots: Int) {
            for (i in 0 until slots) {
                val r = s.next()
                // A mix of all modes: hits on some cells, a big-tile hit now and then, time passing.
                val score = when {
                    r == big && i % 500 == 0 -> 0.9f
                    r % 3 == 0 -> 0.8f
                    else -> 0.1f
                }
                s.onResult(r, score)
                clock.now += 200
            }
        }
        churn(50_000)
        val id = Thread.currentThread().id
        val before = bean.getThreadAllocatedBytes(id)
        churn(100_000)
        val allocated = bean.getThreadAllocatedBytes(id) - before
        // 100 000 slots: anything per call would be megabytes. Allow the measuring call itself.
        assertTrue("allocated $allocated bytes", allocated < 4_096)
    }
}
