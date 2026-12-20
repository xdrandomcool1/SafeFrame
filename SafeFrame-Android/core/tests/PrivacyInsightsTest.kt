package com.childsafety.engine

import com.childsafety.engine.family.CheckIn
import com.childsafety.engine.family.CheckInKind
import com.childsafety.engine.family.InsightCategory
import com.childsafety.engine.family.InsightPeriod
import com.childsafety.engine.family.InsightTrend
import com.childsafety.engine.family.PrivacyInsights
import com.childsafety.engine.family.RequestReason
import com.childsafety.engine.family.RequestStatus
import com.childsafety.engine.family.SafetySignal
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.TimeRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class PrivacyInsightsTest {

    private fun at(day: Int, hour: Int, minute: Int = 0, month: Int = Calendar.DECEMBER): Long =
        Calendar.getInstance().apply {
            set(2026, month, day, hour, minute, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    // Monday 7 December 2026, 12:00.
    private val now = at(7, 12)

    private fun signal(category: SignalCategory, severity: Severity, at: Long) =
        SafetySignal(category = category, severity = severity, atMillis = at)

    private fun request(id: Long, at: Long, reason: RequestReason? = null, status: RequestStatus = RequestStatus.APPROVED) =
        TimeRequest(id = id, minutes = 15, requestedAt = at, status = status, reason = reason)

    // --- Period boundaries ---

    @Test
    fun weekStartsOnMonday() {
        // 2026-12-07 is a Monday; the week start is that day at 00:00.
        val ws = PrivacyInsights.weekStart(now)
        val c = Calendar.getInstance().apply { timeInMillis = ws }
        assertEquals(Calendar.MONDAY, c.get(Calendar.DAY_OF_WEEK))
        assertEquals(0, c.get(Calendar.HOUR_OF_DAY))
        // A Wednesday maps to the same Monday.
        assertEquals(ws, PrivacyInsights.weekStart(at(9, 15)))
        // The previous day (Sunday 6th) maps to the previous Monday (30 Nov).
        assertTrue(PrivacyInsights.weekStart(at(6, 12)) < ws)
    }

    @Test
    fun monthStartsOnFirst() {
        val ms = PrivacyInsights.monthStart(now)
        val c = Calendar.getInstance().apply { timeInMillis = ms }
        assertEquals(1, c.get(Calendar.DAY_OF_MONTH))
        assertEquals(Calendar.DECEMBER, c.get(Calendar.MONTH))
        assertEquals(0, c.get(Calendar.HOUR_OF_DAY))
    }

    @Test
    fun periodEndIsExclusive() {
        val ws = PrivacyInsights.weekStart(now)
        val we = PrivacyInsights.periodEnd(now, InsightPeriod.WEEK)
        assertEquals(7 * 24 * 3_600_000L, we - ws)
        val ms = PrivacyInsights.monthStart(now)
        val me = PrivacyInsights.periodEnd(now, InsightPeriod.MONTH)
        assertTrue(me > ms)
        // December 2026 has 31 days.
        assertEquals(31L * 24 * 3_600_000L, me - ms)
    }

    // --- Aggregation: category/reason counts only ---

    @Test
    fun signalsByCategoryCountsOnlyInsideWindow() {
        val ws = PrivacyInsights.weekStart(now)
        val we = PrivacyInsights.periodEnd(now, InsightPeriod.WEEK)
        val signals = listOf(
            signal(SignalCategory.BULLYING, Severity.HIGH, ws + 1000),
            signal(SignalCategory.BULLYING, Severity.MEDIUM, ws + 2000),
            signal(SignalCategory.GROOMING, Severity.HIGH, ws + 3000),
            signal(SignalCategory.SOS, Severity.HIGH, we - 1),           // last ms of window
            signal(SignalCategory.BULLYING, Severity.LOW, we),            // outside: next week
            signal(SignalCategory.BULLYING, Severity.LOW, ws - 1)         // outside: previous week
        )
        val b = PrivacyInsights.aggregateSignalsByCategory(signals, ws, we)
        assertEquals(2, b.count("BULLYING"))
        assertEquals(1, b.count("GROOMING"))
        assertEquals(1, b.count("SOS"))
        assertNull("a category with no events is absent, not zero", b.count("SELF_HARM"))
        assertEquals(4, b.total)
    }

    @Test
    fun signalsBySeverity() {
        val ws = PrivacyInsights.weekStart(now)
        val we = PrivacyInsights.periodEnd(now, InsightPeriod.WEEK)
        val signals = listOf(
            signal(SignalCategory.BULLYING, Severity.HIGH, ws + 1000),
            signal(SignalCategory.BULLYING, Severity.HIGH, ws + 2000),
            signal(SignalCategory.GROOMING, Severity.LOW, ws + 3000)
        )
        val b = PrivacyInsights.aggregateSignalsBySeverity(signals, ws, we)
        assertEquals(2, b.count("HIGH"))
        assertEquals(1, b.count("LOW"))
        assertNull(b.count("MEDIUM"))
    }

    @Test
    fun requestsByReasonUsesNoneKeyForNullReason() {
        val ws = PrivacyInsights.weekStart(now)
        val we = PrivacyInsights.periodEnd(now, InsightPeriod.WEEK)
        val requests = listOf(
            request(1, ws + 1000, RequestReason.HOMEWORK),
            request(2, ws + 2000, RequestReason.HOMEWORK),
            request(3, ws + 3000, null),
            request(4, ws + 4000, RequestReason.MOVIE)
        )
        val b = PrivacyInsights.aggregateRequestsByReason(requests, ws, we)
        assertEquals(2, b.count("HOMEWORK"))
        assertEquals(1, b.count(PrivacyInsights.KEY_NO_REASON))
        assertEquals(1, b.count("MOVIE"))
        assertNull(b.count("READING"))
    }

    @Test
    fun requestsByOutcomeSplitsApprovedDeniedExpiredWaiting() {
        val ws = PrivacyInsights.weekStart(now)
        val we = PrivacyInsights.periodEnd(now, InsightPeriod.WEEK)
        val requests = listOf(
            request(1, ws + 1000, status = RequestStatus.APPROVED),
            request(2, ws + 2000, status = RequestStatus.DENIED),
            request(3, ws + 3000, status = RequestStatus.EXPIRED),
            // Pending but older than 2 h at `now`: counts as expired.
            request(4, now - 3 * 3_600_000L, status = RequestStatus.PENDING),
            // Pending and recent: waiting.
            request(5, now - 60_000L, status = RequestStatus.PENDING)
        )
        val b = PrivacyInsights.aggregateRequestsByOutcome(requests, ws, we, now)
        assertEquals(1, b.count(PrivacyInsights.KEY_APPROVED))
        assertEquals(1, b.count(PrivacyInsights.KEY_DENIED))
        assertEquals(2, b.count(PrivacyInsights.KEY_EXPIRED))
        assertEquals(1, b.count(PrivacyInsights.KEY_WAITING))
    }

    @Test
    fun checkInsByKindIgnoresPlaceNames() {
        val ws = PrivacyInsights.weekStart(now)
        val we = PrivacyInsights.periodEnd(now, InsightPeriod.WEEK)
        val checkIns = listOf(
            CheckIn(1, CheckInKind.ARRIVED, ws + 1000, place = "Iskola"),
            CheckIn(2, CheckInKind.DEPARTED, ws + 2000, place = "Otthon"),
            CheckIn(3, CheckInKind.ARRIVED, ws + 3000)
        )
        val b = PrivacyInsights.aggregateCheckInsByKind(checkIns, ws, we)
        assertEquals(2, b.count("ARRIVED"))
        assertEquals(1, b.count("DEPARTED"))
        // The bucket holds enum names only; no place string appears anywhere.
        assertTrue(b.counts.keys.all { it == "ARRIVED" || it == "DEPARTED" })
    }

    // --- Unknown stays null, never fabricated zero ---

    @Test
    fun emptyWindowYieldsNullBucketNotZero() {
        val ws = PrivacyInsights.weekStart(now)
        val we = PrivacyInsights.periodEnd(now, InsightPeriod.WEEK)
        val b = PrivacyInsights.aggregateSignalsByCategory(emptyList(), ws, we)
        assertNull("no events: total is null, not 0", b.total)
        assertTrue(b.counts.isEmpty())
    }

    @Test
    fun buildInsightsYieldsNullBucketsAndUnknownTrendWhenNoData() {
        val results = PrivacyInsights.buildInsights(
            signals = emptyList(), requests = emptyList(), checkIns = emptyList(),
            now = now, period = InsightPeriod.WEEK
        )
        assertEquals(InsightCategory.entries.size, results.size)
        for (r in results) {
            assertNull("${r.category}: current bucket null when no data", r.current)
            assertNull("${r.category}: previous bucket null when no data", r.previous)
            assertEquals("${r.category}: trend UNKNOWN, never FLAT from fabricated zeros",
                InsightTrend.UNKNOWN, r.trend)
        }
    }

    // --- Trends ---

    @Test
    fun trendUpDownFlat() {
        val ws = PrivacyInsights.weekStart(now)
        val prevWs = PrivacyInsights.previousPeriodStart(now, InsightPeriod.WEEK)
        fun bucket(start: Long, n: Int) = PrivacyInsights.aggregateSignalsByCategory(
            List(n) { signal(SignalCategory.BULLYING, Severity.LOW, start + 1000 + it) },
            start, start + 7 * 24 * 3_600_000L
        )
        assertEquals(InsightTrend.UP, PrivacyInsights.trendOf(bucket(ws, 5), bucket(prevWs, 3)))
        assertEquals(InsightTrend.DOWN, PrivacyInsights.trendOf(bucket(ws, 2), bucket(prevWs, 4)))
        assertEquals(InsightTrend.FLAT, PrivacyInsights.trendOf(bucket(ws, 3), bucket(prevWs, 3)))
    }

    @Test
    fun trendUnknownWhenEitherSideMissing() {
        val ws = PrivacyInsights.weekStart(now)
        val b = PrivacyInsights.aggregateSignalsByCategory(
            listOf(signal(SignalCategory.BULLYING, Severity.LOW, ws + 1000)),
            ws, ws + 7 * 24 * 3_600_000L
        )
        assertEquals(InsightTrend.UNKNOWN, PrivacyInsights.trendOf(b, null))
        assertEquals(InsightTrend.UNKNOWN, PrivacyInsights.trendOf(null, b))
        assertEquals(InsightTrend.UNKNOWN, PrivacyInsights.trendOf(null, null))
        // An empty bucket (no known counts) is also unknown, not zero.
        val empty = PrivacyInsights.aggregateSignalsByCategory(emptyList(), ws, ws + 1000)
        assertEquals(InsightTrend.UNKNOWN, PrivacyInsights.trendOf(b, empty))
    }

    @Test
    fun buildInsightsComputesRealTrend() {
        val ws = PrivacyInsights.weekStart(now)
        val prevWs = PrivacyInsights.previousPeriodStart(now, InsightPeriod.WEEK)
        val signals = listOf(
            // This week: 3 signals.
            signal(SignalCategory.BULLYING, Severity.HIGH, ws + 1000),
            signal(SignalCategory.BULLYING, Severity.MEDIUM, ws + 2000),
            signal(SignalCategory.GROOMING, Severity.HIGH, ws + 3000),
            // Last week: 1 signal.
            signal(SignalCategory.BULLYING, Severity.LOW, prevWs + 1000)
        )
        val results = PrivacyInsights.buildInsights(signals, emptyList(), emptyList(), now, InsightPeriod.WEEK)
        val byCat = results.first { it.category == InsightCategory.SIGNALS_BY_CATEGORY }
        assertEquals(3, byCat.current?.total)
        assertEquals(1, byCat.previous?.total)
        assertEquals(InsightTrend.UP, byCat.trend)
        // Check-ins: no data either week → unknown.
        val checkins = results.first { it.category == InsightCategory.CHECKINS_BY_KIND }
        assertEquals(InsightTrend.UNKNOWN, checkins.trend)
    }

    // --- Retention ---

    @Test
    fun retentionDropsOldBuckets() {
        val ws = PrivacyInsights.weekStart(now)
        fun bucket(start: Long) = PrivacyInsights.aggregateSignalsByCategory(
            listOf(signal(SignalCategory.BULLYING, Severity.LOW, start + 1000)),
            start, start + 7 * 24 * 3_600_000L
        )
        val ancient = bucket(now - PrivacyInsights.MAX_BUCKET_AGE_MS - 7 * 24 * 3_600_000L)
        val recent = bucket(ws)
        val kept = PrivacyInsights.enforceRetention(listOf(ancient, recent), now)
        assertEquals(1, kept.size)
        assertEquals(recent.periodStart, kept.first().periodStart)
    }

    @Test
    fun retentionCapsPeriodsPerCategory() {
        val ws = PrivacyInsights.weekStart(now)
        fun bucket(weeksBack: Long) = PrivacyInsights.aggregateSignalsByCategory(
            listOf(signal(SignalCategory.BULLYING, Severity.LOW, ws - weeksBack * 7 * 24 * 3_600_000L + 1000)),
            ws - weeksBack * 7 * 24 * 3_600_000L,
            ws - weeksBack * 7 * 24 * 3_600_000L + 7 * 24 * 3_600_000L
        )
        // 20 weekly buckets, all within the age limit.
        val many = (0L until 20L).map { bucket(it) }
        val kept = PrivacyInsights.enforceRetention(many, now)
        assertEquals(PrivacyInsights.MAX_PERIODS_RETAINED, kept.size)
        // The newest are kept.
        assertEquals(ws, kept.maxOf { it.periodStart })
    }

    @Test
    fun retentionKeepsCategoriesIndependent() {
        val ws = PrivacyInsights.weekStart(now)
        val sigBucket = PrivacyInsights.aggregateSignalsByCategory(
            listOf(signal(SignalCategory.BULLYING, Severity.LOW, ws + 1000)), ws, ws + 1000)
        val reqBucket = PrivacyInsights.aggregateRequestsByReason(
            listOf(request(1, ws + 1000)), ws, ws + 1000)
        val kept = PrivacyInsights.enforceRetention(listOf(sigBucket, reqBucket), now)
        assertEquals(2, kept.size)
        assertEquals(
            setOf(InsightCategory.SIGNALS_BY_CATEGORY, InsightCategory.REQUESTS_BY_REASON),
            kept.map { it.category }.toSet()
        )
    }
}
