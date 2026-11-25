package com.childsafety.engine

import com.childsafety.engine.family.Agreement
import com.childsafety.engine.family.ChildStatus
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.LimitPolicy.Block
import com.childsafety.engine.family.Limits
import com.childsafety.engine.family.NotifyPrefs
import com.childsafety.engine.family.RequestStatus
import com.childsafety.engine.family.Schedule
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.TimeRequest
import com.childsafety.engine.family.cleanChildName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** 2.7.0: weekend limit and downtime, the downtime countdown, unlock time, streak and small models. */
class LimitPolicyWeekendTest {

    /** 2026-11-27 is a Friday, 28 Saturday, 29 Sunday, 30 Monday. */
    private fun at(day: Int, hour: Int, minute: Int = 0): Long = Calendar.getInstance().apply {
        set(2026, Calendar.NOVEMBER, day, hour, minute, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private val limits = Limits(dailyLimitMinutes = 60, downtime = Schedule(21 * 60, 7 * 60, enabled = true))
    private fun state(l: Limits = limits) = FamilyState(onboarded = true, limits = l)

    @Test fun weekendLimitAppliesOnSaturdayAndSundayOnly() {
        val l = limits.copy(weekendLimitMinutes = 180)
        assertEquals(60, LimitPolicy.dailyLimitFor(l, at(27, 12)))
        assertEquals(180, LimitPolicy.dailyLimitFor(l, at(28, 12)))
        assertEquals(180, LimitPolicy.dailyLimitFor(l, at(29, 12)))
        assertEquals(60, LimitPolicy.dailyLimitFor(l, at(30, 12)))
        assertEquals(60, LimitPolicy.dailyLimitFor(limits, at(28, 12))) // not set: weekday limit
        assertEquals(120, LimitPolicy.minutesLeft(state(l), 60, at(28, 12)))
        assertNull(LimitPolicy.minutesLeft(state(l.copy(weekendLimitMinutes = 0)), 60, at(28, 12)))
    }

    @Test fun weekendNightsCanBeFree() {
        val free = state(limits.copy(downtimeWeekends = false))
        assertTrue(LimitPolicy.isDowntime(free, at(26, 22)))   // Thursday night
        assertTrue(LimitPolicy.isDowntime(free, at(27, 6)))    // Friday morning (Thursday's night)
        assertFalse(LimitPolicy.isDowntime(free, at(27, 22)))  // Friday night
        assertFalse(LimitPolicy.isDowntime(free, at(28, 6)))   // Saturday morning (Friday's night)
        assertFalse(LimitPolicy.isDowntime(free, at(28, 23)))  // Saturday night
        assertTrue(LimitPolicy.isDowntime(free, at(29, 22)))   // Sunday night: school tomorrow
        assertTrue(LimitPolicy.isDowntime(state(), at(27, 22))) // default: every night
    }

    @Test fun countdownToDowntime() {
        assertEquals(90, LimitPolicy.minutesUntilDowntime(state(), at(26, 19, 30)))
        assertNull(LimitPolicy.minutesUntilDowntime(state(), at(26, 22)))
        assertNull(LimitPolicy.minutesUntilDowntime(state(limits.copy(downtimeWeekends = false)), at(27, 20)))
        assertNull(LimitPolicy.minutesUntilDowntime(state(limits.copy(downtime = Schedule(21 * 60, 7 * 60, false))), at(26, 20)))
    }

    @Test fun unlockTimes() {
        val evening = at(26, 22)
        assertEquals(at(27, 7), LimitPolicy.unlockAt(state(), Block.DOWNTIME, evening))
        assertEquals(at(26, 7), LimitPolicy.unlockAt(state(), Block.DOWNTIME, at(26, 5)))
        assertEquals(at(27, 0), LimitPolicy.unlockAt(state(), Block.DAILY_LIMIT, at(26, 15)))
        assertEquals(evening + 60_000L, LimitPolicy.unlockAt(state().copy(pauseUntil = evening + 60_000L), Block.PAUSE, evening))
        assertNull(LimitPolicy.unlockAt(state(), Block.CATEGORY, evening))
    }

    @Test fun streakCountsDaysBeforeTodayWithinTheLimit() {
        val now = at(30, 12) // Monday
        // Sunday 60, Saturday 30, Friday 40, Thursday 50 within 60; Wednesday 70 ends it. Today does not count.
        assertEquals(4, LimitPolicy.streak(limits, listOf(90, 70, 50, 40, 30, 60, 200), now))
        assertEquals(0, LimitPolicy.streak(limits, listOf(10, 10, 10, 10, 10, 61, 0), now))
        assertEquals(0, LimitPolicy.streak(limits, emptyList(), now))
        assertEquals(0, LimitPolicy.streak(limits.copy(dailyLimitMinutes = 0), listOf(1, 1, 1, 1, 1, 1, 1), now))
        // Sunday had 120 minutes against a 180 weekend limit: within it.
        assertEquals(6, LimitPolicy.streak(limits.copy(weekendLimitMinutes = 180), listOf(10, 10, 10, 10, 120, 120, 0), now))
    }

    @Test fun requestsGoStaleAfterTwoHours() {
        val r = TimeRequest(1, 15, requestedAt = 0L)
        assertTrue(r.isOpen(TimeRequest.EXPIRY_MS))
        assertTrue(r.isStale(TimeRequest.EXPIRY_MS + 1))
        assertFalse(r.copy(status = RequestStatus.APPROVED).isStale(TimeRequest.EXPIRY_MS + 1))
    }

    @Test fun quietHoursAndOnlyHigh() {
        val quiet = NotifyPrefs(quietHours = true)
        assertFalse(quiet.rings(Severity.MEDIUM, 23 * 60))
        assertTrue(quiet.rings(Severity.MEDIUM, 12 * 60))
        assertTrue(quiet.rings(Severity.HIGH, 23 * 60))
        assertFalse(NotifyPrefs(onlyHigh = true).rings(Severity.LOW, 12 * 60))
        assertTrue(NotifyPrefs().rings(Severity.LOW, 3 * 60))
    }

    @Test fun childStatusFlags() {
        assertTrue(ChildStatus(lastSeenAt = 1L).isStale(1L + ChildStatus.STALE_MS + 1))
        assertFalse(ChildStatus().isStale(Long.MAX_VALUE)) // never seen: not "stale"
        assertTrue(ChildStatus(batteryPct = 10, charging = false).batteryLow)
        assertFalse(ChildStatus(batteryPct = 10, charging = true).batteryLow)
        assertFalse(ChildStatus().batteryLow)
    }

    @Test fun agreementAndNameAreCleaned() {
        val a = Agreement(listOf("  Vacsoránál   nincs telefon ", "", "x".repeat(300)) + List(30) { "r$it" }).sanitized()
        assertEquals("Vacsoránál nincs telefon", a.rules[0])
        assertEquals(Agreement.MAX_RULE_CHARS, a.rules[1].length)
        assertEquals(Agreement.MAX_RULES, a.rules.size)
        assertEquals("Bence Kis", cleanChildName("  Bence\u0007   Kis "))
        assertEquals(30, cleanChildName("a".repeat(50)).length)
    }
}
