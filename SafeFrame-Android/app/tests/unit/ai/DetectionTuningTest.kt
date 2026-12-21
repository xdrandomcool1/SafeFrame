package com.childsafety.engine

import com.childsafety.engine.ai.DetectionTuning
import com.childsafety.engine.ai.MaskRules
import com.childsafety.engine.ai.SizeRule
import com.childsafety.engine.ai.SkinTone
import org.junit.Assert.assertEquals
import org.junit.Test

/** A compromised relay must not be able to switch the protection off (GEMINI.md §11). */
class DetectionTuningTest {

    @Test
    fun defaultsPassUnchanged() {
        assertEquals(DetectionTuning.DEFAULT, DetectionTuning.DEFAULT.clamped())
    }

    @Test
    fun valuesAreCappedAtTheLimits() {
        val t = DetectionTuning(
            smallBoxBoost = 5f, smallBoxArea = 1f, tinyBoxArea = 1f, tinyBoxMinScore = 1.5f,
            minSkin = 1f, minSkinTorso = 0.99f, tiles = 7
        ).clamped()
        assertEquals(0.30f, t.smallBoxBoost, 0f)
        assertEquals(0.02f, t.smallBoxArea, 0f)
        assertEquals(0.006f, t.tinyBoxArea, 0f)
        assertEquals(0.80f, t.tinyBoxMinScore, 0f)
        // 3.2.0: the cap is the built-in 70 % (DetectionTuning.MAX_MIN_SKIN).
        assertEquals(0.70f, t.minSkin, 0f)
        assertEquals(0.70f, t.minSkinTorso, 0f)
        assertEquals(2, t.tiles)
    }

    @Test
    fun negativeAndNanValuesAreSafe() {
        val t = DetectionTuning(
            smallBoxBoost = -1f, smallBoxArea = Float.NaN, tinyBoxArea = -0.5f, tinyBoxMinScore = Float.NaN,
            minSkin = -3f, minSkinTorso = Float.NaN, tiles = 0
        ).clamped()
        assertEquals(0f, t.smallBoxBoost, 0f)
        assertEquals(SizeRule.SMALL_BOX_AREA, t.smallBoxArea, 0f)
        assertEquals(0f, t.tinyBoxArea, 0f)
        assertEquals(SizeRule.TINY_BOX_MIN_SCORE, t.tinyBoxMinScore, 0f)
        assertEquals(0f, t.minSkin, 0f)
        assertEquals(SkinTone.MIN_SKIN_TORSO, t.minSkinTorso, 0f)
        assertEquals(2, t.tiles)
    }

    @Test
    fun tinyAreaNeverExceedsSmallArea() {
        val t = DetectionTuning(smallBoxArea = 0.002f, tinyBoxArea = 0.005f).clamped()
        assertEquals(0.002f, t.tinyBoxArea, 0f)
    }

    @Test
    fun oneTileIsAllowed() {
        assertEquals(1, DetectionTuning(tiles = 1).clamped().tiles)
    }

    @Test
    fun hugeAreaFloorKeepsLargeDetectionsMaskable() {
        // 4.0.8: a compromised relay may not push the huge-box skip below a quarter of the
        // screen — at the old 0.10 floor every box over 10% was unmaskable inside the clamps.
        val hostile = DetectionTuning(maxArea = 0.01f).clamped()
        assertEquals(DetectionTuning.MIN_HUGE_AREA, hostile.maxArea, 0f)
        assertEquals(0.25f, hostile.maxArea, 0f)
        // A 20% box of clear bare skin at a strong score is still masked at the loosest floor.
        assertEquals(
            MaskRules.MASK,
            MaskRules.decide(3, 0.85f, 0.20f, 0.9f, 0.32f, hostile)
        )
        // ...and only genuinely screen-filling boxes (over the floor) are skipped as huge.
        assertEquals(
            MaskRules.SKIP_HUGE,
            MaskRules.decide(3, 0.85f, 0.30f, 0.9f, 0.32f, hostile)
        )
    }

    @Test
    fun tinyBoxScoreCapStillAllowsRealDetections() {
        // 4.0.8: the cap is 0.80 (was 0.90, near-unmaskable in practice), not lower either.
        val hostile = DetectionTuning(tinyBoxMinScore = 9f).clamped()
        assertEquals(0.80f, hostile.tinyBoxMinScore, 0f)
        val tiny = hostile.copy(smallBoxArea = 0.02f, tinyBoxArea = 0.006f)
        // A tiny box at 0.85 still masks; the cap cannot demand the impossible.
        assertEquals(MaskRules.MASK, MaskRules.decide(3, 0.85f, 0.001f, 0.9f, 0.32f, tiny))
    }

    @Test
    fun theWorstCaseStillMasksAClearDetection() {
        // Everything at its loosest limit: a 3% box of clear bare skin (80 % skin) at 0.75 is still masked.
        val worst = DetectionTuning(
            smallBoxBoost = 9f, smallBoxArea = 9f, tinyBoxArea = 9f, tinyBoxMinScore = 9f,
            minSkin = 9f, minSkinTorso = 9f, tiles = 1
        ).clamped()
        assertEquals(MaskRules.MASK, MaskRules.decide(3, 0.75f, 0.03f, 0.8f, 0.32f, worst))
        // and a strong bare-genitalia detection of any size or colour.
        assertEquals(MaskRules.MASK, MaskRules.decide(4, 0.85f, 0.0005f, 0f, 0.30f, worst))
    }
}
