import Foundation
import XCTest
@testable import SafeFrameParentKit

/// The widget snapshot (iOS parent widgets): unknowns stay nil, household order, no secrets,
/// Live Activity wants, deep links and queued widget actions.
final class WidgetSnapshotTests: XCTestCase {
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

    private func reported(_ used: Int, limit: Int = 120) -> ParentState {
        var s = ParentState()
        s.limits.dailyLimitMinutes = limit
        s.child.lastSeenAt = now - 60_000
        s.usedMinutes = used
        s.usedDayKey = LimitPolicy.dayKey(now)
        return s
    }

    private func build(_ s: ParentState, id: String = "fam-a", name: String = "Bence") -> WidgetChild {
        WidgetSnapshotBuilder.child(.init(id: id, name: name, state: s), now: now)
    }

    func testUnknownMinutesStayNilNeverZero() {
        var s = ParentState()
        s.limits.dailyLimitMinutes = 120
        let c = build(s)
        XCTAssertNil(c.usedMinutes, "no heartbeat yet: unknown, not 0")
        XCTAssertNil(c.minutesLeft, "minutes left unknown without today's minutes")
        XCTAssertEqual(c.limitMinutes, 120)
        XCTAssertNil(c.fractionLeft(now: now))

        s.limits.dailyLimitMinutes = 0
        let noLimit = build(s)
        XCTAssertNil(noLimit.limitMinutes, "no limit is nil, not 0")
        XCTAssertNil(noLimit.minutesLeft)
    }

    func testYesterdaysMinutesAreNotToday() {
        var s = reported(50)
        s.usedDayKey = LimitPolicy.dayKey(at(3, 18))
        XCTAssertNil(build(s).usedMinutes)
    }

    func testMinutesLeftWithBonusAndNewDayHidesThem() {
        var s = reported(100)
        s.bonusMinutes = 15
        s.bonusDay = LimitPolicy.dayKey(now)
        let c = build(s)
        XCTAssertEqual(c.usedMinutes, 100)
        XCTAssertEqual(c.limitMinutes, 135)
        XCTAssertEqual(c.minutesLeft, 35)
        XCTAssertEqual(c.fractionLeft(now: now)!, 35.0 / 135.0, accuracy: 0.0001)
        // The widget still holds this snapshot after midnight: the figures belong to yesterday.
        XCTAssertNil(c.minutesLeft(now: at(5, 0, 5)))
        XCTAssertNil(c.usedMinutes(now: at(5, 0, 5)))
        XCTAssertEqual(c.minutesLeft(now: at(4, 23, 59)), 35)
    }

    func testUsedOverLimitIsZeroLeftNotNegative() {
        XCTAssertEqual(build(reported(150)).minutesLeft, 0)
    }

    func testProtectionStates() {
        var s = ParentState()
        XCTAssertEqual(build(s).protection, .off)
        s.protection.enabled = true
        XCTAssertEqual(build(s).protection, .unknown)
        s.childProtectionRunning = true
        XCTAssertEqual(build(s).protection, .running)
        s.childProtectionRunning = false
        XCTAssertEqual(build(s).protection, .stopped)
    }

    func testPauseAndDowntime() {
        var s = ParentState()
        s.limits.downtime.enabled = false
        s.pauseUntil = now + 30 * 60_000
        let c = build(s)
        XCTAssertEqual(c.pausedUntil, now + 30 * 60_000)
        XCTAssertFalse(c.downtime)
        s.pauseUntil = now - 1
        XCTAssertNil(build(s).pausedUntil)
    }

    func testRequestsOpenFirstAndRecentAnsweredKept() {
        var s = ParentState()
        s.requests = [
            TimeRequest(id: 3, minutes: 30, requestedAt: now - 60_000, reason: .homework),
            TimeRequest(id: 1, minutes: 20, requestedAt: now - 3 * 3_600_000),               // stale, too old to keep
            TimeRequest(id: 2, minutes: 0, requestedAt: now - 5 * 60_000, kind: .protectionPause),
            TimeRequest(id: 4, minutes: 15, requestedAt: now - 10 * 60_000, status: .approved, grantedMinutes: 15)
        ]
        let c = build(s)
        XCTAssertEqual(c.requests.map(\.id), [4, 2, 3], "oldest first, the 3 h old one dropped")
        XCTAssertEqual(c.openRequests(now: now).map(\.id), [2, 3])
        XCTAssertTrue(c.openRequests(now: now)[0].isProtectionPause)
        XCTAssertEqual(c.requests.first { $0.id == 4 }?.grantedMinutes, 15)
        XCTAssertEqual(c.requests.first { $0.id == 3 }?.reason, .homework)
        // Two hours later the open one has expired for the widget too.
        XCTAssertTrue(c.openRequests(now: now + TimeRequest.expiryMs + 1).isEmpty)
    }

    func testStaleRequestIsReportedExpired() {
        var s = ParentState()
        s.requests = [TimeRequest(id: 9, minutes: 30, requestedAt: now - TimeRequest.expiryMs - 60_000)]
        let c = build(s)
        XCTAssertEqual(c.requests.first?.status, .expired)
        XCTAssertTrue(c.openRequests(now: now).isEmpty)
    }

    func testLastAlertSosAndLocationWithoutCoordinates() {
        var s = ParentState()
        let loc = ChildLocation(latitude: 47.5, longitude: 19.3, accuracy: 20, speed: 0, atMillis: now - 120_000)
        s.location = loc
        s.places = [Place(id: "home", name: "Otthon", latitude: 47.5, longitude: 19.3)]
        s.insidePlaces = ["home"]
        s.child.batteryPct = 42
        s.child.charging = true
        s.signals = [
            SafetySignal(category: .bullying, severity: .medium, atMillis: now - 7_200_000),
            SafetySignal(category: .sos, severity: .high, atMillis: now - 600_000, location: loc)
        ]
        let c = build(s)
        XCTAssertEqual(c.lastAlert, WidgetAlert(category: .sos, severity: .high, at: now - 600_000))
        XCTAssertEqual(c.sos, WidgetSos(at: now - 600_000, hasLocation: true))
        XCTAssertEqual(c.location, WidgetLocation(placeName: "Otthon", updatedAt: now - 120_000))
        XCTAssertEqual(c.batteryPct, 42)
        XCTAssertEqual(c.charging, true)
        XCTAssertEqual(c.unreadAlerts, 2)

        s.insidePlaces = []
        XCTAssertNil(build(s).location?.placeName, "not in a saved place: no name, and no coordinates either")

        // The encoded snapshot carries no coordinates.
        let json = String(decoding: try! WidgetSnapshot(generatedAt: now, paired: true, demo: false, children: [build(s)]).encoded(), as: UTF8.self)
        XCTAssertFalse(json.contains("47.5"))
        XCTAssertFalse(json.contains("latitude"))
    }

    func testSosOlderThanAnHourIsNotActive() {
        var s = ParentState()
        s.signals = [SafetySignal(category: .sos, severity: .high, atMillis: now - WidgetSnapshot.sosActiveMs - 1)]
        XCTAssertNil(build(s).sos)
        s.signals = [SafetySignal(category: .sos, severity: .high, atMillis: now - 1000)]
        let c = build(s)
        XCTAssertNotNil(c.activeSos(now: now))
        XCTAssertNil(c.activeSos(now: now + WidgetSnapshot.sosActiveMs), "the widget lets it go after an hour by itself")
        XCTAssertEqual(c.sos?.hasLocation, false)
    }

    func testHouseholdOrderCapAndDemo() {
        let inputs = (0..<10).map { WidgetSnapshotBuilder.Input(id: "f\($0)", name: "Gyerek \($0)", state: ParentState()) }
        let snap = WidgetSnapshotBuilder.build(inputs, paired: true, demo: false, now: now)
        XCTAssertEqual(snap.children.count, Household.maxChildren)
        XCTAssertEqual(snap.children.first?.id, "f0")
        XCTAssertEqual(snap.child(nil)?.id, "f0", "no choice = the first child")
        XCTAssertEqual(snap.child("f3")?.name, "Gyerek 3")
        XCTAssertNil(snap.child("missing"))
        XCTAssertTrue(WidgetSnapshotBuilder.build([], paired: false, demo: true, now: now).paired, "demo counts as set up")
        XCTAssertFalse(WidgetSnapshot.empty(now: now).paired)
    }

    func testRoundTripAndSameContent() throws {
        var s = reported(30)
        s.requests = [TimeRequest(id: 5, minutes: 30, requestedAt: now - 1000, reason: .reading)]
        let a = WidgetSnapshotBuilder.build([.init(id: "f", name: "Anna", state: s)], paired: true, demo: false, now: now)
        let decoded = try XCTUnwrap(WidgetSnapshot.decode(a.encoded()))
        XCTAssertEqual(decoded, a)
        var b = a
        b.generatedAt += 5000
        XCTAssertTrue(a.sameContent(as: b))
        b.children[0].name = "Anna B"
        XCTAssertFalse(a.sameContent(as: b))
        XCTAssertNil(WidgetSnapshot.decode(Data("{}".utf8)))
        var newer = a
        newer.version = WidgetSnapshot.currentVersion + 1
        XCTAssertNil(WidgetSnapshot.decode(try newer.encoded()), "a file from a newer app is not guessed at")
    }

    func testLiveActivityWants() {
        var a = ParentState()
        a.requests = [
            TimeRequest(id: 2, minutes: 30, requestedAt: now - 60_000),
            TimeRequest(id: 1, minutes: 15, requestedAt: now - 120_000)
        ]
        var b = ParentState()
        b.signals = [SafetySignal(category: .sos, severity: .high, atMillis: now - 30_000)]
        b.requests = [TimeRequest(id: 7, minutes: 0, requestedAt: now - 300_000, kind: .protectionPause)]
        let snap = WidgetSnapshotBuilder.build([.init(id: "a", name: "Anna", state: a), .init(id: "b", name: "Bence", state: b)],
                                               paired: true, demo: false, now: now)
        let wants = snap.liveActivityWants(now: now)
        XCTAssertEqual(wants.map(\.key), ["sos-b-\(now - 30_000)", "req-b-7", "req-a-1"],
                       "SOS first; one request per child, the oldest, oldest child first")
        XCTAssertTrue(WidgetSnapshot.empty(now: now).liveActivityWants(now: now).isEmpty)

        var answered = a
        _ = ParentReducer.answerAll(requestId: 1, approve: true, granted: nil, state: &answered, now: now)
        let after = WidgetSnapshotBuilder.build([.init(id: "a", name: "Anna", state: answered)], paired: true, demo: false, now: now)
        XCTAssertEqual(after.finalStatus(childId: "a", requestId: 1), .approved)
        XCTAssertEqual(after.liveActivityWants(now: now).map(\.key), ["req-a-2"])
        XCTAssertNil(after.finalStatus(childId: "a", requestId: 99))
    }

    func testRequestActivitiesAreCapped() {
        let inputs = (0..<5).map { i -> WidgetSnapshotBuilder.Input in
            var s = ParentState()
            s.requests = [TimeRequest(id: Int64(i), minutes: 10, requestedAt: now - Int64(i) * 1000)]
            return .init(id: "f\(i)", name: "\(i)", state: s)
        }
        let wants = WidgetSnapshotBuilder.build(inputs, paired: true, demo: false, now: now).liveActivityWants(now: now)
        XCTAssertEqual(wants.count, WidgetSnapshot.maxRequestActivities)
    }

    func testDeepLinks() {
        let links: [WidgetDeepLink] = [.today(child: "abc_-1", request: 42), .today(child: nil, request: nil),
                                       .location(child: "x"), .directions(child: "y"), .location(child: nil)]
        for l in links { XCTAssertEqual(WidgetDeepLink.parse(l.url), l, l.url.absoluteString) }
        XCTAssertEqual(WidgetDeepLink.today(child: "f", request: 7).url.absoluteString, "safeframe://today?child=f&request=7")
        XCTAssertNil(WidgetDeepLink.parse(URL(string: "safeframe://pair?f=1&t=2")!), "the pairing link stays the pairing screen's")
        XCTAssertNil(WidgetDeepLink.parse(URL(string: "https://today?child=x")!))
        XCTAssertEqual(WidgetDeepLink.parse(URL(string: "safeframe://today?child=&request=nope")!), .today(child: nil, request: nil))
    }

    func testPendingActionsRunOnceAndNotLate() {
        let approve = WidgetAction.answer(childId: "a", requestId: 1, approve: true, minutes: nil, note: nil)
        let plus = WidgetAction.plus15(childId: nil)
        let items = [
            PendingWidgetAction(action: plus, at: now - 2000),
            PendingWidgetAction(action: approve, at: now - 5000),
            PendingWidgetAction(action: approve, at: now - 4000),
            PendingWidgetAction(action: .plus15(childId: "b"), at: now - PendingWidgetAction.maxAgeMs - 1)
        ]
        XCTAssertEqual(PendingWidgetAction.runnable(items, now: now), [approve, plus])
        let data = try! JSONEncoder().encode(items)
        XCTAssertEqual(try! JSONDecoder().decode([PendingWidgetAction].self, from: data), items)
    }
}
