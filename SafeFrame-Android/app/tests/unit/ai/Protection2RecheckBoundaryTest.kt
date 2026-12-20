package com.childsafety.engine

import com.childsafety.engine.ai.MaskRules
import com.childsafety.engine.ai.Protection2Recheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Protection 2.0: recheck boundary behavior.
 *
 * Proves the pure recheck logic at every boundary: inside/outside the uncertainty band,
 * first-look hold, second-look confirm/clear (2-frame resolution), cap enforcement, and the
 * fail-safe direction (when the cap is reached, the box is masked as legacy would).
 */
class Protection2RecheckBoundaryTest {

    private val BAND = 0.05f
    private val REQUIRED = 0.45f

    // --- isBoundaryUncertain ---

    @Test
    fun bandZeroIsNeverUncertain() {
        assertFalse(Protection2Recheck.isBoundaryUncertain(0.46f, REQUIRED, 0f))
        assertFalse(Protection2Recheck.isBoundaryUncertain(0.99f, REQUIRED, 0f))
    }

    @Test
    fun exactlyAtThresholdIsUncertain() {
        assertTrue(Protection2Recheck.isBoundaryUncertain(REQUIRED, REQUIRED, BAND))
    }

    @Test
    fun justBelowBandEdgeIsUncertain() {
        assertTrue(Protection2Recheck.isBoundaryUncertain(REQUIRED + BAND - 0.001f, REQUIRED, BAND))
    }

    @Test
    fun exactlyAtBandEdgeIsNotUncertain() {
        assertFalse(Protection2Recheck.isBoundaryUncertain(REQUIRED + BAND, REQUIRED, BAND))
    }

    @Test
    fun aboveBandIsNotUncertain() {
        assertFalse(Protection2Recheck.isBoundaryUncertain(REQUIRED + BAND + 0.01f, REQUIRED, BAND))
        assertFalse(Protection2Recheck.isBoundaryUncertain(0.99f, REQUIRED, BAND))
    }

    @Test
    fun belowThresholdIsNotUncertain() {
        assertFalse(Protection2Recheck.isBoundaryUncertain(REQUIRED - 0.01f, REQUIRED, BAND))
        assertFalse(Protection2Recheck.isBoundaryUncertain(0.30f, REQUIRED, BAND))
    }

    @Test
    fun nanInputsAreNotUncertain() {
        assertFalse(Protection2Recheck.isBoundaryUncertain(Float.NaN, REQUIRED, BAND))
        assertFalse(Protection2Recheck.isBoundaryUncertain(0.5f, Float.NaN, BAND))
    }

    @Test
    fun negativeRequiredIsNotUncertain() {
        assertFalse(Protection2Recheck.isBoundaryUncertain(0.5f, -1f, BAND))
    }

    // --- decide: first look (STATE_NONE) ---

    @Test
    fun firstLookLegacySkipsPassThrough() {
        for (code in intArrayOf(
            MaskRules.BELOW, MaskRules.SKIP_SKIN, MaskRules.SKIP_SIZE,
            MaskRules.SKIP_UNCONFIRMED, MaskRules.SKIP_SHAPE, MaskRules.SKIP_HUGE,
            MaskRules.SKIP_ASPECT, MaskRules.SKIP_FLAT, MaskRules.SKIP_EDGE,
            MaskRules.SKIP_CHROME
        )) {
            assertEquals(
                "skip $code", code,
                Protection2Recheck.decide(code, REQUIRED + 0.01f, REQUIRED, BAND,
                    Protection2Recheck.STATE_NONE, 0, 4)
            )
        }
    }

    @Test
    fun firstLookAtUncertainMaskIsHeld() {
        val d = Protection2Recheck.decide(
            MaskRules.MASK, REQUIRED + 0.01f, REQUIRED, BAND,
            Protection2Recheck.STATE_NONE, 0, 4
        )
        assertEquals(MaskRules.P2_RECHECK_PENDING, d)
        assertTrue(Protection2Recheck.isHoldingForRecheck(d))
        assertFalse(Protection2Recheck.isMasking(d))
    }

    @Test
    fun firstLookAtConfidentMaskIsNotHeld() {
        val d = Protection2Recheck.decide(
            MaskRules.MASK, REQUIRED + BAND + 0.01f, REQUIRED, BAND,
            Protection2Recheck.STATE_NONE, 0, 4
        )
        assertEquals(MaskRules.MASK, d)
        assertTrue(Protection2Recheck.isMasking(d))
    }

    @Test
    fun bandZeroDisablesRecheck() {
        val d = Protection2Recheck.decide(
            MaskRules.MASK, REQUIRED + 0.01f, REQUIRED, 0f,
            Protection2Recheck.STATE_NONE, 0, 4
        )
        assertEquals(MaskRules.MASK, d)
    }

    @Test
    fun capReachedOnFirstLookMasksFailSafe() {
        val d = Protection2Recheck.decide(
            MaskRules.MASK, REQUIRED + 0.01f, REQUIRED, BAND,
            Protection2Recheck.STATE_NONE, 4, 4
        )
        assertEquals(MaskRules.MASK, d)
        assertTrue(Protection2Recheck.isMasking(d))
    }

    @Test
    fun underCapOnFirstLookHolds() {
        val d = Protection2Recheck.decide(
            MaskRules.MASK, REQUIRED + 0.01f, REQUIRED, BAND,
            Protection2Recheck.STATE_NONE, 3, 4
        )
        assertEquals(MaskRules.P2_RECHECK_PENDING, d)
    }

    // --- decide: second look (STATE_PENDING) resolves immediately ---

    @Test
    fun secondLookStillOverConfirms() {
        // The box was held last frame; this frame the legacy rules still say MASK.
        val d = Protection2Recheck.decide(
            MaskRules.MASK, REQUIRED + 0.01f, REQUIRED, BAND,
            Protection2Recheck.STATE_PENDING, 0, 4
        )
        assertEquals(MaskRules.P2_RECHECK_CONFIRMED, d)
        assertTrue(Protection2Recheck.isMasking(d))
        assertFalse(Protection2Recheck.isHoldingForRecheck(d))
    }

    @Test
    fun secondLookDroppedUnderClears() {
        // The box was held last frame; this frame the legacy rules say BELOW (score dropped).
        val d = Protection2Recheck.decide(
            MaskRules.BELOW, REQUIRED - 0.05f, REQUIRED, BAND,
            Protection2Recheck.STATE_PENDING, 0, 4
        )
        assertEquals(MaskRules.P2_RECHECK_CLEARED, d)
        assertFalse(Protection2Recheck.isMasking(d))
        assertFalse(Protection2Recheck.isHoldingForRecheck(d))
    }

    @Test
    fun secondLookSkippedForSkinClears() {
        // Any legacy skip on the second look means cleared, not just BELOW.
        val d = Protection2Recheck.decide(
            MaskRules.SKIP_SKIN, REQUIRED + 0.01f, REQUIRED, BAND,
            Protection2Recheck.STATE_PENDING, 0, 4
        )
        assertEquals(MaskRules.P2_RECHECK_CLEARED, d)
        assertFalse(Protection2Recheck.isMasking(d))
    }

    @Test
    fun secondLookResolutionIgnoresCap() {
        // The cap limits new holds, not the resolution of an existing hold.
        val d = Protection2Recheck.decide(
            MaskRules.MASK, REQUIRED + 0.01f, REQUIRED, BAND,
            Protection2Recheck.STATE_PENDING, 99, 4
        )
        assertEquals(MaskRules.P2_RECHECK_CONFIRMED, d)
    }

    @Test
    fun secondLookWithBandZeroStillResolves() {
        // Once held, the second look resolves even if the band was turned off meanwhile.
        val d = Protection2Recheck.decide(
            MaskRules.MASK, REQUIRED + 0.01f, REQUIRED, 0f,
            Protection2Recheck.STATE_PENDING, 0, 4
        )
        assertEquals(MaskRules.P2_RECHECK_CONFIRMED, d)
    }

    // --- isMasking ---

    @Test
    fun isMaskingOnlyForMaskAndRecheckConfirmed() {
        assertTrue(Protection2Recheck.isMasking(MaskRules.MASK))
        assertTrue(Protection2Recheck.isMasking(MaskRules.P2_RECHECK_CONFIRMED))
        assertFalse(Protection2Recheck.isMasking(MaskRules.P2_RECHECK_PENDING))
        assertFalse(Protection2Recheck.isMasking(MaskRules.P2_RECHECK_CLEARED))
        assertFalse(Protection2Recheck.isMasking(MaskRules.BELOW))
        assertFalse(Protection2Recheck.isMasking(MaskRules.SKIP_SKIN))
        assertFalse(Protection2Recheck.isMasking(MaskRules.P2_CONTEXT_SKIP))
        assertFalse(Protection2Recheck.isMasking(MaskRules.P2_MULTIVIEW_SKIP))
    }

    // --- nextState ---

    @Test
    fun nextStateOnlyPersistsHold() {
        assertEquals(Protection2Recheck.STATE_PENDING,
            Protection2Recheck.nextState(MaskRules.P2_RECHECK_PENDING))
        assertEquals(Protection2Recheck.STATE_NONE,
            Protection2Recheck.nextState(MaskRules.MASK))
        assertEquals(Protection2Recheck.STATE_NONE,
            Protection2Recheck.nextState(MaskRules.P2_RECHECK_CONFIRMED))
        assertEquals(Protection2Recheck.STATE_NONE,
            Protection2Recheck.nextState(MaskRules.P2_RECHECK_CLEARED))
        assertEquals(Protection2Recheck.STATE_NONE,
            Protection2Recheck.nextState(MaskRules.BELOW))
    }

    // --- full two-frame recheck cycles ---

    @Test
    fun fullCycleConfirmInTwoFrames() {
        // Frame 1 (STATE_NONE): boundary-uncertain MASK → held.
        val f1 = Protection2Recheck.decide(
            MaskRules.MASK, 0.46f, REQUIRED, BAND,
            Protection2Recheck.STATE_NONE, 0, 4
        )
        assertEquals(MaskRules.P2_RECHECK_PENDING, f1)
        assertEquals(Protection2Recheck.STATE_PENDING, Protection2Recheck.nextState(f1))

        // Frame 2 (STATE_PENDING from tracker): legacy still MASK → confirmed, masked.
        val f2 = Protection2Recheck.decide(
            MaskRules.MASK, 0.47f, REQUIRED, BAND,
            Protection2Recheck.STATE_PENDING, 0, 4
        )
        assertEquals(MaskRules.P2_RECHECK_CONFIRMED, f2)
        assertTrue(Protection2Recheck.isMasking(f2))
        // Resolution leaves the tracker.
        assertEquals(Protection2Recheck.STATE_NONE, Protection2Recheck.nextState(f2))
    }

    @Test
    fun fullCycleClearInTwoFrames() {
        // Frame 1: held.
        val f1 = Protection2Recheck.decide(
            MaskRules.MASK, 0.46f, REQUIRED, BAND,
            Protection2Recheck.STATE_NONE, 0, 4
        )
        assertEquals(MaskRules.P2_RECHECK_PENDING, f1)

        // Frame 2: score dropped under → legacy BELOW → cleared, not masked.
        val f2 = Protection2Recheck.decide(
            MaskRules.BELOW, 0.40f, REQUIRED, BAND,
            Protection2Recheck.STATE_PENDING, 0, 4
        )
        assertEquals(MaskRules.P2_RECHECK_CLEARED, f2)
        assertFalse(Protection2Recheck.isMasking(f2))
        assertEquals(Protection2Recheck.STATE_NONE, Protection2Recheck.nextState(f2))
    }

    @Test
    fun confidentMaskNeverEntersRecheckCycle() {
        // A confident mask (well above the band) is masked on the first look, no hold.
        val f1 = Protection2Recheck.decide(
            MaskRules.MASK, 0.90f, REQUIRED, BAND,
            Protection2Recheck.STATE_NONE, 0, 4
        )
        assertEquals(MaskRules.MASK, f1)
        assertEquals(Protection2Recheck.STATE_NONE, Protection2Recheck.nextState(f1))
    }
}
