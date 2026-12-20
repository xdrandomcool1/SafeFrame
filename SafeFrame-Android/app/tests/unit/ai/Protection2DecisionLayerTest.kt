package com.childsafety.engine

import com.childsafety.engine.ai.MaskRules
import com.childsafety.engine.ai.Protection2DecisionLayer
import com.childsafety.engine.ai.Protection2FeatureBuffer
import com.childsafety.engine.ai.Protection2Recheck
import com.childsafety.engine.config.Protection2Tuning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Protection 2.0: decision-layer orchestrator.
 *
 * Proves the layer composes all features correctly: pass-through when off, 2-frame recheck
 * hold and resolution when on, flag composition, and the fail-safe direction (cap reached →
 * mask). All logic is pure and role-independent — no Android dependencies.
 */
class Protection2DecisionLayerTest {

    private val layer = Protection2DecisionLayer()
    private val features = Protection2FeatureBuffer(16)

    private fun apply(
        tuning: Protection2Tuning,
        legacyDecision: Int = MaskRules.MASK,
        score: Float = 0.46f,
        required: Float = 0.45f,
        recheckState: Int = Protection2Recheck.STATE_NONE,
        rechecksUsed: Int = 0
    ): Protection2DecisionLayer.Result {
        features.clear()
        return layer.apply(
            tuning, legacyDecision, 3, score, 0.05f, 1f, 1f, -1f, -1f,
            0.45f, required, recheckState, rechecksUsed, features, layer.reusableResult
        )
    }

    // --- off: pass-through ---

    @Test
    fun offIsPassThroughForMask() {
        val r = apply(Protection2Tuning.DEFAULT, MaskRules.MASK, 0.46f, 0.45f)
        assertEquals(MaskRules.MASK, r.decision)
        assertTrue(r.mask)
        assertFalse(r.holdForRecheck)
        assertEquals(0, r.flags)
        assertEquals(0, features.count)
    }

    @Test
    fun offIsPassThroughForSkips() {
        for (code in 1..10) {
            val r = apply(Protection2Tuning.DEFAULT, code, 0.46f, 0.45f)
            assertEquals("code $code", code, r.decision)
            assertFalse(r.mask)
            assertFalse(r.holdForRecheck)
        }
    }

    // --- recheck on: first look holds ---

    @Test
    fun recheckOnHoldsBoundaryUncertainMask() {
        val r = apply(Protection2Tuning.RECHECK_ONLY, MaskRules.MASK, 0.46f, 0.45f)
        assertEquals(MaskRules.P2_RECHECK_PENDING, r.decision)
        assertFalse(r.mask)
        assertTrue(r.holdForRecheck)
        assertEquals(Protection2FeatureBuffer.FLAG_RECHECK, r.flags)
        assertEquals(Protection2Recheck.STATE_PENDING, r.nextRecheckState)
        assertEquals(1, features.count)
    }

    @Test
    fun recheckOnDoesNotHoldConfidentMask() {
        val r = apply(Protection2Tuning.RECHECK_ONLY, MaskRules.MASK, 0.90f, 0.45f)
        assertEquals(MaskRules.MASK, r.decision)
        assertTrue(r.mask)
        assertFalse(r.holdForRecheck)
        assertEquals(Protection2Recheck.STATE_NONE, r.nextRecheckState)
    }

    @Test
    fun recheckOnDoesNotTouchSkips() {
        val r = apply(Protection2Tuning.RECHECK_ONLY, MaskRules.SKIP_SKIN, 0.46f, 0.45f)
        assertEquals(MaskRules.SKIP_SKIN, r.decision)
        assertFalse(r.mask)
        assertFalse(r.holdForRecheck)
    }

    // --- recheck on: second look resolves in one frame ---

    @Test
    fun secondLookStillOverConfirmsAndMasks() {
        val r = apply(
            Protection2Tuning.RECHECK_ONLY, MaskRules.MASK, 0.47f, 0.45f,
            recheckState = Protection2Recheck.STATE_PENDING
        )
        assertEquals(MaskRules.P2_RECHECK_CONFIRMED, r.decision)
        assertTrue(r.mask)
        assertFalse(r.holdForRecheck)
        assertEquals(Protection2Recheck.STATE_NONE, r.nextRecheckState)
    }

    @Test
    fun secondLookDroppedUnderClearsAndDoesNotMask() {
        val r = apply(
            Protection2Tuning.RECHECK_ONLY, MaskRules.BELOW, 0.40f, 0.45f,
            recheckState = Protection2Recheck.STATE_PENDING
        )
        assertEquals(MaskRules.P2_RECHECK_CLEARED, r.decision)
        assertFalse(r.mask)
        assertFalse(r.holdForRecheck)
        assertEquals(Protection2Recheck.STATE_NONE, r.nextRecheckState)
    }

    // --- cap enforcement (first look only) ---

    @Test
    fun capReachedOnFirstLookMasksFailSafe() {
        val tuning = Protection2Tuning(recheckEnabled = true, recheckMaxPerFrame = 2)
        val r = apply(tuning, MaskRules.MASK, 0.46f, 0.45f, rechecksUsed = 2)
        assertEquals(MaskRules.MASK, r.decision)
        assertTrue(r.mask)
        assertFalse(r.holdForRecheck)
    }

    @Test
    fun underCapOnFirstLookHolds() {
        val tuning = Protection2Tuning(recheckEnabled = true, recheckMaxPerFrame = 2)
        val r = apply(tuning, MaskRules.MASK, 0.46f, 0.45f, rechecksUsed = 1)
        assertEquals(MaskRules.P2_RECHECK_PENDING, r.decision)
        assertTrue(r.holdForRecheck)
    }

    @Test
    fun capDoesNotBlockSecondLookResolution() {
        val tuning = Protection2Tuning(recheckEnabled = true, recheckMaxPerFrame = 2)
        val r = apply(
            tuning, MaskRules.MASK, 0.47f, 0.45f,
            recheckState = Protection2Recheck.STATE_PENDING, rechecksUsed = 99
        )
        assertEquals(MaskRules.P2_RECHECK_CONFIRMED, r.decision)
        assertTrue(r.mask)
    }

    // --- flag composition ---

    @Test
    fun allOnComposesFlags() {
        val r = apply(Protection2Tuning.ALL_ON, MaskRules.MASK, 0.90f, 0.45f)
        assertTrue(r.flags and Protection2FeatureBuffer.FLAG_MULTIVIEW != 0)
        assertTrue(r.flags and Protection2FeatureBuffer.FLAG_CONTEXT != 0)
    }

    @Test
    fun recheckOnlySetsOnlyRecheckFlag() {
        val r = apply(Protection2Tuning.RECHECK_ONLY, MaskRules.MASK, 0.46f, 0.45f)
        assertEquals(Protection2FeatureBuffer.FLAG_RECHECK, r.flags)
        assertEquals(0, r.flags and Protection2FeatureBuffer.FLAG_MULTIVIEW)
        assertEquals(0, r.flags and Protection2FeatureBuffer.FLAG_CONTEXT)
    }

    // --- result holder is reused (no allocation per call) ---

    @Test
    fun resultHolderIsReused() {
        val r1 = apply(Protection2Tuning.DEFAULT)
        val r2 = apply(Protection2Tuning.RECHECK_ONLY)
        assertTrue("holder must be the same instance", r1 === r2)
    }

    // --- role independence: the layer has no Android dependencies ---

    @Test
    fun layerIsPureJvmLogic() {
        val r = apply(Protection2Tuning.RECHECK_ONLY, MaskRules.MASK, 0.46f, 0.45f)
        assertEquals(MaskRules.P2_RECHECK_PENDING, r.decision)
    }

    // --- full 2-frame cycle through the layer ---

    @Test
    fun fullCycleThroughLayer() {
        val tuning = Protection2Tuning.RECHECK_ONLY

        // Frame 1: hold.
        val f1 = apply(tuning, MaskRules.MASK, 0.46f, 0.45f)
        assertEquals(MaskRules.P2_RECHECK_PENDING, f1.decision)
        assertTrue(f1.holdForRecheck)
        assertEquals(Protection2Recheck.STATE_PENDING, f1.nextRecheckState)

        // Frame 2: second look, still over → confirmed, masked, leaves tracker.
        val f2 = apply(
            tuning, MaskRules.MASK, 0.47f, 0.45f,
            recheckState = f1.nextRecheckState
        )
        assertEquals(MaskRules.P2_RECHECK_CONFIRMED, f2.decision)
        assertTrue(f2.mask)
        assertEquals(Protection2Recheck.STATE_NONE, f2.nextRecheckState)
    }
}
