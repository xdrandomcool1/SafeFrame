package com.childsafety.engine

import com.childsafety.engine.family.FamilyRoutine
import com.childsafety.engine.family.FamilyRoutines
import com.childsafety.engine.family.RoutineApplyState
import com.childsafety.engine.family.RoutineDay
import com.childsafety.engine.family.RoutineKind
import com.childsafety.engine.family.RoutineWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class FamilyRoutinesTest {

    private fun at(day: Int, hour: Int, minute: Int = 0): Long = Calendar.getInstance().apply {
        set(2026, Calendar.DECEMBER, day, hour, minute, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    // Monday 7 December 2026.
    private val monday = at(7, 12)
    // Sunday 6 December 2026.
    private val sunday = at(6, 12)

    private fun routine(
        id: String = "r1",
        kind: RoutineKind = RoutineKind.SLEEP,
        name: String = "Alvásidő",
        start: Int = 21 * 60,
        end: Int = 7 * 60,
        days: Set<RoutineDay> = RoutineDay.ALL,
        revision: Long = 0L
    ) = FamilyRoutine(id, kind, name, RoutineWindow(start, end), days, revision)

    // --- Window wrapping ---

    @Test
    fun windowWrapsMidnight() {
        val w = RoutineWindow(21 * 60, 7 * 60)
        assertTrue(w.wrapsMidnight)
        assertTrue(w.contains(21 * 60))       // start inclusive
        assertTrue(w.contains(23 * 60 + 59))
        assertTrue(w.contains(0))              // past midnight
        assertTrue(w.contains(6 * 60 + 59))
        assertFalse(w.contains(7 * 60))        // end exclusive
        assertFalse(w.contains(12 * 60))
        assertFalse(w.contains(20 * 60 + 59))
    }

    @Test
    fun windowNonWrapping() {
        val w = RoutineWindow(8 * 60, 14 * 60)
        assertFalse(w.wrapsMidnight)
        assertFalse(w.contains(7 * 60 + 59))
        assertTrue(w.contains(8 * 60))
        assertTrue(w.contains(13 * 60 + 59))
        assertFalse(w.contains(14 * 60))
    }

    @Test
    fun emptyWindowIsNeverActive() {
        val w = RoutineWindow(10 * 60, 10 * 60)
        assertFalse(w.contains(10 * 60))
        assertFalse(w.contains(0))
        assertFalse(w.contains(23 * 60))
    }

    @Test
    fun windowRejectsOutOfRange() {
        try {
            RoutineWindow(-1, 100)
            throw AssertionError("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) { /* expected */ }
        try {
            RoutineWindow(0, 24 * 60)
            throw AssertionError("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) { /* expected */ }
    }

    // --- Routine active checks ---

    @Test
    fun routineActiveOnlyOnSelectedDays() {
        val school = routine(
            kind = RoutineKind.SCHOOL, name = "Iskola",
            start = 8 * 60, end = 14 * 60,
            days = RoutineDay.WEEKDAYS
        )
        assertTrue(school.isActiveAt(10 * 60, RoutineDay.MON))
        assertTrue(school.isActiveAt(10 * 60, RoutineDay.FRI))
        assertFalse(school.isActiveAt(10 * 60, RoutineDay.SAT))
        assertFalse(school.isActiveAt(10 * 60, RoutineDay.SUN))
        assertFalse(school.isActiveAt(7 * 60, RoutineDay.MON))
        assertFalse(school.isActiveAt(15 * 60, RoutineDay.MON))
    }

    @Test
    fun activeNowResolvesWrappingWindowAcrossMidnight() {
        val sleep = routine(days = RoutineDay.ALL)
        // Monday 23:00 — evening part, Monday is selected.
        assertEquals(1, FamilyRoutines.activeNow(listOf(sleep), at(7, 23)).size)
        // Tuesday 06:00 — morning part, Monday (yesterday) is selected.
        assertEquals(1, FamilyRoutines.activeNow(listOf(sleep), at(8, 6)).size)
        // Tuesday 12:00 — outside the window.
        assertEquals(0, FamilyRoutines.activeNow(listOf(sleep), at(8, 12)).size)
    }

    @Test
    fun activeNowWrappingMorningRequiresYesterdaySelected() {
        // Sleep only on Friday night (wraps into Saturday morning).
        val sleep = routine(days = setOf(RoutineDay.FRI))
        // Saturday 06:00 — Friday is yesterday and selected: active.
        assertEquals(1, FamilyRoutines.activeNow(listOf(sleep), at(12, 6)).size)
        // Saturday 23:00 — Saturday is not selected: inactive.
        assertEquals(0, FamilyRoutines.activeNow(listOf(sleep), at(12, 23)).size)
        // Sunday 06:00 — Saturday (yesterday) not selected: inactive.
        assertEquals(0, FamilyRoutines.activeNow(listOf(sleep), at(13, 6)).size)
    }

    @Test
    fun activeForChildIsPerChild() {
        val sleep = routine(id = "sleep", kind = RoutineKind.SLEEP)
        val school = routine(id = "school", kind = RoutineKind.SCHOOL, start = 8 * 60, end = 14 * 60)
        val selections = mapOf(
            "child-a" to listOf(sleep),
            "child-b" to listOf(school)
        )
        // Monday 22:00: sleep active for child-a, nothing for child-b.
        val mondayNight = at(7, 22)
        assertEquals(listOf("sleep"), FamilyRoutines.activeForChild(selections, "child-a", mondayNight).map { it.id })
        assertEquals(emptyList<String>(), FamilyRoutines.activeForChild(selections, "child-b", mondayNight).map { it.id })
        // Unknown child: empty, never another child's routines.
        assertEquals(emptyList<String>(), FamilyRoutines.activeForChild(selections, "child-c", mondayNight).map { it.id })
    }

    // --- Validation and cleaning ---

    @Test
    fun cleanNameFlattensAndTruncates() {
        assertEquals("Alvásidő", FamilyRoutines.cleanName("  Alvásidő  "))
        assertEquals("a b c", FamilyRoutines.cleanName("a\n\tb   c"))
        assertNull(FamilyRoutines.cleanName("   "))
        assertNull(FamilyRoutines.cleanName(null))
        val long = "x".repeat(100)
        assertEquals(40, FamilyRoutines.cleanName(long)!!.length)
    }

    @Test
    fun cleanIdRejectsBlankAndTooLong() {
        assertEquals("r1", FamilyRoutines.cleanId(" r1 "))
        assertNull(FamilyRoutines.cleanId(""))
        assertNull(FamilyRoutines.cleanId(null))
        assertNull(FamilyRoutines.cleanId("x".repeat(65)))
    }

    @Test
    fun validateRejectsEmptyDaysAndEmptyWindow() {
        assertNull(FamilyRoutines.validate(routine(days = emptySet())))
        assertNull(FamilyRoutines.validate(routine(start = 600, end = 600)))
        assertNull(FamilyRoutines.validate(routine(name = "  ")))
        val ok = FamilyRoutines.validate(routine(name = "  Alvás  "))
        assertEquals("Alvás", ok?.name)
    }

    // --- Upsert / remove ---

    @Test
    fun upsertReplacesByIdAndCapsList() {
        val r1 = routine(id = "r1", name = "One")
        val r2 = routine(id = "r2", name = "Two")
        var list = listOf(r1)
        list = FamilyRoutines.upsert(list, r2)!!
        assertEquals(2, list.size)
        // Replace r1 with a new name.
        val r1b = routine(id = "r1", name = "One v2")
        list = FamilyRoutines.upsert(list, r1b)!!
        assertEquals(2, list.size)
        assertEquals("One v2", list.first { it.id == "r1" }.name)
        // Fill to cap, then a new id is refused.
        var full = listOf<FamilyRoutine>()
        for (i in 1..FamilyRoutines.MAX_ROUTINES_PER_CHILD) {
            full = FamilyRoutines.upsert(full, routine(id = "r$i", name = "R$i"))!!
        }
        assertNull(FamilyRoutines.upsert(full, routine(id = "new", name = "New")))
        // But replacing an existing id still works at cap.
        assertEquals(FamilyRoutines.MAX_ROUTINES_PER_CHILD,
            FamilyRoutines.upsert(full, routine(id = "r1", name = "R1 v2"))!!.size)
    }

    @Test
    fun removeById() {
        val list = listOf(routine(id = "r1"), routine(id = "r2"))
        assertEquals(1, FamilyRoutines.remove(list, "r1").size)
        assertEquals(2, FamilyRoutines.remove(list, "nope").size)
    }

    // --- Apply state: explicit active/pending, no silent adoption ---

    @Test
    fun applyStateFollowsRevisionHonesty() {
        // Never sent: active (nothing to confirm).
        assertEquals(RoutineApplyState.ACTIVE, RoutineApplyState.of(0L, null, childReports = true))
        // Sent, child confirmed same or newer: active.
        assertEquals(RoutineApplyState.ACTIVE, RoutineApplyState.of(100L, 100L, childReports = true))
        assertEquals(RoutineApplyState.ACTIVE, RoutineApplyState.of(100L, 101L, childReports = true))
        // Sent, child behind: pending.
        assertEquals(RoutineApplyState.PENDING, RoutineApplyState.of(100L, 99L, childReports = true))
        // Child does not report: unconfirmed.
        assertEquals(RoutineApplyState.UNCONFIRMED, RoutineApplyState.of(100L, null, childReports = false))
    }

    @Test
    fun neverAdoptsChildValuesOverPendingEdit() {
        // No pending edit: may adopt.
        assertTrue(FamilyRoutines.mayAdoptChildValues(0L, 50L, childReports = true))
        // Pending edit, child confirmed: may adopt.
        assertTrue(FamilyRoutines.mayAdoptChildValues(100L, 100L, childReports = true))
        // Pending edit, child behind: may NOT adopt (the parent's intent wins).
        assertFalse(FamilyRoutines.mayAdoptChildValues(100L, 99L, childReports = true))
        // Child does not report: may NOT adopt.
        assertFalse(FamilyRoutines.mayAdoptChildValues(100L, null, childReports = false))
        assertFalse(FamilyRoutines.mayAdoptChildValues(0L, null, childReports = false))
    }

    // --- Next transition ---

    @Test
    fun minutesUntilNextTransitionFindsNearestStart() {
        val school = routine(kind = RoutineKind.SCHOOL, start = 8 * 60, end = 14 * 60, days = RoutineDay.WEEKDAYS)
        // Monday 07:00: school starts in 60 minutes today.
        assertEquals(60, FamilyRoutines.minutesUntilNextTransition(school, 7 * 60, RoutineDay.MON))
        // Monday 15:00: next start is Tuesday 08:00 = 17 hours = 1020 minutes.
        assertEquals(17 * 60, FamilyRoutines.minutesUntilNextTransition(school, 15 * 60, RoutineDay.MON))
        // Friday 15:00: next start is Monday 08:00 = 65 hours = 3900 minutes.
        assertEquals(65 * 60, FamilyRoutines.minutesUntilNextTransition(school, 15 * 60, RoutineDay.FRI))
    }

    @Test
    fun minutesUntilNextTransitionWrappingMorningEnd() {
        // Sleep Friday only, 21:00 -> 07:00 (wraps midnight).
        val sleep = routine(days = setOf(RoutineDay.FRI))
        // Saturday 06:00 is inside the morning part that started Friday: the next transition
        // is the end at 07:00 today, 60 minutes away.
        assertEquals(60, FamilyRoutines.minutesUntilNextTransition(sleep, 6 * 60, RoutineDay.SAT))
        // Saturday 12:00 (outside the window): next start is Friday 21:00 = 6 days + 9 hours.
        assertEquals(6 * 24 * 60 + 9 * 60,
            FamilyRoutines.minutesUntilNextTransition(sleep, 12 * 60, RoutineDay.SAT))
    }

    @Test
    fun minutesUntilNextTransitionSameWeekdayNextWeek() {
        // School Monday only; Monday 15:00 is past the window, so the next start is next
        // Monday 08:00 = 7 days - 7 hours = 9660 minutes.
        val school = routine(kind = RoutineKind.SCHOOL, start = 8 * 60, end = 14 * 60, days = setOf(RoutineDay.MON))
        assertEquals(7 * 24 * 60 - 7 * 60,
            FamilyRoutines.minutesUntilNextTransition(school, 15 * 60, RoutineDay.MON))
    }

    @Test
    fun minutesUntilNextTransitionNullWhenNoDays() {
        val r = routine(days = emptySet())
        assertNull(FamilyRoutines.minutesUntilNextTransition(r, 12 * 60, RoutineDay.MON))
    }

    // --- RoutineDay ---

    @Test
    fun routineDayOfMillis() {
        // 2026-12-07 is a Monday.
        assertEquals(RoutineDay.MON, RoutineDay.of(at(7, 12)))
        // 2026-12-06 is a Sunday.
        assertEquals(RoutineDay.SUN, RoutineDay.of(at(6, 12)))
        // 2026-12-12 is a Saturday.
        assertEquals(RoutineDay.SAT, RoutineDay.of(at(12, 12)))
    }
}
