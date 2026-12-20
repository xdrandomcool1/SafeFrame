package com.childsafety.engine.family

import java.util.Calendar

/**
 * 4.0 foundations: privacy-preserving insights (weekly/monthly aggregates and trends).
 *
 * Pure Kotlin (no Android imports), mirrored by SafeFrameParentKit `PrivacyInsights.swift`.
 * NOT yet wired to any UI, wire message or storage — foundations only; see
 * docs/FAMILY_4_PRIVACY_INSIGHTS.md for what remains unintegrated.
 *
 * Hard privacy rules (docs/PRIVACY.md):
 * - Category/reason aggregates only. Never message text, never screenshots, never precise
 *   location history, never per-app usage. A bucket holds counts keyed by enum name only.
 * - Unknown stays null, never fabricated as zero. A category the phone did not report is absent
 *   from the bucket and listed in [InsightBucket.unknownKeys]; it is never counted as 0.
 * - Retention limits are enforced on every read and write: buckets older than
 *   [PrivacyInsights.MAX_BUCKET_AGE_MS] or beyond [PrivacyInsights.MAX_PERIODS_RETAINED] are
 *   dropped, so old data does not accumulate forever.
 */

/** What an insight aggregate counts. Each maps to a fixed key set, never free text. */
enum class InsightCategory {
    /** Signals grouped by [SignalCategory]. */
    SIGNALS_BY_CATEGORY,
    /** Signals grouped by [Severity]. */
    SIGNALS_BY_SEVERITY,
    /** Time requests grouped by [RequestReason] (null reason = "none" key). */
    REQUESTS_BY_REASON,
    /** Time requests grouped by outcome (approved/denied/expired/waiting). */
    REQUESTS_BY_OUTCOME,
    /** Check-ins grouped by [CheckInKind]. */
    CHECKINS_BY_KIND
}

/** The aggregation period. */
enum class InsightPeriod { WEEK, MONTH }

/** Trend between the current and the previous period's total. */
enum class InsightTrend { UP, DOWN, FLAT, UNKNOWN }

/**
 * One aggregate bucket for one period. [counts] maps a fixed key (enum name or a documented
 * literal like "approved") to a count. [unknownKeys] lists keys that were not reported (null on
 * the source data); they are never present in [counts] with value 0 — absence means unknown.
 */
data class InsightBucket(
    val category: InsightCategory,
    val periodStart: Long,
    val periodEnd: Long,
    val counts: Map<String, Int>,
    val unknownKeys: Set<String> = emptySet()
) {
    /** Total across all known keys. Null when nothing is known (all unknown or empty). */
    val total: Int? get() = if (counts.isEmpty()) null else counts.values.sum()

    /** Count for [key], or null when unknown (never 0 for an unreported key). */
    fun count(key: String): Int? = counts[key]
}

/** A trend between two adjacent periods for one category. */
data class InsightTrendResult(
    val category: InsightCategory,
    val current: InsightBucket?,
    val previous: InsightBucket?,
    val trend: InsightTrend
)

/** Pure rules for privacy-preserving insights, shared by both roles (mirrored in SafeFrameParentKit). */
object PrivacyInsights {
    /** At most this many period buckets retained per category (12 weeks or 12 months). */
    const val MAX_PERIODS_RETAINED = 12
    /** Buckets older than this are dropped (~1 year). */
    const val MAX_BUCKET_AGE_MS = 366L * 24 * 3_600_000L
    /** Key used for a request with no reason (null reason). */
    const val KEY_NO_REASON = "none"
    /** Outcome keys for [InsightCategory.REQUESTS_BY_OUTCOME]. */
    const val KEY_APPROVED = "approved"
    const val KEY_DENIED = "denied"
    const val KEY_EXPIRED = "expired"
    const val KEY_WAITING = "waiting"

    // --- Period boundaries (local timezone, DST-safe via Calendar) ---

    /** Start of the week (Monday 00:00 local) containing [now]. */
    fun weekStart(now: Long): Long {
        val c = Calendar.getInstance().apply {
            timeInMillis = now
            firstDayOfWeek = Calendar.MONDAY
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            set(Calendar.DAY_OF_WEEK, Calendar.MONDAY)
        }
        return c.timeInMillis
    }

    /** Start of the month (1st, 00:00 local) containing [now]. */
    fun monthStart(now: Long): Long {
        val c = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.DAY_OF_MONTH, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return c.timeInMillis
    }

    /** Start of the [period] containing [now]. */
    fun periodStart(now: Long, period: InsightPeriod): Long =
        if (period == InsightPeriod.WEEK) weekStart(now) else monthStart(now)

    /** End (exclusive) of the [period] containing [now]. */
    fun periodEnd(now: Long, period: InsightPeriod): Long {
        val c = Calendar.getInstance().apply { timeInMillis = periodStart(now, period) }
        if (period == InsightPeriod.WEEK) c.add(Calendar.DAY_OF_YEAR, 7) else c.add(Calendar.MONTH, 1)
        return c.timeInMillis
    }

    /** Start of the period immediately before the one containing [now]. */
    fun previousPeriodStart(now: Long, period: InsightPeriod): Long {
        val c = Calendar.getInstance().apply { timeInMillis = periodStart(now, period) }
        if (period == InsightPeriod.WEEK) c.add(Calendar.DAY_OF_YEAR, -7) else c.add(Calendar.MONTH, -1)
        return c.timeInMillis
    }

    // --- Aggregation (category/reason counts only, never content) ---

    /**
     * Aggregates signals in [periodStart, periodEnd) by category. Only category, severity and
     * time are read; nothing else leaves this function. Signals outside the window are ignored.
     */
    fun aggregateSignalsByCategory(
        signals: List<SafetySignal>,
        periodStart: Long,
        periodEnd: Long
    ): InsightBucket {
        val counts = LinkedHashMap<String, Int>()
        for (s in signals) {
            if (s.atMillis < periodStart || s.atMillis >= periodEnd) continue
            val key = s.category.name
            counts[key] = (counts[key] ?: 0) + 1
        }
        return InsightBucket(InsightCategory.SIGNALS_BY_CATEGORY, periodStart, periodEnd, counts)
    }

    /** Aggregates signals in [periodStart, periodEnd) by severity. */
    fun aggregateSignalsBySeverity(
        signals: List<SafetySignal>,
        periodStart: Long,
        periodEnd: Long
    ): InsightBucket {
        val counts = LinkedHashMap<String, Int>()
        for (s in signals) {
            if (s.atMillis < periodStart || s.atMillis >= periodEnd) continue
            val key = s.severity.name
            counts[key] = (counts[key] ?: 0) + 1
        }
        return InsightBucket(InsightCategory.SIGNALS_BY_SEVERITY, periodStart, periodEnd, counts)
    }

    /**
     * Aggregates time requests in [periodStart, periodEnd) by reason. A null reason counts under
     * [KEY_NO_REASON]. Only the reason enum and time are read; the parent's note text and any
     * other field never leave this function.
     */
    fun aggregateRequestsByReason(
        requests: List<TimeRequest>,
        periodStart: Long,
        periodEnd: Long
    ): InsightBucket {
        val counts = LinkedHashMap<String, Int>()
        for (r in requests) {
            if (r.requestedAt < periodStart || r.requestedAt >= periodEnd) continue
            val key = r.reason?.name ?: KEY_NO_REASON
            counts[key] = (counts[key] ?: 0) + 1
        }
        return InsightBucket(InsightCategory.REQUESTS_BY_REASON, periodStart, periodEnd, counts)
    }

    /**
     * Aggregates time requests in [periodStart, periodEnd) by outcome at [now]: approved, denied,
     * expired (including stale pending), or still waiting. A request whose outcome is not yet
     * known because the phone has not synced is not guessed — it is simply absent.
     */
    fun aggregateRequestsByOutcome(
        requests: List<TimeRequest>,
        periodStart: Long,
        periodEnd: Long,
        now: Long
    ): InsightBucket {
        val counts = LinkedHashMap<String, Int>()
        for (r in requests) {
            if (r.requestedAt < periodStart || r.requestedAt >= periodEnd) continue
            val key = when {
                r.status == RequestStatus.APPROVED -> KEY_APPROVED
                r.status == RequestStatus.DENIED -> KEY_DENIED
                r.status == RequestStatus.EXPIRED -> KEY_EXPIRED
                r.isStale(now) -> KEY_EXPIRED
                else -> KEY_WAITING
            }
            counts[key] = (counts[key] ?: 0) + 1
        }
        return InsightBucket(InsightCategory.REQUESTS_BY_OUTCOME, periodStart, periodEnd, counts)
    }

    /** Aggregates check-ins in [periodStart, periodEnd) by kind. Place names are never read. */
    fun aggregateCheckInsByKind(
        checkIns: List<CheckIn>,
        periodStart: Long,
        periodEnd: Long
    ): InsightBucket {
        val counts = LinkedHashMap<String, Int>()
        for (c in checkIns) {
            if (c.atMillis < periodStart || c.atMillis >= periodEnd) continue
            val key = c.kind.name
            counts[key] = (counts[key] ?: 0) + 1
        }
        return InsightBucket(InsightCategory.CHECKINS_BY_KIND, periodStart, periodEnd, counts)
    }

    // --- Trends ---

    /**
     * Trend between [current] and [previous] totals. UNKNOWN when either bucket is null or has
     * no known counts (null total): an unknown past is never treated as zero, so "up from
     * nothing" is not fabricated.
     */
    fun trend(category: InsightCategory, current: InsightBucket?, previous: InsightBucket?): InsightTrendResult {
        val t = trendOf(current, previous)
        return InsightTrendResult(category, current, previous, t)
    }

    /** The raw trend enum between two buckets. */
    fun trendOf(current: InsightBucket?, previous: InsightBucket?): InsightTrend {
        val cur = current?.total ?: return InsightTrend.UNKNOWN
        val prev = previous?.total ?: return InsightTrend.UNKNOWN
        return when {
            cur > prev -> InsightTrend.UP
            cur < prev -> InsightTrend.DOWN
            else -> InsightTrend.FLAT
        }
    }

    // --- Retention ---

    /**
     * Drops buckets that are older than [MAX_BUCKET_AGE_MS] relative to [now], then keeps at most
     * [MAX_PERIODS_RETAINED] newest per category. Called on every read and write so old aggregates
     * never accumulate. Buckets with a future start (clock skew) are kept.
     */
    fun enforceRetention(buckets: List<InsightBucket>, now: Long): List<InsightBucket> {
        val fresh = buckets.filter { now - it.periodStart <= MAX_BUCKET_AGE_MS }
        return fresh
            .groupBy { it.category }
            .values
            .flatMap { group -> group.sortedByDescending { it.periodStart }.take(MAX_PERIODS_RETAINED) }
            .sortedBy { it.periodStart }
    }

    /**
     * Builds the insight set for [period] at [now] from the raw family data. Each category gets a
     * current bucket, a previous bucket and a trend. Categories with no data at all yield null
     * buckets and UNKNOWN trend — never a fabricated zero.
     */
    fun buildInsights(
        signals: List<SafetySignal>,
        requests: List<TimeRequest>,
        checkIns: List<CheckIn>,
        now: Long,
        period: InsightPeriod
    ): List<InsightTrendResult> {
        val curStart = periodStart(now, period)
        val curEnd = periodEnd(now, period)
        val prevStart = previousPeriodStart(now, period)
        val prevEnd = curStart

        fun pair(build: (Long, Long) -> InsightBucket, category: InsightCategory): InsightTrendResult {
            val cur = build(curStart, curEnd)
            val prev = build(prevStart, prevEnd)
            // A bucket with zero known counts and zero events is "no data", not "zero".
            val curOrNull = if (cur.counts.isEmpty()) null else cur
            val prevOrNull = if (prev.counts.isEmpty()) null else prev
            return trend(category, curOrNull, prevOrNull)
        }

        return listOf(
            pair({ s, e -> aggregateSignalsByCategory(signals, s, e) }, InsightCategory.SIGNALS_BY_CATEGORY),
            pair({ s, e -> aggregateSignalsBySeverity(signals, s, e) }, InsightCategory.SIGNALS_BY_SEVERITY),
            pair({ s, e -> aggregateRequestsByReason(requests, s, e) }, InsightCategory.REQUESTS_BY_REASON),
            pair({ s, e -> aggregateRequestsByOutcome(requests, s, e, now) }, InsightCategory.REQUESTS_BY_OUTCOME),
            pair({ s, e -> aggregateCheckInsByKind(checkIns, s, e) }, InsightCategory.CHECKINS_BY_KIND)
        )
    }
}
