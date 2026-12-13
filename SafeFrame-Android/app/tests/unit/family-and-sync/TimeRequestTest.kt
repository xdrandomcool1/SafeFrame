package com.childsafety.engine

import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.RequestReason
import com.childsafety.engine.family.RequestStatus
import org.junit.Assert.assertEquals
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
}
