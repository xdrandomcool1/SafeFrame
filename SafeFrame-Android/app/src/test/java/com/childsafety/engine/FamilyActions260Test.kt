package com.childsafety.engine

import com.childsafety.engine.core.sync.Incoming
import com.childsafety.engine.core.sync.WireMessage
import com.childsafety.engine.family.AppCategory
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.Limits
import com.childsafety.engine.family.Place
import com.childsafety.engine.family.Schedule
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.sync.FamilyActions
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 2.6.0 messages: SOS, battery / coverage / week in the heartbeat, timed pause, places, school time. */
class FamilyActions260Test {

    private var n = 0
    private fun msg(type: String, body: JSONObject) = Incoming("m${n++}", "peer", WireMessage(type, body, 0))

    @Before fun reset() = FamilyStore.wipe()

    private fun parent() = FamilyStore.update { it.copy(onboarded = true, role = DeviceRole.PARENT) }
    private fun child() = FamilyStore.update { it.copy(onboarded = true, role = DeviceRole.CHILD) }

    @Test fun sosReachesTheParentOnceWithThePosition() {
        parent()
        val body = JSONObject().put("at", 1_000L).put("lat", 47.5).put("lon", 19.0).put("accuracy", 15.0).put("speed", 0.0).put("locAt", 900L)
        val e = FamilyActions.handle(msg(WireMessage.SOS, body))
        assertTrue(e is FamilyActions.Effect.Sos)
        assertEquals(47.5, (e as FamilyActions.Effect.Sos).location!!.latitude, 1e-9)
        assertEquals(SignalCategory.SOS, FamilyStore.state.value.signals.first().category)
        assertEquals(47.5, FamilyStore.state.value.location!!.latitude, 1e-9)
        // A retried message is applied once.
        assertEquals(FamilyActions.Effect.None, FamilyActions.handle(msg(WireMessage.SOS, body)))
        assertEquals(1, FamilyStore.state.value.signals.size)
    }

    @Test fun sosWithoutPositionAndNeverOnAChildPhone() {
        parent()
        val e = FamilyActions.handle(msg(WireMessage.SOS, JSONObject().put("at", 5L)))
        assertNull((e as FamilyActions.Effect.Sos).location)
        FamilyStore.wipe()
        child()
        assertEquals(FamilyActions.Effect.None, FamilyActions.handle(msg(WireMessage.SOS, JSONObject().put("at", 6L))))
    }

    private fun heartbeat(battery: Int?, charging: Boolean, coverage: Int? = null, week: List<Int>? = null) = msg(
        WireMessage.HEARTBEAT,
        JSONObject().put("usedMinutes", 10).apply {
            if (battery != null) put("battery", battery).put("charging", charging)
            if (coverage != null) put("coverage", coverage)
            if (week != null) put("week", JSONArray(week))
        }
    )

    @Test fun lowBatteryIsToldOnceWhenItFallsUnderTheLine() {
        parent()
        assertEquals(FamilyActions.Effect.None, FamilyActions.handle(heartbeat(40, false, coverage = 96, week = listOf(30, 40))))
        assertEquals(40, FamilyStore.state.value.childBatteryPct)
        assertEquals(96, FamilyStore.state.value.childCoveragePct)
        assertEquals(listOf(30, 40), FamilyStore.state.value.childWeek)
        assertTrue(FamilyStore.state.value.childSeenAt > 0)
        assertEquals(FamilyActions.Effect.LowBattery(15), FamilyActions.handle(heartbeat(15, false)))
        // Still low: no second notice. Charging: none either.
        assertEquals(FamilyActions.Effect.None, FamilyActions.handle(heartbeat(10, false)))
        FamilyStore.update { it.copy(childBatteryPct = 50) }
        assertEquals(FamilyActions.Effect.None, FamilyActions.handle(heartbeat(10, true)))
        // An old app's heartbeat without the fields keeps what is known.
        FamilyActions.handle(heartbeat(null, false))
        assertEquals(10, FamilyStore.state.value.childBatteryPct)
        assertEquals(listOf(30, 40), FamilyStore.state.value.childWeek)
    }

    @Test fun timedPauseEndsByItself() {
        child()
        FamilyActions.handle(msg(WireMessage.QUICK_ACTION, JSONObject().put("action", FamilyActions.PAUSE_FOR).put("minutes", 30).put("at", 1_000L)))
        assertEquals(1_000L + 30 * 60_000L, FamilyStore.state.value.pauseUntil)
        // Clamped: at most 12 hours.
        FamilyActions.handle(msg(WireMessage.QUICK_ACTION, JSONObject().put("action", FamilyActions.PAUSE_FOR).put("minutes", 100_000).put("at", 0L)))
        assertEquals(12 * 60 * 60_000L, FamilyStore.state.value.pauseUntil)
    }

    private fun location(lat: Double, at: Long) = msg(
        WireMessage.LOCATION, JSONObject().put("lat", lat).put("lon", 19.0).put("accuracy", 10.0).put("speed", 0.0).put("at", at)
    )

    @Test fun placesNotifyArrivalAndLeaving() {
        parent()
        FamilyStore.update { it.copy(places = listOf(Place("home", "Otthon", 47.5, 19.0, 150.0))) }
        val arrived = FamilyActions.handle(location(47.5001, 1L))
        assertEquals(listOf("home"), (arrived as FamilyActions.Effect.PlacesChanged).entered.map { it.id })
        assertEquals(setOf("home"), FamilyStore.state.value.insidePlaces)
        assertEquals(FamilyActions.Effect.LocationUpdated, FamilyActions.handle(location(47.5002, 2L)))
        val left = FamilyActions.handle(location(47.51, 3L))
        assertEquals(listOf("home"), (left as FamilyActions.Effect.PlacesChanged).left.map { it.id })
        assertTrue(FamilyStore.state.value.insidePlaces.isEmpty())
    }

    @Test fun schoolTimeTravelsWithTheLimits() {
        val l = Limits(school = Schedule(7 * 60 + 45, 13 * 60, true), schoolBlocked = setOf(AppCategory.GAME))
        val back = FamilyActions.parseLimits(FamilyActions.limitsJson(l))
        assertEquals(l.school, back.school)
        assertEquals(setOf(AppCategory.GAME), back.schoolBlocked)
        // From a 2.5 phone (no fields): off, with the default categories.
        val old = FamilyActions.parseLimits(JSONObject().put("dailyLimitMinutes", 60))
        assertEquals(false, old.school.enabled)
        assertEquals(Limits.DEFAULT_SCHOOL_BLOCKED, old.schoolBlocked)
    }
}
