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

    /** Saturday or Sunday at [millis]. */
    fun isWeekend(millis: Long): Boolean {
        val d = Calendar.getInstance().apply { timeInMillis = millis }.get(Calendar.DAY_OF_WEEK)
        return d == Calendar.SATURDAY || d == Calendar.SUNDAY
    }

    /** Friday or Saturday at [millis]: the evening before a weekend day. */
    private fun isWeekendEve(millis: Long): Boolean {
        val d = Calendar.getInstance().apply { timeInMillis = millis }.get(Calendar.DAY_OF_WEEK)
        return d == Calendar.FRIDAY || d == Calendar.SATURDAY
    }

    /** The day's limit in minutes (0 = none): the weekend one on Saturday and Sunday when it is set (2.7.0). */
    fun dailyLimitFor(limits: Limits, now: Long): Int {
        val weekend = limits.weekendLimitMinutes
        return if (weekend != Limits.SAME_AS_WEEKDAY && isWeekend(now)) weekend.coerceIn(0, Limits.MAX_LIMIT_MINUTES)
        else limits.dailyLimitMinutes
    }

    fun bonusToday(state: FamilyState, now: Long): Int =
        if (state.bonusDay == dayKey(now)) state.bonusMinutes else 0

    /** Today's limit including granted extra minutes; 0 when there is no limit. */
    fun limitToday(state: FamilyState, now: Long): Int {
        val limit = dailyLimitFor(state.limits, now)
        return if (limit <= 0) 0 else limit + bonusToday(state, now)
    }

    /** Minutes left today, or null when there is no daily limit. */
    fun minutesLeft(state: FamilyState, usedMinutes: Int, now: Long): Int? {
        val limit = dailyLimitFor(state.limits, now)
        if (limit <= 0) return null
        return (limit + bonusToday(state, now) - usedMinutes).coerceAtLeast(0)
    }

    /**
     * Whether the schedule covers [now]. With [Limits.downtimeWeekends] off, the nights that start
     * on Friday and Saturday evening are free: the evening part belongs to today, the morning part
     * of a schedule that wraps past midnight to yesterday.
     */
    private fun scheduleCovers(limits: Limits, now: Long): Boolean {
        val schedule = limits.downtime
        val m = minuteOfDay(now)
        if (!schedule.contains(m)) return false
        if (limits.downtimeWeekends) return true
        val wraps = schedule.startMinute > schedule.endMinute
        val startedYesterday = wraps && m < schedule.endMinute
        val nightStart = if (startedYesterday) now - 24 * 3_600_000L else now
        return !isWeekendEve(nightStart)
    }

    fun isDowntime(state: FamilyState, now: Long): Boolean {
        val schedule = state.limits.downtime
        if (scheduleCovers(state.limits, now)) return true
        // "Alvásidő" pressed early: active from the press until the scheduled end.
        if (state.bedtimeFrom > 0 && now >= state.bedtimeFrom && now - state.bedtimeFrom < 16 * 3_600_000L) {
            val end = schedule.endMinute
            val m = minuteOfDay(now)
            val pressedAt = minuteOfDay(state.bedtimeFrom)
            return if (pressedAt <= end) m in pressedAt until end else m >= pressedAt || m < end
        }
        return false
    }

    /**
     * 2.10.1 (from the family line): weekday (Monday–Friday) inside the enabled school window.
     * Saturday and Sunday are never school time, whatever the schedule says, so a phone left with
     * school time on stays usable at the weekend.
     */
    fun isSchoolTime(limits: Limits, now: Long): Boolean =
        !isWeekend(now) && limits.school.contains(minuteOfDay(now))

    /**
     * 2.10.1: whether school time pauses [category] at [now]. Only the categories the parent picked
     * are paused, and an app without a category is never touched. It is an extra rule on top of
     * the daily limit and the downtime: it never shortens either of them.
     */
    fun schoolBlocks(limits: Limits, category: AppCategory?, now: Long): Boolean =
        category != null && category in limits.schoolBlocked && isSchoolTime(limits, now)

    /**
     * 2.10.1: minutes until today's school time starts (the child's 10-minute notice), or null
     * when it is off, already running, at the weekend or not today.
     */
    fun minutesUntilSchool(limits: Limits, now: Long): Int? {
        val schedule = limits.school
        if (!schedule.enabled || schedule.startMinute == schedule.endMinute) return null
        if (isWeekend(now) || isSchoolTime(limits, now)) return null
        val m = minuteOfDay(now)
        if (m >= schedule.startMinute) return null
        return schedule.startMinute - m
    }

    /**
     * Minutes until today's downtime starts (2.7.0, the child's countdown and the 10-minute
     * notice), or null when it is off, already running or not today.
     */
    fun minutesUntilDowntime(state: FamilyState, now: Long): Int? {
        val schedule = state.limits.downtime
        if (!schedule.enabled || schedule.startMinute == schedule.endMinute || isDowntime(state, now)) return null
        val m = minuteOfDay(now)
        if (m >= schedule.startMinute) return null
        if (!state.limits.downtimeWeekends && isWeekendEve(now)) return null
        return schedule.startMinute - m
    }

    /**
     * When the block ends, in epoch millis (2.7.0, shown on the block screen), or null when it
     * does not end by itself (a blocked category).
     */
    fun unlockAt(state: FamilyState, block: Block, now: Long): Long? {
        fun atMinute(minute: Int, nextDay: Boolean): Long = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, minute / 60); set(Calendar.MINUTE, minute % 60)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            if (nextDay) add(Calendar.DAY_OF_YEAR, 1)
        }.timeInMillis
        return when (block) {
            Block.PAUSE -> state.pauseUntil.takeIf { it > now }
            Block.DOWNTIME -> {
                val end = state.limits.downtime.endMinute
                atMinute(end, nextDay = minuteOfDay(now) >= end)
            }
            Block.DAILY_LIMIT -> atMinute(0, nextDay = true)
            Block.SCHOOL -> atMinute(state.limits.school.endMinute, nextDay = minuteOfDay(now) >= state.limits.school.endMinute)
            Block.CATEGORY, Block.NONE -> null
        }
    }

    /**
     * Days in a row before today that stayed within the limit (2.7.0, the child's streak). [week]
     * is minutes per day, oldest first, the last entry today. Days without a limit or without data
     * (an empty week) end the streak.
     */
    fun streak(limits: Limits, week: List<Int>, now: Long): Int {
        var count = 0
        val day = Calendar.getInstance().apply { timeInMillis = now }
        for (back in 1 until week.size) {
            val minutes = week[week.size - 1 - back]
            // Calendar days, not 24-hour steps: on the 25-hour DST day, now - back*24h can
            // land on the same calendar date twice and judge a day by the wrong day's limit.
            day.add(Calendar.DAY_OF_YEAR, -1)
            val limit = dailyLimitFor(limits, day.timeInMillis)
            if (limit <= 0 || minutes > limit) break
            count++
        }
        return count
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
        // 2.10.1: school time sits after the downtime (a whole-phone pause names the truer reason)
        // and before the blocked categories, so the child sees "iskolaidő" rather than a category.
        if (schoolBlocks(state.limits, category, now)) return Block.SCHOOL
        if (category != null && category in state.limits.blockedCategories) return Block.CATEGORY
        val left = minutesLeft(state, usedMinutes, now)
        if (left != null && left <= 0) return Block.DAILY_LIMIT
        return Block.NONE
    }
}
