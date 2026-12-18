package com.childsafety.engine

import com.childsafety.engine.core.watch.WatchAction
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
