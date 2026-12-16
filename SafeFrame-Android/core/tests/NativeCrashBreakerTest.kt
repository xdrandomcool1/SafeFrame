package com.childsafety.engine

import com.childsafety.engine.nativebridge.NativeCrashBreaker
import com.childsafety.engine.nativebridge.NativeCrashBreaker.Companion.COOL_DOWN_MS
import com.childsafety.engine.nativebridge.NativeCrashBreaker.Companion.STABLE_AFTER_MS
import com.childsafety.engine.nativebridge.NativeCrashBreaker.PreviousExit.NATIVE_CRASH
import com.childsafety.engine.nativebridge.NativeCrashBreaker.PreviousExit.OTHER
import com.childsafety.engine.nativebridge.NativeCrashBreaker.PreviousExit.UNKNOWN
import com.childsafety.engine.nativebridge.NativeCrashStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 3.6.1: the native crash breaker's state machine (pure: injected clock and store).
 * Each "process" is a new [NativeCrashBreaker] on the same store, as on the phone.
 */
class NativeCrashBreakerTest {

    private class MemoryStore(var raw: String? = null) : NativeCrashStore {
        var writes = 0
        override fun load(): String? = raw
        override fun save(raw: String) {
            this.raw = raw
            writes++
        }
    }

    private val store = MemoryStore()
    private var now = 1_700_000_000_000L
    private var version = 89L

    private fun process() = NativeCrashBreaker(store, { now }, version)

    /** A run that dies [aliveMs] after its start without a clean stop. */
    private fun startAndDie(exit: NativeCrashBreaker.PreviousExit = UNKNOWN, aliveMs: Long = 5_000L): NativeCrashBreaker.Decision {
        val d = process().onProcessStart(exit, now)
        now += aliveMs
        return d
    }

    @Test
    fun firstStartLeavesTheEngineOnAndOpensARun() {
        val d = process().onProcessStart(UNKNOWN)
        assertFalse(d.disabled)
        assertFalse(d.justTripped)
        assertEquals(0, d.unclean)
        val m = NativeCrashBreaker.Marker.decode(store.raw)!!
        assertTrue(m.open)
        assertFalse(m.stable)
        assertEquals(now, m.startedAtMs)
    }

    @Test
    fun cleanStopIsNeverCounted() {
        repeat(5) {
            val b = process()
            assertFalse(b.onProcessStart(UNKNOWN).disabled)
            now += 3_000L
            b.onCleanStop()
            now += 1_000L
        }
        assertFalse(process().onProcessStart(UNKNOWN).disabled)
        assertEquals(0, NativeCrashBreaker.Marker.decode(store.raw)!!.unclean)
    }

    @Test
    fun twoEarlyUncleanStartsDisableTheEngine() {
        assertFalse(startAndDie().disabled)            // run 1 dies after 5 s
        val second = startAndDie()                      // counts run 1
        assertFalse(second.disabled)
        assertEquals(1, second.unclean)
        val third = process().onProcessStart(UNKNOWN)   // counts run 2 -> trip
        assertTrue(third.disabled)
        assertTrue(third.justTripped)
        assertEquals(now + COOL_DOWN_MS, third.disabledUntilMs)
        assertTrue(process().isDisabledNow())
    }

    @Test
    fun longLivedRunsKilledBySystemAreNotCounted() {
        // Swipe-away / low-memory kills after the run was alive > 60 s, forever: never trips.
        repeat(10) {
            val b = process()
            assertFalse(b.onProcessStart(UNKNOWN).disabled)
            now += STABLE_AFTER_MS
            b.onStable()
            now += 10 * 60_000L
        }
        assertEquals(0, NativeCrashBreaker.Marker.decode(store.raw)!!.unclean)
    }

    @Test
    fun stableIsOnlyMarkedAfterSixtySeconds() {
        val b = process()
        b.onProcessStart(UNKNOWN)
        now += STABLE_AFTER_MS - 1
        b.onStable()
        assertFalse(NativeCrashBreaker.Marker.decode(store.raw)!!.stable)
        now += 1
        b.onStable()
        assertTrue(NativeCrashBreaker.Marker.decode(store.raw)!!.stable)
    }

    @Test
    fun platformExitReasonWinsOverTheSixtySecondRule() {
        // Early deaths that the platform says were low-memory kills: never counted.
        repeat(4) { assertFalse(startAndDie(OTHER).disabled) }
        // ...the OTHER above described the run before; now two native crashes, even after long runs.
        val b1 = process()
        assertFalse(b1.onProcessStart(OTHER, now).disabled)
        now += 2 * STABLE_AFTER_MS
        b1.onStable()
        val b2 = process()
        val d2 = b2.onProcessStart(NATIVE_CRASH, now)
        assertFalse(d2.disabled)
        assertEquals(1, d2.unclean)
        now += 2 * STABLE_AFTER_MS
        b2.onStable()
        assertTrue(process().onProcessStart(NATIVE_CRASH, now).disabled)
    }

    @Test
    fun anOtherExitBreaksTheChain() {
        startAndDie(UNKNOWN)
        assertEquals(1, startAndDie(NATIVE_CRASH).unclean)
        assertEquals(0, startAndDie(OTHER).unclean)          // the run before was not a crash
        assertFalse(process().onProcessStart(NATIVE_CRASH, now).disabled)
    }

    @Test
    fun anExitRecordOlderThanThePreviousRunIsIgnored() {
        val crashAt = now - 1_000L
        process().onProcessStart(UNKNOWN)
        now += 2 * STABLE_AFTER_MS
        process().onStable() // fresh instance reads the store: the run is stable
        // The record predates the run that just ended: falls back to the 60 s rule (stable -> 0).
        assertEquals(0, process().onProcessStart(NATIVE_CRASH, crashAt).unclean)
    }

    @Test
    fun coolDownExpiresAfterTwentyFourHours() {
        startAndDie(); startAndDie()
        assertTrue(process().onProcessStart(UNKNOWN).disabled)
        // Restarts during the cool-down stay off and count nothing.
        now += 5_000L
        val during = process().onProcessStart(UNKNOWN)
        assertTrue(during.disabled)
        assertFalse(during.justTripped)
        assertEquals(0, during.unclean)
        now += COOL_DOWN_MS
        val after = process().onProcessStart(UNKNOWN)
        assertFalse(after.disabled)
        assertEquals(0, after.unclean)
        assertFalse(process().isDisabledNow())
    }

    @Test
    fun aNewVersionCodeReEnablesAtOnce() {
        startAndDie(); startAndDie()
        assertTrue(process().onProcessStart(UNKNOWN).disabled)
        now += 60_000L
        version = 90L
        assertFalse(process().isDisabledNow())
        val d = process().onProcessStart(UNKNOWN)
        assertFalse(d.disabled)
        assertEquals(0, d.unclean)
    }

    @Test
    fun aClockSetBackEndsTheCoolDown() {
        startAndDie(); startAndDie()
        assertTrue(process().onProcessStart(UNKNOWN).disabled)
        now -= 3_600_000L
        assertFalse(process().onProcessStart(UNKNOWN).disabled)
    }

    @Test
    fun corruptedMarkerReadsAsNoMarker() {
        for (bad in listOf("", "garbage", "ncb1|1|0|1", "ncb1|2|0|1|0|0|0", "ncb1|1|0|-4|0|0|0",
            "ncb1|1|0|99999999|0|0|0", "ncb0|1|0|1|0|0|0", "ncb1|1|0|x|0|0|0", "ncb1|1|0|1|0|0|0|extra")) {
            store.raw = bad
            assertNull(bad, NativeCrashBreaker.Marker.decode(bad))
            val d = process().onProcessStart(UNKNOWN)
            assertFalse(bad, d.disabled)
            assertEquals(bad, 0, d.unclean)
            assertTrue(bad, NativeCrashBreaker.Marker.decode(store.raw) != null) // overwritten
        }
    }

    @Test
    fun engineStartReopensAndCleanStopIsIdempotent() {
        val b = process()
        b.onProcessStart(UNKNOWN)
        now += 2 * STABLE_AFTER_MS
        b.onStable()
        b.onCleanStop()
        val writes = store.writes
        b.onCleanStop()
        assertEquals(writes, store.writes)
        now += 1_000L
        b.onEngineStart()
        val m = NativeCrashBreaker.Marker.decode(store.raw)!!
        assertTrue(m.open)
        assertFalse(m.stable)
        assertEquals(now, m.startedAtMs)
        // The engine started again and the process died 2 s later: counted at the next start.
        now += 2_000L
        assertEquals(1, process().onProcessStart(UNKNOWN).unclean)
    }

    @Test
    fun markerRoundTrips() {
        val m = NativeCrashBreaker.Marker(true, false, 1, 123L, 456L, 89L)
        assertEquals(m, NativeCrashBreaker.Marker.decode(m.encode()))
    }
}
