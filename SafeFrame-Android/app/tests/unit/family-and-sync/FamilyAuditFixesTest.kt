package com.childsafety.engine

import com.childsafety.engine.core.sync.Incoming
import com.childsafety.engine.core.sync.WireMessage
import com.childsafety.engine.family.ChildSettings
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.DispatcherRules
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.Limits
import com.childsafety.engine.family.RequestKind
import com.childsafety.engine.family.SafetySignal
import com.childsafety.engine.family.ScreenProtection
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.family.SosRules
import com.childsafety.engine.family.TimeRequest
import com.childsafety.engine.family.WitnessReportAlert
import com.childsafety.engine.sync.FamilyActions
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Regression tests for the Lead audit fixes in family/sync/persistence/protocol rules. */
class FamilyAuditFixesTest {

    @Before
    fun reset() = FamilyStore.wipe()

    @Test
    fun dispatcherCannotSendLegacyPinUpdateOrParentHello() {
        assertFalse(SosRules.senderRoleAllowedForLegacyType(WireMessage.PIN_UPDATE, DispatcherRules.ROLE_DISPATCHER))
        assertFalse(SosRules.senderRoleAllowedForLegacyType(WireMessage.PARENT_HELLO, DispatcherRules.ROLE_DISPATCHER))
        assertFalse(SosRules.senderRoleAllowedForLegacyType("unknown_type", DispatcherRules.ROLE_DISPATCHER))
        // Family roles and unknown (legacy relay null) remain allowed for bidirectional types.
        assertTrue(SosRules.senderRoleAllowedForLegacyType(WireMessage.PIN_UPDATE, SosRules.ROLE_PARENT))
        assertTrue(SosRules.senderRoleAllowedForLegacyType(WireMessage.PIN_UPDATE, SosRules.ROLE_CHILD))
        assertTrue(SosRules.senderRoleAllowedForLegacyType(WireMessage.PIN_UPDATE, null))
        assertTrue(SosRules.senderRoleAllowedForLegacyType(WireMessage.PARENT_HELLO, SosRules.ROLE_PARENT))
    }

    @Test
    fun childClockAheadDuringPauseApprovalDoesNotBlockParentResume() {
        val parentClock = 1_700_000_000_000L
        val childClockAhead = parentClock + 3_600_000L // child's clock is 1 hour ahead

        FamilyStore.update {
            it.copy(
                onboarded = true,
                role = DeviceRole.CHILD,
                limits = Limits(dailyLimitMinutes = 90),
                protection = ScreenProtection(enabled = true, revision = parentClock - 10_000L),
                screenProtectionEnabled = true,
                keyboardNudges = true,
                childSettings = ChildSettings(keyboardNudges = true, revision = parentClock - 10_000L),
                requests = listOf(TimeRequest(id = 77L, minutes = 0, requestedAt = parentClock, kind = RequestKind.PROTECTION_PAUSE))
            )
        }

        // Child processes PAUSE_ANSWER with its local clock 1 hour ahead.
        val pauseEffect = FamilyActions.handle(
            Incoming("m1", "parent", WireMessage(WireMessage.PAUSE_ANSWER, FamilyActions.pauseAnswerJson(77L, approve = true), parentClock), SosRules.ROLE_PARENT),
            now = childClockAhead
        )
        assertTrue(pauseEffect is FamilyActions.Effect.Answered)
        val paused = FamilyStore.state.value
        assertFalse(paused.protection.enabled)
        assertFalse(paused.keyboardNudges)
        assertEquals("child must not stamp its ahead clock onto protection.revision", parentClock - 10_000L, paused.protection.revision)
        assertEquals("child must not stamp its ahead clock onto childSettings.revision", parentClock - 10_000L, paused.childSettings.revision)

        // Parent resumes 5 seconds later using parent's real clock (still ~1 hour behind childClockAhead).
        val resumeAt = parentClock + 5_000L
        val protEffect = FamilyActions.handle(
            Incoming("m2", "parent", WireMessage(WireMessage.PROTECTION_UPDATE, JSONObject().put("protection", FamilyActions.protectionJson(ScreenProtection(enabled = true, revision = resumeAt))), resumeAt), SosRules.ROLE_PARENT),
            now = childClockAhead + 5_000L
        )
        val settingsEffect = FamilyActions.handle(
            Incoming("m3", "parent", WireMessage(WireMessage.CHILD_SETTINGS, JSONObject().put("settings", FamilyActions.settingsJson(ChildSettings(keyboardNudges = true, revision = resumeAt))), resumeAt), SosRules.ROLE_PARENT),
            now = childClockAhead + 5_000L
        )
        assertTrue(protEffect is FamilyActions.Effect.ProtectionChanged)
        assertTrue(settingsEffect is FamilyActions.Effect.ChildSettingsChanged)

        val resumed = FamilyStore.state.value
        assertTrue(resumed.protection.enabled)
        assertTrue(resumed.keyboardNudges)
        assertEquals("pre-pause limits restored after parent resume", 90, resumed.limits.dailyLimitMinutes)
    }

    @Test
    fun parentUpdateProtectionAndSettingsAdvancePastExistingRevision() {
        FamilyStore.update {
            it.copy(
                onboarded = true,
                role = DeviceRole.PARENT,
                protection = ScreenProtection(enabled = false, revision = 5_000L),
                childSettings = ChildSettings(keyboardNudges = false, revision = 6_000L)
            )
        }
        // Even if the local clock is behind an adopted revision, the new edit strictly advances it.
        FamilyActions.updateProtection(ScreenProtection(enabled = true), now = 4_000L)
        FamilyActions.updateChildSettings(ChildSettings(keyboardNudges = true), now = 4_000L)
        assertEquals(5_001L, FamilyStore.state.value.protection.revision)
        assertEquals(5_001L, FamilyStore.state.value.sent.protection)
        assertEquals(6_001L, FamilyStore.state.value.childSettings.revision)
        assertEquals(6_001L, FamilyStore.state.value.sent.settings)
    }

    @Test
    fun witnessReportsSurviveLocalPersistenceRoundTrip() {
        val incidentId = "11111111-2222-3333-4444-555555555555"
        val withCoords = WitnessReportAlert(
            incidentId = incidentId,
            reportId = "rep-1",
            hasPhoto = true,
            description = "Kék kabátban láttam a megállónál",
            lat = 47.4979,
            lon = 19.0402,
            atMillis = 1_766_000_123_000L
        )
        val withoutCoords = WitnessReportAlert(
            incidentId = incidentId,
            reportId = "rep-2",
            hasPhoto = false,
            description = null,
            lat = null,
            lon = null,
            atMillis = 1_766_000_456_000L
        )
        val original = FamilyState(
            role = DeviceRole.PARENT,
            witnessReports = listOf(withCoords, withoutCoords)
        )
        val restored = FamilyStore.decode(FamilyStore.encode(original))
        assertEquals(original.witnessReports, restored.witnessReports)
    }

    @Test
    fun sendNewSignalsSkipsSosSignalsAlreadySentBySos() {
        val t1 = 1_000L
        val t2 = 2_000L
        FamilyStore.update {
            it.copy(
                role = DeviceRole.CHILD,
                signals = listOf(
                    SafetySignal(SignalCategory.SOS, Severity.HIGH, t2),
                    SafetySignal(SignalCategory.BULLYING, Severity.MEDIUM, t1)
                )
            )
        }
        // Only the non-SOS signal advances the watermark (FamilySync is not initialized in unit tests).
        val next = FamilyActions.sendNewSignals(0L)
        assertEquals(t1, next)
    }
}
