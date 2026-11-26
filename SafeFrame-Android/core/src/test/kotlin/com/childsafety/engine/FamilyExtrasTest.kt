package com.childsafety.engine

import com.childsafety.engine.family.AgePreset
import com.childsafety.engine.family.AppCategory
import com.childsafety.engine.family.ChildLocation
import com.childsafety.engine.family.CoverageCounter
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.Geofence
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.LimitPolicy.Block
import com.childsafety.engine.family.LimitWarnings
import com.childsafety.engine.family.Limits
import com.childsafety.engine.family.Place
import com.childsafety.engine.family.SafetySignal
import com.childsafety.engine.family.ScanFrequency
import com.childsafety.engine.family.ScreenProtection
import com.childsafety.engine.family.Schedule
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.family.WeeklySummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class FamilyExtrasTest {

    private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int = 0): Long = Calendar.getInstance().apply {
        set(year, month, day, hour, minute, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    // 2026-11-23 is a Monday, 2026-11-28 a Saturday, 2026-11-29 a Sunday.
    private val monday10 = at(2026, Calendar.NOVEMBER, 23, 10)
    private val saturday10 = at(2026, Calendar.NOVEMBER, 28, 10)

    private val school = FamilyState(
        onboarded = true,
        limits = Limits(dailyLimitMinutes = 0, downtime = Schedule(21 * 60, 7 * 60, true), school = Schedule(8 * 60, 14 * 60, true))
    )

    @Test
    fun schoolTimeBlocksEntertainmentOnWeekdaysOnly() {
        assertEquals(Block.SCHOOL, LimitPolicy.decide(school, "game", AppCategory.GAME, 0, monday10))
        assertEquals(Block.NONE, LimitPolicy.decide(school, "maps", AppCategory.MAPS, 0, monday10))
        // An app without a category is not touched by school time.
        assertEquals(Block.NONE, LimitPolicy.decide(school, "x", null, 0, monday10))
        assertEquals(Block.NONE, LimitPolicy.decide(school, "game", AppCategory.GAME, 0, saturday10))
        assertEquals(Block.NONE, LimitPolicy.decide(school, "game", AppCategory.GAME, 0, at(2026, Calendar.NOVEMBER, 23, 15)))
        // Always-allowed wins, and off means off.
        assertEquals(Block.NONE, LimitPolicy.decide(school.copy(limits = school.limits.copy(alwaysAllowed = setOf("game"))), "game", AppCategory.GAME, 0, monday10))
        assertEquals(Block.NONE, LimitPolicy.decide(school.copy(limits = school.limits.copy(school = Schedule(8 * 60, 14 * 60, false))), "game", AppCategory.GAME, 0, monday10))
    }

    // --- Geofence ---

    private val home = Place("home", "Otthon", 47.4979, 19.0402, 150.0)
    private fun fix(lat: Double, lon: Double, acc: Double = 20.0) = ChildLocation(lat, lon, acc, 0.0, 0L)

    @Test
    fun enteringAndLeavingAPlaceWithAMargin() {
        val inside = Geofence.update(listOf(home), emptySet(), fix(47.4980, 19.0403))
        assertEquals(listOf(home), inside.entered)
        assertEquals(setOf("home"), inside.inside)
        // ~170 m away: past the radius but inside the exit margin, still inside.
        val edge = Geofence.update(listOf(home), inside.inside, fix(47.4979 + 0.00153, 19.0402))
        assertTrue(edge.left.isEmpty())
        assertEquals(setOf("home"), edge.inside)
        // ~400 m away: left.
        val away = Geofence.update(listOf(home), edge.inside, fix(47.5015, 19.0402))
        assertEquals(listOf(home), away.left)
        assertTrue(away.inside.isEmpty())
    }

    @Test
    fun inaccurateFixesChangeNothingAndRemovedPlacesAreForgotten() {
        val r = Geofence.update(listOf(home), setOf("home", "gone"), fix(48.0, 20.0, acc = 500.0))
        assertTrue(r.entered.isEmpty() && r.left.isEmpty())
        assertEquals(setOf("home"), r.inside)
        assertEquals(111_195.0, Geofence.distanceM(0.0, 0.0, 1.0, 0.0), 50.0)
    }

    // --- AgePreset ---

    @Test
    fun presetsSetLimitsAndProtection() {
        val l = AgePreset.AGE_6_9.applyTo(Limits())
        assertEquals(60, l.dailyLimitMinutes)
        assertTrue(l.downtime.enabled && l.school.enabled)
        assertTrue(AppCategory.SOCIAL in l.blockedCategories)
        val p = AgePreset.AGE_16_PLUS.applyTo(ScreenProtection(enabled = false, allApps = false, watchedApps = setOf("a")))
        assertTrue(p.enabled && p.allApps)
        assertEquals(ScanFrequency.BALANCED, p.frequency)
        // Younger children get the full scan rate.
        assertEquals(ScanFrequency.REALTIME, AgePreset.AGE_10_12.frequency)
    }

    // --- CoverageCounter ---

    @Test
    fun coverageCountsOnlyScreenOnTimeAndResetsDaily() {
        val c = CoverageCounter()
        assertNull(c.percent(1))
        repeat(15) { c.add(1, 4_000, running = true) }
        repeat(5) { c.add(1, 4_000, running = false) }
        assertEquals(75, c.percent(1))
        // A long gap (screen was off) counts at most MAX_STEP_MS.
        c.add(1, 3_600_000, running = false)
        assertEquals(54, c.percent(1))
        c.add(2, 4_000, running = true)
        assertNull(c.percent(2))
        assertNull(c.percent(1))
    }

    // --- LimitWarnings ---

    @Test
    fun warnsOnceAtTenAndAtFive() {
        assertNull(LimitWarnings.due(30, emptySet()))
        assertEquals(10, LimitWarnings.due(10, emptySet()))
        assertNull(LimitWarnings.due(9, setOf(10)))
        assertEquals(5, LimitWarnings.due(4, setOf(10)))
        // Jumped straight to 3 left: only the closer warning.
        assertEquals(5, LimitWarnings.due(3, emptySet()))
        assertNull(LimitWarnings.due(0, emptySet()))
        assertNull(LimitWarnings.due(null, emptySet()))
    }

    // --- WeeklySummary ---

    @Test
    fun weeklySummaryCountsTheLastSevenDays() {
        val now = at(2026, Calendar.NOVEMBER, 29, 19)
        val signals = listOf(
            SafetySignal(SignalCategory.EXPLICIT_IMAGE, Severity.MEDIUM, now - 3_600_000),
            SafetySignal(SignalCategory.EXPLICIT_IMAGE, Severity.MEDIUM, now - 2 * 86_400_000L),
            SafetySignal(SignalCategory.BULLYING, Severity.HIGH, now - 86_400_000L),
            SafetySignal(SignalCategory.BULLYING, Severity.HIGH, now - 9 * 86_400_000L)
        )
        val s = WeeklySummary.of(listOf(60, 90, 30, 0, 120, 45, 75), signals, now)
        assertEquals(420, s.totalMinutes)
        assertEquals(60, s.averageMinutes)
        assertEquals(2, s.coveredImages)
        assertEquals(mapOf(SignalCategory.BULLYING to 1), s.signals)
    }

    @Test
    fun weeklySummaryIsDueSundayEveningOncePerWeek() {
        val sunday19 = at(2026, Calendar.NOVEMBER, 29, 19)
        assertTrue(WeeklySummary.isDue(sunday19, 0))
        assertFalse(WeeklySummary.isDue(sunday19, WeeklySummary.weekKey(sunday19)))
        assertFalse(WeeklySummary.isDue(at(2026, Calendar.NOVEMBER, 29, 17), 0))
        assertFalse(WeeklySummary.isDue(saturday10, 0))
        assertEquals(WeeklySummary.weekKey(monday10), WeeklySummary.weekKey(sunday19))
    }
}
