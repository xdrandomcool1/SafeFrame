package com.childsafety.engine

import com.childsafety.engine.config.Protection2Tuning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Protection 2.0: tuning flags.
 *
 * Proves every flag defaults OFF, the clamping keeps values inside safe limits, the lab
 * presets enable exactly what they say, and the process-wide current defaults to off.
 */
class Protection2TuningTest {

    @Test
    fun defaultIsEverythingOff() {
        val t = Protection2Tuning.DEFAULT
        assertFalse(t.recheckEnabled)
        assertFalse(t.multiViewEnabled)
        assertFalse(t.contextEnabled)
        assertFalse(t.anyEnabled)
    }

    @Test
    fun effectiveBandIsZeroWhenRecheckOff() {
        val t = Protection2Tuning(recheckEnabled = false, recheckBand = 0.10f)
        assertEquals(0f, t.effectiveRecheckBand, 0f)
        assertEquals(0, t.effectiveRecheckMax)
    }

    @Test
    fun effectiveBandIsClampedWhenOn() {
        val t = Protection2Tuning(recheckEnabled = true, recheckBand = 0.05f)
        assertEquals(0.05f, t.effectiveRecheckBand, 0f)
        // Above the max: clamped.
        val high = Protection2Tuning(recheckEnabled = true, recheckBand = 1.0f)
        assertEquals(Protection2Tuning.MAX_RECHECK_BAND, high.effectiveRecheckBand, 0f)
        // Negative: clamped to 0.
        val neg = Protection2Tuning(recheckEnabled = true, recheckBand = -1f)
        assertEquals(0f, neg.effectiveRecheckBand, 0f)
    }

    @Test
    fun effectiveMaxIsClampedWhenOn() {
        val t = Protection2Tuning(recheckEnabled = true, recheckMaxPerFrame = 4)
        assertEquals(4, t.effectiveRecheckMax)
        val high = Protection2Tuning(recheckEnabled = true, recheckMaxPerFrame = 999)
        assertEquals(Protection2Tuning.MAX_RECHECK_PER_FRAME, high.effectiveRecheckMax)
        val neg = Protection2Tuning(recheckEnabled = true, recheckMaxPerFrame = -5)
        assertEquals(0, neg.effectiveRecheckMax)
    }

    @Test
    fun recheckOnlyPresetEnablesOnlyRecheck() {
        val t = Protection2Tuning.RECHECK_ONLY
        assertTrue(t.recheckEnabled)
        assertFalse(t.multiViewEnabled)
        assertFalse(t.contextEnabled)
        assertTrue(t.anyEnabled)
    }

    @Test
    fun allOnPresetEnablesEverything() {
        val t = Protection2Tuning.ALL_ON
        assertTrue(t.recheckEnabled)
        assertTrue(t.multiViewEnabled)
        assertTrue(t.contextEnabled)
        assertTrue(t.anyEnabled)
    }

    @Test
    fun anyEnabledReflectsIndividualFlags() {
        assertFalse(Protection2Tuning().anyEnabled)
        assertTrue(Protection2Tuning(recheckEnabled = true).anyEnabled)
        assertTrue(Protection2Tuning(multiViewEnabled = true).anyEnabled)
        assertTrue(Protection2Tuning(contextEnabled = true).anyEnabled)
    }

    @Test
    fun currentDefaultsToOff() {
        assertFalse(Protection2Tuning.current.anyEnabled)
        assertEquals(Protection2Tuning.DEFAULT, Protection2Tuning.current)
    }

    @Test
    fun maxBandIsNarrow() {
        // The recheck is a boundary probe, not a second decision layer: the band stays narrow.
        assertTrue(Protection2Tuning.MAX_RECHECK_BAND <= 0.15f)
        assertTrue(Protection2Tuning.DEFAULT_RECHECK_BAND > 0f)
        assertTrue(Protection2Tuning.DEFAULT_RECHECK_BAND <= Protection2Tuning.MAX_RECHECK_BAND)
    }
}
