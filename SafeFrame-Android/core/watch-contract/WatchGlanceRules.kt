package com.childsafety.engine.core.watch

import java.util.Calendar
import java.util.TimeZone

/**
 * 3.7.6: what the watch's tile and complication show, decided here so it is unit-tested (the wear
 * module has no tests). Rule: a number the phone does not know, or one from an earlier day, is null
 * and shown as "–" / no data, never as 0.
 */
data class WatchGlance(
    val kind: Kind,
    /** [Kind.LEFT]: minutes left. [Kind.USED]: minutes used. [Kind.TIME_REQUEST]: minutes asked for. Else null. */
    val minutes: Int?,
    /** Share of the daily limit for the ring, 0..1; null = no limit, or not known. */
    val progress: Float?,
    val protection: WatchProtection?,
    /** Rest time: minute of day it starts (or ends, when [resting]); null = none coming today. */
    val restMinute: Int?,
    val resting: Boolean,
    /** Parent: open requests of the child on the phone's screen. */
    val openRequests: Int
) {
    enum class Kind {
        /** Nothing from the phone yet, or it is not paired. */
        NO_DATA,
        /** Today's minutes are not known (no usage access, no report today). */
        UNKNOWN,
        LEFT,
        USED,
        /** Parent: the child waits for more time. */
        TIME_REQUEST,
        /** Parent: the child asks for the protection to be turned off. */
        PAUSE_REQUEST
    }

    /** Whether a watch face can show a number at all. */
    val hasNumber: Boolean get() = minutes != null

    companion object {
        fun of(s: WatchSnapshot?, now: Long, zone: TimeZone = TimeZone.getDefault()): WatchGlance {
            if (s == null || !s.paired) return WatchGlance(Kind.NO_DATA, null, null, null, null, false, 0)
            val today = sameDay(s.updatedAt, now, zone)
            val known = today && s.usedKnown
            val progress = s.progress.takeIf { known && s.limitMinutes > 0 }
            // Rest time and protection are the phone's last word of today; yesterday's say nothing.
            val protection = s.protection.takeIf { today }
            val rest = s.restMinute.takeIf { today }
            val resting = today && s.resting
            fun glance(kind: Kind, minutes: Int?) =
                WatchGlance(kind, minutes, progress, protection, rest, resting, if (s.isParent) s.openCount else 0)
            return when {
                s.isParent && s.pendingId != null && s.pendingProtectionPause -> glance(Kind.PAUSE_REQUEST, null)
                s.isParent && s.pendingId != null && s.pendingMinutes != null -> glance(Kind.TIME_REQUEST, s.pendingMinutes)
                !known -> glance(Kind.UNKNOWN, null)
                !s.isParent && s.leftMinutes != null -> glance(Kind.LEFT, s.leftMinutes)
                else -> glance(Kind.USED, s.usedMinutes)
            }
        }

        private fun sameDay(a: Long, b: Long, zone: TimeZone): Boolean {
            if (a <= 0L) return false
            fun key(t: Long) = Calendar.getInstance(zone).run { timeInMillis = t; get(Calendar.YEAR) * 1000 + get(Calendar.DAY_OF_YEAR) }
            return key(a) == key(b)
        }
    }
}
