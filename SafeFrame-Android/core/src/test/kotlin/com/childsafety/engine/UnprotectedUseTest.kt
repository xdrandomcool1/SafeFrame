package com.childsafety.engine

import com.childsafety.engine.family.UnprotectedUseWatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnprotectedUseTest {

    private val start = 1_800_000_000_000L
    private val tick = 4_000L

    /** Runs [ticks] screen-on ticks of 4 s; returns how many asked for a signal. */
    private fun UnprotectedUseWatch.run(
        ticks: Int,
        from: Long,
        wanted: Boolean = true,
        running: Boolean = false,
        lastSignalAt: Long = 0L
    ): Int {
        var fired = 0
        for (i in 0 until ticks) {
            val elapsed = if (i == 0) 0L else tick
            if (onScreenOnTick(wanted, running, elapsed, from + i * tick, lastSignalAt)) fired++
        }
        return fired
    }

    @Test
    fun unlockWithoutConsentTellsTheParentOnceAfterTheGrace() {
        val w = UnprotectedUseWatch()
        // 29 ticks = 112 s of screen-on time: still inside the two minutes.
        assertEquals(0, w.run(29, start))
        // 116 s: not yet. 120 s: exactly one signal.
        assertFalse(w.onScreenOnTick(true, false, tick, start + 29 * tick, 0L))
        assertTrue(w.onScreenOnTick(true, false, tick, start + 30 * tick, 0L))
        assertFalse(w.onScreenOnTick(true, false, tick, start + 31 * tick, 0L))
        // Using the phone for another 10 minutes does not repeat it.
        assertEquals(0, w.run(150, start + 32 * tick))
    }

    @Test
    fun protectionBackBeforeTheGraceSendsNothing() {
        val w = UnprotectedUseWatch()
        assertEquals(0, w.run(20, start))
        // The child allowed the capture again: the episode ends.
        assertFalse(w.onScreenOnTick(true, true, tick, start + 20 * tick, 0L))
        assertEquals(0L, w.unprotectedMillis)
        assertEquals(0, w.run(29, start + 21 * tick))
    }

    @Test
    fun aNewEpisodeAfterProtectionRanAgainIsReportedAgain() {
        val w = UnprotectedUseWatch()
        assertEquals(1, w.run(40, start))
        w.onScreenOnTick(true, true, tick, start + 40 * tick, 0L)
        assertEquals(1, w.run(40, start + 41 * tick))
    }

    @Test
    fun notWantedNeverSignals() {
        val w = UnprotectedUseWatch()
        assertEquals(0, w.run(200, start, wanted = false))
    }

    @Test
    fun theCaptureServiceAlreadyToldTheParent() {
        val w = UnprotectedUseWatch()
        // MediaProjectionService recorded SCREEN_PROTECTION_OFF 3 s before the guard's first tick.
        assertEquals(0, w.run(200, start, lastSignalAt = start - 3_000L))
    }

    @Test
    fun anOldSignalDoesNotSilenceANewEpisode() {
        val w = UnprotectedUseWatch()
        // Yesterday's signal belongs to another stop.
        assertEquals(1, w.run(40, start, lastSignalAt = start - 86_400_000L))
    }

    @Test
    fun aLongGapCountsAsOneStepOnly() {
        val w = UnprotectedUseWatch()
        assertFalse(w.onScreenOnTick(true, false, 0L, start, 0L))
        // One stale hour between two ticks is not two minutes of use.
        assertFalse(w.onScreenOnTick(true, false, 3_600_000L, start + 3_600_000L, 0L))
        assertEquals(UnprotectedUseWatch.MAX_STEP_MS, w.unprotectedMillis)
        assertFalse(w.onScreenOnTick(true, false, -5_000L, start + 3_604_000L, 0L))
        assertEquals(UnprotectedUseWatch.MAX_STEP_MS, w.unprotectedMillis)
    }
}
