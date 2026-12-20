package com.childsafety.engine

import com.childsafety.engine.family.ChildSettings
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.Limits
import com.childsafety.engine.family.ProtectionPauseBackup
import com.childsafety.engine.family.RequestKind
import com.childsafety.engine.family.RequestReason
import com.childsafety.engine.family.RequestStatus
import com.childsafety.engine.family.Schedule
import com.childsafety.engine.family.ScanFrequency
import com.childsafety.engine.family.ScreenProtection
import com.childsafety.engine.family.SentRevisions
import com.childsafety.engine.family.TimeRequest
import com.childsafety.engine.sync.FamilyActions
import com.childsafety.engine.ui.parent.resumeLimitsUnavailable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** FamilyStore runs in memory here (no init -> no SharedPreferences). */
class TimeRequestTest {

    @Before
    fun reset() = FamilyStore.wipe()

    @Test
    fun childCanAskForAnyAmountWithinBounds() {
        FamilyStore.requestMoreTime(25, RequestReason.FINISH_GAME)
        val r = FamilyStore.state.value.requests.single()
        assertEquals(25, r.minutes)
        assertEquals(RequestReason.FINISH_GAME, r.reason)
        FamilyStore.wipe()
        FamilyStore.requestMoreTime(500)
        assertEquals(120, FamilyStore.state.value.requests.single().minutes)
        FamilyStore.wipe()
        FamilyStore.requestMoreTime(1)
        assertEquals(5, FamilyStore.state.value.requests.single().minutes)
    }

    @Test
    fun onlyOnePendingRequestAtATime() {
        FamilyStore.requestMoreTime(25)
        FamilyStore.requestMoreTime(40)
        assertEquals(1, FamilyStore.state.value.requests.size)
    }

    @Test
    fun parentCanGrantADifferentAmount() {
        val now = System.currentTimeMillis()
        FamilyStore.requestMoreTime(25, now = now)
        val id = FamilyStore.state.value.requests.single().id
        FamilyStore.answerRequest(id, approve = true, grantedMinutes = 15, now = now)
        val s = FamilyStore.state.value
        assertEquals(RequestStatus.APPROVED, s.requests.single().status)
        assertEquals(15, s.requests.single().grantedMinutes)
        assertEquals(15, LimitPolicy.bonusToday(s, now))
    }

    @Test
    fun declineGrantsNothing() {
        val now = System.currentTimeMillis()
        FamilyStore.requestMoreTime(25, now = now)
        FamilyStore.answerRequest(FamilyStore.state.value.requests.single().id, approve = false, now = now)
        assertEquals(RequestStatus.DENIED, FamilyStore.state.value.requests.single().status)
        assertEquals(0, LimitPolicy.bonusToday(FamilyStore.state.value, now))
    }

    @Test
    fun protectionPauseIsDistinctFromTimeRequestAndTurnsProtectionOffWhenApproved() {
        val now = 1_766_000_000_000L
        FamilyStore.update {
            it.copy(protection = ScreenProtection(enabled = true, revision = 10L), screenProtectionEnabled = true)
        }
        FamilyStore.requestMoreTime(20, RequestReason.HOMEWORK, now = now)
        FamilyStore.requestProtectionPause(now = now)
        assertEquals("time request and pause request stay distinct", 2, FamilyStore.state.value.requests.size)

        val pause = FamilyStore.state.value.requests.first { it.isProtectionPause }
        assertEquals(RequestKind.PROTECTION_PAUSE, pause.kind)
        assertEquals(0, pause.minutes)
        assertNull(pause.grantedMinutes)

        // A second pending pause request is ignored while one is already open.
        FamilyStore.requestProtectionPause(now = now + 1000)
        assertEquals(2, FamilyStore.state.value.requests.size)

        FamilyStore.answerRequest(pause.id, approve = true, grantedMinutes = 15, now = now + 2000)
        val s = FamilyStore.state.value
        val answered = s.requests.first { it.id == pause.id }
        assertEquals(RequestStatus.APPROVED, answered.status)
        assertNull("pause approval never sets grantedMinutes", answered.grantedMinutes)
        assertFalse("protection turns off on pause approval", s.protection.enabled)
        assertFalse("local screen protection flag turns off too", s.screenProtectionEnabled)
        assertEquals("pause approval never adds bonus screen time", 0, LimitPolicy.bonusToday(s, now + 2000))
        // The pending time request stays open and untouched.
        assertTrue(s.requests.first { !it.isProtectionPause }.isOpen(now + 2000))
    }

    @Test
    fun deniedProtectionPauseKeepsProtectionEnabled() {
        val now = 1_766_000_000_000L
        FamilyStore.update {
            it.copy(protection = ScreenProtection(enabled = true, revision = 10L), screenProtectionEnabled = true)
        }
        FamilyStore.requestProtectionPause(now = now)
        val pause = FamilyStore.state.value.requests.single()
        FamilyStore.answerRequest(pause.id, approve = false, now = now + 1000)
        val s = FamilyStore.state.value
        assertEquals(RequestStatus.DENIED, s.requests.single().status)
        assertTrue(s.protection.enabled)
        assertTrue(s.screenProtectionEnabled)
        assertEquals(0, LimitPolicy.bonusToday(s, now + 1000))
    }

    @Test
    fun parentAnswerIsAcceptedOnlyOnce() {
        val now = 1_766_000_000_000L
        FamilyStore.update {
            it.copy(
                role = DeviceRole.PARENT,
                requests = listOf(TimeRequest(42L, 0, now, kind = RequestKind.PROTECTION_PAUSE)),
                limits = Limits(dailyLimitMinutes = 75),
                protection = ScreenProtection(enabled = true)
            )
        }

        assertTrue(FamilyStore.answerParentRequest(42L, approve = true))
        val first = FamilyStore.state.value
        assertEquals(RequestStatus.APPROVED, first.requests.single().status)
        assertNotNull(first.protectionPauseBackup)
        assertEquals(75, first.protectionPauseBackup?.limits?.dailyLimitMinutes)

        // A second tap cannot change the answer or emit another accepted transition for the caller.
        assertFalse(FamilyStore.answerParentRequest(42L, approve = false))
        assertEquals(first.requests, FamilyStore.state.value.requests)
        assertEquals(RequestStatus.APPROVED, FamilyStore.state.value.requests.single().status)
    }

    @Test
    fun resumeTargetsRestoreTheSavedRulesAndAlwaysOnTelemetry() {
        val savedLimits = Limits(
            dailyLimitMinutes = 90,
            downtime = Schedule(20 * 60, 7 * 60, enabled = true),
            school = Schedule(8 * 60, 13 * 60, enabled = true)
        )
        val savedProtection = ScreenProtection(
            enabled = true,
            allApps = false,
            watchedApps = setOf("example.app"),
            frequency = ScanFrequency.SAVER
        )
        val stopped = FamilyState(
            role = DeviceRole.PARENT,
            limits = Limits(dailyLimitMinutes = 0),
            sent = SentRevisions(limits = 10L),
            protection = savedProtection.copy(enabled = false, revision = 20L),
            childSettings = ChildSettings(keyboardNudges = false, detectionLog = false),
            protectionPauseBackup = ProtectionPauseBackup(savedLimits, 10L)
        )

        val targets = FamilyActions.resumeTargets(stopped)
        assertEquals(savedLimits, targets.limits)
        assertTrue(targets.protection.enabled)
        assertEquals(savedProtection.allApps, targets.protection.allApps)
        assertEquals(savedProtection.watchedApps, targets.protection.watchedApps)
        assertEquals(savedProtection.frequency, targets.protection.frequency)
        assertTrue(targets.settings.keyboardNudges)
        assertTrue(targets.settings.detectionLog)
    }

    @Test
    fun deliberateEditUpdatesSnapshotAndKeepsCurrentProtection() {
        val currentProtection = ScreenProtection(
            enabled = false,
            allApps = false,
            watchedApps = setOf("new.app"),
            frequency = ScanFrequency.REALTIME,
            revision = 30L
        )
        val state = FamilyState(
            role = DeviceRole.PARENT,
            limits = Limits(dailyLimitMinutes = 0),
            sent = SentRevisions(limits = 10L),
            protection = currentProtection,
            protectionPauseBackup = ProtectionPauseBackup(Limits(dailyLimitMinutes = 90), 10L)
        )

        val edited = FamilyActions.applyLocalLimitsEdit(state, Limits(dailyLimitMinutes = 35), 20L)
        val targets = FamilyActions.resumeTargets(edited)
        assertEquals(35, targets.limits.dailyLimitMinutes)
        assertEquals(35, edited.protectionPauseBackup?.limits?.dailyLimitMinutes)
        assertEquals(20L, edited.protectionPauseBackup?.limitsRevision)
        assertEquals(currentProtection.copy(enabled = true), targets.protection)
    }

    @Test
    fun incidentalPauseShapedResendNeverReplacesTheSnapshot() {
        val state = FamilyState(
            role = DeviceRole.PARENT,
            limits = Limits(dailyLimitMinutes = 90),
            sent = SentRevisions(limits = 10L),
            protectionPauseBackup = ProtectionPauseBackup(Limits(dailyLimitMinutes = 90), 10L)
        )
        val resent = FamilyActions.applyLocalLimitsEdit(state, Limits(dailyLimitMinutes = 120).pausedForProtectionStop(), 20L)
        assertEquals(90, resent.protectionPauseBackup?.limits?.dailyLimitMinutes)
        assertEquals(10L, resent.protectionPauseBackup?.limitsRevision)
        assertEquals(90, FamilyActions.resumeTargets(resent).limits.dailyLimitMinutes)
    }

    @Test
    fun childEditDuringPauseUsesSnapshotAndKeepsActiveLimitsZero() {
        val state = FamilyState(
            role = DeviceRole.CHILD,
            limits = Limits(dailyLimitMinutes = 120).pausedForProtectionStop(),
            appliedLimitsRev = 100L,
            protectionPauseBackup = ProtectionPauseBackup(Limits(dailyLimitMinutes = 90), 100L)
        )
        val edited = FamilyActions.applyLocalLimitsEdit(state, Limits(dailyLimitMinutes = 35), 200L)
        assertEquals(0, edited.limits.dailyLimitMinutes)
        assertEquals(100L, edited.appliedLimitsRev)
        assertEquals(35, edited.protectionPauseBackup?.limits?.dailyLimitMinutes)
        assertEquals(200L, edited.protectionPauseBackup?.limitsRevision)

        val transformed = FamilyActions.transformFamilyEdit(state) {
            it.copy(limits = it.limits.copy(dailyLimitMinutes = it.limits.dailyLimitMinutes + 5))
        }
        assertEquals(0, transformed.limits.dailyLimitMinutes)
        assertEquals(95, transformed.protectionPauseBackup?.limits?.dailyLimitMinutes)
        assertTrue(transformed.protectionPauseBackup?.limits?.downtime?.enabled == true)
    }

    @Test
    fun missingPauseBackupIsReportedOnlyForAnApprovedPause() {
        val approvedPause = TimeRequest(
            id = 1L, minutes = 0, requestedAt = 1L,
            status = RequestStatus.APPROVED, kind = RequestKind.PROTECTION_PAUSE
        )
        val state = FamilyState(
            limits = Limits(dailyLimitMinutes = 120).pausedForProtectionStop(),
            protection = ScreenProtection(enabled = false),
            requests = listOf(approvedPause)
        )
        assertTrue(resumeLimitsUnavailable(state))
        assertFalse(resumeLimitsUnavailable(state.copy(requests = emptyList())))
        assertFalse(
            resumeLimitsUnavailable(
                state.copy(protectionPauseBackup = ProtectionPauseBackup(Limits(dailyLimitMinutes = 90), 1L))
            )
        )
    }

    @Test
    fun protectionPauseBackupSurvivesLocalPersistenceRoundTrip() {
        val saved = Limits(
            dailyLimitMinutes = 90,
            alwaysAllowed = setOf("example.app"),
            downtime = Schedule(20 * 60, 7 * 60, enabled = true),
            school = Schedule(8 * 60, 13 * 60, enabled = true)
        )
        val original = FamilyState(
            role = DeviceRole.CHILD,
            appliedLimitsRev = 123L,
            protectionPauseBackup = ProtectionPauseBackup(saved, 123L)
        )
        FamilyStore.update { original } // parseLimits uses the current device-bound app list as fallback.

        val encoded = FamilyStore.encode(original)
        val restored = FamilyStore.decode(encoded)
        assertEquals(original.protectionPauseBackup, restored.protectionPauseBackup)

        // A local save from the first iteration had no revision; it remains readable and keeps
        // its snapshot rather than mistaking the pause's zeroed limits for a newer edit.
        encoded.getJSONObject("protectionPauseBackup").remove("limitsRevision")
        val legacy = FamilyStore.decode(encoded).protectionPauseBackup
        assertEquals(saved, legacy?.limits)
        assertNull(legacy?.limitsRevision)
        assertEquals(saved, FamilyActions.resumeTargets(FamilyStore.decode(encoded)).limits)
    }
}
