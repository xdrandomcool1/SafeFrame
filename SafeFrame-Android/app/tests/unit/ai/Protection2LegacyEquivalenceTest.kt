package com.childsafety.engine

import com.childsafety.engine.ai.MaskRules
import com.childsafety.engine.ai.Protection2DecisionLayer
import com.childsafety.engine.ai.Protection2FeatureBuffer
import com.childsafety.engine.ai.Protection2Recheck
import com.childsafety.engine.ai.DetectionTuning
import com.childsafety.engine.ai.SizeRule
import com.childsafety.engine.config.Protection2Tuning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Protection 2.0: legacy equivalence.
 *
 * Proves that when every Protection2Tuning flag is off (the default), the decision layer is a
 * bit-for-bit pass-through: for a comprehensive matrix of inputs, the output decision equals
 * the legacy MaskRules.decide output exactly, no features are recorded, and no P2 code appears.
 */
class Protection2LegacyEquivalenceTest {

    private val layer = Protection2DecisionLayer()
    private val features = Protection2FeatureBuffer(64)
    private val d = DetectionTuning.DEFAULT

    /** Runs the layer with all flags off and returns the decision. */
    private fun applyOff(
        legacyDecision: Int, cls: Int, score: Float, area: Float, skin: Float,
        threshold: Float, required: Float
    ): Int {
        features.clear()
        val r = layer.apply(
            Protection2Tuning.DEFAULT, legacyDecision, cls, score, area, skin,
            1f, -1f, -1f, threshold, required,
            Protection2Recheck.STATE_NONE, 0, features, layer.reusableResult
        )
        return r.decision
    }

    @Test
    fun defaultTuningHasEveryFlagOff() {
        val t = Protection2Tuning.DEFAULT
        assertFalse(t.recheckEnabled)
        assertFalse(t.multiViewEnabled)
        assertFalse(t.contextEnabled)
        assertFalse(t.anyEnabled)
        assertEquals(0f, t.effectiveRecheckBand, 0f)
        assertEquals(0, t.effectiveRecheckMax)
    }

    @Test
    fun offLayerReturnsLegacyDecisionForEveryLegacyCode() {
        // Every legacy decision code passes through unchanged.
        for (code in 0..10) {
            assertEquals("code $code", code, applyOff(code, 3, 0.5f, 0.05f, 1f, 0.32f, 0.45f))
        }
    }

    @Test
    fun offLayerNeverProducesAP2Code() {
        // Even for boundary-uncertain inputs that would trigger the recheck when on.
        val r = layer.apply(
            Protection2Tuning.DEFAULT,
            MaskRules.MASK, 3, 0.46f, 0.05f, 1f, 1f, -1f, -1f,
            0.45f, 0.45f, // score 0.46 is 0.01 over required 0.45 — inside any band
            Protection2Recheck.STATE_NONE, 0, features, layer.reusableResult
        )
        assertEquals(MaskRules.MASK, r.decision)
        assertFalse(r.holdForRecheck)
        assertTrue(r.mask)
        assertEquals(0, r.flags)
    }

    @Test
    fun offLayerRecordsNothing() {
        features.clear()
        layer.apply(
            Protection2Tuning.DEFAULT,
            MaskRules.MASK, 3, 0.9f, 0.05f, 1f, 1f, -1f, -1f,
            0.32f, 0.45f, Protection2Recheck.STATE_NONE, 0, features, layer.reusableResult
        )
        assertEquals(0, features.count)
    }

    @Test
    fun offLayerMatchesLegacyDecideAcrossInputMatrix() {
        // For a matrix of realistic inputs, the layer's output with flags off equals what
        // MaskRules.decide produces directly — bit-for-bit.
        data class Case(
            val cls: Int, val score: Float, val area: Float, val skin: Float,
            val classTh: Float, val aspect: Float, val spread: Float, val edge: Float
        )
        val cases = listOf(
            Case(3, 0.30f, 0.05f, 1f, 0.32f, 1f, -1f, -1f),        // below
            Case(3, 0.90f, 0.05f, 1f, 0.32f, 1f, -1f, -1f),        // mask
            Case(5, 0.70f, 0.05f, 0.05f, 0.50f, 1f, -1f, -1f),     // skin skip
            Case(16, 0.50f, 0.001f, 1f, 0.38f, 1f, -1f, -1f),      // size skip
            Case(16, 0.90f, 0.50f, 1f, 0.38f, 1f, -1f, -1f),       // huge skip
            Case(5, 0.90f, 0.05f, 1f, 0.50f, 8f, -1f, -1f),        // shape skip
            Case(16, 0.90f, 0.05f, 1f, 0.38f, 5f, -1f, -1f),       // aspect skip
            Case(5, 0.85f, 0.005f, 1f, 0.50f, 1f, 1f, -1f),        // flat skip
            Case(5, 0.85f, 0.005f, 1f, 0.50f, 1f, -1f, 0.80f),     // edge skip
            Case(4, 0.85f, 0.002f, 0f, 0.30f, 1f, -1f, -1f),       // explicit always
            Case(4, 0.79f, 0.05f, 0.05f, 0.30f, 1f, -1f, -1f)      // explicit below always
        )
        for (c in cases) {
            val th = MaskRules.floorThreshold(c.classTh)
            val legacy = MaskRules.decide(
                c.cls, c.score, c.area, c.skin, th, d, c.aspect, c.spread, c.edge, false
            )
            val required = SizeRule.threshold(th, c.area, d)
            val viaLayer = applyOff(legacy, c.cls, c.score, c.area, c.skin, th, required)
            assertEquals(
                "cls=${c.cls} score=${c.score} area=${c.area} skin=${c.skin}",
                legacy, viaLayer
            )
        }
    }

    @Test
    fun offLayerMaskFlagMatchesLegacyMask() {
        // The mask boolean must also match: only legacy MASK masks, nothing else.
        for (code in 0..10) {
            val r = layer.apply(
                Protection2Tuning.DEFAULT, code, 3, 0.5f, 0.05f, 1f, 1f, -1f, -1f,
                0.32f, 0.45f, Protection2Recheck.STATE_NONE, 0, null, layer.reusableResult
            )
            assertEquals("code $code mask flag", code == MaskRules.MASK, r.mask)
            assertFalse("code $code hold", r.holdForRecheck)
        }
    }

    @Test
    fun currentTuningDefaultsToOff() {
        // The process-wide current must default to all-off (the detector reads this per frame).
        assertFalse(Protection2Tuning.current.anyEnabled)
    }
}
