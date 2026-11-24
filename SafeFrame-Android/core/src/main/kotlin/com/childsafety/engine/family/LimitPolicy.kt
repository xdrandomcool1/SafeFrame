package com.childsafety.engine.family

import java.util.Calendar

/** Pure decision logic for the limit guard; unit-tested in LimitPolicyTest. */
object LimitPolicy {

    enum class Block { NONE, PAUSE, DOWNTIME, DAILY_LIMIT, CATEGORY, SCHOOL }

    fun dayKey(millis: Long): Long {
        val c = Calendar.getInstance().apply { timeInMillis = millis }
        return c.get(Calendar.YEAR) * 1000L + c.get(Calendar.DAY_OF_YEAR)
    }

    fun minuteOfDay(millis: Long): Int {
        val c = Calendar.getInstance().apply { timeInMillis = millis }
        return c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
    }

    fun bonusToday(state: FamilyState, now: Long): Int =
        if (state.bonusDay == dayKey(now)) state.bonusMinutes else 0

    /** Minutes left today, or null when there is no daily limit. */
    fun minutesLeft(state: FamilyState, usedMinutes: Int, now: Long): Int? {
        val limit = state.limits.dailyLimitMinutes
        if (limit <= 0) return null
        return (limit + bonusToday(state, now) - usedMinutes).coerceAtLeast(0)
    }

    fun isDowntime(state: FamilyState, now: Long): Boolean {
        val schedule = state.limits.downtime
        if (schedule.contains(minuteOfDay(now))) return true
        // "Alvásidő" pressed early: active from the press until the scheduled end.
        if (state.bedtimeFrom > 0 && now >= state.bedtimeFrom && now - state.bedtimeFrom < 16 * 3_600_000L) {
            val end = schedule.endMinute
            val m = minuteOfDay(now)
            val pressedAt = minuteOfDay(state.bedtimeFrom)
            return if (pressedAt <= end) m in pressedAt until end else m >= pressedAt || m < end
        }
        return false
    }

    /** Weekday (Monday–Friday) inside the school schedule (2.6.0). */
    fun isSchoolTime(state: FamilyState, now: Long): Boolean {
        val c = Calendar.getInstance().apply { timeInMillis = now }
        val day = c.get(Calendar.DAY_OF_WEEK)
        if (day == Calendar.SATURDAY || day == Calendar.SUNDAY) return false
        return state.limits.school.contains(minuteOfDay(now))
    }

    fun decide(
        state: FamilyState,
        packageName: String,
        category: AppCategory?,
        usedMinutes: Int,
        now: Long
    ): Block {
        if (packageName in state.limits.alwaysAllowed) return Block.NONE
        if (state.pauseUntil > now) return Block.PAUSE
        if (isDowntime(state, now)) return Block.DOWNTIME
        if (category != null && category in state.limits.schoolBlocked && isSchoolTime(state, now)) return Block.SCHOOL
        if (category != null && category in state.limits.blockedCategories) return Block.CATEGORY
        val left = minutesLeft(state, usedMinutes, now)
        if (left != null && left <= 0) return Block.DAILY_LIMIT
        return Block.NONE
    }
}
