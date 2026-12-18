package com.childsafety.engine.family

import java.util.Calendar

/**
 * 2.19.0: the parent's "Mai összefoglaló" – what today brought, from data the phone already holds
 * (signals, time requests, the heartbeat's cover count, the limit). No new message, no relay change.
 * Mirrored in SafeFrameParentKit `Model/DaySummary.swift`; keep both and their tests in step.
 *
 * Honesty rules: a number the phone does not know stays null (an older child app sends no cover
 * count), it is never shown as zero; "no limit" is null minutes left, not 0.
 */
data class DaySummary(
    /** Times the protection covered something today; null = not reported. */
    val covered: Int?,
    val signals: Int,
    val high: Int,
    val medium: Int,
    val low: Int,
    /** Newest signal of today, or null. */
    val latestSignal: SafetySignal?,
    /** Time requests asked today (any outcome). */
    val requests: Int,
    val approved: Int,
    val denied: Int,
    /** Still waiting for an answer (not stale). */
    val waiting: Int,
    /** Not answered in time (stale or marked expired). */
    val expired: Int,
    /** Minutes granted through today's approved requests. */
    val grantedMinutes: Int,
    val usedMinutes: Int,
    /** Today's limit with the bonus, 0 = no limit. */
    val limitMinutes: Int,
    /** Null without a daily limit. */
    val minutesLeft: Int?
) {
    /** Nothing was signalled, asked or covered: a calm day, said as such rather than an empty card. */
    val quiet: Boolean get() = signals == 0 && requests == 0 && (covered ?: 0) == 0

    companion object {
        /** Local midnight of the day [now] is in. */
        fun startOfDay(now: Long): Long = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        /**
         * [covered] comes from the caller, because only the app knows which counter is real on this
         * phone (heartbeat on the parent's phone, the local counter on the child's).
         */
        fun of(state: FamilyState, usedMinutes: Int, covered: Int?, now: Long): DaySummary {
            val midnight = startOfDay(now)
            var high = 0
            var medium = 0
            var low = 0
            var latest: SafetySignal? = null
            for (s in state.signals) {
                if (s.atMillis < midnight || s.atMillis > now) continue
                when (s.severity) {
                    Severity.HIGH -> high++
                    Severity.MEDIUM -> medium++
                    Severity.LOW -> low++
                }
                if (latest == null || s.atMillis > latest.atMillis) latest = s
            }
            var requests = 0
            var approved = 0
            var denied = 0
            var waiting = 0
            var expired = 0
            var granted = 0
            for (r in state.requests) {
                if (r.requestedAt < midnight || r.requestedAt > now) continue
                requests++
                when {
                    r.status == RequestStatus.APPROVED -> {
                        approved++
                        if (!r.isProtectionPause) granted += (r.grantedMinutes ?: r.minutes).coerceAtLeast(0)
                    }
                    r.status == RequestStatus.DENIED -> denied++
                    r.isOpen(now) -> waiting++
                    else -> expired++
                }
            }
            val used = usedMinutes.coerceAtLeast(0)
            return DaySummary(
                covered = covered?.coerceAtLeast(0),
                signals = high + medium + low,
                high = high,
                medium = medium,
                low = low,
                latestSignal = latest,
                requests = requests,
                approved = approved,
                denied = denied,
                waiting = waiting,
                expired = expired,
                grantedMinutes = granted,
                usedMinutes = used,
                limitMinutes = LimitPolicy.limitToday(state, now),
                minutesLeft = LimitPolicy.minutesLeft(state, used, now)
            )
        }
    }
}
