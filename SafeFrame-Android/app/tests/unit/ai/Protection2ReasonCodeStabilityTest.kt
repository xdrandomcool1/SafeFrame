package com.childsafety.engine

import com.childsafety.engine.ai.Explanation
import com.childsafety.engine.ai.MaskRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Protection 2.0: reason-code stability.
 *
 * Proves the append-only contract: every legacy code (0..10) keeps its exact value and token,
 * and the Protection2 codes (11..15) are new, distinct, and never collide with a legacy code.
 */
class Protection2ReasonCodeStabilityTest {

    @Test
    fun legacyCodesKeepTheirExactValues() {
        assertEquals(0, MaskRules.MASK)
        assertEquals(1, MaskRules.BELOW)
        assertEquals(2, MaskRules.SKIP_SKIN)
        assertEquals(3, MaskRules.SKIP_SIZE)
        assertEquals(4, MaskRules.SKIP_UNCONFIRMED)
        assertEquals(5, MaskRules.SKIP_SHAPE)
        assertEquals(6, MaskRules.SKIP_HUGE)
        assertEquals(7, MaskRules.SKIP_ASPECT)
        assertEquals(8, MaskRules.SKIP_FLAT)
        assertEquals(9, MaskRules.SKIP_EDGE)
        assertEquals(10, MaskRules.SKIP_CHROME)
        assertEquals(16, MaskRules.SKIP_SCALE)
    }

    @Test
    fun legacyTokensAreUnchanged() {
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
    fun protection2CodesAreAppendOnly() {
        // Every P2 code is strictly greater than every legacy code.
        assertTrue(MaskRules.P2_RECHECK_PENDING > MaskRules.SKIP_CHROME)
        assertTrue(MaskRules.P2_RECHECK_CONFIRMED > MaskRules.SKIP_CHROME)
        assertTrue(MaskRules.P2_RECHECK_CLEARED > MaskRules.SKIP_CHROME)
        assertTrue(MaskRules.P2_CONTEXT_SKIP > MaskRules.SKIP_CHROME)
        assertTrue(MaskRules.P2_MULTIVIEW_SKIP > MaskRules.SKIP_CHROME)
        // And they are all distinct from each other.
        val p2 = intArrayOf(
            MaskRules.P2_RECHECK_PENDING, MaskRules.P2_RECHECK_CONFIRMED,
            MaskRules.P2_RECHECK_CLEARED, MaskRules.P2_CONTEXT_SKIP,
            MaskRules.P2_MULTIVIEW_SKIP
        )
        assertEquals(p2.size, p2.toSet().size)
    }

    @Test
    fun protection2CodesHaveDistinctTokens() {
        val tokens = listOf(
            Explanation.decisionToken(MaskRules.P2_RECHECK_PENDING),
            Explanation.decisionToken(MaskRules.P2_RECHECK_CONFIRMED),
            Explanation.decisionToken(MaskRules.P2_RECHECK_CLEARED),
            Explanation.decisionToken(MaskRules.P2_CONTEXT_SKIP),
            Explanation.decisionToken(MaskRules.P2_MULTIVIEW_SKIP)
        )
        assertEquals(tokens.size, tokens.toSet().size)
        // None collides with a legacy token.
        val legacy = setOf(
            "mask", "below", "skin", "size", "wait", "shape",
            "huge", "aspect", "flat", "edge", "chrome", "scale"
        )
        for (t in tokens) assertFalse("token $t collides with legacy", legacy.contains(t))
    }

    @Test
    fun everyCodeInByteRangeHasStableToken() {
        // Decisions are logged as a byte (0..255). Every code must map deterministically.
        for (code in 0..255) {
            val token = Explanation.decisionToken(code)
            assertEquals("code $code must be deterministic", token, Explanation.decisionToken(code))
        }
    }

    @Test
    fun tokensListCoversEveryReachableToken() {
        val reachable = (0..255).map { Explanation.decisionToken(it) }.filter { it != "unknown" }.toSet()
        assertEquals(Explanation.TOKENS.toSet(), reachable)
        assertEquals(Explanation.TOKENS.size, Explanation.TOKENS.toSet().size)
    }

    @Test
    fun outOfRangeCodesAreUnknown() {
        assertEquals("unknown", Explanation.decisionToken(-1))
        assertEquals("unknown", Explanation.decisionToken(256))
        assertEquals("unknown", Explanation.decisionToken(999))
    }
}
