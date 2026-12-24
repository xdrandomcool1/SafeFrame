package com.childsafety.engine

import com.childsafety.engine.ai.GridRegions
import com.childsafety.engine.ai.GridScheduler
import com.childsafety.engine.ai.GridScheduler.Companion.COOL_DOWN_ROUNDS
import com.childsafety.engine.ai.GridScheduler.Companion.IDLE_TO_SEARCH_MS
import com.childsafety.engine.ai.GridScheduler.Companion.MODE_SEARCH
import com.childsafety.engine.ai.GridScheduler.Companion.MODE_TRACK
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 3.5.4: tests for the 11-square multi-scale geometry (3 big + 8 small overlapping squares) and
 * the dual-lane parallel [GridScheduler].
 */
class GridSchedulerTest {

    private var now = 0L
    private val s = GridScheduler { now }
    private val pair = IntArray(2)

    private fun runPairs(slots: Int, eligible: Int = GridRegions.ALL_MASK, score: (Int) -> Float = { 0f }): List<Pair<String, String?>> {
        val out = ArrayList<Pair<String, String?>>(slots)
        repeat(slots) {
            s.nextPair(eligible, pair)
            val r0 = pair[0]
            val r1 = pair[1]
            s.onResult(r0, score(r0))
            if (r1 >= 0) s.onResult(r1, score(r1))
            out.add(GridRegions.name(r0) to if (r1 >= 0) GridRegions.name(r1) else null)
        }
        return out
    }

    private fun region(name: String): Int = (0 until GridRegions.COUNT).first { GridRegions.name(it) == name }

    private fun heat(vararg names: String) {
        for (n in names) s.onResult(region(n), 0.9f)
    }

    // --- geometry ---

    @Test
    fun portraitDividesIntoThreeBigAndEightSmallOverlappingTrueSquares() {
        assertEquals(3, GridRegions.BIG_COUNT)
        assertEquals(8, GridRegions.SMALL_COUNT)
        assertEquals(11, GridRegions.COUNT)
        assertEquals(0x7FF, GridRegions.ALL_MASK)

        val out = IntArray(4)
        // 640x1424 portrait capture (1080x2400 phone):
        // Big squares: 640x640 at y = 0, 392, 784 (~39% overlap).
        GridRegions.bounds(0, 0, 0, 640, 1424, out); assertEquals(listOf(0, 0, 640, 640), out.toList())
        GridRegions.bounds(1, 0, 0, 640, 1424, out); assertEquals(listOf(0, 392, 640, 1032), out.toList())
        GridRegions.bounds(2, 0, 0, 640, 1424, out); assertEquals(listOf(0, 784, 640, 1424), out.toList())

        // Small squares: 8 overlapping 384x384 squares (2 cols x 4 rows, 128 px H-overlap, 37 px V-overlap).
        for (r in GridRegions.BIG_COUNT until GridRegions.COUNT) {
            GridRegions.bounds(r, 0, 0, 640, 1424, out)
            assertEquals("small $r width", 384, out[2] - out[0])
            assertEquals("small $r height", 384, out[3] - out[1])
            assertTrue(out[0] >= 0 && out[2] <= 640)
            assertTrue(out[1] >= 0 && out[3] <= 1424)
        }
        // Horizontal overlap between left & right columns (s1 and s2) is 128 px (33%).
        val left = IntArray(4); val right = IntArray(4)
        GridRegions.bounds(3, 0, 0, 640, 1424, left)
        GridRegions.bounds(4, 0, 0, 640, 1424, right)
        assertEquals(0, left[0]); assertEquals(384, left[2])
        assertEquals(256, right[0]); assertEquals(640, right[2])
        assertTrue("horizontal overlap > 0", left[2] > right[0])
        // Vertical overlap between consecutive rows (s1 and s3).
        val row1 = IntArray(4)
        GridRegions.bounds(5, 0, 0, 640, 1424, row1)
        assertTrue("vertical overlap > 0", left[3] > row1[1])
    }

    @Test
    fun landscapeDividesIntoThreeBigAndEightSmallTrueSquares() {
        val out = IntArray(4)
        GridRegions.bounds(0, 0, 0, 1424, 640, out); assertEquals(listOf(0, 0, 640, 640), out.toList())
        GridRegions.bounds(1, 0, 0, 1424, 640, out); assertEquals(listOf(392, 0, 1032, 640), out.toList())
        GridRegions.bounds(2, 0, 0, 1424, 640, out); assertEquals(listOf(784, 0, 1424, 640), out.toList())
        for (r in GridRegions.BIG_COUNT until GridRegions.COUNT) {
            GridRegions.bounds(r, 0, 0, 1424, 640, out)
            assertEquals("landscape small $r width", 384, out[2] - out[0])
            assertEquals("landscape small $r height", 384, out[3] - out[1])
        }
    }

    // --- search mode (dual-lane parallel) ---

    @Test
    fun searchSweepsAllElevenSquaresInSixParallelSlotsBigFirst() {
        val slots = runPairs(6)
        assertEquals(
            listOf(
                "b1" to "b2",
                "b3" to "s1",
                "s2" to "s3",
                "s4" to "s5",
                "s6" to "s7",
                "s8" to "b1"
            ),
            slots
        )
        assertEquals(MODE_SEARCH, s.mode)
        assertEquals(6, s.revisitSlots(0))
    }

    @Test
    fun resultsUnderThresholdNeverLeaveSearch() {
        runPairs(6) { 0.4499f }
        assertEquals(MODE_SEARCH, s.mode)
    }

    // --- tracking mode (dual-lane parallel: lane 0 = hot, lane 1 = cool sweep) ---

    @Test
    fun trackingRunsHotOnLaneZeroAndSweepsCoolOnLaneOneSimultaneously() {
        s.onResult(region("s3"), 0.45f)
        assertEquals(MODE_TRACK, s.mode)
        assertTrue(s.isHot(region("s3")))

        val slots = runPairs(10) { r -> if (r == region("s3")) 0.8f else 0f }
        // Lane 0 stays locked onto hot s3 every single slot while Lane 1 sweeps all 10 cool regions!
        for ((l0, l1) in slots) {
            assertEquals("s3", l0)
            assertNotEquals("s3", l1)
        }
        val coolSeen = slots.mapNotNull { it.second }.toSet()
        assertEquals(10, coolSeen.size)
        assertEquals(1, s.revisitSlots(region("s3")))
        assertEquals(10, s.revisitSlots(region("b1")))
    }

    @Test
    fun eligibleMaskSkipsStaticRegionsAndDropsLaneOneWhenOnlyOneChanged() {
        // Only s4 moved (bit 6): Lane 0 runs s4, Lane 1 stays idle (-1).
        val maskOne = 1 shl region("s4")
        assertEquals(listOf("s4" to null, "s4" to null), runPairs(2, eligible = maskOne))

        // Only s4 and s5 moved: both run together in parallel every slot.
        val maskTwo = (1 shl region("s4")) or (1 shl region("s5"))
        val two = runPairs(2, eligible = maskTwo)
        assertEquals(setOf("s4", "s5"), setOf(two[0].first, two[0].second))
    }

    // --- revisit bounds, cool-down, idle, reset ---

    @Test
    fun revisitSlotsBoundHoldsAcrossAllHotSets() {
        for (hotCount in listOf(0, 1, 2, 5, 11)) {
            val sch = GridScheduler { 0L }
            val p = IntArray(2)
            for (r in 0 until hotCount) sch.onResult(r, 0.9f)
            val last = IntArray(GridRegions.COUNT) { -1 }
            val maxGap = IntArray(GridRegions.COUNT)
            for (step in 0 until 120) {
                sch.nextPair(GridRegions.ALL_MASK, p)
                for (lane in 0..1) {
                    val r = p[lane]
                    if (r < 0) continue
                    if (last[r] >= 0) maxGap[r] = maxOf(maxGap[r], step - last[r])
                    last[r] = step
                    sch.onResult(r, if (r < hotCount) 0.9f else 0f)
                }
            }
            for (r in 0 until GridRegions.COUNT) {
                assertTrue(
                    "hotCount=$hotCount r=$r gap=${maxGap[r]} bound=${sch.revisitSlots(r)}",
                    maxGap[r] in 1..sch.revisitSlots(r)
                )
            }
        }
    }

    @Test
    fun hotSquareCoolsDownAfterTenMissesAndIdleReturnsToSearch() {
        heat("s2")
        assertTrue(s.isHot(region("s2")))
        repeat(COOL_DOWN_ROUNDS - 1) { s.onResult(region("s2"), 0.2f) }
        assertTrue(s.isHot(region("s2")))
        s.onResult(region("s2"), 0.2f)
        assertFalse(s.isHot(region("s2")))

        now += IDLE_TO_SEARCH_MS
        s.nextPair(GridRegions.ALL_MASK, pair)
        assertEquals(MODE_SEARCH, s.mode)
        assertEquals(0, pair[0]) // back to b1
        assertEquals(1, pair[1]) // and b2
    }

    @Test
    fun resetReturnsToSearchAtFirstBigPair() {
        heat("s5", "s6")
        runPairs(4)
        s.reset()
        assertEquals(MODE_SEARCH, s.mode)
        assertEquals(0, s.hotMask)
        assertEquals(listOf("b1" to "b2"), runPairs(1))
    }

    @Test
    fun badInputsDoNothingAndNeverAllocate() {
        s.onResult(-1, 1f)
        s.onResult(99, 1f)
        s.onResult(0, Float.NaN)
        assertEquals(MODE_SEARCH, s.mode)
        assertEquals(0, s.revisitSlots(-1))
        assertEquals(0, s.revisitSlots(99))
    }

    // --- 4.3.5: skin-first order ---

    private fun skin(vararg best: String) = IntArray(GridRegions.COUNT).also { p ->
        best.forEachIndexed { i, name -> p[region(name)] = 100 - i }
    }

    private fun slot(priority: IntArray, score: Float = 0f): List<Int> {
        s.nextPair(GridRegions.ALL_MASK, pair, priority)
        for (r in pair) if (r >= 0) s.onResult(r, score)
        return pair.toList()
    }

    @Test
    fun skinFirstStartsWithTheBestBigAndTheBestSmallSquare() {
        assertEquals(listOf(region("b3"), region("s7")), slot(skin("s7", "b3", "s5")))
        // Then the next best small one; without any skin the lower number goes first.
        assertEquals(listOf(region("b1"), region("s5")), slot(skin("s7", "b3", "s5")))
    }

    @Test
    fun skinFirstStillSeesEverySquareInSixSlots() {
        val seen = HashSet<Int>()
        repeat(6) { seen.addAll(slot(skin("b2", "s1"))) }
        assertEquals((0 until GridRegions.COUNT).toSet(), seen)
    }

    @Test
    fun aChangeRestartsTheRoundAtTheBestSquare() {
        slot(skin("b1", "s1"))
        slot(skin("b1", "s1"))
        s.contentChanged()
        assertEquals(listOf(region("b1"), region("s1")), slot(skin("b1", "s1")))
    }

    @Test
    fun aConstantlyChangingScreenStillReachesEverySquare() {
        val last = IntArray(GridRegions.COUNT) { 0 }
        for (n in 1..200) {
            s.contentChanged()
            for (r in slot(skin("b1", "s1", "s2"))) if (r >= 0) last[r] = n
            if (n > 11) for (r in last.indices) {
                assertTrue("${GridRegions.name(r)} not seen for ${n - last[r]} slots", n - last[r] <= 11)
            }
        }
    }

    @Test
    fun trackingKeepsTheHotSquareAndSweepsTheRestSkinFirst() {
        heat("s4")
        assertEquals(MODE_TRACK, s.mode)
        val p = skin("s8", "b2")
        val seen = ArrayList<Int>()
        repeat(GridRegions.COUNT - 1) {
            s.nextPair(GridRegions.ALL_MASK, pair, p)
            s.onResult(pair[0], 0.9f)
            assertEquals(region("s4"), pair[0])
            seen.add(pair[1])
        }
        // The big squares first, the best of them leading, then the small ones.
        assertEquals(listOf("b2", "b1", "b3", "s8"), seen.take(4).map { GridRegions.name(it) })
        assertEquals(GridRegions.COUNT - 1, seen.toSet().size)
    }
}
