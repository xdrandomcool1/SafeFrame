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
        assertEquals(0.90f, t.tinyBoxMinScore, 0f)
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
