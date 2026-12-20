package com.childsafety.engine

import android.graphics.Rect
import android.graphics.RectF
import com.childsafety.engine.ai.DetectedObject
import com.childsafety.engine.ai.DetectionTuning
import com.childsafety.engine.ai.GridRegions
import com.childsafety.engine.ai.GridSweep
import com.childsafety.engine.ai.MotionModeLatch
import com.childsafety.engine.ai.PlateMemory
import com.childsafety.engine.ai.PreciseSpatialDetector
import com.childsafety.engine.ai.rect
import com.childsafety.engine.ai.RegionBoard
import com.childsafety.engine.ai.SafetyCascadeEngine
import com.childsafety.engine.ai.ScrollEstimator
import com.childsafety.engine.ai.ScrollMotion
import com.childsafety.engine.config.SteadyPlateTuning
import com.childsafety.engine.policy.MaskAction
import com.childsafety.engine.policy.PolicyEngine
import com.childsafety.engine.policy.ResolvedMaskRegion
import com.childsafety.engine.policy.SafetyCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

/**
 * 3.6.2: plates that follow a scroll and survive a busy video. Unit tests of the new pieces plus a
 * deterministic timeline SIMULATION of the live path (3.6.1 vs 3.6.2), whose numbers are printed
 * and go into docs/changelogs/android/v3.6.2.md. The simulation is a model (see [Sim]), not a
 * phone measurement.
 */
class ScrollAndVideoMotionTest {

    // ---------------------------------------------------------------- unit tests of the new code

    private fun texturedProfile(out: IntArray, offset: Int) {
        for (i in out.indices) {
            val y = i + offset
            out[i] = 60 + ((y * 37) % 97) + if (y % 11 == 0) 80 else 0
        }
    }

    @Test
    fun scrollMotionMeasuresAShiftAndItsSpeed() {
        val m = ScrollMotion()
        texturedProfile(m.profile, 0)
        assertTrue(!m.measureProfile(1_000))
        texturedProfile(m.profile, 10) // content moved up by 10 rows
        assertTrue(m.measureProfile(1_100))
        assertEquals(-10f / ScrollMotion.ROWS, m.lastDy, 0.5f / ScrollMotion.ROWS)
        assertEquals(m.lastDy / 100f, m.velocityPerMs, 1e-6f)
        // The same frame again: no motion, nothing to follow.
        texturedProfile(m.profile, 10)
        assertTrue(!m.measureProfile(1_200))
        assertEquals(0f, m.lastDy, 0f)
    }

    @Test
    fun aFlatScreenIsNeverAScroll() {
        val m = ScrollMotion()
        m.profile.fill(120)
        m.measureProfile(0)
        m.profile.fill(120)
        assertTrue(!m.measureProfile(100))
        m.profile.fill(ScrollEstimator.EMPTY)
        assertTrue(!m.measureProfile(200))
    }

    @Test
    fun boardBoxesMoveWithTheScrollAndOldOrOffScreenOnesGo() {
        val board = RegionBoard<String>(8)
        val at = LongArray(GridRegions.COUNT)
        board.add(0, 0.1f, 0.2f, 0.4f, 0.3f, 1, "a")
        board.add(0, 0.1f, 0.02f, 0.4f, 0.05f, 1, "off")
        board.add(2, 0.1f, 0.7f, 0.4f, 0.8f, 1, "b")
        at[0] = 1_000; at[2] = 0
        val moved = ArrayList<Pair<String, Float>>()
        board.shift(-0.1f, 1_600, at, PlateMemory.MOTION_HOLD_MS) { p, dy -> moved.add(p to dy); p }
        assertEquals(1, board.count(0)) // "off" left the frame
        assertEquals(0, board.count(2)) // not analysed for 1.6 s
        assertEquals(listOf("a" to -0.1f), moved)
        val out = ArrayList<String>()
        board.collect(-1, out)
        assertEquals(listOf("a"), out)
    }

    @Test
    fun boxesOutliveASceneCutOnlyUntilTheirSquareIsDue() {
        val board = RegionBoard<String>(8)
        val at = LongArray(GridRegions.COUNT)
        board.add(0, 0.1f, 0.1f, 0.2f, 0.2f, 1, "old")
        board.add(1, 0.1f, 0.4f, 0.2f, 0.5f, 1, "fresh")
        at[0] = 1_000; at[1] = 1_300
        board.dropStale(at, cutAtMs = 1_200, nowMs = 1_200, maxAgeMs = 250)
        assertEquals(1, board.count(0))
        board.dropStale(at, cutAtMs = 1_200, nowMs = 1_260, maxAgeMs = 250)
        assertEquals(0, board.count(0))
        assertEquals(1, board.count(1))
    }

    private fun det(t: Float, b: Float) = DetectedObject(SafetyCategory.NUDITY, 0.8f, rect(0.2f, t, 0.6f, b), 3)

    @Test
    fun plateMemoryHoldsMovedBoxesOnlyWhileBlackAndNotTooLong() {
        // The 4.0.1 PLATE_LAG grace below is steady-flag-ON behavior: inject it explicitly.
        val previous = SteadyPlateTuning.current
        SteadyPlateTuning.current = SteadyPlateTuning.ALL_ON
        try {
        val m = PlateMemory()
        val black = { _: RectF -> 1f }
        m.merge(listOf(det(0.4f, 0.5f)), 0, sceneCut = false, blackShare = black)
        m.markMoved()
        assertEquals(1, m.merge(emptyList(), 1_000, sceneCut = false, blackShare = black).size)
        m.markMoved()
        assertEquals(0, m.merge(emptyList(), PlateMemory.MOTION_HOLD_MS, sceneCut = false, blackShare = black).size)
        // Moved, but no plate over the new place: held only while the plate may still be on its way
        // there (4.0.1, steady ON), then not.
        m.merge(listOf(det(0.4f, 0.5f)), 10_000, sceneCut = false, blackShare = black)
        m.shift(-0.1f)
        assertEquals(1, m.merge(emptyList(), 10_100, sceneCut = false, blackShare = { 0f }).size)
        assertEquals(0, m.merge(emptyList(), 10_100 + PlateMemory.PLATE_LAG_MS, sceneCut = false, blackShare = { 0f }).size)
        } finally {
            SteadyPlateTuning.current = previous
        }
    }

    @Test
    fun leadGrowsPlatesOnlyAheadAndIsCapped() {
        assertEquals(0f, SafetyCascadeEngine.motionLead(0f, 80), 0f)
        assertEquals(-0.0001f * 230, SafetyCascadeEngine.motionLead(-0.0001f, 80), 1e-6f)
        assertEquals(SafetyCascadeEngine.MAX_LEAD, SafetyCascadeEngine.motionLead(0.01f, 80), 0f)
        assertEquals(2, SafetyCascadeEngine.incomingEdge(-0.01f, portrait = true))
        assertEquals(0, SafetyCascadeEngine.incomingEdge(0.01f, portrait = true))
        assertEquals(-1, SafetyCascadeEngine.incomingEdge(0.01f, portrait = false))
        assertEquals(-1, SafetyCascadeEngine.incomingEdge(0f, portrait = true))

        val region = ResolvedMaskRegion(
            SafetyCategory.NUDITY, MaskAction.MASK_SOLID_SHIELD,
            Rect().apply { left = 10; top = 500; right = 300; bottom = 900 }, 0.8f
        )
        val up = PolicyEngine.growAhead(region, -200, 2400).screenBounds
        assertEquals(300, up.top); assertEquals(900, up.bottom); assertEquals(10, up.left); assertEquals(300, up.right)
        val down = PolicyEngine.growAhead(region, 2000, 2400).screenBounds
        assertEquals(500, down.top); assertEquals(2400, down.bottom)
        assertEquals(-240, PolicyEngine.leadPixels(-0.1f, 2400, null))
        assertEquals(0, PolicyEngine.leadPixels(0f, 2400, null))
    }

    @Test
    fun motionKillSwitchParsesAndClamps() {
        assertTrue(DetectionTuning.DEFAULT.motionOn)
        assertTrue(!DetectionTuning(motion = DetectionTuning.MOTION_OFF).clamped().motionOn)
        assertTrue(DetectionTuning(motion = 7).clamped().motionOn)
    }

    // ------------------------------------------- 3.6.3 fix: motion state (MotionModeLatch)

    /** A realistic clock: 0 is the latch's "never" marker, as in the live code. */
    private val T = 10_000L

    @Test
    fun localizedMotionNeverSwitchesTheWholeScreenToBigSquares() {
        val latch = MotionModeLatch()
        val videoBlock = 1L shl (6 * 8 + 6)
        assertTrue(!latch.update(T + 0, blank = false, broad = false, strongMask = videoBlock, continuousWindowMs = 400))
        // The small squares keep running; the block is tracked without changing plate geometry.
        assertTrue(!latch.scrollMode)
        assertTrue(!latch.shieldHold)
        assertEquals(videoBlock, latch.movingBlockMask)
        // The next frame continues the same local motion: still only that block, never broad.
        latch.update(T + 100, blank = false, broad = false, strongMask = videoBlock, continuousWindowMs = 400)
        assertEquals(videoBlock, latch.movingBlockMask)
        assertTrue(!latch.continuousBroad)
        assertTrue(!latch.scrollMode)
        // 2.5 s after the animation stops the motion hold ends and the small squares are swept again.
        assertTrue(!latch.update(T + 2_000, blank = false, broad = false, strongMask = 0L, continuousWindowMs = 400))
        assertEquals(videoBlock, latch.movingBlockMask)
        assertTrue(latch.update(T + 100 + MotionModeLatch.HOLD_MS, blank = false, broad = false, strongMask = 0L, continuousWindowMs = 400))
        assertEquals(0L, latch.movingBlockMask)
        assertTrue(latch.smallSquaresDue)
        assertTrue(!latch.refinePending)
    }

    @Test
    fun broadScrollRefinesMotionStateAfter320msAndClearsHoldAfter2500ms() {
        assertEquals(320L, SafetyCascadeEngine.SCROLL_REFINE_MS)
        assertEquals(2_500L, SafetyCascadeEngine.SCROLL_HOLD_MS)
        val latch = MotionModeLatch()
        latch.update(T + 0, blank = false, broad = true, strongMask = -1L, continuousWindowMs = 400)
        assertTrue(latch.scrollMode && latch.shieldHold)
        assertEquals(-1L, latch.movingBlockMask)
        // Still within the refine time: scroll mode remains active; the follow-up wakes at 320 ms.
        assertTrue(!latch.update(T + 200, blank = false, broad = false, strongMask = 0L, continuousWindowMs = 400))
        assertTrue(latch.scrollMode)
        assertEquals(140L, latch.refineDelayMs(T + 200))
        // 320 ms of stillness: small squares are due again; visible boxes stay precise throughout.
        assertTrue(latch.update(T + 320, blank = false, broad = false, strongMask = 0L, continuousWindowMs = 400))
        assertTrue(!latch.scrollMode)
        assertTrue(latch.smallSquaresDue)
        assertTrue(latch.shieldHold)
        assertEquals(-1L, latch.movingBlockMask)
        assertEquals(MotionModeLatch.HOLD_MS - 320 + 20, latch.refineDelayMs(T + 320))
        // 2.5 s: the motion hold clears; no geometry change was needed because boxes stayed precise.
        assertTrue(latch.update(T + MotionModeLatch.HOLD_MS, blank = false, broad = false, strongMask = 0L, continuousWindowMs = 400))
        assertTrue(!latch.shieldHold)
        assertEquals(0L, latch.movingBlockMask)
        assertTrue(!latch.refinePending)
        assertEquals(0L, latch.refineDelayMs(T + MotionModeLatch.HOLD_MS))
    }

    @Test
    fun continuousBroadMotionAndBlankFrames() {
        val latch = MotionModeLatch()
        latch.update(T + 0, blank = false, broad = true, strongMask = -1L, continuousWindowMs = 400)
        assertTrue(!latch.continuousBroad)
        latch.update(T + 300, blank = false, broad = true, strongMask = -1L, continuousWindowMs = 400)
        assertTrue(latch.continuousBroad)
        latch.update(T + 800, blank = false, broad = true, strongMask = -1L, continuousWindowMs = 400)
        assertTrue(!latch.continuousBroad)
        // Motion off (window 0): never continuous.
        latch.update(T + 900, blank = false, broad = true, strongMask = -1L, continuousWindowMs = 0)
        assertTrue(!latch.continuousBroad)
        // A blank frame ends every mode.
        latch.update(T + 1_000, blank = true, broad = false, strongMask = 0L, continuousWindowMs = 400)
        assertTrue(!latch.scrollMode && !latch.shieldHold)
        assertEquals(0L, latch.movingBlockMask)
    }

    // ------------------------------------------- 3.6.4: video hold (ring moving in place)

    /** A ring whose luma the test sets per analysis. */
    private class TestRing(var luma: Int = 100) : PlateMemory.RingSampler {
        override fun sample(box: RectF, out: IntArray): Boolean { out.fill(luma); return true }
    }

    private val black = { _: RectF -> 1f }

    @Test
    fun aVideoPlayingAroundThePlateHoldsItUpToVideoHoldMs() {
        val m = PlateMemory()
        val ring = TestRing(100)
        m.merge(listOf(det(0.3f, 0.5f)), T, sceneCut = false, ring = ring, videoOk = true, blackShare = black)
        // First held analysis: the ring baseline is taken.
        assertEquals(1, m.merge(emptyList(), T + 200, sceneCut = false, ring = ring, videoOk = true, blackShare = black).size)
        // The video keeps changing the ring on every analysis: the plate stays (the old rule
        // released it at the first change).
        var t = T + 400
        while (t < T + PlateMemory.VIDEO_HOLD_MS) {
            ring.luma += 30
            assertEquals("held at +${t - T} ms", 1, m.merge(emptyList(), t, sceneCut = false, ring = ring, videoOk = true, blackShare = black).size)
            t += 200
        }
        // VIDEO_HOLD_MS after the model last saw it the plate comes down, so the model looks again.
        ring.luma += 30
        assertEquals(0, m.merge(emptyList(), T + PlateMemory.VIDEO_HOLD_MS, sceneCut = false, ring = ring, videoOk = true, blackShare = black).size)
    }

    @Test
    fun aScrollOrScreenWideChangeNeverGetsTheVideoHold() {
        val m = PlateMemory()
        val ring = TestRing(100)
        m.merge(listOf(det(0.3f, 0.5f)), T, sceneCut = false, ring = ring, videoOk = false, blackShare = black)
        assertEquals(1, m.merge(emptyList(), T + 200, sceneCut = false, ring = ring, videoOk = false, blackShare = black).size)
        // Not a video frame (scroll measured, broad change or scene cut): a changed ring releases at once.
        ring.luma = 160
        assertEquals(0, m.merge(emptyList(), T + 400, sceneCut = false, ring = ring, videoOk = false, blackShare = black).size)
    }

    @Test
    fun contentThatChangedOnceAndStoppedIsReleasedOneLookLater() {
        val m = PlateMemory()
        val ring = TestRing(100)
        m.merge(listOf(det(0.3f, 0.5f)), T, sceneCut = false, ring = ring, videoOk = true, blackShare = black)
        m.merge(emptyList(), T + 200, sceneCut = false, ring = ring, videoOk = true, blackShare = black)
        // A carousel swap: the ring changes once ...
        ring.luma = 180
        assertEquals(1, m.merge(emptyList(), T + 400, sceneCut = false, ring = ring, videoOk = true, blackShare = black).size)
        // ... and then stays: it was replaced, not playing. The plate comes down.
        assertEquals(0, m.merge(emptyList(), T + 600, sceneCut = false, ring = ring, videoOk = true, blackShare = black).size)
    }

    @Test
    fun aVideoThatPausesKeepsTheOrdinaryStillHold() {
        val m = PlateMemory()
        val ring = TestRing(100)
        m.merge(listOf(det(0.3f, 0.5f)), T, sceneCut = false, ring = ring, videoOk = true, blackShare = black)
        m.merge(emptyList(), T + 200, sceneCut = false, ring = ring, videoOk = true, blackShare = black)
        ring.luma = 140
        assertEquals(1, m.merge(emptyList(), T + 400, sceneCut = false, ring = ring, videoOk = true, blackShare = black).size)
        // Paused back on a frame like the one the hold began with: the ring matches its baseline,
        // so the ordinary still hold applies again (refreshed, far past VIDEO_HOLD_MS).
        ring.luma = 100
        assertEquals(1, m.merge(emptyList(), T + 600, sceneCut = false, ring = ring, videoOk = true, blackShare = black).size)
        assertEquals(1, m.merge(emptyList(), T + 20_000, sceneCut = false, ring = ring, videoOk = true, blackShare = black).size)
    }

    @Test
    fun regionBoardClearRegionDropsOnlyStaleSmallSquareAndGridSweepMarksBigDirty() {
        val board = RegionBoard<String>(8)
        board.add(0, 0.1f, 0.1f, 0.3f, 0.3f, 1, "big")
        board.add(3, 0.1f, 0.1f, 0.2f, 0.2f, 1, "small")
        board.clearRegion(3)
        assertEquals(1, board.count(0))
        assertEquals(0, board.count(3))

        val sweep = GridSweep()
        sweep.clearDirty()
        assertTrue(!sweep.bigPending && !sweep.pending)
        sweep.markBigDirty()
        assertTrue(sweep.bigPending)
        for (r in 0 until GridRegions.BIG_COUNT) assertTrue(sweep.isDirty(r))
        for (r in GridRegions.BIG_COUNT until GridRegions.COUNT) assertTrue(!sweep.isDirty(r))
    }

    @Test
    fun shiftedVideoBoxIgnoresMovingRingAndAlwaysExpiresAtMotionHoldMs() {
        val m = PlateMemory()
        var ringLuma = 120
        val movingRing = PlateMemory.RingSampler { _, out -> out.fill(ringLuma); true }
        val black = { _: RectF -> 1f }

        m.merge(listOf(det(0.3f, 0.5f)), 0, sceneCut = false, ring = movingRing, blackShare = black)
        m.markMoved()
        // Moving video background around the big shield changes ring drastically: must stay up.
        ringLuma = 20
        assertEquals(1, m.merge(emptyList(), 200, sceneCut = false, ring = movingRing, blackShare = black).size)
        ringLuma = 220
        assertEquals(1, m.merge(emptyList(), 800, sceneCut = false, ring = movingRing, blackShare = black).size)
        // Even if the ring becomes steady, a shifted box must NEVER extend past MOTION_HOLD_MS.
        assertEquals(1, m.merge(emptyList(), 1_400, sceneCut = false, ring = movingRing, blackShare = black).size)
        assertEquals(0, m.merge(emptyList(), PlateMemory.MOTION_HOLD_MS, sceneCut = false, ring = movingRing, blackShare = black).size)
    }

    // ---------------------------------------------------------------- timeline simulation

    /**
     * A 1080 x 2400 portrait screen, one target, the three big squares of scroll mode (top
     * 0-1080, middle 660-1740, bottom 1320-2400 px). Every analysed frame is a scene cut (a scroll
     * or a busy video changes most of the screen). A square analysed at capture time finds the
     * target when at least half of its height lies in the square and at least half of it is not
     * under one of our plates (the capture records them). Frame interval 1000/fps, processing 60
     * ms (both squares in parallel), overlay 20 ms. Plates use the same tight proportional padding
     * as PolicyEngine in every motion mode, plus 16 px; only measured scroll adds leading-edge lead.
     * - 3.6.1: a cut empties the board and the plate memory; pairs (0,1), (2,0), (1,2).
     * - 3.6.2 scroll: the board and the memory move by the measured shift (taken as exact here; the
     *   estimator itself is tested above), the incoming square runs every slot, plates grow ahead
     *   by [SafetyCascadeEngine.motionLead].
     * - 3.6.2 video: boxes outlive a cut for [PreciseSpatialDetector.CUT_KEEP_MS] until their
     *   square is analysed, the memory holds a box under a black plate up to
     *   [PlateMemory.MOTION_HOLD_MS] on continuous cuts.
     */
    private class Sim(val fps: Int, val v3_6_2: Boolean, val video: Boolean) {
        val h = 2400f
        val squares = arrayOf(0f to 1080f, 660f to 1740f, 1320f to 2400f)
        val processingMs = 60L
        val overlayMs = 20L
        // scroll: a 400 px target enters at the bottom and leaves at the top at 1.2 px/ms (up).
        // video: a 450 px target in the top square drifting down at 0.15 px/ms.
        val height = if (video) 450f else 400f
        val speed = if (video) 0.15f else -1.2f
        val durationMs = if (video) 3000L else 2500L
        fun top(t: Long): Float = if (video) 150f + speed * t else 2500f + speed * t

        class Update(val showAt: Long, val plates: List<Pair<Float, Float>>)
        val updates = ArrayList<Update>()

        fun platesAt(t: Long): List<Pair<Float, Float>> =
            updates.lastOrNull { it.showAt <= t }?.plates ?: emptyList()

        fun uncovered(a: Float, b: Float, plates: List<Pair<Float, Float>>): Float {
            val lo = max(a, 0f)
            val hi = min(b, h)
            if (hi <= lo) return 0f
            // plates are few: subtract the union by sweeping
            val sorted = plates.map { max(it.first, lo) to min(it.second, hi) }.filter { it.second > it.first }.sortedBy { it.first }
            var covered = 0f
            var end = lo
            for ((s, e) in sorted) {
                if (e <= end) continue
                covered += e - max(s, end)
                end = e
            }
            return (hi - lo) - covered
        }

        fun run(): DoubleArray {
            val interval = 1000L / fps
            val board = arrayOfNulls<Pair<Float, Float>>(3)
            val analysedAt = LongArray(3) { -10_000 }
            var memory: Pair<Float, Float>? = null
            var memoryAt = 0L
            var turn = false
            var k = 0
            var tc = 0L
            while (tc <= durationMs) {
                val t0 = top(tc)
                val t1 = t0 + height
                val shown = platesAt(tc)
                val dy = if (k == 0) 0f else top(tc) - top(tc - interval)
                if (!v3_6_2) {
                    board.fill(null); memory = null
                } else if (!video) {
                    for (i in 0..2) board[i] = board[i]?.let { it.first + dy to it.second + dy }
                    for (i in 0..2) if (tc - analysedAt[i] > PlateMemory.MOTION_HOLD_MS) board[i] = null
                    memory = memory?.let { it.first + dy to it.second + dy }
                } else {
                    for (i in 0..2) if (tc - analysedAt[i] > PreciseSpatialDetector.CUT_KEEP_MS) board[i] = null
                }
                val pair = if (v3_6_2 && !video) {
                    turn = !turn
                    intArrayOf(2, if (turn) 0 else 1)
                } else {
                    arrayOf(intArrayOf(0, 1), intArrayOf(2, 0), intArrayOf(1, 2))[k % 3]
                }
                val visible = uncovered(t0, t1, shown) / height
                var seen = false
                for (s in pair) {
                    val (a, b) = squares[s]
                    val inside = max(0f, min(t1, b) - max(t0, a)) / height
                    board[s] = if (inside >= 0.5f && visible >= 0.5f) (t0 to t1).also { seen = true } else null
                    analysedAt[s] = tc
                }
                if (seen) { memory = t0 to t1; memoryAt = tc }
                val boxes = board.filterNotNull().toMutableList()
                val m = memory
                if (v3_6_2 && !seen && m != null) {
                    val blackShare = 1f - uncovered(m.first, m.second, shown) / (m.second - m.first)
                    if (blackShare >= 0.55f && tc - memoryAt < PlateMemory.MOTION_HOLD_MS) boxes.add(m) else memory = null
                }
                val (share, minPad, maxPad) = PolicyEngine.padding(classId = 3, nudity = true)
                val pad = ((height / h * share).coerceIn(minPad, maxPad) * h) + 16f
                val lead = if (v3_6_2 && !video) SafetyCascadeEngine.motionLead(speed / h, processingMs) * h else 0f
                val plates = boxes.map { (a, b) ->
                    (a - pad + min(lead, 0f)) to (b + pad + max(lead, 0f))
                }
                updates.add(Update(tc + processingMs + overlayMs, plates))
                k++
                tc += interval
            }
            // Measure every millisecond while the target is on screen.
            var exposedMs = 0
            var exposedPxMs = 0.0
            var firstCover = -1L
            var enteredAt = -1L
            var plateMs = 0
            for (t in 0..durationMs) {
                val a = top(t)
                val onScreen = min(a + height, h) - max(a, 0f)
                if (onScreen < 40f) continue
                if (enteredAt < 0) enteredAt = t
                val plates = platesAt(t)
                if (plates.isNotEmpty()) plateMs++
                val u = uncovered(a, a + height, plates)
                if (u > 8f) {
                    exposedMs++
                    exposedPxMs += u
                } else if (firstCover < 0) {
                    firstCover = t - enteredAt
                }
            }
            return doubleArrayOf(
                firstCover.toDouble(), exposedMs.toDouble(),
                if (exposedMs == 0) 0.0 else exposedPxMs / exposedMs,
                plateMs.toDouble(), exposedPxMs
            )
        }
    }

    @Test
    fun precisePaddingIsSmallerThanTheLegacyMotionShield() {
        val height = 400f
        val screenH = 2400f
        val (share, minPad, maxPad) = PolicyEngine.padding(classId = 3, nudity = true)
        val precise = (height / screenH * share).coerceIn(minPad, maxPad) * screenH + 16f
        val legacy = (height / screenH * 0.38f).coerceIn(0.055f, 0.15f) * screenH + 24f
        assertEquals(56f, precise, 0.001f)
        assertEquals(176f, legacy, 0.001f)
        assertTrue("precise $precise must be smaller than legacy $legacy", precise < legacy)
    }

    @Test
    fun simulatedScrollAndVideoBoundsCoverageWithPrecisePadding() {
        val lines = ArrayList<String>()
        for (video in listOf(false, true)) {
            for (fps in listOf(10, 15)) {
                val old = Sim(fps, v3_6_2 = false, video = video).run()
                val new = Sim(fps, v3_6_2 = true, video = video).run()
                val name = if (video) "video" else "scroll"
                lines.add(
                    "[SIMULATED] $name @$fps FPS: first full cover ${old[0].toInt()} -> ${new[0].toInt()} ms, " +
                        "uncovered ${old[1].toInt()} -> ${new[1].toInt()} ms, mean uncovered while exposed " +
                        "${"%.0f".format(old[2])} -> ${"%.0f".format(new[2])} px, total exposed " +
                        "${"%.0f".format(old[4] / 1000.0)} -> ${"%.0f".format(new[4] / 1000.0)} px·s"
                )
                assertTrue("$name $fps produced no plates", new[3] > 0.0)
                assertTrue("$name $fps baseline has no measurable exposure", old[4] > 0.0)
                val oldFirstCover = if (old[0] < 0) Double.MAX_VALUE else old[0]
                assertTrue(
                    "$name $fps first cover regressed: ${old[0]} -> ${new[0]} ms",
                    new[0] >= 0.0 && new[0] <= oldFirstCover
                )
                // Precise plates may leave a narrow sliver exposed for more milliseconds, so duration
                // alone is not a valid bound. Compare total exposed pixel-ms against the same-geometry
                // baseline; the separate test above compares the removed legacy shield geometry.
                assertTrue(
                    "$name $fps total exposed pixel-ms regressed: ${old[4]} -> ${new[4]}",
                    new[4] <= old[4]
                )
            }
        }
        // A deterministic model bound, not a physical-device flicker/exposure proof.
        lines.forEach(::println)
    }

}
