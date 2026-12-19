package com.childsafety.engine.family

import java.util.Calendar

/**
 * 3.7.6: pure decision logic behind the child's home-screen widgets ("Jó napok" streak, rest-time
 * countdown, time-left colours) and the two-step heads-up before the limit and the downtime.
 * Unit-tested in ChildWidgetRulesTest; the widgets and the guard service only render the answers.
 */

/** One day's dot on the streak widget. */
enum class DayMark {
    /** The day stayed within its limit (today: within it so far). */
    KEPT,
    /** The day went over its limit. */
    OVER,
    /** No limit that day, or no usage data: drawn as an outlined dot, never as a failure. */
    UNKNOWN
}

/**
 * The streak widget's model. [days] is [LimitPolicy.streak] (the same definition as the child's
 * home screen), or null when there is no usage data at all, so the widget never shows a made-up 0.
 * [marks] holds 7 entries, oldest first, the last one today.
 */
data class StreakSummary(val days: Int?, val marks: List<DayMark>, val hasLimit: Boolean) {

    /** Which kind line the widget shows; never shaming on 0. */
    enum class Line { NO_DATA, NO_LIMIT, FRESH_START, ONE_DAY, DAYS }

    val line: Line
        get() = when {
            days == null -> Line.NO_DATA
            !hasLimit -> Line.NO_LIMIT
            days == 0 -> Line.FRESH_START
            days == 1 -> Line.ONE_DAY
            else -> Line.DAYS
        }
}

object StreakDays {
    const val DOTS = 7

    /**
     * [week] is minutes per day, oldest first, the last entry today (UsageRepository.week), or
     * empty without usage access. A past day is judged by [LimitPolicy.dailyLimitFor] exactly as
     * [LimitPolicy.streak] does; today by [LimitPolicy.limitToday] (granted extra minutes count).
     */
    fun of(state: FamilyState, week: List<Int>, now: Long): StreakSummary {
        val hasLimit = state.limits.dailyLimitMinutes > 0 ||
            (state.limits.weekendLimitMinutes != Limits.SAME_AS_WEEKDAY && state.limits.weekendLimitMinutes > 0)
        if (week.isEmpty()) return StreakSummary(null, List(DOTS) { DayMark.UNKNOWN }, hasLimit)
        val marks = ArrayList<DayMark>(DOTS)
        val day = Calendar.getInstance().apply { timeInMillis = now }
        // Newest first while walking back by calendar days (DST-safe, as in LimitPolicy.streak).
        for (back in 0 until DOTS) {
            val index = week.size - 1 - back
            if (back > 0) day.add(Calendar.DAY_OF_YEAR, -1)
            if (index < 0) { marks.add(DayMark.UNKNOWN); continue }
            val minutes = week[index]
            val limit = if (back == 0) LimitPolicy.limitToday(state, now) else LimitPolicy.dailyLimitFor(state.limits, day.timeInMillis)
            marks.add(
                when {
                    limit <= 0 -> DayMark.UNKNOWN
                    minutes > limit -> DayMark.OVER
                    else -> DayMark.KEPT
                }
            )
        }
        marks.reverse()
        return StreakSummary(LimitPolicy.streak(state.limits, week, now), marks, hasLimit)
    }
}

/** The time-left colour on the child's widget: sage, then sand/amber under 15, terracotta under 5. */
enum class TimeLeftTone {
    NORMAL, LOW, CRITICAL;

    companion object {
        const val LOW_UNDER = 15
        const val CRITICAL_UNDER = 5

        /** [minutesLeft] null (no limit) is always [NORMAL]. */
        fun of(minutesLeft: Int?): TimeLeftTone = when {
            minutesLeft == null -> NORMAL
            minutesLeft < CRITICAL_UNDER -> CRITICAL
            minutesLeft < LOW_UNDER -> LOW
            else -> NORMAL
        }
    }
}

/** The rest-time (downtime / bedtime) countdown widget's model. */
data class BedtimeView(
    val kind: Kind,
    /** Minutes until the downtime starts ([Kind.SOON]), else null. */
    val minutesUntil: Int?,
    /** Minute of day the downtime starts ([Kind.SOON], [Kind.LATER]) or ends ([Kind.ACTIVE]). */
    val clockMinute: Int?,
    val tone: TimeLeftTone,
    /**
     * When the widget should be redrawn next, epoch millis (an inexact, non-waking alarm): every
     * minute boundary only while the countdown runs (60 minutes or less before), otherwise once at
     * the next change of what it shows (60 minutes before, the end of the rest time, midnight).
     */
    val nextRefreshAt: Long
) {
    enum class Kind {
        /** No rest time today (none set, or a free weekend night). */
        NONE_TODAY,
        /** Today's rest time is over already. */
        DONE_TODAY,
        /** More than [BedtimeCountdown.COUNTDOWN_FROM] minutes away: shows the start time. */
        LATER,
        /** Counting down: "Pihenőidőig 45 perc". */
        SOON,
        /** Rest time now, until [clockMinute]. */
        ACTIVE
    }
}

object BedtimeCountdown {
    /** The countdown (and the once-a-minute refresh) starts this many minutes before. */
    const val COUNTDOWN_FROM = 60

    fun of(state: FamilyState, now: Long): BedtimeView {
        val schedule = state.limits.downtime
        if (LimitPolicy.isDowntime(state, now)) {
            val end = LimitPolicy.unlockAt(state, LimitPolicy.Block.DOWNTIME, now) ?: nextMidnight(now)
            return BedtimeView(BedtimeView.Kind.ACTIVE, null, schedule.endMinute, TimeLeftTone.NORMAL, end + 1_000L)
        }
        val until = LimitPolicy.minutesUntilDowntime(state, now)
        if (until == null) {
            val configured = schedule.enabled && schedule.startMinute != schedule.endMinute
            val doneToday = configured && LimitPolicy.minuteOfDay(now) >= schedule.startMinute &&
                (state.limits.downtimeWeekends || !isWeekendEve(now))
            val kind = if (doneToday) BedtimeView.Kind.DONE_TODAY else BedtimeView.Kind.NONE_TODAY
            return BedtimeView(kind, null, null, TimeLeftTone.NORMAL, nextMidnight(now) + 5_000L)
        }
        if (until > COUNTDOWN_FROM) {
            val countdownStart = startOfMinute(now) + (until - COUNTDOWN_FROM) * 60_000L
            return BedtimeView(BedtimeView.Kind.LATER, until, schedule.startMinute, TimeLeftTone.NORMAL, countdownStart)
        }
        return BedtimeView(BedtimeView.Kind.SOON, until, schedule.startMinute, TimeLeftTone.of(until), startOfMinute(now) + 60_000L)
    }

    private fun startOfMinute(now: Long): Long = now - Math.floorMod(now, 60_000L)

    private fun nextMidnight(now: Long): Long = Calendar.getInstance().apply {
        timeInMillis = now
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        add(Calendar.DAY_OF_YEAR, 1)
    }.timeInMillis

    private fun isWeekendEve(millis: Long): Boolean {
        val d = Calendar.getInstance().apply { timeInMillis = millis }.get(Calendar.DAY_OF_WEEK)
        return d == Calendar.FRIDAY || d == Calendar.SATURDAY
    }
}

/** The two heads-up steps before the daily limit and before the downtime. */
enum class WarnStep(val minutes: Int, val quiet: Boolean, val bit: Int) {
    /** 10 minutes before: a quiet, low-importance notice. */
    EARLY(10, quiet = true, bit = 1),
    /** 2 minutes before: the heads-up on the existing warnings channel. */
    FINAL(2, quiet = false, bit = 2)
}

object WarnSteps {
    /**
     * The step to show now, or null. [left] is the minutes left (limit) or until the downtime;
     * [shown] holds today's steps already shown. Only the closest step the time is at or under
     * counts, so jumping from 12 to 1 minute shows the 2-minute notice alone.
     */
    fun due(left: Int?, shown: Set<WarnStep>): WarnStep? {
        val l = left ?: return null
        if (l <= 0) return null
        val step = when {
            l <= WarnStep.FINAL.minutes -> WarnStep.FINAL
            l <= WarnStep.EARLY.minutes -> WarnStep.EARLY
            else -> return null
        }
        return if (step in shown) null else step
    }

    /** Every step [left] is already at or under: a later step implies the earlier one is done. */
    fun covered(left: Int): Set<WarnStep> = WarnStep.entries.filter { left <= it.minutes }.toSet()

    fun encode(steps: Set<WarnStep>): Int = steps.fold(0) { acc, s -> acc or s.bit }

    fun decode(mask: Int): Set<WarnStep> = WarnStep.entries.filter { mask and it.bit != 0 }.toSet()
}

/**
 * What the guard has already shown today (persisted in prefs, so a service restart cannot repeat a
 * step). [forDay] starts a fresh ledger on a new day.
 */
data class WarnLedger(
    val day: Long = 0L,
    val limit: Set<WarnStep> = emptySet(),
    val downtime: Set<WarnStep> = emptySet(),
    val school: Boolean = false
) {
    fun forDay(today: Long): WarnLedger = if (day == today) this else WarnLedger(day = today)
}
