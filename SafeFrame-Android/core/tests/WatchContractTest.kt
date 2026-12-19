package com.childsafety.engine

import com.childsafety.engine.core.watch.WatchAction
import com.childsafety.engine.core.watch.WatchGlance
import com.childsafety.engine.core.watch.WatchProtection
import com.childsafety.engine.core.watch.WatchSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WatchContractTest {

    @Test fun snapshotRoundTrip() {
        val s = WatchSnapshot(
            isParent = true, paired = true, childName = "Bence", usedMinutes = 84, limitMinutes = 120, leftMinutes = 36,
            pendingId = 42, pendingMinutes = 25, pendingReason = "Befejezem a játékot", paused = true,
            signalTitle = "Zaklatás · magas", signalTime = "21:40", signalHigh = true, updatedAt = 7
        )
        assertEquals(s, WatchSnapshot.parse(s.toJson()))
        assertEquals(0.7f, s.progress, 0.001f)
    }

    @Test fun noLimitAndNoRequest() {
        val s = WatchSnapshot(isParent = false, paired = true, childName = "", usedMinutes = 10, limitMinutes = 0, leftMinutes = null)
        val back = WatchSnapshot.parse(s.toJson())!!
        assertNull(back.leftMinutes)
        assertNull(back.pendingId)
        assertEquals(0f, back.progress, 0f)
    }

    @Test fun protectionPauseSnapshotRoundTrip() {
        val s = WatchSnapshot(
            isParent = true, paired = true, childName = "Bence", usedMinutes = 20, limitMinutes = 120, leftMinutes = 100,
            pendingId = 99, pendingMinutes = null, pendingReason = null, pendingProtectionPause = true, updatedAt = 9
        )
        assertEquals(s, WatchSnapshot.parse(s.toJson()))
    }

    private val now = 1_766_000_000_000L
    private val utc = java.util.TimeZone.getTimeZone("UTC")
    private val child = WatchSnapshot(
        isParent = false, paired = true, childName = "Bence", usedMinutes = 84, limitMinutes = 120, leftMinutes = 36, updatedAt = now,
        protection = WatchProtection.RUNNING, restMinute = 21 * 60, openRequests = 0
    )
    private fun glance(s: WatchSnapshot?, at: Long = now) = WatchGlance.of(s, at, utc)

    @Test fun newFieldsRoundTripAndAreOptional() {
        val s = child.copy(usedKnown = false, resting = true, openRequests = 3, protection = WatchProtection.STOPPED)
        assertEquals(s, WatchSnapshot.parse(s.toJson()))
        // A 3.7.5 phone: none of the new keys.
        val old = WatchSnapshot.parse("""{"isParent":true,"paired":true,"used":5,"limit":0,"left":-1,"pendingId":9,"pendingMinutes":20}""")!!
        assertEquals(true, old.usedKnown)
        assertNull(old.protection)
        assertNull(old.restMinute)
        assertEquals(1, old.openCount)
        assertNull(WatchSnapshot.parse("""{"protection":"SOMETHING_NEW"}""")!!.protection)
    }

    @Test fun childGlanceShowsTimeLeftProtectionAndRest() {
        val g = glance(child)
        assertEquals(WatchGlance.Kind.LEFT, g.kind)
        assertEquals(36, g.minutes)
        assertEquals(0.7f, g.progress!!, 0.001f)
        assertEquals(WatchProtection.RUNNING, g.protection)
        assertEquals(21 * 60, g.restMinute)
        assertEquals(WatchGlance.Kind.USED, glance(child.copy(limitMinutes = 0, leftMinutes = null)).kind)
        assertNull(glance(child.copy(limitMinutes = 0, leftMinutes = null)).progress)
        assertEquals("a real zero stays zero", 0, glance(child.copy(leftMinutes = 0)).minutes)
    }

    @Test fun unknownIsNeverZero() {
        for (g in listOf(glance(null), glance(child.copy(paired = false)), glance(child.copy(usedKnown = false)), glance(child, at = now + 86_400_000L))) {
            assertNull(g.minutes)
            assertNull(g.progress)
            assertEquals(false, g.hasNumber)
        }
        assertEquals(WatchGlance.Kind.UNKNOWN, glance(child, at = now + 86_400_000L).kind)
        assertNull("yesterday's protection says nothing about today", glance(child, at = now + 86_400_000L).protection)
    }

    @Test fun parentGlancePutsTheRequestFirst() {
        val p = child.copy(isParent = true, pendingId = 1, pendingMinutes = 20, openRequests = 2)
        assertEquals(WatchGlance.Kind.TIME_REQUEST, glance(p).kind)
        assertEquals(20, glance(p).minutes)
        assertEquals(2, glance(p).openRequests)
        assertEquals(WatchGlance.Kind.PAUSE_REQUEST, glance(p.copy(pendingMinutes = null, pendingProtectionPause = true)).kind)
        assertEquals(WatchGlance.Kind.USED, glance(p.copy(pendingId = null, pendingMinutes = null)).kind)
        assertEquals("a child's own pending request does not replace the time left", WatchGlance.Kind.LEFT, glance(p.copy(isParent = false)).kind)
    }

    @Test fun actionsRoundTrip() {
        listOf(
            WatchAction.Answer(42, approve = true, minutes = 15),
            WatchAction.Answer(42, approve = false, minutes = null),
            WatchAction.Quick("PAUSE_NOW"),
            WatchAction.Request(25)
        ).forEach { assertEquals(it, WatchAction.parse(it.toJson())) }
        assertNull(WatchAction.parse("{\"type\":\"wipe\"}"))
    }
}
