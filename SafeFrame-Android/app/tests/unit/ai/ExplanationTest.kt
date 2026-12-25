package com.childsafety.engine

import com.childsafety.engine.ai.DetectionTuning
import com.childsafety.engine.ai.Explanation
import com.childsafety.engine.ai.MaskRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Live Decision Ledger tokens and their cross-check against the real mask rules. */
class ExplanationTest {
    private val d = DetectionTuning.DEFAULT

    private fun decide(
        cls: Int,
        score: Float,
        area: Float,
        skin: Float,
        threshold: Float,
        aspect: Float = 1f,
        spread: Float = -1f,
        edgeDensity: Float = -1f,
        chrome: Boolean = false
    ): Int = MaskRules.decide(
        cls, score, area, skin, MaskRules.floorThreshold(threshold), d,
        aspect, spread, edgeDensity, chrome
    )

    @Test
    fun everyDecisionCodeHasItsOwnToken() {
        assertEquals("mask", Explanation.decisionToken(MaskRules.MASK))
        assertEquals("below", Explanation.decisionToken(MaskRules.BELOW))
        assertEquals("skin", Explanation.decisionToken(MaskRules.SKIP_SKIN))
        assertEquals("size", Explanation.decisionToken(MaskRules.SKIP_SIZE))
        assertEquals("wait", Explanation.decisionToken(MaskRules.SKIP_UNCONFIRMED))
        assertEquals("shape", Explanation.decisionToken(MaskRules.SKIP_SHAPE))
        assertEquals("huge", Explanation.decisionToken(MaskRules.SKIP_HUGE))
        assertEquals("aspect", Explanation.decisionToken(MaskRules.SKIP_ASPECT))
        assertEquals("flat", Explanation.decisionToken(MaskRules.SKIP_FLAT))
        assertEquals("edge", Explanation.decisionToken(MaskRules.SKIP_EDGE))
        assertEquals("chrome", Explanation.decisionToken(MaskRules.SKIP_CHROME))
    }

    @Test
    fun outOfRangeCodesAreUnknown() {
        assertEquals("unknown", Explanation.decisionToken(-1))
        // 11..15 are the append-only Protection2 codes, 16 is CrossScaleCheck (4.3.5);
        // 17 is the first still-unassigned code.
        assertEquals("scale", Explanation.decisionToken(MaskRules.SKIP_SCALE))
        assertEquals("unknown", Explanation.decisionToken(17))
        assertEquals("unknown", Explanation.decisionToken(99))
        assertEquals("unknown", Explanation.decisionToken(255))
    }

    @Test
    fun tokensListEveryReachableTokenExactlyOnce() {
        assertEquals(Explanation.TOKENS.size, Explanation.TOKENS.toSet().size)
        assertFalse(Explanation.TOKENS.contains("unknown"))
        val reachable = (0..255).map { Explanation.decisionToken(it) }.filter { it != "unknown" }.toSet()
        assertEquals(Explanation.TOKENS.toSet(), reachable)
    }

    private data class Case(
        val cls: Int,
        val score: Float,
        val area: Float,
        val skin: Float,
        val threshold: Float,
        val token: String,
        val aspect: Float = 1f,
        val spread: Float = -1f,
        val edge: Float = -1f,
        val chrome: Boolean = false
    )

    @Test
    fun theTokenMatchesWhatDecideActuallyDecided() {
        listOf(
            Case(16, 0.30f, 0.05f, 1f, 0.38f, "below"),
            Case(16, 0.45f, 0.05f, 1f, 0.38f, "mask"),
            Case(5, 0.70f, 0.05f, 0.05f, 0.50f, "skin"),
            Case(16, 0.50f, 0.001f, 1f, 0.38f, "size"),
            Case(16, 0.90f, 0.50f, 1f, 0.38f, "huge"),
            Case(5, 0.90f, 0.05f, 1f, 0.50f, "shape", aspect = 8f),
            Case(16, 0.90f, 0.05f, 1f, 0.38f, "aspect", aspect = 5f),
            Case(16, 0.90f, 0.02f, 1f, 0.38f, "chrome", chrome = true),
            Case(5, 0.85f, 0.005f, 1f, 0.50f, "flat", spread = 1f),
            Case(5, 0.85f, 0.005f, 1f, 0.50f, "edge", edge = 0.80f)
        ).forEach { c ->
            val decision = decide(c.cls, c.score, c.area, c.skin, c.threshold, c.aspect, c.spread, c.edge, c.chrome)
            assertEquals(c.token, Explanation.decisionToken(decision))
        }
    }

    @Test
    fun aStrongExplicitBoxIsMaskedByDecideItself() {
        for (cls in intArrayOf(4, 14, 6)) {
            val decision = decide(cls, 0.85f, 0.002f, 0f, 0.30f)
            assertEquals("cls $cls", MaskRules.MASK, decision)
            assertTrue(MaskRules.isExplicitExposed(cls))
        }
        assertEquals(MaskRules.SKIP_SKIN, decide(4, 0.79f, 0.05f, 0.05f, 0.30f))
    }
}
