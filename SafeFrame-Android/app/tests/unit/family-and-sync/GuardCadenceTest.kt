package com.childsafety.engine

import com.childsafety.engine.limits.GuardCadence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.0.3: the child's guard rests more, without slowing anything a family waits for. */
class GuardCadenceTest {

    @Test
    fun onlyMobileDataWithoutAFreshSosPollsLessOften() {
        assertEquals(GuardCadence.SYNC_MS, GuardCadence.syncMs(metered = false, freshSos = false))
        assertEquals(GuardCadence.SYNC_METERED_MS, GuardCadence.syncMs(metered = true, freshSos = false))
        assertEquals(GuardCadence.SYNC_MS, GuardCadence.syncMs(metered = true, freshSos = true))
        assertTrue(GuardCadence.SYNC_PENDING_MS < GuardCadence.SYNC_MS)
    }

    @Test
    fun theIdleCheckIsRareOnlyWhenScreenOnWakesTheGuard() {
        assertEquals(5 * 60_000L, GuardCadence.idleMs(screenEvents = true))
        assertEquals(15_000L, GuardCadence.idleMs(screenEvents = false))
    }
}
