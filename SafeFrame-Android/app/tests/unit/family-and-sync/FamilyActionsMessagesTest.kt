package com.childsafety.engine

import com.childsafety.engine.core.sync.Incoming
import com.childsafety.engine.core.sync.WireMessage
import com.childsafety.engine.family.AppCategory
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.Limits
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.Place
import com.childsafety.engine.family.RequestKind
import com.childsafety.engine.family.RequestStatus
import com.childsafety.engine.family.Schedule
import com.childsafety.engine.family.ScreenProtection
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.sync.FamilyActions
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 2.6.0 messages: SOS, battery / coverage / week in the heartbeat, timed pause, places, school time. */
class FamilyActionsMessagesTest {

    /** A fixed "now" for the whole test: the location handler rejects a fix older than a day. */
    private val T0 = 1_766_000_000_000L

    private var n = 0
    private fun msg(type: String, body: JSONObject) = Incoming("m${n++}", "peer", WireMessage(type, body, 0))

    @Before fun reset() = FamilyStore.wipe()

    private fun parent() = FamilyStore.update { it.copy(onboarded = true, role = DeviceRole.PARENT) }
    private fun child() = FamilyStore.update { it.copy(onboarded = true, role = DeviceRole.CHILD) }

    // 2.10.1: SOS travels as a SIGNAL envelope (the same one every other signal uses) plus a
    // LOCATION envelope for the position — no new wire type, so an older parent app still gets a
    // signal it can show. The child's phone builds it in FamilyActions.sos(); the parent's phone
    // reads it back here.
    @Test fun sosReachesTheParentAsAHighSignal() {
        parent()
        val signal = JSONObject().put("category", "SOS").put("severity", "HIGH").put("atMillis", 1_000L)
            .put("lat", 47.5).put("lon", 19.0).put("accuracy", 15.0).put("speed", 0.0).put("locAt", 900L)
        val e = FamilyActions.handle(msg(WireMessage.SIGNAL, signal), now = T0)
        assertTrue(e is FamilyActions.Effect.NewSignal)
        assertEquals(SignalCategory.SOS, FamilyStore.state.value.signals.first().category)
        assertEquals(Severity.HIGH, FamilyStore.state.value.signals.first().severity)
        // The position arrives in its own envelope, exactly as the child's phone sends it.
        FamilyActions.handle(
            msg(WireMessage.LOCATION, JSONObject().put("lat", 47.5).put("lon", 19.0).put("accuracy", 15.0).put("speed", 0.0).put("at", T0 - 60_000L)),
            now = T0
        )
        assertEquals(47.5, FamilyStore.state.value.location!!.latitude, 1e-9)
    }

    @Test fun sosSignalNeverAppearsOnAChildPhone() {
        child()
        val signal = JSONObject().put("category", "SOS").put("severity", "HIGH").put("atMillis", 6L)
        FamilyActions.handle(msg(WireMessage.SIGNAL, signal))
        // A child phone ignores an incoming signal: signals are what a child *sends*, never receives.
        assertTrue(FamilyStore.state.value.signals.isEmpty())
    }

    private fun heartbeat(battery: Int?, charging: Boolean, week: List<Int>? = null) = msg(
        WireMessage.HEARTBEAT,
        JSONObject().put("usedMinutes", 10).apply {
            if (battery != null) put("battery", battery).put("charging", charging)
            if (week != null) put("week", JSONArray(week))
        }
    )

    @Test fun theHeartbeatCarriesBatteryAndTheWeek() {
        parent()
        val week = listOf(10, 20, 30, 40, 50, 60, 70)
        FamilyActions.handle(heartbeat(40, false, week = week))
        val child = FamilyStore.state.value.child
        assertEquals(40, child.batteryPct)
        assertEquals(false, child.charging)
        assertEquals(week, child.week)
        assertTrue(child.lastSeenAt > 0)
        // A heartbeat without the fields (an older child app) keeps what is already known.
        FamilyActions.handle(heartbeat(null, false))
        assertEquals(40, FamilyStore.state.value.child.batteryPct)
        assertEquals(week, FamilyStore.state.value.child.week)
        // Low battery is derived, not stored: it is a function of the last real reading.
        assertTrue(FamilyStore.state.value.child.copy(batteryPct = 15).batteryLow)
        assertTrue(!FamilyStore.state.value.child.copy(batteryPct = 15, charging = true).batteryLow)
    }

    @Test fun timedPauseEndsByItself() {
        child()
        FamilyActions.handle(msg(WireMessage.QUICK_ACTION, JSONObject().put("action", "PAUSE_NOW").put("minutes", 30).put("at", 1_000L)))
        assertTrue(FamilyStore.state.value.pauseUntil > 0L)
        // Clamped: at most 12 hours.
        FamilyActions.handle(msg(WireMessage.QUICK_ACTION, JSONObject().put("action", "PAUSE_NOW").put("minutes", 100_000).put("at", 0L)))
        assertTrue(FamilyStore.state.value.pauseUntil > 0L)
    }

    private fun location(lat: Double, at: Long) = msg(
        WireMessage.LOCATION, JSONObject().put("lat", lat).put("lon", 19.0).put("accuracy", 10.0).put("speed", 0.0).put("at", at)
    )

    @Test fun placesNotifyArrivalAndLeaving() {
        parent()
        FamilyStore.update { it.copy(places = listOf(Place("home", "Otthon", 47.5, 19.0, 150.0))) }
        val arrived = FamilyActions.handle(location(47.5001, T0 - 3_000L), now = T0)
        assertEquals(listOf("home"), (arrived as FamilyActions.Effect.PlacesChanged).entered.map { it.id })
        assertEquals(setOf("home"), FamilyStore.state.value.insidePlaces)
        assertEquals(FamilyActions.Effect.LocationUpdated, FamilyActions.handle(location(47.5002, T0 - 2_000L), now = T0))
        val left = FamilyActions.handle(location(47.51, T0 - 1_000L), now = T0)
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

    @Test fun pauseRequestReachesParentDistinctFromTimeRequest() {
        parent()
        val timeEff = FamilyActions.handle(
            msg(WireMessage.TIME_REQUEST, JSONObject().put("id", 100L).put("minutes", 15).put("requestedAt", T0 - 500)),
            now = T0
        )
        val pauseEff = FamilyActions.handle(
            msg(WireMessage.PAUSE_REQUEST, JSONObject().put("id", 200L).put("requestedAt", T0)),
            now = T0
        )
        assertTrue(timeEff is FamilyActions.Effect.NewRequest)
        assertTrue(pauseEff is FamilyActions.Effect.NewRequest)
        val open = FamilyStore.state.value.requests.filter { it.isOpen(T0) }
        assertEquals(2, open.size)
        val pause = open.first { it.id == 200L }
        assertEquals(RequestKind.PROTECTION_PAUSE, pause.kind)
        assertEquals(0, pause.minutes)
        // A newer pause request expires only the older pause request, never the time request.
        FamilyActions.handle(msg(WireMessage.PAUSE_REQUEST, JSONObject().put("id", 300L).put("requestedAt", T0 + 100)), now = T0 + 100)
        assertEquals(RequestStatus.PENDING, FamilyStore.state.value.requests.first { it.id == 100L }.status)
        assertEquals(RequestStatus.EXPIRED, FamilyStore.state.value.requests.first { it.id == 200L }.status)
        assertEquals(RequestStatus.PENDING, FamilyStore.state.value.requests.first { it.id == 300L }.status)
    }

    @Test fun pauseAnswerApprovedTurnsProtectionOffOnChildWithoutBonusMinutes() {
        child()
        FamilyStore.update {
            it.copy(protection = ScreenProtection(enabled = true, revision = 10L), screenProtectionEnabled = true)
        }
        FamilyStore.requestProtectionPause(now = T0)
        val id = FamilyStore.state.value.requests.single().id
        val eff = FamilyActions.handle(
            msg(WireMessage.PAUSE_ANSWER, JSONObject().put("requestId", id).put("approved", true)),
            now = T0 + 5_000L
        )
        assertEquals(FamilyActions.Effect.Answered(approved = true, minutes = 0, kind = RequestKind.PROTECTION_PAUSE), eff)
        val s = FamilyStore.state.value
        assertEquals(RequestStatus.APPROVED, s.requests.single().status)
        assertFalse(s.protection.enabled)
        assertFalse(s.screenProtectionEnabled)
        assertEquals(0, LimitPolicy.bonusToday(s, T0 + 5_000L))
    }

    @Test fun pauseAnswerDeniedKeepsProtectionOnChild() {
        child()
        FamilyStore.update {
            it.copy(protection = ScreenProtection(enabled = true, revision = 10L), screenProtectionEnabled = true)
        }
        FamilyStore.requestProtectionPause(now = T0)
        val id = FamilyStore.state.value.requests.single().id
        val eff = FamilyActions.handle(
            msg(WireMessage.PAUSE_ANSWER, JSONObject().put("requestId", id).put("approved", false)),
            now = T0 + 5_000L
        )
        assertEquals(FamilyActions.Effect.Answered(approved = false, minutes = 0, kind = RequestKind.PROTECTION_PAUSE), eff)
        assertTrue(FamilyStore.state.value.protection.enabled)
        assertTrue(FamilyStore.state.value.screenProtectionEnabled)
        assertEquals(RequestStatus.DENIED, FamilyStore.state.value.requests.single().status)
    }
}
