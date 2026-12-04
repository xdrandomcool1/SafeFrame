import Foundation
import XCTest
@testable import SafeFrameParentKit

/// Mirrors Android `core/src/test/.../DaySummaryTest.kt`.
final class DaySummaryTests: XCTestCase {
    override func setUp() {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = TimeZone(identifier: "Europe/Budapest")!
        LimitPolicy.calendar = c
    }

    func at(_ day: Int, _ hour: Int, _ minute: Int = 0) -> Int64 {
        LimitPolicy.calendar.date(from: DateComponents(year: 2026, month: 12, day: day, hour: hour, minute: minute))!.millis
    }

    // Friday 4 December 2026, 18:00.
    var now: Int64 { at(4, 18) }

    func testEmptyStateIsQuietAndKeepsUnknownsNil() {
        var s = ParentState()
        s.limits.dailyLimitMinutes = 0
        let d = DaySummary.of(s, now: now)
        XCTAssertTrue(d.quiet)
        XCTAssertNil(d.covered, "an older child app sends no cover count: not zero")
        XCTAssertNil(d.minutesLeft, "no limit: no minutes left, never 0")
        XCTAssertEqual(d.limitMinutes, 0)
        XCTAssertNil(d.latestSignal)
    }

    func testOnlyTodayCountsAndSeveritiesSplit() {
        var s = ParentState()
        s.signals = [
            SafetySignal(category: .bullying, severity: .high, atMillis: at(4, 17)),
            SafetySignal(category: .bullying, severity: .medium, atMillis: at(4, 9)),
            SafetySignal(category: .bullying, severity: .low, atMillis: at(4, 0, 0)),
            SafetySignal(category: .bullying, severity: .high, atMillis: at(3, 23, 59)) // yesterday
        ]
        s.child.coveredToday = 3
        let d = DaySummary.of(s, now: now)
        XCTAssertEqual(d.signals, 3)
        XCTAssertEqual(d.high, 1)
        XCTAssertEqual(d.medium, 1)
        XCTAssertEqual(d.low, 1)
        XCTAssertEqual(d.latestSignal?.atMillis, at(4, 17))
        XCTAssertEqual(d.covered, 3)
        XCTAssertFalse(d.quiet)
    }

    func testRequestsByOutcome() {
        var s = ParentState()
        s.child.coveredToday = 0
        s.requests = [
            TimeRequest(id: 1, minutes: 20, requestedAt: at(4, 17, 30)), // open
            TimeRequest(id: 2, minutes: 30, requestedAt: at(4, 12), status: .approved, grantedMinutes: 15),
            TimeRequest(id: 3, minutes: 10, requestedAt: at(4, 11), status: .approved),
            TimeRequest(id: 4, minutes: 10, requestedAt: at(4, 10), status: .denied),
            TimeRequest(id: 5, minutes: 10, requestedAt: at(4, 8)), // pending but older than 2 h
            TimeRequest(id: 6, minutes: 10, requestedAt: at(4, 7), status: .expired),
            TimeRequest(id: 7, minutes: 60, requestedAt: at(3, 20), status: .approved) // yesterday
        ]
        let d = DaySummary.of(s, now: now)
        XCTAssertEqual(d.requests, 6)
        XCTAssertEqual(d.approved, 2)
        XCTAssertEqual(d.denied, 1)
        XCTAssertEqual(d.waiting, 1)
        XCTAssertEqual(d.expired, 2)
        XCTAssertEqual(d.grantedMinutes, 25, "granted minutes win over the asked ones")
        XCTAssertFalse(d.quiet)
    }

    func testTimeLeftUsesTodaysLimitWithBonus() {
        var s = ParentState()
        s.limits.dailyLimitMinutes = 60
        s.bonusMinutes = 15
        s.bonusDay = LimitPolicy.dayKey(now)
        s.usedMinutes = 50
        s.usedDayKey = LimitPolicy.dayKey(now)
        s.child.coveredToday = 0
        let d = DaySummary.of(s, now: now)
        XCTAssertEqual(d.limitMinutes, 75)
        XCTAssertEqual(d.minutesLeft, 25)
        XCTAssertEqual(d.usedMinutes, 50)
        XCTAssertTrue(d.quiet, "zero covers and nothing else is still a quiet day")
        s.usedMinutes = 90
        XCTAssertEqual(DaySummary.of(s, now: now).minutesLeft, 0)
    }
}
