package com.childsafety.engine

import com.childsafety.engine.family.AppCategory
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.LimitPolicy.Block
import com.childsafety.engine.family.Limits
import com.childsafety.engine.family.Schedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class LimitPolicyTest {

    private fun at(hour: Int, minute: Int = 0): Long = Calendar.getInstance().apply {
        set(2026, Calendar.OCTOBER, 31, hour, minute, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private val base = FamilyState(
        onboarded = true,
        limits = Limits(
            dailyLimitMinutes = 60,
            downtime = Schedule(21 * 60, 7 * 60, enabled = true),
            alwaysAllowed = setOf("com.phone"),
            blockedCategories = setOf(AppCategory.GAME)
        )
    )

    @Test
    fun scheduleWrapsPastMidnight() {
        val s = Schedule(21 * 60, 7 * 60, enabled = true)
        assertTrue(s.contains(22 * 60))
        assertTrue(s.contains(6 * 60 + 59))
        assertFalse(s.contains(7 * 60))
        assertFalse(s.contains(12 * 60))
        assertFalse(s.copy(enabled = false).contains(22 * 60))
    }

    @Test
    fun dailyLimitWithBonus() {
        val noon = at(12)
        assertEquals(Block.NONE, LimitPolicy.decide(base, "com.video", null, 59, noon))
        assertEquals(Block.DAILY_LIMIT, LimitPolicy.decide(base, "com.video", null, 60, noon))
        val withBonus = base.copy(bonusMinutes = 15, bonusDay = LimitPolicy.dayKey(noon))
        assertEquals(Block.NONE, LimitPolicy.decide(withBonus, "com.video", null, 70, noon))
        assertEquals(5, LimitPolicy.minutesLeft(withBonus, 70, noon))
        // yesterday's bonus does not count
        val stale = base.copy(bonusMinutes = 15, bonusDay = LimitPolicy.dayKey(noon) - 1)
        assertEquals(Block.DAILY_LIMIT, LimitPolicy.decide(stale, "com.video", null, 70, noon))
    }

    @Test
    fun downtimePauseAndCategories() {
        assertEquals(Block.DOWNTIME, LimitPolicy.decide(base, "com.video", null, 0, at(22)))
        assertEquals(Block.CATEGORY, LimitPolicy.decide(base, "com.game", AppCategory.GAME, 0, at(12)))
        val paused = base.copy(pauseUntil = at(13))
        assertEquals(Block.PAUSE, LimitPolicy.decide(paused, "com.video", null, 0, at(12)))
    }

    @Test
    fun alwaysAllowedWinsEverything() {
        val paused = base.copy(pauseUntil = at(23))
        assertEquals(Block.NONE, LimitPolicy.decide(paused, "com.phone", null, 999, at(22)))
    }

    @Test
    fun earlyBedtimeRunsUntilScheduledEnd() {
        val early = base.copy(bedtimeFrom = at(19, 30))
        assertTrue(LimitPolicy.isDowntime(early, at(20)))
        assertTrue(LimitPolicy.isDowntime(early, at(23)))
        assertFalse(LimitPolicy.isDowntime(early, at(19)))
    }

    @Test
    fun noLimitMeansNoDailyBlock() {
        val unlimited = base.copy(limits = base.limits.copy(dailyLimitMinutes = 0))
        assertEquals(null, LimitPolicy.minutesLeft(unlimited, 500, at(12)))
        assertEquals(Block.NONE, LimitPolicy.decide(unlimited, "com.video", null, 500, at(12)))
    }
}
