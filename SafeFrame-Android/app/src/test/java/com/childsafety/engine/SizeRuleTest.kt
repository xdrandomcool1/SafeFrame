package com.childsafety.engine

import com.childsafety.engine.ai.DetectionTuning
import com.childsafety.engine.ai.MaskRules
import com.childsafety.engine.ai.SizeRule
import org.junit.Assert.assertEquals
import org.junit.Test

class SizeRuleTest {

    private val d = DetectionTuning.DEFAULT

    @Test
    fun boxesFromOnePercentKeepTheClassThreshold() {
        assertEquals(0.50f, SizeRule.threshold(0.50f, 0.01f, d), 0f)
        assertEquals(0.30f, SizeRule.threshold(0.30f, 0.20f, d), 0f)
    }

    @Test
    fun smallBoxesNeedTwentyPointsMoreCappedAtNinety() {
        assertEquals(0.70f, SizeRule.threshold(0.50f, 0.005f, d), 1e-6f)
        assertEquals(0.58f, SizeRule.threshold(0.38f, 0.0099f, d), 1e-6f)
        // 0.75 + 0.20 would be 0.95: capped.
        assertEquals(0.90f, SizeRule.threshold(0.75f, 0.005f, d), 1e-6f)
    }

    @Test
    fun tinyBoxesNeedEighty() {
        assertEquals(0.80f, SizeRule.threshold(0.30f, 0.0029f, d), 1e-6f)
        assertEquals(0.80f, SizeRule.threshold(0.55f, 0.001f, d), 1e-6f)
        // At exactly 0.3% the small-box rule applies, not the tiny one.
        assertEquals(0.50f, SizeRule.threshold(0.30f, 0.003f, d), 1e-6f)
    }

    @Test
    fun decisionsSaySizeWhenTheSizeRuleSkips() {
        // Covered breast on a 0.5% box: the class threshold 0.38 is raised to 0.60 (3.2.0
        // MaskRules.MIN_MASK_SCORE), so the size rule needs 0.80.
        assertEquals(MaskRules.MASK, MaskRules.decide(16, 0.80f, 0.005f, 1f, 0.38f, d))
        assertEquals(MaskRules.SKIP_SIZE, MaskRules.decide(16, 0.79f, 0.005f, 1f, 0.38f, d))
        // Tiny text-sized box at 0.75: skipped for size; at 0.81 masked.
        assertEquals(MaskRules.SKIP_SIZE, MaskRules.decide(3, 0.75f, 0.001f, 1f, 0.32f, d))
        assertEquals(MaskRules.MASK, MaskRules.decide(3, 0.81f, 0.001f, 1f, 0.32f, d))
    }

    @Test
    fun remoteValuesChangeTheRule() {
        val t = DetectionTuning(smallBoxBoost = 0.1f, smallBoxArea = 0.005f, tinyBoxArea = 0.001f, tinyBoxMinScore = 0.6f)
        assertEquals(0.38f, SizeRule.threshold(0.38f, 0.006f, t), 1e-6f)
        assertEquals(0.48f, SizeRule.threshold(0.38f, 0.004f, t), 1e-6f)
        assertEquals(0.60f, SizeRule.threshold(0.38f, 0.0005f, t), 1e-6f)
    }
}
