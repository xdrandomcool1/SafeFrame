package com.childsafety.engine.ai

import android.graphics.Rect
import com.childsafety.engine.overlay.DebounceFilter
import com.childsafety.engine.overlay.PlateSettle
import com.childsafety.engine.overlay.RegionMatcher
import com.childsafety.engine.policy.ParentalProfile
import com.childsafety.engine.policy.PolicyEngine
import com.childsafety.engine.policy.SafetyCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 3.6.0 regression tests for the one-frame mask flicker (see [PlateSettle] for the root cause).
 *
 * Deterministic frame-sequence simulations: the real [PolicyEngine] and [DebounceFilter] run every
 * frame; the overlay is modelled by its matching ([RegionMatcher]) and its expiry / settle rules
 * ([PlateSettle]), which the live overlay manager calls. The compositor model is the one that
 * produced the flash on devices: a relayout of an existing window is visible one frame after the
 * call, a newly added window two frames after it.
 */
class MaskFlickerRegressionTest {

    private val screenW = 1080
    private val screenH = 2400
    private val frameMs = 33L

    private fun box(l: Float, t: Float, r: Float, b: Float) =
        DetectedObject(SafetyCategory.NUDITY, 0.92f, rect(l, t, r, b), classId = 3, threshold = 0.32f)

    private class Plate(var bounds: Rect, var lastSeen: Long)

    private fun covered(plates: List<Rect>, x: Int, y: Int): Boolean =
        plates.any { x >= it.left && x < it.right && y >= it.top && y < it.bottom }

    private fun centre(r: Rect) = Pair((r.left + r.right) / 2, (r.top + r.bottom) / 2)

    /**
     * Runs [frames] through policy -> debounce -> overlay and returns, per frame, whether the
     * centre of [watch] (frame-normalized) was under a plate. [modeRefinedAt]: frame index on which
     * the cascade reports `modeRefined` and the model missed the watched box. [legacy]: the 3.5.9
     * behaviour (modeRefined forwarded as a scene cut).
     */
    private fun simulate(frames: Int, modeRefinedAt: Int, legacy: Boolean): BooleanArray {
        val policy = PolicyEngine(ParentalProfile.STRICT)
        val debounce = DebounceFilter(persistenceMs = 400L).also { it.setScreenSize(screenW, screenH) }
        val plates = ArrayList<Plate>()
        val watched = box(0.30f, 0.30f, 0.50f, 0.45f)
        val other = box(0.60f, 0.70f, 0.80f, 0.85f)
        val out = BooleanArray(frames)
        val maxDist = RegionMatcher.maxDistancePx(screenW, screenH)
        var watchedScreen: Rect? = null
        for (f in 0 until frames) {
            val now = 1_000_000L + f * frameMs
            val refined = f == modeRefinedAt
            val detections = if (refined) listOf(other) else listOf(watched, other)
            val evaluation = CascadeEvaluationResult(
                frameSkippedDueToNoChange = false,
                detections = detections,
                modeRefined = refined
            )
            val decision = policy.evaluate(evaluation, screenW, screenH)
            if (f == 0) watchedScreen = decision.regionsToMask.first { it.screenBounds.top < screenH / 2 }.screenBounds
            val sceneCut = if (legacy) evaluation.sceneCut || evaluation.modeRefined
            else PlateSettle.overlaySceneCut(evaluation.sceneCut, evaluation.modeRefined)
            if (sceneCut) debounce.clear()
            val masks = debounce.filter(decision.regionsToMask, now)
            val matched = HashSet<Plate>()
            for (m in masks) {
                val p = plates.filter { it !in matched && RegionMatcher.matches(m.screenBounds, it.bounds, maxDist) }
                    .minByOrNull { RegionMatcher.centerDistance(m.screenBounds, it.bounds) }
                if (p != null) {
                    p.bounds = m.screenBounds; p.lastSeen = now; matched.add(p)
                } else {
                    val np = Plate(m.screenBounds, now); plates.add(np); matched.add(np)
                }
            }
            plates.removeAll { it !in matched && PlateSettle.expireNow(sceneCut, now, it.lastSeen, 350L) }
            val (cx, cy) = centre(watchedScreen!!)
            out[f] = covered(plates.map { it.bounds }, cx, cy)
        }
        return out
    }

    @Test
    fun modeRefinedFrameKeepsAPlateTheModelMissedOnce() {
        val covered = simulate(frames = 12, modeRefinedAt = 5, legacy = false)
        for (f in covered.indices) assertTrue("watched content uncovered on frame $f", covered[f])
    }

    @Test
    fun legacyModeRefinedAsSceneCutFlashedThePlate() {
        // Documents the 3.5.9 root cause: the plate came off on exactly the refine frame.
        val covered = simulate(frames = 12, modeRefinedAt = 5, legacy = true)
        assertFalse("3.5.9 behaviour should uncover on the refine frame", covered[5])
        assertTrue("and cover again on the next frame", covered[6])
    }

    @Test
    fun overlaySceneCutIgnoresRefinementButKeepsRealCuts() {
        assertFalse(PlateSettle.overlaySceneCut(sceneCut = false, modeRefined = true))
        assertTrue(PlateSettle.overlaySceneCut(sceneCut = true, modeRefined = false))
        assertTrue(PlateSettle.overlaySceneCut(sceneCut = true, modeRefined = true))
        // Expiry: a real cut removes at once, otherwise only after the expiry window.
        assertTrue(PlateSettle.expireNow(true, 100L, 100L, 350L))
        assertFalse(PlateSettle.expireNow(false, 400L, 100L, 350L))
        assertTrue(PlateSettle.expireNow(false, 451L, 100L, 350L))

        // Measured scroll and continuous video are not hard cuts; a genuine first page cut is.
        assertFalse(PlateSettle.hardOverlayCut(contentSceneCut = true, translated = true, continuousCut = false))
        assertFalse(PlateSettle.hardOverlayCut(contentSceneCut = true, translated = false, continuousCut = true))
        assertTrue(PlateSettle.hardOverlayCut(contentSceneCut = true, translated = false, continuousCut = false))
        assertFalse(PlateSettle.hardOverlayCut(contentSceneCut = false, translated = false, continuousCut = false))
    }

    /**
     * A merged shield (one plate over two boxes) refines into two plates: the old window shrinks
     * onto the first box and a new window is added for the second. Compositor model: relayout
     * visible after 1 frame, new window after 2. Returns the frames on which the second box's centre
     * was visible.
     */
    private fun shieldSplit(makeBeforeBreak: Boolean): List<Int> {
        val shield = intArrayOf(100, 600, 800, 900) // x, y, w, h of the window on screen
        val first = intArrayOf(100, 600, 300, 300)
        val second = intArrayOf(560, 1150, 300, 300)
        val secondCentre = Pair(710, 1300)
        val out = IntArray(4)
        // Window states per compositor frame.
        val visible = ArrayList<Int>()
        val passAt = 0L
        val settleAt = passAt + PlateSettle.SETTLE_MS + 16L
        var oldWindow = shield.copyOf()
        var pendingOld: Pair<Int, IntArray>? = null
        var newWindowVisibleFrom = -1
        for (frame in 0 until 8) {
            val t = frame * 16L
            if (t == passAt) {
                PlateSettle.settledBounds(
                    oldWindow[0], oldWindow[1], oldWindow[2], oldWindow[3],
                    first[0], first[1], first[2], first[3],
                    holding = makeBeforeBreak, out = out
                )
                pendingOld = Pair(frame + 1, out.copyOf())
                newWindowVisibleFrom = frame + 2
            }
            if (makeBeforeBreak && t >= settleAt && pendingOld == null && !oldWindow.contentEquals(first)) {
                PlateSettle.settledBounds(
                    oldWindow[0], oldWindow[1], oldWindow[2], oldWindow[3],
                    first[0], first[1], first[2], first[3], holding = false, out = out
                )
                pendingOld = Pair(frame + 1, out.copyOf())
            }
            pendingOld?.let { (at, b) -> if (frame >= at) { oldWindow = b; pendingOld = null } }
            val windows = ArrayList<Rect>()
            windows += Rect().also { it.left = oldWindow[0]; it.top = oldWindow[1]; it.right = oldWindow[0] + oldWindow[2]; it.bottom = oldWindow[1] + oldWindow[3] }
            if (newWindowVisibleFrom in 0..frame) {
                windows += Rect().also { it.left = second[0]; it.top = second[1]; it.right = second[0] + second[2]; it.bottom = second[1] + second[3] }
            }
            if (!covered(windows, secondCentre.first, secondCentre.second)) visible += frame
        }
        // After settling the old window is exactly on the first box.
        if (makeBeforeBreak) assertTrue(oldWindow.contentEquals(first))
        return visible
    }

    @Test
    fun shieldSplitNeverUncoversWithMakeBeforeBreak() {
        assertEquals(emptyList<Int>(), shieldSplit(makeBeforeBreak = true))
    }

    @Test
    fun shieldSplitFlashedOneFrameBefore() {
        assertEquals(listOf(1), shieldSplit(makeBeforeBreak = false))
    }

    @Test
    fun settledBoundsOnlyGrowsWhileHolding() {
        val out = IntArray(4)
        PlateSettle.settledBounds(0, 0, 100, 100, 50, 50, 20, 20, holding = true, out = out)
        assertEquals(listOf(0, 0, 100, 100), out.toList())
        PlateSettle.settledBounds(0, 0, 100, 100, 50, 50, 100, 100, holding = true, out = out)
        assertEquals(listOf(0, 0, 150, 150), out.toList())
        PlateSettle.settledBounds(0, 0, 100, 100, 50, 50, 20, 20, holding = false, out = out)
        assertEquals(listOf(50, 50, 20, 20), out.toList())
    }
}
