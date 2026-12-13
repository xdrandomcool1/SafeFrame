package com.childsafety.engine

import com.childsafety.engine.core.sync.Incoming
import com.childsafety.engine.core.sync.WireMessage
import com.childsafety.engine.family.AppliedRevisions
import com.childsafety.engine.family.ApplyState
import com.childsafety.engine.family.Caps
import com.childsafety.engine.family.ChildDeviceStatus
import com.childsafety.engine.family.ChildSettings
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.Limits
import com.childsafety.engine.family.ScanFrequency
import com.childsafety.engine.family.ScreenProtection
import com.childsafety.engine.family.SentRevisions
import com.childsafety.engine.sync.FamilyActions
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * 2.17.0: the parent's phone manages the child phone's settings (family/RemoteControl.kt). Shared
 * vectors in docs/test-vectors/remote-control.json; SafeFrameParentKit checks the same file.
 */
class RemoteControlTest {

    private val vectors: JSONObject by lazy {
        val f = generateSequence(File("").absoluteFile) { it.parentFile }.take(6)
            .map { File(it, "docs/test-vectors/remote-control.json") }.first { it.exists() }
        JSONObject(f.readText())
    }

    private fun msg(type: String, body: JSONObject, sentAt: Long = 0) =
        Incoming("m${System.nanoTime()}", "peer", WireMessage(type, body, sentAt))

    private fun strings(a: JSONArray) = (0 until a.length()).map { a.getString(it) }

    private fun settings(o: JSONObject) = ChildSettings(
        o.getBoolean("keyboardNudges"), o.getBoolean("haptics"), o.getBoolean("plateDebug"), o.getBoolean("detectionLog"), o.getLong("revision")
    )

    @Before fun reset() = FamilyStore.wipe()

    // --- shared vectors ---

    @Test fun capsMatchVectors() {
        val c = vectors.getJSONObject("caps")
        assertEquals(strings(c.getJSONArray("all")).toSet(), Caps.ALL)
        val cases = c.getJSONArray("managesChild")
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            assertEquals(case.toString(), case.getBoolean("expect"), Caps.parentManagesChild(strings(case.getJSONArray("caps")).toSet()))
        }
    }

    @Test fun settingsMatchVectors() {
        val s = vectors.getJSONObject("childSettings")
        val full = s.getJSONObject("full")
        val parsed = FamilyActions.parseSettings(full.getJSONObject("wire"))
        assertEquals(settings(full.getJSONObject("expect")), parsed)
        assertEquals(parsed, FamilyActions.parseSettings(FamilyActions.settingsJson(parsed)))
        val partial = s.getJSONObject("partialKeepsBase")
        assertEquals(
            settings(partial.getJSONObject("expect")),
            FamilyActions.parseSettings(partial.getJSONObject("wire"), settings(partial.getJSONObject("base")))
        )
    }

    @Test fun deviceMatchesVectors() {
        val d = vectors.getJSONObject("device")
        val full = d.getJSONObject("full")
        val parsed = FamilyActions.parseDevice(full.getJSONObject("wire"))
        val e = full.getJSONObject("expect")
        assertEquals(
            ChildDeviceStatus(
                e.getBoolean("overlay"), e.getBoolean("notifications"), e.getBoolean("keyboardEnabled"), e.getString("location"),
                e.getBoolean("uninstallProtection"), e.getBoolean("batteryUnrestricted"), e.getString("dns"),
                e.getBoolean("detectionLogFailing"), e.getLong("detectionLogSentAt")
            ),
            parsed
        )
        assertEquals(parsed, FamilyActions.parseDevice(FamilyActions.deviceJson(parsed)))
        val na = full.getJSONObject("needsAttention")
        assertEquals(strings(na.getJSONArray("expect")), parsed.needsAttention(na.getBoolean("protectionWanted"), na.getBoolean("dnsWanted")))
        assertEquals(ChildDeviceStatus(), FamilyActions.parseDevice(d.getJSONObject("unknownValuesAreNotReported").getJSONObject("wire")))
    }

    @Test fun applyStateMatchesVectors() {
        val cases = vectors.getJSONArray("applyState")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val applied = if (c.isNull("applied")) null else c.getLong("applied")
            assertEquals(
                c.toString(), ApplyState.valueOf(c.getString("expect")),
                ApplyState.of(c.getLong("sent"), applied, c.getBoolean("childReports"), c.getBoolean("childUnderstands"))
            )
        }
    }

    @Test fun parentAdoptsReportOnlyWhereNothingIsPending() {
        val v = vectors.getJSONObject("heartbeatReport")
        val sent = v.getJSONObject("parentSent")
        FamilyStore.update {
            it.copy(
                onboarded = true, role = DeviceRole.PARENT, childName = "Anna",
                limits = Limits(dailyLimitMinutes = 120),
                sent = SentRevisions(sent.getLong("limits"), sent.getLong("protection"), sent.getLong("settings"))
            )
        }
        FamilyActions.handle(msg(WireMessage.HEARTBEAT, v.getJSONObject("heartbeat")))
        val s = FamilyStore.state.value
        val e = v.getJSONObject("expect")
        assertEquals(strings(e.getJSONArray("childCaps")).toSet(), s.childCaps)
        val a = e.getJSONObject("applied")
        assertEquals(AppliedRevisions(a.getLong("limits"), a.getLong("protection"), a.getLong("settings")), s.childApplied)
        // Limits pending: this phone's 120 minutes and the name stay until the child confirms them.
        assertTrue(e.getBoolean("limitsPending"))
        assertEquals(120, s.limits.dailyLimitMinutes)
        assertEquals("Anna", s.childName)
        assertEquals(ScanFrequency.valueOf(e.getString("protectionFrequency")), s.protection.frequency)
        assertEquals(e.getBoolean("settingsKeyboardNudges"), s.childSettings.keyboardNudges)
        assertEquals(e.getBoolean("deviceOverlay"), s.childDevice.overlay)
    }

    // --- behaviour ---

    @Test fun parentAdoptsLimitsAndAllowedAppsOnceConfirmed() {
        FamilyStore.update { it.copy(onboarded = true, role = DeviceRole.PARENT, sent = SentRevisions(limits = 1000)) }
        val hb = JSONObject().put("usedMinutes", 1).put("limitMinutes", 45).put("childName", "Bence")
            .put("caps", JSONArray(Caps.ALL.toList()))
            .put("applied", JSONObject().put("limits", 1000).put("protection", 0).put("settings", 0))
            .put("limitsNow", JSONObject().put("dailyLimitMinutes", 45).put("allowedApps", JSONArray(listOf("com.duolingo"))))
        FamilyActions.handle(msg(WireMessage.HEARTBEAT, hb))
        val s = FamilyStore.state.value
        assertEquals(45, s.limits.dailyLimitMinutes)
        assertEquals(setOf("com.duolingo"), s.limits.alwaysAllowed)
        assertEquals("Bence", s.childName)
    }

    @Test fun olderChildHeartbeatLeavesReportEmpty() {
        FamilyStore.update { it.copy(onboarded = true, role = DeviceRole.PARENT, sent = SentRevisions(protection = 5)) }
        FamilyActions.handle(msg(WireMessage.HEARTBEAT, JSONObject().put("usedMinutes", 3).put("versionCode", 69)))
        val s = FamilyStore.state.value
        assertNull(s.childApplied)
        assertTrue(s.childCaps.isEmpty())
        assertEquals(ApplyState.UNCONFIRMED, ApplyState.of(s.sent.protection, s.childApplied?.protection, s.childApplied != null))
    }

    @Test fun childAppliesNewestSettingsOnly() {
        FamilyStore.update { it.copy(onboarded = true, role = DeviceRole.CHILD) }
        val newer = ChildSettings(keyboardNudges = false, haptics = false, plateDebug = true, detectionLog = false, revision = 200)
        val effect = FamilyActions.handle(msg(WireMessage.CHILD_SETTINGS, JSONObject().put("settings", FamilyActions.settingsJson(newer))))
        assertTrue(effect is FamilyActions.Effect.ChildSettingsChanged)
        val late = FamilyActions.handle(
            msg(WireMessage.CHILD_SETTINGS, JSONObject().put("settings", FamilyActions.settingsJson(ChildSettings(revision = 100))))
        )
        assertEquals(FamilyActions.Effect.None, late)
        val s = FamilyStore.state.value
        assertEquals(newer, s.childSettings)
        assertFalse(s.keyboardNudges)
        assertFalse(s.haptics)
    }

    @Test fun secondParentMirrorsSettingsButNeverActsOnThem() {
        FamilyStore.update { it.copy(onboarded = true, role = DeviceRole.PARENT, keyboardNudges = true) }
        val effect = FamilyActions.handle(
            msg(WireMessage.CHILD_SETTINGS, JSONObject().put("settings", FamilyActions.settingsJson(ChildSettings(keyboardNudges = false, revision = 9))))
        )
        assertEquals(FamilyActions.Effect.None, effect)
        assertFalse(FamilyStore.state.value.childSettings.keyboardNudges)
        assertTrue(FamilyStore.state.value.keyboardNudges) // the parent's own phone is not touched
    }

    @Test fun limitsRevisionIsRecordedAndOldAllowedListIgnored() {
        FamilyStore.update {
            it.copy(onboarded = true, role = DeviceRole.CHILD, limits = Limits(alwaysAllowed = setOf("com.child.app")))
        }
        // A 2.16 parent: `alwaysAllowed` names the parent's own apps, so it is never read.
        val old = JSONObject().put("dailyLimitMinutes", 60).put("alwaysAllowed", JSONArray(listOf("com.parent.app")))
        FamilyActions.handle(msg(WireMessage.LIMITS_UPDATE, JSONObject().put("limits", old).put("revision", 500)))
        assertEquals(setOf("com.child.app"), FamilyStore.state.value.limits.alwaysAllowed)
        assertEquals(500, FamilyStore.state.value.appliedLimitsRev)
        // A 2.17 parent: `allowedApps` was picked from the child's own list.
        val new = JSONObject().put("dailyLimitMinutes", 60).put("allowedApps", JSONArray(listOf("com.duolingo")))
        FamilyActions.handle(msg(WireMessage.LIMITS_UPDATE, JSONObject().put("limits", new).put("revision", 400)))
        assertEquals(setOf("com.duolingo"), FamilyStore.state.value.limits.alwaysAllowed)
        assertEquals(500, FamilyStore.state.value.appliedLimitsRev) // never goes back
    }

    @Test fun parentSendsAllowedAppsOnlyToAChildThatTakesThem() {
        FamilyStore.update { it.copy(onboarded = true, role = DeviceRole.PARENT) }
        val l = Limits(alwaysAllowed = setOf("com.duolingo"))
        assertFalse(FamilyActions.limitsJson(l).has("allowedApps"))
        FamilyStore.update { it.copy(childCaps = Caps.ALL) }
        assertEquals(listOf("com.duolingo"), strings(FamilyActions.limitsJson(l).getJSONArray("allowedApps")))
    }

    @Test fun parentHelloIsKeptAndOlderParentCannotBringFallbackBack() {
        FamilyStore.update { it.copy(onboarded = true, role = DeviceRole.CHILD) }
        val hello = vectors.getJSONObject("parentHello").getJSONObject("wire")
        FamilyActions.handle(msg(WireMessage.PARENT_HELLO, hello, sentAt = 1000))
        assertTrue(Caps.parentManagesChild(FamilyStore.state.value.parentCaps))
        assertEquals(1000, FamilyStore.state.value.parentSeenAt)
        FamilyActions.handle(msg(WireMessage.PARENT_HELLO, JSONObject().put("caps", JSONArray()), sentAt = 2000))
        assertTrue(Caps.parentManagesChild(FamilyStore.state.value.parentCaps))
    }

    @Test fun anyParentMessageCountsAsSeenButNotAChildOne() {
        FamilyStore.update { it.copy(onboarded = true, role = DeviceRole.CHILD, parentSeenAt = 0) }
        FamilyActions.handle(msg(WireMessage.QUICK_ACTION, JSONObject().put("action", "nothing"), sentAt = 5000), now = 9000)
        assertEquals(5000, FamilyStore.state.value.parentSeenAt)
        // A parent clock running ahead never moves it into the future.
        FamilyActions.handle(msg(WireMessage.AGREEMENT_UPDATE, JSONObject(), sentAt = 50_000), now = 9000)
        assertEquals(9000, FamilyStore.state.value.parentSeenAt)
        FamilyActions.handle(msg(WireMessage.HEARTBEAT, JSONObject(), sentAt = 20_000), now = 30_000)
        assertEquals(9000, FamilyStore.state.value.parentSeenAt)
    }

    @Test fun parentIgnoresHelloAndUnknownTypes() {
        FamilyStore.update { it.copy(onboarded = true, role = DeviceRole.PARENT) }
        FamilyActions.handle(msg(WireMessage.PARENT_HELLO, JSONObject().put("caps", JSONArray(Caps.ALL.toList()))))
        assertTrue(FamilyStore.state.value.parentCaps.isEmpty())
        assertEquals(FamilyActions.Effect.None, FamilyActions.handle(msg("child_settings_v9", JSONObject().put("x", 1))))
    }

    @Test fun childReportCarriesRevisionsAndNoContent() {
        FamilyStore.update {
            it.copy(
                onboarded = true, role = DeviceRole.CHILD, appliedLimitsRev = 7,
                protection = ScreenProtection(true, revision = 8), childSettings = ChildSettings(revision = 9)
            )
        }
        val r = FamilyActions.childReport(FamilyStore.state.value, ChildSettings(haptics = false), ChildDeviceStatus(overlay = true))
        val applied = r.getJSONObject("applied")
        assertEquals(7, applied.getLong("limits"))
        assertEquals(8, applied.getLong("protection"))
        assertEquals(9, applied.getLong("settings"))
        assertFalse(r.getJSONObject("settingsNow").getBoolean("haptics"))
        assertEquals(9, r.getJSONObject("settingsNow").getLong("revision"))
        assertFalse(r.getJSONObject("limitsNow").has("childName"))
        assertEquals(setOf("caps", "applied", "limitsNow", "protectionNow", "settingsNow", "device"), r.keys().asSequence().toSet())
    }
}
