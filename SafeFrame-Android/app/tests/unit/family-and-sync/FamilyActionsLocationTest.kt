package com.childsafety.engine

import com.childsafety.engine.core.sync.Incoming
import com.childsafety.engine.core.sync.WireMessage
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.sync.FamilyActions
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** The parent keeps only the newest position; a child phone ignores positions (mirrors iOS AppTests). */
class FamilyActionsLocationTest {

    private fun location(lat: Double, at: Long) = Incoming(
        "m$at", "child",
        WireMessage(WireMessage.LOCATION, JSONObject().put("lat", lat).put("lon", 19.28).put("accuracy", 12.0).put("speed", 5.0).put("at", at), 0)
    )

    @Before fun reset() = FamilyStore.wipe()

    @Test fun parentKeepsOnlyTheNewest() {
        FamilyStore.update { it.copy(onboarded = true, role = DeviceRole.PARENT) }
        val now = 1_800_000_000_000L
        FamilyActions.handle(location(47.53, now), now)
        FamilyActions.handle(location(47.0, now - 60_000), now) // late, older: must not move the pin back
        FamilyActions.handle(location(123.0, now + 1), now)     // out of range: dropped
        val loc = FamilyStore.state.value.location!!
        assertEquals(47.53, loc.latitude, 1e-9)
        assertEquals(now, loc.atMillis)
        assertEquals(18, loc.kmh)
    }

    @Test fun parentDropsFutureAndDayOldPositions() {
        FamilyStore.update { it.copy(onboarded = true, role = DeviceRole.PARENT) }
        val now = 1_800_000_000_000L
        FamilyActions.handle(location(47.1, now + 10 * 60_000L), now)  // clock ahead by 10 minutes
        FamilyActions.handle(location(47.2, now - 25 * 3_600_000L), now) // more than a day old
        assertNull(FamilyStore.state.value.location)
        FamilyActions.handle(location(47.3, now + 60_000L), now) // a minute of skew is fine
        assertEquals(47.3, FamilyStore.state.value.location!!.latitude, 1e-9)
    }

    @Test fun childIgnoresIncomingLocation() {
        FamilyStore.update { it.copy(onboarded = true, role = DeviceRole.CHILD) }
        FamilyActions.handle(location(47.5, 1L))
        assertNull(FamilyStore.state.value.location)
    }
}
