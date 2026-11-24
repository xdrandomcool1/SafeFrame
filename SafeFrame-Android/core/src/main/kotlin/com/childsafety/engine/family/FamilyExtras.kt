package com.childsafety.engine.family

import java.util.Calendar
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Arrive / leave notices for the parent's saved places (2.6.0), worked out on the parent's phone
 * from the positions the child's phone already shares. Nothing about places leaves the parent's
 * phone. Leaving needs the child to be [EXIT_MARGIN_M] (or the fix's accuracy, whichever is larger)
 * beyond the radius, so a fix wobbling on the edge does not notify in and out; a fix less accurate
 * than [MAX_ACCURACY_M] changes nothing.
 */
object Geofence {
    const val DEFAULT_RADIUS_M = 150.0
    const val EXIT_MARGIN_M = 40.0
    const val MAX_ACCURACY_M = 150.0
    private const val EARTH_M = 6_371_000.0

    data class Result(val entered: List<Place>, val left: List<Place>, val inside: Set<String>)

    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = p2 - p1
        val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * EARTH_M * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    fun update(places: List<Place>, insideBefore: Set<String>, l: ChildLocation): Result {
        if (!l.isValid || l.accuracy > MAX_ACCURACY_M) return Result(emptyList(), emptyList(), insideBefore.filter { id -> places.any { it.id == id } }.toSet())
        val entered = ArrayList<Place>()
        val left = ArrayList<Place>()
        val inside = HashSet<String>()
        for (p in places) {
            val d = distanceM(p.latitude, p.longitude, l.latitude, l.longitude)
            val was = p.id in insideBefore
            val now = if (was) d <= p.radiusM + max(EXIT_MARGIN_M, l.accuracy) else d <= p.radiusM
            if (now) inside.add(p.id)
            if (now && !was) entered.add(p)
            if (!now && was) left.add(p)
        }
        return Result(entered, left, inside)
    }
}

/**
 * Starting points by age (2.6.0): one tap sets the daily limit, bedtime, school time and the AI
 * protection. Everything stays editable afterwards; nothing here is enforced as a minimum.
 */
enum class AgePreset(val dailyMinutes: Int, val bedtimeStart: Int, val bedtimeEnd: Int, val blocked: Set<AppCategory>, val frequency: ScanFrequency) {
    AGE_6_9(60, 19 * 60 + 30, 7 * 60, setOf(AppCategory.SOCIAL), ScanFrequency.REALTIME),
    AGE_10_12(90, 20 * 60 + 30, 7 * 60, emptySet(), ScanFrequency.REALTIME),
    AGE_13_15(120, 21 * 60 + 30, 6 * 60 + 30, emptySet(), ScanFrequency.REALTIME),
    AGE_16_PLUS(180, 22 * 60 + 30, 6 * 60 + 30, emptySet(), ScanFrequency.BALANCED);

    fun applyTo(limits: Limits): Limits = limits.copy(
        dailyLimitMinutes = dailyMinutes,
        downtime = Schedule(bedtimeStart, bedtimeEnd, enabled = true),
        blockedCategories = blocked,
        school = limits.school.copy(enabled = true)
    )

    fun applyTo(p: ScreenProtection): ScreenProtection = p.copy(enabled = true, allApps = true, frequency = frequency)
}

/**
 * How much of today's screen-on time the AI protection actually ran (2.6.0), for the parent's
 * "Védelem ma: 97%". Fed by the child's limit guard every few seconds while the screen is on.
 */
class CoverageCounter(var day: Long = 0L, var screenOnMs: Long = 0L, var protectedMs: Long = 0L) {
    fun add(dayKey: Long, elapsedMs: Long, running: Boolean) {
        if (dayKey != day) { day = dayKey; screenOnMs = 0L; protectedMs = 0L }
        val e = elapsedMs.coerceIn(0L, MAX_STEP_MS)
        screenOnMs += e
        if (running) protectedMs += e
    }

    /** 0..100, or null before a minute of screen-on time today. */
    fun percent(dayKey: Long): Int? {
        if (dayKey != day || screenOnMs < 60_000L) return null
        return ((protectedMs * 100) / screenOnMs).toInt().coerceIn(0, 100)
    }

    companion object {
        /** One step never counts more than this (the guard sleeps while the screen is off). */
        const val MAX_STEP_MS = 30_000L
    }
}

/** "Még 10 perc" / "Még 5 perc" on the child's phone before the daily limit (2.6.0). */
object LimitWarnings {
    val THRESHOLDS = intArrayOf(10, 5)

    /** The threshold to warn about now, or null. [warned] holds the ones already shown today. */
    fun due(minutesLeft: Int?, warned: Set<Int>): Int? {
        val left = minutesLeft ?: return null
        if (left <= 0) return null
        var pick: Int? = null
        for (t in THRESHOLDS) if (left <= t && t !in warned) pick = t
        return pick
    }
}

/**
 * The parent's weekly summary (2.6.0): from the minutes the child's phone sends with its heartbeat
 * and the signals already on the parent's phone. Category and count only, like everything else.
 */
data class WeeklySummary(
    val totalMinutes: Int,
    val days: Int,
    val averageMinutes: Int,
    val signals: Map<SignalCategory, Int>,
    val coveredImages: Int
) {
    companion object {
        private const val WEEK_MS = 7 * 24 * 3_600_000L

        fun of(week: List<Int>, signals: List<SafetySignal>, now: Long): WeeklySummary {
            val days = week.size
            val total = week.sum()
            val recent = signals.filter { now - it.atMillis in 0 until WEEK_MS }
            val counts = recent.groupingBy { it.category }.eachCount()
            return WeeklySummary(
                totalMinutes = total,
                days = days,
                averageMinutes = if (days > 0) total / days else 0,
                signals = counts.filterKeys { it != SignalCategory.EXPLICIT_IMAGE },
                coveredImages = counts[SignalCategory.EXPLICIT_IMAGE] ?: 0
            )
        }

        /** ISO-ish week key (year * 100 + week of year) of [now]. */
        fun weekKey(now: Long): Int {
            val c = Calendar.getInstance().apply { firstDayOfWeek = Calendar.MONDAY; minimalDaysInFirstWeek = 4; timeInMillis = now }
            return c.get(Calendar.YEAR) * 100 + c.get(Calendar.WEEK_OF_YEAR)
        }

        /** Sunday from 18:00, once per week ([lastShownWeek] = the week key it was last shown). */
        fun isDue(now: Long, lastShownWeek: Int): Boolean {
            val c = Calendar.getInstance().apply { timeInMillis = now }
            return c.get(Calendar.DAY_OF_WEEK) == Calendar.SUNDAY && c.get(Calendar.HOUR_OF_DAY) >= 18 && weekKey(now) != lastShownWeek
        }
    }
}
