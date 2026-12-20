import Foundation
import XCTest
@testable import SafeFrameParentKit

/// Mirrors Android `core/tests/PrivacyInsightsTest.kt`.
final class PrivacyInsightsTests: XCTestCase {
    override func setUp() {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = TimeZone(identifier: "Europe/Budapest")!
        LimitPolicy.calendar = c
    }

    func at(_ day: Int, _ hour: Int, _ minute: Int = 0, month: Int = 12) -> Int64 {
        LimitPolicy.calendar.date(from: DateComponents(year: 2026, month: month, day: day, hour: hour, minute: minute))!.millis
    }

    // Monday 7 December 2026, 12:00.
    var now: Int64 { at(7, 12) }

    func signal(_ category: SignalCategory, _ severity: Severity, _ at: Int64) -> SafetySignal {
        SafetySignal(category: category, severity: severity, atMillis: at)
    }

    func request(_ id: Int64, _ at: Int64, reason: RequestReason? = nil, status: RequestStatus = .approved) -> TimeRequest {
        TimeRequest(id: id, minutes: 15, requestedAt: at, status: status, reason: reason)
    }

    // MARK: - Period boundaries

    func testWeekStartsOnMonday() {
        let ws = PrivacyInsights.weekStart(now)
        let c = LimitPolicy.calendar
        XCTAssertEqual(2, c.component(.weekday, from: Date(millis: ws)), "week starts on Monday")
        XCTAssertEqual(0, c.component(.hour, from: Date(millis: ws)))
        // A Wednesday maps to the same Monday.
        XCTAssertEqual(ws, PrivacyInsights.weekStart(at(9, 15)))
        // Sunday 6th maps to the previous Monday (30 Nov).
        XCTAssertLessThan(PrivacyInsights.weekStart(at(6, 12)), ws)
    }

    func testMonthStartsOnFirst() {
        let ms = PrivacyInsights.monthStart(now)
        let c = LimitPolicy.calendar
        XCTAssertEqual(1, c.component(.day, from: Date(millis: ms)))
        XCTAssertEqual(12, c.component(.month, from: Date(millis: ms)))
        XCTAssertEqual(0, c.component(.hour, from: Date(millis: ms)))
    }

    func testPeriodEndIsExclusive() {
        let ws = PrivacyInsights.weekStart(now)
        let we = PrivacyInsights.periodEnd(now, period: .week)
        XCTAssertEqual(7 * 24 * 3_600_000, we - ws)
        let ms = PrivacyInsights.monthStart(now)
        let me = PrivacyInsights.periodEnd(now, period: .month)
        XCTAssertGreaterThan(me, ms)
        // December 2026 has 31 days.
        XCTAssertEqual(31 * 24 * 3_600_000, me - ms)
    }

    // MARK: - Aggregation: category/reason counts only

    func testSignalsByCategoryCountsOnlyInsideWindow() {
        let ws = PrivacyInsights.weekStart(now)
        let we = PrivacyInsights.periodEnd(now, period: .week)
        let signals = [
            signal(.bullying, .high, ws + 1000),
            signal(.bullying, .medium, ws + 2000),
            signal(.grooming, .high, ws + 3000),
            signal(.sos, .high, we - 1),
            signal(.bullying, .low, we),      // outside: next week
            signal(.bullying, .low, ws - 1)   // outside: previous week
        ]
        let b = PrivacyInsights.aggregateSignalsByCategory(signals, periodStart: ws, periodEnd: we)
        XCTAssertEqual(2, b.count("BULLYING"))
        XCTAssertEqual(1, b.count("GROOMING"))
        XCTAssertEqual(1, b.count("SOS"))
        XCTAssertNil(b.count("SELF_HARM"), "a category with no events is absent, not zero")
        XCTAssertEqual(4, b.total)
    }

    func testSignalsBySeverity() {
        let ws = PrivacyInsights.weekStart(now)
        let we = PrivacyInsights.periodEnd(now, period: .week)
        let signals = [
            signal(.bullying, .high, ws + 1000),
            signal(.bullying, .high, ws + 2000),
            signal(.grooming, .low, ws + 3000)
        ]
        let b = PrivacyInsights.aggregateSignalsBySeverity(signals, periodStart: ws, periodEnd: we)
        XCTAssertEqual(2, b.count("HIGH"))
        XCTAssertEqual(1, b.count("LOW"))
        XCTAssertNil(b.count("MEDIUM"))
    }

    func testRequestsByReasonUsesNoneKeyForNilReason() {
        let ws = PrivacyInsights.weekStart(now)
        let we = PrivacyInsights.periodEnd(now, period: .week)
        let requests = [
            request(1, ws + 1000, reason: .homework),
            request(2, ws + 2000, reason: .homework),
            request(3, ws + 3000, reason: nil),
            request(4, ws + 4000, reason: .movie)
        ]
        let b = PrivacyInsights.aggregateRequestsByReason(requests, periodStart: ws, periodEnd: we)
        XCTAssertEqual(2, b.count("HOMEWORK"))
        XCTAssertEqual(1, b.count(PrivacyInsights.keyNoReason))
        XCTAssertEqual(1, b.count("MOVIE"))
        XCTAssertNil(b.count("READING"))
    }

    func testRequestsByOutcomeSplitsApprovedDeniedExpiredWaiting() {
        let ws = PrivacyInsights.weekStart(now)
        let we = PrivacyInsights.periodEnd(now, period: .week)
        let requests = [
            request(1, ws + 1000, status: .approved),
            request(2, ws + 2000, status: .denied),
            request(3, ws + 3000, status: .expired),
            request(4, now - 3 * 3_600_000, status: .pending), // stale at `now`
            request(5, now - 60_000, status: .pending)          // still waiting
        ]
        let b = PrivacyInsights.aggregateRequestsByOutcome(requests, periodStart: ws, periodEnd: we, now: now)
        XCTAssertEqual(1, b.count(PrivacyInsights.keyApproved))
        XCTAssertEqual(1, b.count(PrivacyInsights.keyDenied))
        XCTAssertEqual(2, b.count(PrivacyInsights.keyExpired))
        XCTAssertEqual(1, b.count(PrivacyInsights.keyWaiting))
    }

    func testCheckInsByKindIgnoresPlaceNames() {
        let ws = PrivacyInsights.weekStart(now)
        let we = PrivacyInsights.periodEnd(now, period: .week)
        let checkIns = [
            CheckIn(id: 1, kind: .arrived, atMillis: ws + 1000, place: "Iskola"),
            CheckIn(id: 2, kind: .departed, atMillis: ws + 2000, place: "Otthon"),
            CheckIn(id: 3, kind: .arrived, atMillis: ws + 3000)
        ]
        let b = PrivacyInsights.aggregateCheckInsByKind(checkIns, periodStart: ws, periodEnd: we)
        XCTAssertEqual(2, b.count("ARRIVED"))
        XCTAssertEqual(1, b.count("DEPARTED"))
        XCTAssertTrue(b.counts.keys.allSatisfy { $0 == "ARRIVED" || $0 == "DEPARTED" })
    }

    // MARK: - Unknown stays nil, never fabricated zero

    func testEmptyWindowYieldsNilTotalNotZero() {
        let ws = PrivacyInsights.weekStart(now)
        let we = PrivacyInsights.periodEnd(now, period: .week)
        let b = PrivacyInsights.aggregateSignalsByCategory([], periodStart: ws, periodEnd: we)
        XCTAssertNil(b.total, "no events: total is nil, not 0")
        XCTAssertTrue(b.counts.isEmpty)
    }

    func testBuildInsightsYieldsNilBucketsAndUnknownTrendWhenNoData() {
        let results = PrivacyInsights.buildInsights(signals: [], requests: [], checkIns: [], now: now, period: .week)
        XCTAssertEqual(InsightCategory.allCases.count, results.count)
        for r in results {
            XCTAssertNil(r.current, "\(r.category): current bucket nil when no data")
            XCTAssertNil(r.previous, "\(r.category): previous bucket nil when no data")
            XCTAssertEqual(.unknown, r.trend, "\(r.category): trend UNKNOWN, never FLAT from fabricated zeros")
        }
    }

    // MARK: - Trends

    func testTrendUpDownFlat() {
        let ws = PrivacyInsights.weekStart(now)
        let prevWs = PrivacyInsights.previousPeriodStart(now, period: .week)
        func bucket(_ start: Int64, _ n: Int) -> InsightBucket {
            PrivacyInsights.aggregateSignalsByCategory(
                (0..<n).map { signal(.bullying, .low, start + 1000 + Int64($0)) },
                periodStart: start, periodEnd: start + 7 * 24 * 3_600_000
            )
        }
        XCTAssertEqual(.up, PrivacyInsights.trendOf(bucket(ws, 5), bucket(prevWs, 3)))
        XCTAssertEqual(.down, PrivacyInsights.trendOf(bucket(ws, 2), bucket(prevWs, 4)))
        XCTAssertEqual(.flat, PrivacyInsights.trendOf(bucket(ws, 3), bucket(prevWs, 3)))
    }

    func testTrendUnknownWhenEitherSideMissing() {
        let ws = PrivacyInsights.weekStart(now)
        let b = PrivacyInsights.aggregateSignalsByCategory(
            [signal(.bullying, .low, ws + 1000)],
            periodStart: ws, periodEnd: ws + 7 * 24 * 3_600_000
        )
        XCTAssertEqual(.unknown, PrivacyInsights.trendOf(b, nil))
        XCTAssertEqual(.unknown, PrivacyInsights.trendOf(nil, b))
        XCTAssertEqual(.unknown, PrivacyInsights.trendOf(nil, nil))
        let empty = PrivacyInsights.aggregateSignalsByCategory([], periodStart: ws, periodEnd: ws + 1000)
        XCTAssertEqual(.unknown, PrivacyInsights.trendOf(b, empty))
    }

    func testBuildInsightsComputesRealTrend() {
        let ws = PrivacyInsights.weekStart(now)
        let prevWs = PrivacyInsights.previousPeriodStart(now, period: .week)
        let signals = [
            signal(.bullying, .high, ws + 1000),
            signal(.bullying, .medium, ws + 2000),
            signal(.grooming, .high, ws + 3000),
            signal(.bullying, .low, prevWs + 1000)
        ]
        let results = PrivacyInsights.buildInsights(signals: signals, requests: [], checkIns: [], now: now, period: .week)
        let byCat = results.first { $0.category == .signalsByCategory }!
        XCTAssertEqual(3, byCat.current?.total)
        XCTAssertEqual(1, byCat.previous?.total)
        XCTAssertEqual(.up, byCat.trend)
        let checkins = results.first { $0.category == .checkInsByKind }!
        XCTAssertEqual(.unknown, checkins.trend)
    }

    // MARK: - Retention

    func testRetentionDropsOldBuckets() {
        let ws = PrivacyInsights.weekStart(now)
        func bucket(_ start: Int64) -> InsightBucket {
            PrivacyInsights.aggregateSignalsByCategory(
                [signal(.bullying, .low, start + 1000)],
                periodStart: start, periodEnd: start + 7 * 24 * 3_600_000
            )
        }
        let ancient = bucket(now - PrivacyInsights.maxBucketAgeMs - 7 * 24 * 3_600_000)
        let recent = bucket(ws)
        let kept = PrivacyInsights.enforceRetention([ancient, recent], now: now)
        XCTAssertEqual(1, kept.count)
        XCTAssertEqual(recent.periodStart, kept.first!.periodStart)
    }

    func testRetentionCapsPeriodsPerCategory() {
        let ws = PrivacyInsights.weekStart(now)
        func bucket(_ weeksBack: Int64) -> InsightBucket {
            let start = ws - weeksBack * 7 * 24 * 3_600_000
            return PrivacyInsights.aggregateSignalsByCategory(
                [signal(.bullying, .low, start + 1000)],
                periodStart: start, periodEnd: start + 7 * 24 * 3_600_000
            )
        }
        let many = (0..<20).map { bucket(Int64($0)) }
        let kept = PrivacyInsights.enforceRetention(many, now: now)
        XCTAssertEqual(PrivacyInsights.maxPeriodsRetained, kept.count)
        XCTAssertEqual(ws, kept.map { $0.periodStart }.max()!)
    }

    func testRetentionKeepsCategoriesIndependent() {
        let ws = PrivacyInsights.weekStart(now)
        let sigBucket = PrivacyInsights.aggregateSignalsByCategory(
            [signal(.bullying, .low, ws + 1000)], periodStart: ws, periodEnd: ws + 1000)
        let reqBucket = PrivacyInsights.aggregateRequestsByReason(
            [request(1, ws + 1000)], periodStart: ws, periodEnd: ws + 1000)
        let kept = PrivacyInsights.enforceRetention([sigBucket, reqBucket], now: now)
        XCTAssertEqual(2, kept.count)
        XCTAssertEqual(Set([InsightCategory.signalsByCategory, .requestsByReason]),
                       Set(kept.map { $0.category }))
    }
}
