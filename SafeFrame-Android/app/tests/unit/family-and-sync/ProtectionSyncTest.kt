package com.childsafety.engine

import com.childsafety.engine.core.sync.Incoming
import com.childsafety.engine.core.sync.WireMessage
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.ScanFrequency
import com.childsafety.engine.family.ScreenProtection
import com.childsafety.engine.sync.FamilyActions
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The parent's AI screen protection settings and the child's app list, end to end through handle(). */
class ProtectionSyncTest {

    private fun msg(type: String, body: JSONObject, id: String = "m${System.nanoTime()}") =
        Incoming(id, "peer", WireMessage(type, body, 0))

    private fun protectionMessage(p: ScreenProtection) =
        msg(WireMessage.PROTECTION_UPDATE, JSONObject().put("protection", FamilyActions.protectionJson(p)))

    @Before fun reset() = FamilyStore.wipe()

    @Test fun protectionJsonRoundTrips() {
        val p = ScreenProtection(true, allApps = false, watchedApps = setOf("com.zhiliaoapp.musically", "com.google.android.youtube"), frequency = ScanFrequency.SAVER, revision = 42)
        assertEquals(p, FamilyActions.parseProtection(FamilyActions.protectionJson(p)))
    }

    @Test fun unknownFrequencyFallsBackToRealtime() {
        val o = FamilyActions.protectionJson(ScreenProtection(true)).put("frequency", "WARP")
        assertEquals(ScanFrequency.REALTIME, FamilyActions.parseProtection(o).frequency)
    }

    @Test fun childAppliesNewestEditOnly() {
        FamilyStore.update { it.copy(onboarded = true, role = DeviceRole.CHILD) }
        val newer = ScreenProtection(true, allApps = false, watchedApps = setOf("a"), frequency = ScanFrequency.LOW, revision = 200)
        val effect = FamilyActions.handle(protectionMessage(newer))
        assertTrue(effect is FamilyActions.Effect.ProtectionChanged)
        FamilyActions.handle(protectionMessage(ScreenProtection(false, revision = 100))) // late, older
        assertEquals(newer, FamilyStore.state.value.protection)
    }

    @Test fun parentIgnoresProtectionUpdates() {
        FamilyStore.update { it.copy(onboarded = true, role = DeviceRole.PARENT) }
        FamilyActions.handle(protectionMessage(ScreenProtection(true, revision = 5)))
        assertFalse(FamilyStore.state.value.protection.enabled)
    }

    @Test fun parentStoresChildAppListSortedByName() {
        FamilyStore.update { it.copy(onboarded = true, role = DeviceRole.PARENT) }
        val apps = JSONArray()
            .put(JSONObject().put("p", "com.b").put("l", "YouTube"))
            .put(JSONObject().put("p", "com.a").put("l", "Chrome"))
            .put(JSONObject().put("p", "").put("l", "broken"))
        FamilyActions.handle(msg(WireMessage.APP_LIST, JSONObject().put("apps", apps)))
        assertEquals(listOf("Chrome", "YouTube"), FamilyStore.state.value.childApps.map { it.label })
    }

    @Test fun heartbeatCarriesProtectionStateToParent() {
        FamilyStore.update { it.copy(onboarded = true, role = DeviceRole.PARENT) }
        FamilyActions.handle(msg(WireMessage.HEARTBEAT, JSONObject().put("usedMinutes", 3).put("screenProtection", true)))
        assertEquals(true, FamilyStore.state.value.childProtectionRunning)
        // An older child build without the field leaves the last known state alone.
        FamilyActions.handle(msg(WireMessage.HEARTBEAT, JSONObject().put("usedMinutes", 4)))
        assertEquals(true, FamilyStore.state.value.childProtectionRunning)
    }

    @Test fun childAnswersAppListRequest() {
        FamilyStore.update { it.copy(onboarded = true, role = DeviceRole.CHILD) }
        val effect = FamilyActions.handle(msg(WireMessage.APP_LIST_REQUEST, JSONObject()))
        assertTrue(effect is FamilyActions.Effect.AppListRequested)
    }

    @Test fun watchesFollowsTheParentsChoice() {
        val all = ScreenProtection(true)
        assertTrue(all.watches("com.any"))
        val some = ScreenProtection(true, allApps = false, watchedApps = setOf("com.tiktok"))
        assertTrue(some.watches("com.tiktok"))
        assertFalse(some.watches("com.duolingo"))
        // Unknown foreground app (no usage access): fail closed.
        assertTrue(some.watches(null))
        assertFalse(ScreenProtection(true, allApps = false).watches("com.tiktok"))
    }

    @Test fun frequencyNeverRaisesTheEngineRate() {
        // REALTIME keeps the engine's 10 FPS / 15 FPS boost policy; every other choice is slower.
        assertEquals(0L, ScanFrequency.REALTIME.minIntervalMs)
        ScanFrequency.entries.drop(1).forEach { assertTrue(it.minIntervalMs >= 500L) }
    }
}
