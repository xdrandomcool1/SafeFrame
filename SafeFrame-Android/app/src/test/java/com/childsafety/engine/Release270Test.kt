package com.childsafety.engine

import com.childsafety.engine.ai.ChangeDetector
import com.childsafety.engine.ai.DetectionMath
import com.childsafety.engine.ai.DetectionTuning
import com.childsafety.engine.ai.MaskRules
import com.childsafety.engine.ai.SafetyCascadeEngine
import com.childsafety.engine.ai.TemporalConfirm
import com.childsafety.engine.ai.ThermalGuard
import com.childsafety.engine.core.sync.Incoming
import com.childsafety.engine.core.sync.WireMessage
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.Limits
import com.childsafety.engine.family.RequestStatus
import com.childsafety.engine.family.SafetySignal
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.family.TimeRequest
import com.childsafety.engine.policy.PolicyEngine
import com.childsafety.engine.sync.FamilyActions
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The 2.7.0 detector rules and family-sync changes. */
class Release270Test {

    @Before fun reset() = FamilyStore.wipe()

    // --- detector ---

    @Test fun nmsOnlySuppressesTheSameBodyPart() {
        // A strong belly box over a weaker bare-genitalia box: class-agnostic NMS dropped the second.
        val score = floatArrayOf(0.9f, 0.6f)
        val l = floatArrayOf(0.1f, 0.12f); val t = floatArrayOf(0.1f, 0.12f)
        val r = floatArrayOf(0.5f, 0.5f); val b = floatArrayOf(0.5f, 0.5f)
        val order = IntArray(2); val keep = IntArray(2)
        assertEquals(1, DetectionMath.greedyNms(score, l, t, r, b, 2, 0.45f, order, keep, 2))
        val parts = intArrayOf(TemporalConfirm.part(13), TemporalConfirm.part(4))
        assertEquals(2, DetectionMath.greedyNms(score, l, t, r, b, 2, 0.45f, order, keep, 2, parts))
        // Covered and exposed breast are one part: still collapsed.
        val same = intArrayOf(TemporalConfirm.part(16), TemporalConfirm.part(3))
        assertEquals(1, DetectionMath.greedyNms(score, l, t, r, b, 2, 0.45f, order, keep, 2, same))
    }

    @Test fun longThinBoxesAreNotMasked() {
        val t = DetectionTuning.DEFAULT
        assertEquals(8f, MaskRules.aspect(400f, 50f), 1e-6f)
        assertEquals(MaskRules.SKIP_SHAPE, MaskRules.decide(16, 0.7f, 0.05f, 0.5f, 0.38f, t, aspect = 8f))
        assertEquals(MaskRules.MASK, MaskRules.decide(16, 0.7f, 0.05f, 0.5f, 0.38f, t, aspect = 2f))
        // Bare genitalia at 0.80+ is masked whatever its shape.
        assertEquals(MaskRules.MASK, MaskRules.decide(4, 0.85f, 0.05f, 0.5f, 0.30f, t, aspect = 9f))
    }

    @Test fun aScrolledBoxStillConfirms() {
        assertTrue(TemporalConfirm.scrolled(0.1f, 0.10f, 0.4f, 0.30f, 0.1f, 0.25f, 0.4f, 0.45f))
        assertFalse(TemporalConfirm.scrolled(0.1f, 0.10f, 0.4f, 0.30f, 0.1f, 0.60f, 0.4f, 0.80f)) // too far
        assertFalse(TemporalConfirm.scrolled(0.1f, 0.10f, 0.4f, 0.30f, 0.1f, 0.20f, 0.8f, 0.40f)) // other size

        val tc = TemporalConfirm()
        tc.begin(1_000L); tc.add(16, 0.1f, 0.10f, 0.4f, 0.30f); tc.end()
        tc.begin(1_500L)
        assertFalse(tc.mustWait(16, 0.45f, 0.38f, 0.15f, 0.1f, 0.25f, 0.4f, 0.45f))
        tc.reset()
        tc.begin(2_000L)
        assertTrue(tc.mustWait(16, 0.45f, 0.38f, 0.15f, 0.1f, 0.25f, 0.4f, 0.45f)) // forgotten after reset
    }

    @Test fun androidThermalStatusDropsToOneTile() {
        val g = ThermalGuard()
        repeat(ThermalGuard.WINDOW) { g.addLatency(40, 2) }
        assertEquals(2, g.update(30f, 0))
        assertEquals(1, g.update(30f, ThermalGuard.STATUS_SEVERE))
        assertEquals(1, g.update(30f, ThermalGuard.STATUS_MODERATE)) // hysteresis: not yet back
        assertEquals(2, g.update(30f, 1))
    }

    @Test fun motionBoostNeedsPermission() {
        assertEquals(SafetyCascadeEngine.FPS_MOTION_BOOST, SafetyCascadeEngine.recommendedFps(0, 30f, boostAllowed = true))
        assertEquals(SafetyCascadeEngine.FPS_DEFAULT, SafetyCascadeEngine.recommendedFps(0, 30f, boostAllowed = false))
        assertEquals(SafetyCascadeEngine.FPS_STILL, SafetyCascadeEngine.recommendedFps(20, 30f, boostAllowed = false))
    }

    @Test fun flatFramesAreBlank() {
        val d = ChangeDetector(lowResWidth = 8, lowResHeight = 8)
        d.evaluatePixels(IntArray(64) { 0xFF101010.toInt() })
        assertTrue(d.lastFrameBlank)
        d.evaluatePixels(IntArray(64) { if (it == 5) 0xFFFFFFFF.toInt() else 0xFF101010.toInt() })
        assertFalse(d.lastFrameBlank)
    }

    @Test fun denseScreensGetOneCover() {
        val screen = 1000L * 2000L
        assertTrue(PolicyEngine.isDense(listOf(700_000L, 500_000L), screen, explicit = true))
        assertFalse(PolicyEngine.isDense(listOf(700_000L, 500_000L), screen, explicit = false)) // two plates, no explicit
        assertTrue(PolicyEngine.isDense(listOf(400_000L, 400_000L, 300_000L), screen, explicit = false))
        assertFalse(PolicyEngine.isDense(listOf(100_000L, 100_000L, 100_000L), screen, explicit = true))
        assertEquals(0.25f, PolicyEngine.padding(4, nudity = true).first, 1e-6f)
        assertEquals(0.20f, PolicyEngine.padding(16, nudity = true).first, 1e-6f)
    }

    // --- family ---

    @Test fun staleRequestsExpireAndOldEntriesAreForgotten() {
        val now = 100L * 24 * 3_600_000L
        val s = FamilyState(
            requests = listOf(
                TimeRequest(3, 15, now - 3 * 3_600_000L),
                TimeRequest(2, 15, now - 40L * 24 * 3_600_000L, RequestStatus.APPROVED)
            ),
            signals = listOf(
                SafetySignal(SignalCategory.BULLYING, Severity.HIGH, now - 1_000L),
                SafetySignal(SignalCategory.BULLYING, Severity.HIGH, now - 31L * 24 * 3_600_000L)
            )
        )
        val p = FamilyStore.prune(s, now)
        assertEquals(1, p.requests.size)
        assertEquals(RequestStatus.EXPIRED, p.requests[0].status)
        assertEquals(1, p.signals.size)
    }

    @Test fun aStaleRequestNoLongerBlocksANewOne() {
        FamilyStore.update { it.copy(onboarded = true, role = DeviceRole.CHILD) }
        val t0 = 1_000_000_000L
        FamilyStore.requestMoreTime(15, now = t0)
        FamilyStore.requestMoreTime(20, now = t0 + 60_000L) // still open: ignored
        assertEquals(1, FamilyStore.state.value.requests.size)
        FamilyStore.requestMoreTime(30, now = t0 + TimeRequest.EXPIRY_MS + 60_000L)
        val r = FamilyStore.state.value.requests
        assertEquals(2, r.size)
        assertEquals(30, r[0].minutes)
        assertEquals(RequestStatus.EXPIRED, r[1].status)
    }

    @Test fun timedPause() {
        val now = 5_000_000L
        val s = FamilyActions.apply(FamilyActions.Quick.PAUSE_NOW, FamilyState(), now, minutes = 30)
        assertEquals(now + 30 * 60_000L, s.pauseUntil)
        assertEquals(now + 12 * 3_600_000L, FamilyActions.apply(FamilyActions.Quick.PAUSE_NOW, FamilyState(), now).pauseUntil)
        assertEquals(now + FamilyActions.MAX_PAUSE_MINUTES * 60_000L,
            FamilyActions.apply(FamilyActions.Quick.PAUSE_NOW, FamilyState(), now, minutes = 99_999).pauseUntil)
    }

    @Test fun aQuickActionFromTheFutureStartsNow() {
        FamilyStore.update { it.copy(onboarded = true, role = DeviceRole.CHILD) }
        val now = 10_000_000L
        val body = JSONObject().put("action", "PAUSE_NOW").put("at", now + 3_600_000L).put("minutes", 30)
        FamilyActions.handle(Incoming("q1", "parent", WireMessage(WireMessage.QUICK_ACTION, body, now)), now)
        assertEquals(now + 30 * 60_000L, FamilyStore.state.value.pauseUntil)
    }

    @Test fun heartbeatFillsTheChildStatusAndWarnsOnceOnLowBattery() {
        FamilyStore.update { it.copy(onboarded = true, role = DeviceRole.PARENT) }
        val now = 50_000_000L
        fun beat(battery: Int, id: String) = FamilyActions.handle(
            Incoming(id, "child", WireMessage(WireMessage.HEARTBEAT, JSONObject()
                .put("usedMinutes", 30).put("battery", battery).put("charging", false)
                .put("versionCode", 56).put("versionName", "2.7.0").put("coveredToday", 3)
                .put("week", JSONArray(listOf(10, 20, 30, 40, 50, 60, 30))).put("childName", "  Bence  "), now - 1_000L)),
            now
        )
        assertTrue(beat(40, "h1") is FamilyActions.Effect.None)
        assertTrue(beat(10, "h2") is FamilyActions.Effect.ChildBatteryLow)
        assertTrue(beat(5, "h3") is FamilyActions.Effect.None) // already told
        val c = FamilyStore.state.value.child
        assertEquals(5, c.batteryPct)
        assertEquals(56, c.versionCode)
        assertEquals(3, c.coveredToday)
        assertEquals(7, c.week.size)
        assertEquals(now - 1_000L, c.lastSeenAt)
        assertEquals("Bence", FamilyStore.state.value.childName)
    }

    @Test fun weekendLimitsTravelAndAreClamped() {
        val json = FamilyActions.limitsJson(Limits(weekendLimitMinutes = 200, downtimeWeekends = false))
        val back = FamilyActions.parseLimits(json)
        assertEquals(200, back.weekendLimitMinutes)
        assertFalse(back.downtimeWeekends)
        val old = FamilyActions.parseLimits(JSONObject().put("dailyLimitMinutes", 99_999)) // older app, bad value
        assertEquals(Limits.SAME_AS_WEEKDAY, old.weekendLimitMinutes)
        assertTrue(old.downtimeWeekends)
        assertEquals(Limits.MAX_LIMIT_MINUTES, old.dailyLimitMinutes)
    }

    @Test fun anAnswerToAnExpiredRequestStillCountsOnce() {
        FamilyStore.update { it.copy(onboarded = true, role = DeviceRole.CHILD) }
        val t0 = 2_000_000_000L
        FamilyStore.requestMoreTime(20, now = t0)
        val id = FamilyStore.state.value.requests[0].id
        FamilyStore.update { FamilyStore.prune(it, t0 + TimeRequest.EXPIRY_MS + 1) }
        val answer = JSONObject().put("requestId", id).put("approved", true).put("grantedMinutes", 20)
        val now = t0 + TimeRequest.EXPIRY_MS + 2
        FamilyActions.handle(Incoming("a1", "p", WireMessage(WireMessage.TIME_ANSWER, answer, now)), now)
        FamilyActions.handle(Incoming("a2", "p", WireMessage(WireMessage.TIME_ANSWER, answer, now)), now)
        assertEquals(RequestStatus.APPROVED, FamilyStore.state.value.requests[0].status)
        assertEquals(20, FamilyStore.state.value.bonusMinutes)
    }
}
