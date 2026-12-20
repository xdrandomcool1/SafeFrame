package com.childsafety.engine.family

import java.util.Calendar

/**
 * 4.0 foundations: unified family routines (school, sleep, homework, travel, weekend, custom).
 *
 * Pure Kotlin (no Android imports), mirrored by SafeFrameParentKit `FamilyRoutines.swift`.
 * NOT yet wired to any UI, wire message or the limit guard — foundations only; see
 * docs/FAMILY_4_ROUTINES.md for what remains unintegrated.
 *
 * Design rules:
 * - A routine is a named time window on selected days of the week. The window may wrap past
 *   midnight (sleep 21:00 → 07:00), like [Schedule] but without the limits system's [Schedule.enabled]
 *   flag: a routine that exists in the list is active on its days.
 * - Each child selects routines independently (per-child selection); one child's routine never
 *   leaks into another child's state.
 * - The parent's edit is explicit: a routine the parent just changed is PENDING until the child's
 *   phone confirms the revision. The parent never silently adopts the child's reported values over
 *   a pending edit (same honesty rule as [ApplyState] in PendingRemoteSettingsTracker.kt).
 */

/** What a routine is for. The first five are the unified profiles; CUSTOM is parent-named. */
enum class RoutineKind { SCHOOL, SLEEP, HOMEWORK, TRAVEL, WEEKEND, CUSTOM }

/** Days of the week a routine applies to. */
enum class RoutineDay { MON, TUE, WED, THU, FRI, SAT, SUN;

    companion object {
        val WEEKDAYS: Set<RoutineDay> = setOf(MON, TUE, WED, THU, FRI)
        val WEEKEND: Set<RoutineDay> = setOf(SAT, SUN)
        val ALL: Set<RoutineDay> = entries.toSet()

        /** The [RoutineDay] of [millis] in the default timezone. */
        fun of(millis: Long): RoutineDay {
            val c = Calendar.getInstance().apply { timeInMillis = millis }
            return when (c.get(Calendar.DAY_OF_WEEK)) {
                Calendar.MONDAY -> MON
                Calendar.TUESDAY -> TUE
                Calendar.WEDNESDAY -> WED
                Calendar.THURSDAY -> THU
                Calendar.FRIDAY -> FRI
                Calendar.SATURDAY -> SAT
                else -> SUN
            }
        }
    }
}

/**
 * A daily time window in minutes after midnight. May wrap past midnight (21:00 → 07:00):
 * [contains] is true for minutes >= start OR < end in that case. start == end means empty
 * (never active), like [Schedule].
 */
data class RoutineWindow(val startMinute: Int, val endMinute: Int) {
    init {
        require(startMinute in 0 until MINUTES_PER_DAY) { "startMinute out of range: $startMinute" }
        require(endMinute in 0 until MINUTES_PER_DAY) { "endMinute out of range: $endMinute" }
    }

    fun contains(minuteOfDay: Int): Boolean {
        if (startMinute == endMinute) return false
        return if (startMinute < endMinute) minuteOfDay in startMinute until endMinute
        else minuteOfDay >= startMinute || minuteOfDay < endMinute
    }

    /** True when the window crosses midnight (the end is on the next calendar day). */
    val wrapsMidnight: Boolean get() = startMinute > endMinute

    companion object {
        const val MINUTES_PER_DAY = 24 * 60
    }
}

/**
 * One named routine. [revision] is the parent's edit time; the child's phone keeps the newest
 * revision only, like [ChildSettings.revision]. [name] is cleaned by [FamilyRoutines.cleanName].
 */
data class FamilyRoutine(
    val id: String,
    val kind: RoutineKind,
    val name: String,
    val window: RoutineWindow,
    val days: Set<RoutineDay>,
    val revision: Long = 0L
) {
    /** Whether this routine covers [minuteOfDay] on [day]. */
    fun isActiveAt(minuteOfDay: Int, day: RoutineDay): Boolean =
        day in days && window.contains(minuteOfDay)

    /** Same values, ignoring the revision (for change detection). */
    fun sameValues(o: FamilyRoutine): Boolean =
        id == o.id && kind == o.kind && name == o.name && window == o.window && days == o.days
}

/**
 * How the parent's screen shows one child's routine assignment. Mirrors the honesty model of
 * [ApplyState]: the parent never shows a pending edit as applied, and never adopts the child's
 * reported values over its own pending edit.
 */
enum class RoutineApplyState {
    /** The child's phone reported this revision or a newer one. */
    ACTIVE,
    /** Sent, the child's phone has not confirmed it yet (offline, asleep, or not synced). */
    PENDING,
    /** The child's app does not report revisions: sent, cannot be confirmed. */
    UNCONFIRMED;

    companion object {
        /**
         * [sentRevision]: this parent phone's last edit (0 = never sent). [appliedRevision]: what
         * the child reported, null when the child does not report ([childReports] false).
         */
        fun of(sentRevision: Long, appliedRevision: Long?, childReports: Boolean): RoutineApplyState = when {
            sentRevision <= 0L -> ACTIVE
            !childReports || appliedRevision == null -> UNCONFIRMED
            appliedRevision >= sentRevision -> ACTIVE
            else -> PENDING
        }
    }
}

/**
 * One child's selection of a routine, with its explicit apply state. [childId] scopes the
 * selection to one child; routines are never shared implicitly between children.
 */
data class ChildRoutineSelection(
    val childId: String,
    val routine: FamilyRoutine,
    val state: RoutineApplyState,
    /** The revision this parent phone last sent for this child. */
    val sentRevision: Long = 0L,
    /** What the child's phone reported as applied; null = not reported (older app). */
    val appliedRevision: Long? = null
)

/** Pure rules for family routines, shared by both roles (mirrored in SafeFrameParentKit). */
object FamilyRoutines {
    /** At most this many user-perceived characters in a routine name. */
    const val MAX_NAME_CHARS = 40
    /** At most this many routines selected per child. */
    const val MAX_ROUTINES_PER_CHILD = 8
    /** At most this many characters in a routine id. */
    const val MAX_ID_CHARS = 64

    /**
     * Control characters and line breaks become spaces, runs of spaces one space, trimmed, then
     * cut to [MAX_NAME_CHARS]. Blank → null, so an empty name is never stored or shown.
     */
    fun cleanName(raw: String?): String? {
        if (raw == null) return null
        val flat = buildString(raw.length) { raw.forEach { append(if (it.isISOControl()) ' ' else it) } }
        val collapsed = Regex("\\s+").replace(flat, " ").trim()
        if (collapsed.isEmpty()) return null
        return collapsed.take(MAX_NAME_CHARS).trimEnd().ifEmpty { null }
    }

    /** A cleaned routine id: non-blank, at most [MAX_ID_CHARS], no control characters. Null when invalid. */
    fun cleanId(raw: String?): String? {
        if (raw == null) return null
        val flat = raw.filter { !it.isISOControl() }.trim()
        if (flat.isEmpty() || flat.length > MAX_ID_CHARS) return null
        return flat
    }

    /**
     * Validates a routine: id and name clean, at least one day selected, window not empty
     * (start != end). Returns the cleaned routine or null when invalid.
     */
    fun validate(routine: FamilyRoutine): FamilyRoutine? {
        val id = cleanId(routine.id) ?: return null
        val name = cleanName(routine.name) ?: return null
        if (routine.days.isEmpty()) return null
        if (routine.window.startMinute == routine.window.endMinute) return null
        return routine.copy(id = id, name = name)
    }

    /**
     * All routines active at [minuteOfDay] on [day], in list order. A routine whose window wraps
     * midnight is active in its evening part on the start day and in its morning part on the next
     * day (when that next day is also in [FamilyRoutine.days]).
     */
    fun activeAt(routines: List<FamilyRoutine>, minuteOfDay: Int, day: RoutineDay): List<FamilyRoutine> =
        routines.filter { it.isActiveAt(minuteOfDay, day) }

    /**
     * All routines active at [now] (epoch millis), resolving the day and minute of day from the
     * default timezone. For a wrapping window the morning part belongs to the previous day's
     * routine only when that previous day is in the routine's [FamilyRoutine.days].
     */
    fun activeNow(routines: List<FamilyRoutine>, now: Long): List<FamilyRoutine> {
        val c = Calendar.getInstance().apply { timeInMillis = now }
        val minute = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
        val today = RoutineDay.of(now)
        // Calendar days, not a 24-hour step: on the 25-hour DST day now - 24h can land on the
        // same calendar date (same rule as LimitPolicy.streak).
        val yesterday = RoutineDay.of(Calendar.getInstance().apply {
            timeInMillis = now
            add(Calendar.DAY_OF_YEAR, -1)
        }.timeInMillis)
        return routines.filter { r ->
            if (r.window.wrapsMidnight && minute < r.window.endMinute) {
                // Morning part of a wrapping window: belongs to yesterday's instance.
                yesterday in r.days && r.window.contains(minute)
            } else {
                today in r.days && r.window.contains(minute)
            }
        }
    }

    /**
     * Minutes until the next start or end of [routine] from [minuteOfDay] on [day], or null when
     * the routine has no days selected or an empty window. Used for "starts in 10 minutes" and
     * "ends in 10 minutes" notices.
     *
     * Walks yesterday plus the next 8 days so that every weekday is visited, including today's
     * weekday next week (a Monday-only routine asked on Monday evening starts next Monday).
     * Yesterday matters for a wrapping window whose morning part is still running (sleep
     * Friday 21:00 → 07:00 asked on Saturday 06:00 ends at 07:00 today, in 60 minutes).
     * Only strictly future transitions count (candidate > 0).
     */
    fun minutesUntilNextTransition(routine: FamilyRoutine, minuteOfDay: Int, day: RoutineDay): Int? {
        if (routine.days.isEmpty()) return null
        val w = routine.window
        if (w.startMinute == w.endMinute) return null
        var best: Int? = null
        fun consider(candidate: Int) {
            if (candidate <= 0) return
            val b = best
            if (b == null || candidate < b) best = candidate
        }
        var d = RoutineDay.entries[(day.ordinal + 6) % 7] // yesterday
        for (dayOffset in -1..7) {
            if (d in routine.days) {
                // Start of the instance beginning on this day.
                consider(dayOffset * RoutineWindow.MINUTES_PER_DAY + w.startMinute - minuteOfDay)
                // End: next morning for a wrapping window, same day otherwise.
                val endAbs = if (w.wrapsMidnight) (dayOffset + 1) * RoutineWindow.MINUTES_PER_DAY + w.endMinute
                else dayOffset * RoutineWindow.MINUTES_PER_DAY + w.endMinute
                consider(endAbs - minuteOfDay)
            }
            d = RoutineDay.entries[(d.ordinal + 1) % 7]
        }
        return best
    }

    /**
     * Per-child selection: the routines active for [childId] at [now], from a map of child id to
     * that child's routine list. Children are fully independent; an absent child yields an empty
     * list, never another child's routines.
     */
    fun activeForChild(
        selections: Map<String, List<FamilyRoutine>>,
        childId: String,
        now: Long
    ): List<FamilyRoutine> = activeNow(selections[childId] ?: emptyList(), now)

    /**
     * Whether the parent may replace its displayed routine values with the child's reported ones.
     * Never true while this parent has a pending edit ([pendingSentRevision] > the child's applied
     * revision): the parent's intent wins until the child confirms, same rule as the remote
     * settings tracker (AGENTS.md rule 10).
     */
    fun mayAdoptChildValues(
        pendingSentRevision: Long,
        childAppliedRevision: Long?,
        childReports: Boolean
    ): Boolean {
        if (!childReports || childAppliedRevision == null) return false
        if (pendingSentRevision <= 0L) return true
        return childAppliedRevision >= pendingSentRevision
    }

    /**
     * Adds or replaces a routine in a child's list (matched by id), enforcing
     * [MAX_ROUTINES_PER_CHILD]. Returns null when the routine is invalid or the list is full and
     * the id is new. The revision is set by the caller (the parent's edit time).
     */
    fun upsert(existing: List<FamilyRoutine>, routine: FamilyRoutine): List<FamilyRoutine>? {
        val clean = validate(routine) ?: return null
        val idx = existing.indexOfFirst { it.id == clean.id }
        if (idx >= 0) return existing.toMutableList().apply { set(idx, clean) }
        if (existing.size >= MAX_ROUTINES_PER_CHILD) return null
        return existing + clean
    }

    /** Removes the routine with [id] from a child's list. No-op when absent. */
    fun remove(existing: List<FamilyRoutine>, id: String): List<FamilyRoutine> =
        existing.filterNot { it.id == id }
}
