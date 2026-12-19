package com.childsafety.engine

import com.childsafety.engine.family.BedtimeCountdown
import com.childsafety.engine.family.BedtimeView.Kind
import com.childsafety.engine.family.DayMark
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.Limits
import com.childsafety.engine.family.Schedule
import com.childsafety.engine.family.StreakDays
import com.childsafety.engine.family.StreakSummary
import com.childsafety.engine.family.TimeLeftTone
import com.childsafety.engine.family.WarnLedger
import com.childsafety.engine.family.WarnStep
import com.childsafety.engine.family.WarnSteps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** 3.7.6: the child's streak / rest-time widgets, the time-left colours and the two-step heads-up. */
class ChildWidgetRulesTest {

    /** 2026-11-27 is a Friday, 28 Saturday, 29 Sunday, 30 Monday. */
    private fun at(day: Int, hour: Int, minute: Int = 0, second: Int = 0): Long = Calendar.getInstance().apply {
        set(2026, Calendar.NOVEMBER, day, hour, minute, second); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private val limits = Limits(dailyLimitMinutes = 60, downtime = Schedule(21 * 60, 7 * 60, enabled = true))
    private fun state(l: Limits = limits) = FamilyState(onboarded = true, limits = l)

    // --- Streak ---

    @Test fun streakIsTheHomeScreenDefinitionAndDotsMatchIt() {
        val now = at(30, 12) // Monday
        val week = listOf(90, 70, 50, 40, 30, 60, 20)
        val s = StreakDays.of(state(), week, now)
        assertEquals(LimitPolicy.streak(limits, week, now), s.days)
        assertEquals(4, s.days)
        assertEquals(
            listOf(DayMark.OVER, DayMark.OVER, DayMark.KEPT, DayMark.KEPT, DayMark.KEPT, DayMark.KEPT, DayMark.KEPT),
            s.marks
        )
        assertEquals(StreakSummary.Line.DAYS, s.line)
        // The kept days right before today are exactly the streak.
        val leading = s.marks.dropLast(1).reversed().takeWhile { it == DayMark.KEPT }.size
        assertEquals(s.days, leading)
    }

    @Test fun todayCountsGrantedMinutesAndOverIsOver() {
        val now = at(30, 12)
        val st = state().copy(bonusMinutes = 30, bonusDay = LimitPolicy.dayKey(now))
        assertEquals(DayMark.KEPT, StreakDays.of(st, listOf(0, 0, 0, 0, 0, 0, 80), now).marks.last())
        assertEquals(DayMark.OVER, StreakDays.of(state(), listOf(0, 0, 0, 0, 0, 0, 80), now).marks.last())
    }

    @Test fun noDataIsNullNotZeroAndZeroIsAFreshStart() {
        val now = at(30, 12)
        val none = StreakDays.of(state(), emptyList(), now)
        assertNull(none.days)
        assertEquals(StreakSummary.Line.NO_DATA, none.line)
        assertTrue(none.marks.all { it == DayMark.UNKNOWN })
        assertEquals(7, none.marks.size)

        val zero = StreakDays.of(state(), listOf(10, 10, 10, 10, 10, 61, 0), now)
        assertEquals(0, zero.days)
        assertEquals(StreakSummary.Line.FRESH_START, zero.line)
        assertEquals(StreakSummary.Line.ONE_DAY, StreakDays.of(state(), listOf(10, 10, 10, 10, 61, 10, 0), now).line)
    }

    @Test fun noLimitDaysAreUnknownDots() {
        val now = at(30, 12)
        val free = StreakDays.of(state(limits.copy(dailyLimitMinutes = 0)), listOf(1, 1, 1, 1, 1, 1, 1), now)
        assertEquals(StreakSummary.Line.NO_LIMIT, free.line)
        assertTrue(free.marks.all { it == DayMark.UNKNOWN })
        // Short history (a new phone): missing days are unknown, oldest first.
        val short = StreakDays.of(state(), listOf(10, 10), now)
        assertEquals(listOf(DayMark.UNKNOWN, DayMark.UNKNOWN, DayMark.UNKNOWN, DayMark.UNKNOWN, DayMark.UNKNOWN, DayMark.KEPT, DayMark.KEPT), short.marks)
        assertEquals(1, short.days)
    }

    @Test fun weekendLimitJudgesWeekendDots() {
        val now = at(30, 12) // Monday; Saturday and Sunday had 120 minutes against 180
        val s = StreakDays.of(state(limits.copy(weekendLimitMinutes = 180)), listOf(10, 10, 10, 10, 120, 120, 0), now)
        assertEquals(6, s.days)
        assertTrue(s.marks.all { it == DayMark.KEPT })
    }

    // --- Time-left tone ---

    @Test fun timeLeftTone() {
        assertEquals(TimeLeftTone.NORMAL, TimeLeftTone.of(null))
        assertEquals(TimeLeftTone.NORMAL, TimeLeftTone.of(15))
        assertEquals(TimeLeftTone.LOW, TimeLeftTone.of(14))
        assertEquals(TimeLeftTone.LOW, TimeLeftTone.of(5))
        assertEquals(TimeLeftTone.CRITICAL, TimeLeftTone.of(4))
        assertEquals(TimeLeftTone.CRITICAL, TimeLeftTone.of(0))
    }

    // --- Rest-time countdown ---

    @Test fun countdownOnlyInTheLastHourAndRefreshesOnMinuteBoundaries() {
        val far = BedtimeCountdown.of(state(), at(30, 19, 30, 20))
        assertEquals(Kind.LATER, far.kind)
        assertEquals(21 * 60, far.clockMinute)
        assertEquals(at(30, 20, 0), far.nextRefreshAt) // one alarm, when the countdown starts

        val soon = BedtimeCountdown.of(state(), at(30, 20, 15, 40))
        assertEquals(Kind.SOON, soon.kind)
        assertEquals(45, soon.minutesUntil)
        assertEquals(TimeLeftTone.NORMAL, soon.tone)
        assertEquals(at(30, 20, 16), soon.nextRefreshAt)

        assertEquals(TimeLeftTone.LOW, BedtimeCountdown.of(state(), at(30, 20, 50)).tone)
        assertEquals(TimeLeftTone.CRITICAL, BedtimeCountdown.of(state(), at(30, 20, 57)).tone)
    }

    @Test fun duringRestTimeShowsTheEndAndWakesOnceAtTheEnd() {
        val v = BedtimeCountdown.of(state(), at(30, 22, 10))
        assertEquals(Kind.ACTIVE, v.kind)
        assertEquals(7 * 60, v.clockMinute)
        assertEquals(at(31, 7) + 1_000L, v.nextRefreshAt) // 31 November = 1 December, lenient Calendar
        val morning = BedtimeCountdown.of(state(), at(30, 5))
        assertEquals(Kind.ACTIVE, morning.kind)
        assertEquals(at(30, 7) + 1_000L, morning.nextRefreshAt)
    }

    @Test fun noRestTimeAndFreeWeekendNights() {
        val off = BedtimeCountdown.of(state(limits.copy(downtime = Schedule(21 * 60, 7 * 60, enabled = false))), at(30, 20))
        assertEquals(Kind.NONE_TODAY, off.kind)
        assertEquals(at(30, 0) + 24 * 3_600_000L + 5_000L, off.nextRefreshAt)
        // Friday evening with weekend nights free.
        val friday = BedtimeCountdown.of(state(limits.copy(downtimeWeekends = false)), at(27, 20, 30))
        assertEquals(Kind.NONE_TODAY, friday.kind)
        // A daytime rest time already over.
        val day = BedtimeCountdown.of(state(limits.copy(downtime = Schedule(13 * 60, 14 * 60, enabled = true))), at(30, 15))
        assertEquals(Kind.DONE_TODAY, day.kind)
        // Bedtime pressed early by the parent: active right away.
        val early = BedtimeCountdown.of(state().copy(bedtimeFrom = at(30, 19, 30)), at(30, 19, 45))
        assertEquals(Kind.ACTIVE, early.kind)
    }

    // --- Two-step heads-up ---

    @Test fun warnStepsTwoStepsOncePerDay() {
        assertNull(WarnSteps.due(null, emptySet()))
        assertNull(WarnSteps.due(0, emptySet()))
        assertNull(WarnSteps.due(11, emptySet()))
        assertEquals(WarnStep.EARLY, WarnSteps.due(10, emptySet()))
        assertEquals(WarnStep.EARLY, WarnSteps.due(3, emptySet()))
        assertNull(WarnSteps.due(5, setOf(WarnStep.EARLY)))
        assertEquals(WarnStep.FINAL, WarnSteps.due(2, setOf(WarnStep.EARLY)))
        assertEquals(WarnStep.FINAL, WarnSteps.due(1, emptySet())) // jumped from 12 to 1: only the last one
        assertNull(WarnSteps.due(1, setOf(WarnStep.FINAL)))
        assertEquals(setOf(WarnStep.EARLY, WarnStep.FINAL), WarnSteps.covered(1))
        assertEquals(setOf(WarnStep.EARLY), WarnSteps.covered(7))
        // After the final step, extra minutes (left back to 10) cannot repeat the early one.
        assertNull(WarnSteps.due(10, WarnSteps.covered(1)))
        assertTrue(WarnStep.EARLY.quiet)
        assertTrue(!WarnStep.FINAL.quiet)
    }

    @Test fun warnLedgerPersistsAndResetsDaily() {
        val all = setOf(WarnStep.EARLY, WarnStep.FINAL)
        assertEquals(all, WarnSteps.decode(WarnSteps.encode(all)))
        assertEquals(setOf(WarnStep.FINAL), WarnSteps.decode(WarnSteps.encode(setOf(WarnStep.FINAL))))
        assertEquals(emptySet<WarnStep>(), WarnSteps.decode(0))
        val l = WarnLedger(day = 5, limit = all, school = true)
        assertEquals(l, l.forDay(5))
        assertEquals(WarnLedger(day = 6), l.forDay(6))
    }
}
