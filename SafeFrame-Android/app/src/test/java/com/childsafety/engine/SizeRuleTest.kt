package com.childsafety.engine

import com.childsafety.engine.ai.DetectionTuning
import com.childsafety.engine.ai.MaskRules
import com.childsafety.engine.ai.SizeRule
import org.junit.Assert.assertEquals
import org.junit.Test

class SizeRuleTest {

    private val d = DetectionTuning.DEFAULT

    @Test
    fun boxesFromSmallBoxAreaKeepTheClassThreshold() {
        // 3.5.4: 1/8- and 1/12-screen thumbnails (~0.25-0.8 % of screen) keep their threshold cleanly.
        assertEquals(0.50f, SizeRule.threshold(0.50f, 0.002f, d), 0f)
        assertEquals(0.45f, SizeRule.threshold(0.45f, 0.005f, d), 0f)
        assertEquals(0.30f, SizeRule.threshold(0.30f, 0.20f, d), 0f)
    }

    @Test
    fun smallBoxesNeedTenPointsMoreCappedAtNinety() {
        assertEquals(0.60f, SizeRule.threshold(0.50f, 0.001f, d), 1e-6f)
        assertEquals(0.55f, SizeRule.threshold(0.45f, 0.0019f, d), 1e-6f)
        // 0.85 + 0.10 would be 0.95: capped.
        assertEquals(0.90f, SizeRule.threshold(0.85f, 0.001f, d), 1e-6f)
    }

    @Test
    fun tinyBoxesNeedSixtyFive() {
        assertEquals(0.65f, SizeRule.threshold(0.30f, 0.00049f, d), 1e-6f)
        assertEquals(0.65f, SizeRule.threshold(0.55f, 0.0002f, d), 1e-6f)
        // At exactly 0.05 % the small-box boost (+0.10) applies, not the tiny minimum.
        assertEquals(0.55f, SizeRule.threshold(0.45f, 0.0005f, d), 1e-6f)
    }

    @Test
    fun decisionsSaySizeWhenTheSizeRuleSkips() {
        // 0.1 % box: class threshold 0.38 raises to 0.45 (MIN_MASK_SCORE), size rule (+0.10) needs 0.55.
        assertEquals(MaskRules.MASK, MaskRules.decide(16, 0.55f, 0.001f, 1f, 0.38f, d))
        assertEquals(MaskRules.SKIP_SIZE, MaskRules.decide(16, 0.54f, 0.001f, 1f, 0.38f, d))
        // Sub-icon 0.03 % box at 0.60: skipped for size; at 0.66 masked.
        assertEquals(MaskRules.SKIP_SIZE, MaskRules.decide(3, 0.60f, 0.0003f, 1f, 0.32f, d))
        assertEquals(MaskRules.MASK, MaskRules.decide(3, 0.66f, 0.0003f, 1f, 0.32f, d))
    }

    @Test
    fun remoteValuesChangeTheRule() {
        val t = DetectionTuning(smallBoxBoost = 0.1f, smallBoxArea = 0.005f, tinyBoxArea = 0.001f, tinyBoxMinScore = 0.6f)
        assertEquals(0.38f, SizeRule.threshold(0.38f, 0.006f, t), 1e-6f)
        assertEquals(0.48f, SizeRule.threshold(0.38f, 0.004f, t), 1e-6f)
        assertEquals(0.60f, SizeRule.threshold(0.38f, 0.0005f, t), 1e-6f)
    }
}
