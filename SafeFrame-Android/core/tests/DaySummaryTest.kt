package com.childsafety.engine

import com.childsafety.engine.family.DaySummary
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.Limits
import com.childsafety.engine.family.RequestKind
import com.childsafety.engine.family.RequestStatus
import com.childsafety.engine.family.SafetySignal
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.family.TimeRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class DaySummaryTest {

    private fun at(day: Int, hour: Int, minute: Int = 0): Long = Calendar.getInstance().apply {
        set(2026, Calendar.DECEMBER, day, hour, minute, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    // Friday 4 December 2026, 18:00.
    private val now = at(4, 18)

    private fun signal(at: Long, severity: Severity) =
        SafetySignal(category = SignalCategory.values().first(), severity = severity, atMillis = at)

    @Test
    fun emptyStateIsQuietAndKeepsUnknownsNull() {
        val s = DaySummary.of(FamilyState(limits = Limits(dailyLimitMinutes = 0)), usedMinutes = 0, covered = null, now = now)
        assertTrue(s.quiet)
        assertNull("an older child app sends no cover count: not zero", s.covered)
        assertNull("no limit: no minutes left, never 0", s.minutesLeft)
        assertEquals(0, s.limitMinutes)
        assertNull(s.latestSignal)
    }

    @Test
    fun onlyTodayCountsAndSeveritiesSplit() {
        val state = FamilyState(
            signals = listOf(
                signal(at(4, 17), Severity.HIGH),
                signal(at(4, 9), Severity.MEDIUM),
                signal(at(4, 0, 0), Severity.LOW),
                signal(at(3, 23, 59), Severity.HIGH) // yesterday
            )
        )
        val s = DaySummary.of(state, 0, covered = 3, now = now)
        assertEquals(3, s.signals)
        assertEquals(1, s.high)
        assertEquals(1, s.medium)
        assertEquals(1, s.low)
        assertEquals(at(4, 17), s.latestSignal?.atMillis)
        assertEquals(3, s.covered)
        assertFalse(s.quiet)
    }

    @Test
    fun requestsByOutcome() {
        val state = FamilyState(
            requests = listOf(
                TimeRequest(1, 20, at(4, 17, 30)), // open
                TimeRequest(2, 30, at(4, 12), RequestStatus.APPROVED, grantedMinutes = 15),
                TimeRequest(3, 10, at(4, 11), RequestStatus.APPROVED),
                TimeRequest(4, 10, at(4, 10), RequestStatus.DENIED),
                TimeRequest(5, 10, at(4, 8)), // pending but older than 2 h: expired
                TimeRequest(6, 10, at(4, 7), RequestStatus.EXPIRED),
                TimeRequest(7, 60, at(3, 20), RequestStatus.APPROVED) // yesterday
            )
        )
        val s = DaySummary.of(state, 0, covered = 0, now = now)
        assertEquals(6, s.requests)
        assertEquals(2, s.approved)
        assertEquals(1, s.denied)
        assertEquals(1, s.waiting)
        assertEquals(2, s.expired)
        assertEquals("granted minutes win over the asked ones", 25, s.grantedMinutes)
        assertFalse(s.quiet)
    }

    @Test
    fun timeLeftUsesTodaysLimitWithBonus() {
        val state = FamilyState(
            limits = Limits(dailyLimitMinutes = 60),
            bonusMinutes = 15,
            bonusDay = LimitPolicy.dayKey(now)
        )
        val s = DaySummary.of(state, usedMinutes = 50, covered = 0, now = now)
        assertEquals(75, s.limitMinutes)
        assertEquals(25, s.minutesLeft)
        assertTrue("zero covers and nothing else is still a quiet day", s.quiet)
        val over = DaySummary.of(state, usedMinutes = 90, covered = null, now = now)
        assertEquals(0, over.minutesLeft)
    }

    @Test
    fun approvedProtectionPauseNeverAddsGrantedMinutes() {
        val state = FamilyState(
            requests = listOf(
                TimeRequest(1, 0, at(4, 15), RequestStatus.APPROVED, kind = RequestKind.PROTECTION_PAUSE),
                TimeRequest(2, 15, at(4, 16), RequestStatus.APPROVED, grantedMinutes = 15, kind = RequestKind.MORE_TIME)
            )
        )
        val s = DaySummary.of(state, usedMinutes = 10, covered = 0, now = now)
        assertEquals(2, s.requests)
        assertEquals(2, s.approved)
        assertEquals(15, s.grantedMinutes)
    }
}
