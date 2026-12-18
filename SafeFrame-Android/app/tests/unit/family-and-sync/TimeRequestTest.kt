package com.childsafety.engine

import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.RequestKind
import com.childsafety.engine.family.RequestReason
import com.childsafety.engine.family.RequestStatus
import com.childsafety.engine.family.ScreenProtection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
