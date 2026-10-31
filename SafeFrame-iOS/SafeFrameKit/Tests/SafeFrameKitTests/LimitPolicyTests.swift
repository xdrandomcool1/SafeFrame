import Foundation
import XCTest
@testable import SafeFrameKit

/// Mirrors SafeFrame-Android/core LimitPolicyTest.
final class LimitPolicyTests: XCTestCase {

    private func at(_ hour: Int, _ minute: Int = 0) -> Int64 {
        Calendar.current.date(from: DateComponents(year: 2026, month: 10, day: 31, hour: hour, minute: minute))!.millis
    }

    private var base: FamilyState {
        var s = FamilyState()
        s.onboarded = true
        s.limits = Limits(dailyLimitMinutes: 60, downtime: Schedule(startMinute: 21 * 60, endMinute: 7 * 60, enabled: true),
                          alwaysAllowed: ["com.phone"], blockedCategories: [.game])
        return s
    }

    func testScheduleWrapsPastMidnight() {
        var s = Schedule(startMinute: 21 * 60, endMinute: 7 * 60, enabled: true)
        XCTAssertTrue(s.contains(22 * 60))
        XCTAssertTrue(s.contains(6 * 60 + 59))
        XCTAssertFalse(s.contains(7 * 60))
        XCTAssertFalse(s.contains(12 * 60))
        s.enabled = false
        XCTAssertFalse(s.contains(22 * 60))
    }

    func testDailyLimitWithBonus() {
        let noon = at(12)
        XCTAssertEqual(LimitPolicy.decide(base, bundleId: "com.video", category: nil, usedMinutes: 59, now: noon), .none)
        XCTAssertEqual(LimitPolicy.decide(base, bundleId: "com.video", category: nil, usedMinutes: 60, now: noon), .dailyLimit)
        var withBonus = base
        withBonus.bonusMinutes = 15
        withBonus.bonusDay = LimitPolicy.dayKey(noon)
        XCTAssertEqual(LimitPolicy.decide(withBonus, bundleId: "com.video", category: nil, usedMinutes: 70, now: noon), .none)
        XCTAssertEqual(LimitPolicy.minutesLeft(withBonus, usedMinutes: 70, now: noon), 5)
        var stale = withBonus
        stale.bonusDay -= 1 // yesterday's bonus does not count
        XCTAssertEqual(LimitPolicy.decide(stale, bundleId: "com.video", category: nil, usedMinutes: 70, now: noon), .dailyLimit)
    }

    func testDowntimePauseAndCategories() {
        XCTAssertEqual(LimitPolicy.decide(base, bundleId: "com.video", category: nil, usedMinutes: 0, now: at(22)), .downtime)
        XCTAssertEqual(LimitPolicy.decide(base, bundleId: "com.game", category: .game, usedMinutes: 0, now: at(12)), .category)
        var paused = base
        paused.pauseUntil = at(13)
        XCTAssertEqual(LimitPolicy.decide(paused, bundleId: "com.video", category: nil, usedMinutes: 0, now: at(12)), .pause)
    }

    func testAlwaysAllowedWinsEverything() {
        var paused = base
        paused.pauseUntil = at(23)
        XCTAssertEqual(LimitPolicy.decide(paused, bundleId: "com.phone", category: nil, usedMinutes: 999, now: at(22)), .none)
    }

    func testEarlyBedtimeRunsUntilScheduledEnd() {
        var early = base
        early.bedtimeFrom = at(19, 30)
        XCTAssertTrue(LimitPolicy.isDowntime(early, now: at(20)))
        XCTAssertTrue(LimitPolicy.isDowntime(early, now: at(23)))
        XCTAssertFalse(LimitPolicy.isDowntime(early, now: at(19)))
    }

    func testNoLimitMeansNoDailyBlock() {
        var unlimited = base
        unlimited.limits.dailyLimitMinutes = 0
        XCTAssertNil(LimitPolicy.minutesLeft(unlimited, usedMinutes: 500, now: at(12)))
        XCTAssertEqual(LimitPolicy.decide(unlimited, bundleId: "com.video", category: nil, usedMinutes: 500, now: at(12)), .none)
    }

    func testModelsRoundTripTheAndroidWireFormat() throws {
        let json = #"{"id":1761900000000,"minutes":25,"requestedAt":1761900000000,"status":"PENDING","reason":"FINISH_GAME"}"#
        let r = try JSONDecoder().decode(TimeRequest.self, from: Data(json.utf8))
        XCTAssertEqual(r.reason, .finishGame)
        XCTAssertEqual(r.status, .pending)
        XCTAssertNil(r.grantedMinutes)
    }
}

/// The keyboard extension links SafeFrameKit only; it must never be able to reach the network.
final class KeyboardIsolationTests: XCTestCase {
    func testSafeFrameKitHasNoNetworkingCode() throws {
        let sources = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("Sources/SafeFrameKit")
        let files = try XCTUnwrap(FileManager.default.enumerator(atPath: sources.path)).compactMap { $0 as? String }.filter { $0.hasSuffix(".swift") }
        XCTAssertFalse(files.isEmpty)
        let forbidden = ["URLSession", "URLRequest", "FoundationNetworking", "Network.framework", "import Network", "NWConnection", "CFStream"]
        for file in files {
            let text = try String(contentsOf: sources.appendingPathComponent(file), encoding: .utf8)
            for word in forbidden {
                XCTAssertFalse(text.contains(word), "\(file) mentions \(word); networking belongs in SafeFrameSync")
            }
        }
    }
}
