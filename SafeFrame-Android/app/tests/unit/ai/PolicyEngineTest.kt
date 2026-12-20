package com.childsafety.engine

import android.graphics.Rect
import android.graphics.RectF
import com.childsafety.engine.ai.CascadeEvaluationResult
import com.childsafety.engine.ai.CaptureMapping
import com.childsafety.engine.ai.ChangeDetector
import com.childsafety.engine.ai.ClassificationResult
import com.childsafety.engine.ai.CoordinateTransformer
import com.childsafety.engine.ai.DetectedObject
import com.childsafety.engine.ai.DetectionTuning
import com.childsafety.engine.ai.GridRegions
import com.childsafety.engine.ai.GridSweep
import com.childsafety.engine.ai.MaskRules
import com.childsafety.engine.ai.PlateMemory
import com.childsafety.engine.ai.SafetyCascadeEngine
import com.childsafety.engine.ai.SkinTone
import com.childsafety.engine.overlay.DebounceFilter
import com.childsafety.engine.overlay.RegionMatcher
import com.childsafety.engine.policy.MaskAction
import com.childsafety.engine.policy.MaskMerge
import com.childsafety.engine.policy.ParentalProfile
import com.childsafety.engine.policy.PolicyEngine
import com.childsafety.engine.policy.ResolvedMaskRegion
import com.childsafety.engine.policy.SafetyCategory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PolicyEngineTest {

    @Test
    fun testNoChangeSkipsEvaluation() {
        val engine = PolicyEngine(ParentalProfile.CHILD)
        val evaluation = CascadeEvaluationResult(frameSkippedDueToNoChange = true)

        val decision = engine.evaluate(evaluation, 1080, 2400)
        assertFalse(decision.isFullScreenBlocked)
        assertTrue(decision.regionsToMask.isEmpty())
    }

    @Test
    fun cleanAnalysedFramesShareTheImmutableSafeDecision() {
        val engine = PolicyEngine(ParentalProfile.STRICT)
        val first = engine.evaluate(CascadeEvaluationResult(frameSkippedDueToNoChange = false), 1080, 2400)
        val second = engine.evaluate(CascadeEvaluationResult(frameSkippedDueToNoChange = false), 1080, 2400)
        assertFalse(first.isFullScreenBlocked)
        assertTrue(first.regionsToMask.isEmpty())
        assertSame(first, second)
    }

    @Test
    fun testYoungChildBlocksSevereGore() {
        val engine = PolicyEngine(ParentalProfile.YOUNG_CHILD)
        val classification = ClassificationResult(
            categoryProbabilities = mapOf(
                SafetyCategory.GORE to 0.75f,
                SafetyCategory.SAFE to 0.10f
            ),
            maxSuspiciousProbability = 0.75f,
            primaryCategory = SafetyCategory.GORE,
            requiresDeepScan = true,
            latencyMs = 4L
        )

        val evaluation = CascadeEvaluationResult(
            frameSkippedDueToNoChange = false,
            classification = classification
        )

        val decision = engine.evaluate(evaluation, 1080, 2400)
        assertTrue(decision.isFullScreenBlocked)
        assertEquals(SafetyCategory.GORE, decision.triggerCategory)
    }

    @Test
    fun testTeenagerAllowsMildViolence() {
        val engine = PolicyEngine(ParentalProfile.TEENAGER)
        val classification = ClassificationResult(
            categoryProbabilities = mapOf(
                SafetyCategory.VIOLENCE to 0.65f,
                SafetyCategory.SAFE to 0.35f
            ),
            maxSuspiciousProbability = 0.65f,
            primaryCategory = SafetyCategory.VIOLENCE,
            requiresDeepScan = false, // Below teenager 0.85 threshold
            latencyMs = 4L
        )

        val evaluation = CascadeEvaluationResult(
            frameSkippedDueToNoChange = false,
            classification = classification
        )

        val decision = engine.evaluate(evaluation, 1080, 2400)
        assertFalse(decision.isFullScreenBlocked)
        assertTrue(decision.regionsToMask.isEmpty())
    }

    @Test
    fun testMultipleDetectionsCreateMultipleBlockingRegions() {
        val engine = PolicyEngine(ParentalProfile.CHILD)
        val detections = listOf(
            DetectedObject(
                category = SafetyCategory.NUDITY,
                confidence = 0.85f,
                boundingBox = normRect(0.1f, 0.1f, 0.3f, 0.3f)
            ),
            DetectedObject(
                category = SafetyCategory.WEAPONS,
                confidence = 0.80f,
                boundingBox = normRect(0.6f, 0.6f, 0.8f, 0.8f)
            )
        )
        val evaluation = CascadeEvaluationResult(
            frameSkippedDueToNoChange = false,
            detections = detections
        )
        val decision = engine.evaluate(evaluation, 1080, 2400)
        assertFalse(decision.isFullScreenBlocked)
        assertEquals(2, decision.regionsToMask.size)
    }

    @Test
    fun testTenDistinctDetectionsProduceTenSeparateBlackPlates() {
        val engine = PolicyEngine(ParentalProfile.STRICT)
        // 2 columns x 5 rows of separate thumbnails across a 1080x2400 screen (well under 50% area).
        val detections = ArrayList<DetectedObject>(10)
        for (row in 0 until 5) {
            for (col in 0 until 2) {
                val l = 0.06f + col * 0.50f
                val t = 0.05f + row * 0.19f
                detections.add(
                    DetectedObject(
                        category = SafetyCategory.NUDITY,
                        confidence = 0.75f,
                        boundingBox = normRect(l, t, l + 0.14f, t + 0.06f),
                        classId = 3
                    )
                )
            }
        }
        val decision = engine.evaluate(
            CascadeEvaluationResult(frameSkippedDueToNoChange = false, detections = detections),
            1080, 2400
        )
        assertFalse(decision.isFullScreenBlocked)
        assertEquals(10, decision.regionsToMask.size)
    }

    @Test
    fun testInferenceFailureHoldsLastDecision() {
        val engine = PolicyEngine(ParentalProfile.STRICT)
        val goodEvaluation = CascadeEvaluationResult(
            frameSkippedDueToNoChange = false,
            detections = listOf(
                DetectedObject(
                    category = SafetyCategory.NUDITY,
                    confidence = 0.9f,
                    boundingBox = normRect(0.2f, 0.2f, 0.5f, 0.5f)
                )
            )
        )
        val healthy = engine.evaluate(goodEvaluation, 1080, 2400)
        assertTrue(healthy.regionsToMask.isNotEmpty())

        // A failed inference frame must NOT be treated as a clean screen:
        // masks must stay up (fail-closed) instead of flickering away.
        val failedEvaluation = CascadeEvaluationResult(
            frameSkippedDueToNoChange = false,
            inferenceFailed = true
        )
        val held = engine.evaluate(failedEvaluation, 1080, 2400)
        assertFalse(held.regionsToMask.isEmpty())
        assertEquals(healthy.regionsToMask.size, held.regionsToMask.size)
    }

    @Test
    fun testFullScreenBlockLatchesDuringGracePeriodThenReleases() {
        val engine = PolicyEngine(ParentalProfile.STRICT)
        val blockEvaluation = CascadeEvaluationResult(
            frameSkippedDueToNoChange = false,
            classification = ClassificationResult(
                categoryProbabilities = mapOf(SafetyCategory.GORE to 0.9f),
                maxSuspiciousProbability = 0.9f,
                primaryCategory = SafetyCategory.GORE,
                requiresDeepScan = true,
                latencyMs = 4L
            )
        )
        val blocked = engine.evaluate(blockEvaluation, 1080, 2400)
        assertTrue(blocked.isFullScreenBlocked)

        // A single clean frame right after the block must not lift it (anti-flicker latch)
        val cleanEvaluation = CascadeEvaluationResult(frameSkippedDueToNoChange = false)
        val stillBlocked = engine.evaluate(cleanEvaluation, 1080, 2400)
        assertTrue(stillBlocked.isFullScreenBlocked)

        // After the grace window expires, the block must release so benign content is usable
        Thread.sleep(1200)
        val released = engine.evaluate(cleanEvaluation, 1080, 2400)
        assertFalse(released.isFullScreenBlocked)
    }

    @Test
    fun testInferenceFailureDoesNotClearFullScreenBlock() {
        val engine = PolicyEngine(ParentalProfile.STRICT)
        val blockEvaluation = CascadeEvaluationResult(
            frameSkippedDueToNoChange = false,
            classification = ClassificationResult(
                categoryProbabilities = mapOf(SafetyCategory.SELF_HARM to 0.8f),
                maxSuspiciousProbability = 0.8f,
                primaryCategory = SafetyCategory.SELF_HARM,
                requiresDeepScan = true,
                latencyMs = 4L
            )
        )
        assertTrue(engine.evaluate(blockEvaluation, 1080, 2400).isFullScreenBlocked)

        // Engine crashes mid-protection: the block must persist, not expose content
        val failedEvaluation = CascadeEvaluationResult(
            frameSkippedDueToNoChange = false,
            inferenceFailed = true
        )
        assertTrue(engine.evaluate(failedEvaluation, 1080, 2400).isFullScreenBlocked)
    }

    // 3.3.0: a screen with nothing masked must not stay open while the analysis keeps failing.
    @Test
    fun prolongedInferenceFailureCoversTheWholeScreenUntilAFrameIsAnalysed() {
        val engine = PolicyEngine(ParentalProfile.STRICT)
        engine.failClosedAfterMs = 100L
        val failed = CascadeEvaluationResult(frameSkippedDueToNoChange = false, inferenceFailed = true)
        val first = engine.evaluate(failed, 1080, 2400)
        assertFalse(first.isFullScreenBlocked)
        assertFalse(first.failClosed)

        Thread.sleep(150)
        val covered = engine.evaluate(failed, 1080, 2400)
        assertTrue(covered.isFullScreenBlocked)
        assertTrue(covered.failClosed)
        assertTrue(engine.hasActiveMasks())
        // An unchanged (skipped) frame keeps the cover.
        assertTrue(engine.evaluate(CascadeEvaluationResult(frameSkippedDueToNoChange = true), 1080, 2400).isFullScreenBlocked)

        // A frame is analysed again: the cover stays for the block grace, then lifts.
        val clean = CascadeEvaluationResult(frameSkippedDueToNoChange = false)
        assertTrue(engine.evaluate(clean, 1080, 2400).isFullScreenBlocked)
        Thread.sleep(1200)
        val released = engine.evaluate(clean, 1080, 2400)
        assertFalse(released.isFullScreenBlocked)
        assertFalse(released.failClosed)

        // The failure clock starts over after a healthy frame.
        assertFalse(engine.evaluate(failed, 1080, 2400).isFullScreenBlocked)
    }

    @Test
    fun shortInferenceFailuresNeverCoverTheScreen() {
        val engine = PolicyEngine(ParentalProfile.STRICT)
        engine.failClosedAfterMs = 300L
        val failed = CascadeEvaluationResult(frameSkippedDueToNoChange = false, inferenceFailed = true)
        val clean = CascadeEvaluationResult(frameSkippedDueToNoChange = false)
        repeat(5) {
            assertFalse(engine.evaluate(failed, 1080, 2400).isFullScreenBlocked)
            Thread.sleep(100)
            assertFalse(engine.evaluate(clean, 1080, 2400).isFullScreenBlocked)
        }
    }

    // --- 3.5.6: anti-jump matcher, independent stacked plates (up to 28), union coverage ---

    private fun screenRect(l: Int, t: Int, r: Int, b: Int) = Rect().apply {
        left = l; top = t; right = r; bottom = b
    }

    private fun normRect(l: Float, t: Float, r: Float, b: Float) = RectF().apply {
        left = l; top = t; right = r; bottom = b
    }

    private fun assertRectFields(expected: Rect, actual: Rect) {
        assertEquals(expected.left, actual.left)
        assertEquals(expected.top, actual.top)
        assertEquals(expected.right, actual.right)
        assertEquals(expected.bottom, actual.bottom)
    }

    private fun maskRegion(l: Int, t: Int, r: Int, b: Int, conf: Float = 0.8f) = ResolvedMaskRegion(
        category = SafetyCategory.NUDITY,
        action = MaskAction.MASK_SOLID_SHIELD,
        screenBounds = screenRect(l, t, r, b),
        confidence = conf
    )

    @Test
    fun regionMatcherNeverTeleportsOrShrinksAcrossDistinctNearbyOrStackedBoxes() {
        val maxDist = RegionMatcher.maxDistancePx(1080, 2400) // ~86 px
        // Bikini top and belly 150 px apart: must NEVER match (prevents A <-> B ping-pong).
        val top = screenRect(200, 500, 350, 620)
        val belly = screenRect(200, 660, 360, 800)
        assertFalse(RegionMatcher.matches(top, belly, maxDist))

        // Slightly overlapping touching boxes (IoU ~ 0.09, 100 px apart): must stack, not steal.
        val upper = screenRect(200, 500, 320, 620)
        val lower = screenRect(200, 600, 320, 720)
        assertFalse(RegionMatcher.matches(upper, lower, maxDist))

        // Big 400x400 plate vs smaller 150x150 box overlapping near its centre: must stack, not shrink.
        val big = screenRect(200, 400, 600, 800)
        val small = screenRect(280, 540, 430, 690)
        assertFalse(RegionMatcher.matches(big, small, maxDist))

        // Same box jittered by 15 px or scrolled smoothly by 55 px: MUST match cleanly.
        val jittered = screenRect(212, 508, 362, 628)
        val scrolled = screenRect(200, 555, 350, 675)
        assertTrue(RegionMatcher.matches(top, jittered, maxDist))
        assertTrue(RegionMatcher.matches(top, scrolled, maxDist))
    }

    @Test
    fun debounceFilterStacksInsteadOfPingPongJumpingBetweenAlternatingBoxes() {
        val filter = DebounceFilter(persistenceMs = 1000L)
        filter.setScreenSize(1080, 2400)
        val boxA = maskRegion(200, 500, 350, 620)
        val boxB = maskRegion(200, 660, 360, 800)

        val f1 = filter.filter(listOf(boxA), currentTimeMs = 1000L)
        assertEquals(1, f1.size)
        assertEquals(500, f1[0].screenBounds.top)

        // Next frame only B arrives while A dips: A must stay put and B must spawn a second plate.
        val f2 = filter.filter(listOf(boxB), currentTimeMs = 1060L)
        assertEquals(2, f2.size)
        assertTrue(f2.any { it.screenBounds.top == 500 && it.screenBounds.bottom == 620 })
        assertTrue(f2.any { it.screenBounds.top == 660 && it.screenBounds.bottom == 800 })

        // Frame 3: A comes back while B dips: BOTH stay rock-solid in their exact positions.
        val f3 = filter.filter(listOf(boxA), currentTimeMs = 1120L)
        assertEquals(2, f3.size)
        assertTrue(f3.any { it.screenBounds.top == 500 && it.screenBounds.bottom == 620 })
        assertTrue(f3.any { it.screenBounds.top == 660 && it.screenBounds.bottom == 800 })
    }

    @Test
    fun debounceClearDropsPreDetachEntriesBeforeAFreshFrame() {
        val filter = DebounceFilter(persistenceMs = 1_000L)
        filter.setScreenSize(1080, 2400)
        assertEquals(1, filter.filter(listOf(maskRegion(200, 500, 350, 620)), currentTimeMs = 1_000L).size)

        // detach() clears synchronously under the manager monitor, before attach/updateMasks.
        filter.clear()
        assertTrue("a fresh empty frame must not resurrect pre-detach state",
            filter.filter(emptyList(), currentTimeMs = 1_060L).isEmpty())
    }

    @Test
    fun unionCoverageDoesNotDoubleCountStackedPlates() {
        // Five identical plates stacked on the exact same 25 % quadrant -> true union is ~0.25, NOT 1.25.
        val stacked = List(5) { maskRegion(0, 0, 540, 1200) }
        val stackedShare = PolicyEngine.unionCoverage(stacked, 1080, 2400)
        assertEquals(0.25f, stackedShare, 0.03f)

        // Three disjoint 25 % quadrants -> true union is ~0.75.
        val disjoint = listOf(
            maskRegion(0, 0, 540, 1200),
            maskRegion(540, 0, 1080, 1200),
            maskRegion(0, 1200, 540, 2400)
        )
        val disjointShare = PolicyEngine.unionCoverage(disjoint, 1080, 2400)
        assertEquals(0.75f, disjointShare, 0.03f)
    }

    @Test
    fun twentySimultaneousDetectionsProduceTwentyIndependentPlates() {
        assertTrue(MaskMerge.MAX_REGIONS >= 28)
        val engine = PolicyEngine(ParentalProfile.STRICT)
        val detections = ArrayList<DetectedObject>(20)
        for (row in 0 until 5) {
            for (col in 0 until 4) {
                val l = 0.04f + col * 0.24f
                val t = 0.04f + row * 0.19f
                detections.add(
                    DetectedObject(
                        category = SafetyCategory.NUDITY,
                        confidence = 0.78f,
                        boundingBox = normRect(l, t, l + 0.10f, t + 0.06f),
                        classId = 3
                    )
                )
            }
        }
        val decision = engine.evaluate(
            CascadeEvaluationResult(frameSkippedDueToNoChange = false, detections = detections),
            1080, 2400
        )
        assertFalse(decision.isFullScreenBlocked)
        assertEquals(20, decision.regionsToMask.size)
    }

    @Test
    fun mappedDecisionsOwnTheirRectsAcrossDetectionsAndLaterEvaluations() {
        val engine = PolicyEngine(ParentalProfile.STRICT)
        val mapping = CaptureMapping(640, 1424, 1080, 2400)
        fun evaluation(leftA: Float, leftB: Float) = CascadeEvaluationResult(
            frameSkippedDueToNoChange = false,
            detections = listOf(
                DetectedObject(SafetyCategory.NUDITY, 0.9f, normRect(leftA, 0.10f, leftA + 0.08f, 0.20f), 3),
                DetectedObject(SafetyCategory.NUDITY, 0.9f, normRect(leftB, 0.55f, leftB + 0.08f, 0.65f), 3)
            )
        )

        val first = engine.evaluate(evaluation(0.10f, 0.55f), 1080, 2400, mapping)
        assertEquals(2, first.regionsToMask.size)
        val firstRect = first.regionsToMask[0].screenBounds
        val secondRect = first.regionsToMask[1].screenBounds
        assertTrue("two detections must not share one mutable result Rect", firstRect !== secondRect)
        val snapshot = first.regionsToMask.map {
            intArrayOf(it.screenBounds.left, it.screenBounds.top, it.screenBounds.right, it.screenBounds.bottom)
        }

        val later = engine.evaluate(evaluation(0.25f, 0.65f), 1080, 2400, mapping)
        assertEquals(2, later.regionsToMask.size)
        assertTrue("a later evaluation must not reuse the earlier decision's Rect", firstRect !== later.regionsToMask[0].screenBounds)
        first.regionsToMask.forEachIndexed { index, region ->
            assertArrayEquals(
                "earlier mapped decision changed at region $index",
                snapshot[index],
                intArrayOf(region.screenBounds.left, region.screenBounds.top, region.screenBounds.right, region.screenBounds.bottom)
            )
        }
    }

    @Test
    fun stackedSmallerPlateDoesNotHijackRingOwnerAndOverlappingMemoryBoxesStack() {
        // B1's own plate P1 is [0.18, 0.18, 0.52, 0.52]; a smaller stacked plate P2 [0.30, 0.30, 0.44, 0.44]
        // also covers B1's centre (0.35, 0.35). plateFor must keep choosing P1 (higher IoU with B1).
        val regions = floatArrayOf(
            0.18f, 0.18f, 0.52f, 0.52f, // index 0: P1 (B1's own plate)
            0.30f, 0.30f, 0.44f, 0.44f  // index 4: P2 (smaller stacked neighbour)
        )
        assertEquals(0, SafetyCascadeEngine.plateFor(regions, normRect(0.20f, 0.20f, 0.50f, 0.50f)))

        // PlateMemory stacks an overlapping neighbour box (IoU ~ 0.33 < 0.50) instead of overwriting B1.
        val mem = PlateMemory()
        val b1 = DetectedObject(SafetyCategory.NUDITY, 0.8f, normRect(0.20f, 0.20f, 0.50f, 0.50f), 3)
        val b2 = DetectedObject(SafetyCategory.NUDITY, 0.8f, normRect(0.20f, 0.35f, 0.50f, 0.65f), 13)
        assertEquals(1, mem.merge(listOf(b1), 0L, sceneCut = false) { 1f }.size)
        val both = mem.merge(listOf(b2), 200L, sceneCut = false) { 1f }
        assertEquals(2, both.size)
    }

    // --- 3.5.7: fast-swipe instant refresh & red-dress false-positive immunity ---

    @Test
    fun sceneCutClearsStaleMasksImmediatelyAndSkippedEmptyFramesDoNotExtendGraceForever() {
        val engine = PolicyEngine(ParentalProfile.STRICT)
        val det = DetectedObject(SafetyCategory.NUDITY, 0.85f, normRect(0.2f, 0.2f, 0.4f, 0.4f), 3)
        val masked = engine.evaluate(
            CascadeEvaluationResult(frameSkippedDueToNoChange = false, detections = listOf(det)),
            1080, 2400
        )
        assertEquals(1, masked.regionsToMask.size)

        // Fast swipe (sceneCut = true) to a clean screen must drop old masks AT ONCE (no grace stall).
        val afterSwipe = engine.evaluate(
            CascadeEvaluationResult(frameSkippedDueToNoChange = false, detections = emptyList(), sceneCut = true),
            1080, 2400
        )
        assertTrue(afterSwipe.regionsToMask.isEmpty())

        // Re-mask, then simulate a still screen where PlateMemory still holds det -> skipped frame keeps it.
        engine.evaluate(
            CascadeEvaluationResult(frameSkippedDueToNoChange = false, detections = listOf(det)),
            1080, 2400
        )
        Thread.sleep(520)
        val stillHeld = engine.evaluate(
            CascadeEvaluationResult(frameSkippedDueToNoChange = true, detections = listOf(det)),
            1080, 2400
        )
        assertEquals(1, stillHeld.regionsToMask.size)

        // Once the real scan returns empty (detections = empty), skipped still frames must NOT
        // keep extending lastMaskTimestamp for 4-5 s: after MASK_GRACE_MS (450 ms) it clears.
        Thread.sleep(520)
        val expiredOnStill = engine.evaluate(
            CascadeEvaluationResult(frameSkippedDueToNoChange = true, detections = emptyList()),
            1080, 2400
        )
        assertTrue(expiredOnStill.regionsToMask.isEmpty())
    }

    @Test
    fun changeDetectorStrongShareCatchesFastSwipeEvenWithStaticChrome() {
        val w = 64; val h = 36
        fun grey(v: Int) = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        val d = ChangeDetector(w, h)
        val f1 = IntArray(w * h) { grey(50) }
        d.evaluatePixels(f1)

        // Subtle +1 luma jitter across whole screen: NOT a strong scene cut.
        val jitter = IntArray(w * h) { grey(51) }
        d.evaluatePixels(jitter)
        assertEquals(0f, d.lastStrongChangedShare, 1e-6f)

        // Fast swipe replaces the middle 50 % of the screen (rows 9..26) while top/bottom chrome stays static.
        val swiped = IntArray(w * h) { i ->
            val y = i / w
            if (y in 9..26) grey(200) else grey(51)
        }
        d.evaluatePixels(swiped)
        assertTrue(
            "strong share ${d.lastStrongChangedShare} should exceed SCENE_CUT_STRONG_SHARE",
            d.lastStrongChangedShare >= SafetyCascadeEngine.SCENE_CUT_STRONG_SHARE
        )
    }

    @Test
    fun redDressShadesAreNeverSkinAndSleevelessRedDressIsNotMaskedWhileRedBikiniStillIs() {
        fun argb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        val redDressShades = listOf(
            Triple(220, 20, 20),   // bright red
            Triple(150, 35, 35),   // medium red
            Triple(130, 42, 42),   // indoor red dress (previously Cr=171 -> false skin!)
            Triple(110, 25, 25),   // shaded red
            Triple(85, 20, 22),    // dark burgundy / wine
            Triple(65, 20, 22),    // shadowed maroon
            Triple(165, 65, 65),   // highlighted red
            Triple(195, 95, 95),   // lit red satin
            Triple(180, 75, 95),   // crimson rose
            Triple(190, 96, 92),   // coral-red
            Triple(155, 68, 60)    // terracotta-red
        )
        for ((r, g, b) in redDressShades) {
            assertFalse("isSkin($r,$g,$b)", SkinTone.isSkin(r, g, b))
            assertFalse("isChromaticSkin($r,$g,$b)", SkinTone.isChromaticSkin(r, g, b))
            assertFalse("isDenoisedSkin($r,$g,$b)", SkinTone.isDenoisedSkin(r, g, b))
        }

        val skin = argb(215, 165, 120)
        val t = DetectionTuning.DEFAULT
        val halo = FloatArray(3)
        for ((r, g, b) in redDressShades) {
            val red = argb(r, g, b)
            // Sleeveless / low-cut red dress: bare collarbone above (y < 60), bare arms at the
            // outer edges (x < 56 or x >= 104), red dress covering chest & torso all the way down.
            val dress = IntArray(160 * 160) { idx ->
                val x = idx % 160; val y = idx / 160
                when {
                    y < 60 -> skin
                    x in 56 until 104 -> red
                    else -> skin
                }
            }
            // Exposed-breast false detection on red dress must fail the 70 % skin rule.
            val boxSkin = SkinTone.ratioSkin(dress, 160, 50, 60, 110, 100)
            assertEquals(
                "BREAST_EXPOSED on red dress ($r,$g,$b) share=$boxSkin",
                MaskRules.SKIP_SKIN,
                MaskRules.decide(3, 0.70f, 0.05f, boxSkin, 0.32f, t)
            )
            // Covered-breast false detection on sleeveless red dress must fail haloBottom (dress torso).
            SkinTone.haloFor(SkinTone.RULE_SKIN, dress, 160, 160, 50, 60, 110, 100, halo)
            assertEquals(
                "BREAST_COVERED on red dress ($r,$g,$b) halo=${halo.contentToString()}",
                MaskRules.SKIP_SKIN,
                MaskRules.decideCovered(16, 0.85f, 0.05f, halo[0], halo[1], halo[2], 0.38f, t)
            )
        }

        // Actual red bikini (bare collarbone above y < 60 AND bare belly below y >= 100) MUST still mask!
        val redBikiniColor = argb(140, 35, 35)
        val bikini = IntArray(160 * 160) { idx ->
            val x = idx % 160; val y = idx / 160
            if (x in 50 until 110 && y in 60 until 100) redBikiniColor else skin
        }
        SkinTone.haloFor(SkinTone.RULE_SKIN, bikini, 160, 160, 50, 60, 110, 100, halo)
        assertEquals(
            MaskRules.MASK,
            MaskRules.decideCovered(16, 0.65f, 0.05f, halo[0], halo[1], halo[2], 0.38f, t)
        )
    }

    // --- 3.5.8: adaptive scroll big-shield mode <-> still / localized precision small-box mode ---

    @Test
    fun changeDetectorDistinguishesBroadScrollFromLocalizedMotion() {
        val w = 64; val h = 36
        fun grey(v: Int) = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        val d = ChangeDetector(w, h)
        d.evaluatePixels(IntArray(w * h) { grey(40) })

        // Localized video playing ONLY in top 25 % (rows 0..8 of 36 -> 2 of 8 block rows):
        // must NOT trigger broad scroll, while marking only the top zone as moving.
        val localVideo = IntArray(w * h) { i ->
            val y = i / w
            if (y < 9) grey(210) else grey(40)
        }
        d.evaluatePixels(localVideo)
        assertFalse("localized top video must NOT count as broad scroll", d.lastFrameBroadScroll)
        assertTrue(ChangeDetector.isRegionMoving(d.lastStrongBlockMask, 0.1f, 0.05f, 0.4f, 0.20f))
        assertFalse(ChangeDetector.isRegionMoving(d.lastStrongBlockMask, 0.1f, 0.55f, 0.4f, 0.85f))

        // Broad scroll moving rows 4..31 (6 of 8 block rows): MUST trigger broad scroll.
        val scrolling = IntArray(w * h) { i ->
            val y = i / w
            if (y in 4..31) grey(120) else grey(40)
        }
        d.evaluatePixels(scrolling)
        assertTrue("broad scroll across 6 block rows must trigger scroll mode", d.lastFrameBroadScroll)
    }

    @Test
    fun scrollModePlacesFewerLargerShieldsWhileStillAndMotionlessRegionsKeepSmallStackedBoxes() {
        val engine = PolicyEngine(ParentalProfile.STRICT)
        // 8 detections: 4 in top moving cluster (y 0.06..0.24), 4 in bottom motionless half (y 0.55..0.85).
        val topMovingDets = listOf(
            DetectedObject(SafetyCategory.NUDITY, 0.80f, normRect(0.10f, 0.06f, 0.24f, 0.14f), 3),
            DetectedObject(SafetyCategory.NUDITY, 0.80f, normRect(0.28f, 0.06f, 0.42f, 0.14f), 3),
            DetectedObject(SafetyCategory.NUDITY, 0.80f, normRect(0.10f, 0.17f, 0.24f, 0.25f), 13),
            DetectedObject(SafetyCategory.NUDITY, 0.80f, normRect(0.28f, 0.17f, 0.42f, 0.25f), 13)
        )
        val bottomStillDets = listOf(
            DetectedObject(SafetyCategory.NUDITY, 0.80f, normRect(0.08f, 0.56f, 0.20f, 0.63f), 3),
            DetectedObject(SafetyCategory.NUDITY, 0.80f, normRect(0.32f, 0.56f, 0.44f, 0.63f), 3),
            DetectedObject(SafetyCategory.NUDITY, 0.80f, normRect(0.08f, 0.72f, 0.20f, 0.79f), 3),
            DetectedObject(SafetyCategory.NUDITY, 0.80f, normRect(0.32f, 0.72f, 0.44f, 0.79f), 3)
        )
        val allDets = topMovingDets + bottomStillDets

        // 1) Broad scroll mode: fewer, larger merged shields (<= SCROLL_MAX_REGIONS = 6).
        val scrollDecision = engine.evaluate(
            CascadeEvaluationResult(frameSkippedDueToNoChange = false, detections = allDets, scrollMode = true),
            1080, 2400
        )
        assertFalse(scrollDecision.isFullScreenBlocked)
        assertTrue(
            "scroll mode should merge into fewer shields (<= ${PolicyEngine.SCROLL_MAX_REGIONS}), got ${scrollDecision.regionsToMask.size}",
            scrollDecision.regionsToMask.size in 1..PolicyEngine.SCROLL_MAX_REGIONS && scrollDecision.regionsToMask.size < allDets.size
        )

        // 2) Still / precision mode (modeRefined = true): ALL 8 detections stay crisp, tighter small boxes!
        val stillDecision = engine.evaluate(
            CascadeEvaluationResult(
                frameSkippedDueToNoChange = false, detections = allDets,
                scrollMode = false, movingBlockMask = 0L, modeRefined = true
            ),
            1080, 2400
        )
        assertFalse(stillDecision.isFullScreenBlocked)
        assertEquals(8, stillDecision.regionsToMask.size)

        // Verify scroll shields actually cover larger area than tight still boxes for the same single target.
        val single = listOf(DetectedObject(SafetyCategory.NUDITY, 0.85f, normRect(0.35f, 0.40f, 0.50f, 0.50f), 3))
        val singleScroll = engine.evaluate(
            CascadeEvaluationResult(frameSkippedDueToNoChange = false, detections = single, scrollMode = true),
            1080, 2400
        ).regionsToMask.single().screenBounds
        val singleStill = engine.evaluate(
            CascadeEvaluationResult(frameSkippedDueToNoChange = false, detections = single, scrollMode = false, modeRefined = true),
            1080, 2400
        ).regionsToMask.single().screenBounds
        val scrollArea = (singleScroll.right - singleScroll.left).toLong() * (singleScroll.bottom - singleScroll.top)
        val stillArea = (singleStill.right - singleStill.left).toLong() * (singleStill.bottom - singleStill.top)
        assertTrue("scroll box area ($scrollArea) must exceed tight still box area ($stillArea)", scrollArea > stillArea * 1.4)

        // 3) Localized motion ONLY in top 2 block rows (bits 0..15):
        // top 4 detections merge into a larger moving shield, while bottom 4 motionless boxes stay 4 separate crisp plates!
        val topTwoRowsMask = 0xFFFFL
        val mixedDecision = engine.evaluate(
            CascadeEvaluationResult(
                frameSkippedDueToNoChange = false, detections = allDets,
                scrollMode = false, movingBlockMask = topTwoRowsMask
            ),
            1080, 2400
        )
        assertFalse(mixedDecision.isFullScreenBlocked)
        val bottomPlates = mixedDecision.regionsToMask.filter { it.screenBounds.top >= 1200 }
        val topPlates = mixedDecision.regionsToMask.filter { it.screenBounds.top < 1200 }
        assertEquals("motionless bottom must keep all 4 precise small boxes", 4, bottomPlates.size)
        assertTrue("moving top cluster should merge into fewer larger shields (< 4), got ${topPlates.size}", topPlates.size in 1..2)
    }

    @Test
    fun gridSweepTracksBigSquaresDuringScrollAndMarksSmallSquaresForRefinement() {
        val sweep = GridSweep()
        assertTrue(sweep.bigPending)
        assertTrue(sweep.pending)

        // Analysing only the 3 big squares clears bigPending while small squares remain pending.
        sweep.analysed(0, 10L)
        sweep.analysed(1, 20L)
        sweep.analysed(2, 30L)
        assertFalse(sweep.bigPending)
        assertTrue(sweep.pending)

        // Completing all 8 small squares clears pending completely.
        for (r in GridRegions.BIG_COUNT until GridRegions.COUNT) sweep.analysed(r, 40L + r)
        assertFalse(sweep.pending)

        // Post-scroll refinement marks all 8 small squares dirty again without forcing big squares.
        sweep.markSmallDirty()
        assertTrue(sweep.pending)
        assertFalse(sweep.bigPending)
        for (r in GridRegions.BIG_COUNT until GridRegions.COUNT) assertTrue(sweep.isDirty(r))
    }

    // --- 3.5.9: disappearing / shrinking big plates must NEVER trigger motion/scroll chain reaction ---

    @Test
    fun disappearingOrShrinkingBigPlatesDoNotTriggerScrollOrMotionLoopWhileRealScrollStillDoes() {
        val w = 64; val h = 36
        fun grey(v: Int) = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        val content = IntArray(w * h) { i -> grey(140 + ((i % w) * 3 + (i / w) * 5) % 60) }
        // Big scroll plate covering 60 % of the screen (x 8..55, y 4..31).
        val withBigPlate = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            if (x in 8..55 && y in 4..31) grey(0) else content[i]
        }
        // Refined small plate covering only a tight centre box (x 24..39, y 14..21).
        val withSmallPlate = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            if (x in 24..39 && y in 14..21) grey(0) else content[i]
        }
        val bigRegion = floatArrayOf(8f / w, 4f / h, 56f / w, 32f / h)
        val smallRegion = floatArrayOf(24f / w, 14f / h, 40f / w, 22f / h)

        val d = ChangeDetector(w, h)
        d.evaluatePixels(content)
        d.setExemptRegions(bigRegion)
        assertFalse(d.evaluatePixels(withBigPlate))

        // 1) Big plate shrinks down to small plate on a STILL screen:
        //    - AI MUST still rescan the newly uncovered rim (hasChanged / lastFrameChangedStrongly == true)
        //    - Motion / scroll / sceneCut MUST stay 0 so big scroll mode NEVER re-triggers!
        d.setExemptRegions(smallRegion)
        assertTrue(d.evaluatePixels(withSmallPlate))
        assertTrue(d.lastFrameChangedStrongly)
        assertFalse("shrinking big plate must NOT trigger broad scroll", d.lastFrameBroadScroll)
        assertEquals(0L, d.lastStrongBlockMask)
        assertEquals(0, d.lastStrongChangedRows)
        assertEquals(0f, d.lastStrongChangedShare, 1e-6f)
        assertEquals(0f, d.lastChangedShare, 1e-6f)

        // 2) Small plate disappears completely on a STILL screen: STILL zero scroll/motion trigger!
        d.setExemptRegions(null)
        assertTrue(d.evaluatePixels(content))
        assertTrue(d.lastFrameChangedStrongly)
        assertFalse("disappearing plate must NOT trigger broad scroll", d.lastFrameBroadScroll)
        assertEquals(0L, d.lastStrongBlockMask)
        assertEquals(0f, d.lastStrongChangedShare, 1e-6f)

        // 3) Real user scroll on open content outside the lifted area STILL triggers broad scroll immediately!
        val scrolled = IntArray(w * h) { i -> grey(20 + ((i % w) * 7 + (i / w) * 11) % 40) }
        d.evaluatePixels(scrolled)
        assertTrue("genuine user scroll outside lifted plate must still trigger broad scroll", d.lastFrameBroadScroll)
    }
}
