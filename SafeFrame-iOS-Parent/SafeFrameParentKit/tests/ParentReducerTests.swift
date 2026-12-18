import Foundation
import XCTest
@testable import SafeFrameParentKit

func incoming(_ type: String, _ body: [String: Any], sentAt: Int64 = 0, id: String = UUID().uuidString) -> Incoming {
    Incoming(id: id, sender: "child", message: try! WireMessage(type: type, object: body, sentAt: sentAt))
}

/// Round-trips a body through real JSON bytes, as the relay would deliver it.
func roundTrip(_ body: [String: Any]) -> JSONBody {
    JSONBody(data: try! JSONSerialization.data(withJSONObject: body))
}

final class ParentReducerTests: XCTestCase {
    let now: Int64 = 1_764_000_000_000

    func testTimeRequestIsAddedOnceAndExpiresTheOlderOne() {
        var s = ParentState()
        let e1 = ParentReducer.handle(incoming(WireMessage.timeRequest, ["id": now - 1000, "minutes": 20, "requestedAt": now - 1000]), state: &s, now: now)
        XCTAssertEqual(e1.count, 1)
        let e2 = ParentReducer.handle(incoming(WireMessage.timeRequest, ["id": now - 1000, "minutes": 20, "requestedAt": now - 1000]), state: &s, now: now)
        XCTAssertTrue(e2.isEmpty, "duplicate id")
        _ = ParentReducer.handle(incoming(WireMessage.timeRequest, ["id": now, "minutes": 500, "reason": "READING", "requestedAt": now]), state: &s, now: now)
        XCTAssertEqual(s.requests.count, 2)
        XCTAssertEqual(s.requests[0].minutes, 120, "clamped to 120")
        XCTAssertEqual(s.requests[0].reason, .reading)
        XCTAssertEqual(s.requests[1].status, .expired)
        XCTAssertEqual(s.pendingRequest?.id, now)
    }

    func testAnswerClampsAndBuildsAndroidBody() throws {
        var s = ParentState()
        _ = ParentReducer.handle(incoming(WireMessage.timeRequest, ["id": now, "minutes": 30, "requestedAt": now]), state: &s, now: now)
        let out = try XCTUnwrap(ParentReducer.answer(requestId: now, approve: true, granted: 200, state: &s))
        XCTAssertEqual(out.type, "time_answer")
        let b = roundTrip(out.body)
        XCTAssertEqual(b.int64("requestId"), now)
        XCTAssertEqual(b.bool("approved"), true)
        XCTAssertEqual(b.int("grantedMinutes"), 120)
        XCTAssertEqual(s.requests[0].status, .approved)
        XCTAssertNil(ParentReducer.answer(requestId: 42, approve: true, granted: nil, state: &s))
    }

    func testProtectionPauseRequestIsDistinctAndTurnsProtectionOffWhenApproved() throws {
        var s = ParentState()
        s.protection.enabled = true
        let eTime = ParentReducer.handle(incoming(WireMessage.timeRequest, ["id": now - 500, "minutes": 20, "requestedAt": now - 500]), state: &s, now: now)
        let ePause = ParentReducer.handle(incoming(WireMessage.pauseRequest, ["id": now, "requestedAt": now]), state: &s, now: now)
        XCTAssertEqual(eTime.count, 1)
        XCTAssertEqual(ePause.count, 1)
        XCTAssertEqual(s.openRequests(now: now).count, 2, "time request and protection pause stay distinct")
        let pauseReq = try XCTUnwrap(s.requests.first { $0.id == now })
        XCTAssertTrue(pauseReq.isProtectionPause)
        XCTAssertEqual(pauseReq.minutes, 0)

        let out = ParentReducer.answerAll(requestId: now, approve: true, granted: nil, state: &s, now: now + 10)
        XCTAssertEqual(out.count, 2, "pause_answer + protection_update")
        XCTAssertEqual(out[0].type, WireMessage.pauseAnswer)
        let ans = roundTrip(out[0].body)
        XCTAssertEqual(ans.int64("requestId"), now)
        XCTAssertEqual(ans.bool("approved"), true)
        XCTAssertEqual(out[1].type, WireMessage.protectionUpdate)
        XCTAssertEqual(roundTrip(out[1].body).object("protection")?.bool("enabled"), false)
        XCTAssertFalse(s.protection.enabled)
        XCTAssertEqual(s.sent.protection, now + 10)
        XCTAssertEqual(s.bonusMinutes, 0)
    }

    func testDeniedProtectionPauseKeepsProtectionOn() {
        var s = ParentState()
        s.protection.enabled = true
        _ = ParentReducer.handle(incoming(WireMessage.pauseRequest, ["id": now, "requestedAt": now]), state: &s, now: now)
        let out = ParentReducer.answerAll(requestId: now, approve: false, granted: nil, state: &s, now: now + 10)
        XCTAssertEqual(out.count, 1)
        XCTAssertEqual(out[0].type, WireMessage.pauseAnswer)
        XCTAssertEqual(roundTrip(out[0].body).bool("approved"), false)
        XCTAssertTrue(s.protection.enabled)
        XCTAssertEqual(s.requests.first?.status, .denied)
    }

    func testSignalsDedupAndSosCarriesLocation() {
        var s = ParentState()
        let body: [String: Any] = ["category": "SOS", "severity": "HIGH", "atMillis": now, "lat": 47.5, "lon": 19.05, "accuracy": 10.0, "speed": -1.0, "locAt": now]
        XCTAssertEqual(ParentReducer.handle(incoming(WireMessage.signal, body), state: &s, now: now).count, 1)
        XCTAssertTrue(ParentReducer.handle(incoming(WireMessage.signal, body), state: &s, now: now).isEmpty)
        XCTAssertEqual(s.signals.first?.location?.latitude, 47.5)
        XCTAssertTrue(ParentReducer.handle(incoming(WireMessage.signal, ["category": "NOPE", "severity": "HIGH", "atMillis": now]), state: &s, now: now).isEmpty)
        XCTAssertEqual(s.unreadSignals(), 1)
    }

    func testHeartbeatUpdatesStatusAndWarnsOnceOnLowBattery() {
        var s = ParentState()
        s.child.batteryPct = 40
        let hb: [String: Any] = ["usedMinutes": 61, "dayKey": LimitPolicy.dayKey(now), "week": [1, 2, 3, 4, 5, 6, 61], "limitMinutes": 90,
                                 "bonusMinutes": 15, "bonusDay": LimitPolicy.dayKey(now), "pauseUntil": 0, "bedtimeFrom": 0,
                                 "childName": "  Bence  ", "screenProtection": true, "usageAccess": false, "versionCode": 60,
                                 "versionName": "2.10.1", "coveredToday": 4, "battery": 10, "charging": false]
        let e = ParentReducer.handle(incoming(WireMessage.heartbeat, hb, sentAt: now - 500), state: &s, now: now)
        XCTAssertEqual(e, [.childBatteryLow(10)])
        XCTAssertEqual(s.childName, "Bence")
        XCTAssertEqual(s.usedToday(now: now), 61)
        XCTAssertEqual(s.limits.dailyLimitMinutes, 90)
        XCTAssertEqual(LimitPolicy.minutesLeft(s, now: now), 90 + 15 - 61)
        XCTAssertEqual(s.childProtectionRunning, true)
        XCTAssertEqual(s.childUsageAccess, false)
        XCTAssertEqual(s.child.week.count, 7)
        XCTAssertEqual(s.child.coveredToday, 4)
        XCTAssertEqual(s.child.charging, false)
        XCTAssertEqual(s.child.lastSeenAt, now - 500)
        XCTAssertTrue(ParentReducer.handle(incoming(WireMessage.heartbeat, hb), state: &s, now: now).isEmpty, "warned once")
    }

    func testOldHeartbeatWithoutNewFieldsKeepsKnownValues() {
        var s = ParentState()
        s.child.batteryPct = 55
        s.childProtectionRunning = true
        _ = ParentReducer.handle(incoming(WireMessage.heartbeat, ["usedMinutes": 3, "limitMinutes": 60]), state: &s, now: now)
        XCTAssertEqual(s.child.batteryPct, 55)
        XCTAssertEqual(s.childProtectionRunning, true)
    }

    func testLocationOnlyNewerAndPlausible() {
        var s = ParentState()
        func loc(_ at: Int64, lat: Double = 47.5) -> Incoming { incoming(WireMessage.location, ["lat": lat, "lon": 19.0, "accuracy": 10.0, "speed": 2.0, "at": at]) }
        XCTAssertEqual(ParentReducer.handle(loc(now - 1000), state: &s, now: now), [.locationUpdated])
        XCTAssertTrue(ParentReducer.handle(loc(now - 2000), state: &s, now: now).isEmpty, "older")
        XCTAssertTrue(ParentReducer.handle(loc(now + 10 * 60_000), state: &s, now: now).isEmpty, "future")
        XCTAssertTrue(ParentReducer.handle(loc(now, lat: 95), state: &s, now: now).isEmpty, "invalid")
        XCTAssertEqual(s.location?.motion, .walking)
    }

    func testPlacesEnterAndLeaveWithMargin() throws {
        var s = ParentState()
        let home = try XCTUnwrap(ParentReducer.addPlace(name: " Otthon ", latitude: 47.5, longitude: 19.0, state: &s, now: now))
        XCTAssertEqual(home.name, "Otthon")
        let inside = incoming(WireMessage.location, ["lat": 47.5005, "lon": 19.0, "accuracy": 10.0, "speed": 0.0, "at": now - 3000])
        XCTAssertEqual(ParentReducer.handle(inside, state: &s, now: now), [.placesChanged(entered: [home], left: [])])
        // ~170 m: outside the 150 m radius but inside radius + 40 m margin → still inside.
        let edge = incoming(WireMessage.location, ["lat": 47.50153, "lon": 19.0, "accuracy": 10.0, "speed": 0.0, "at": now - 2000])
        XCTAssertEqual(ParentReducer.handle(edge, state: &s, now: now), [.locationUpdated])
        let away = incoming(WireMessage.location, ["lat": 47.51, "lon": 19.0, "accuracy": 10.0, "speed": 0.0, "at": now - 1000])
        XCTAssertEqual(ParentReducer.handle(away, state: &s, now: now), [.placesChanged(entered: [], left: [home])])
    }

    func testAppListSortedAndProtectionBody() {
        var s = ParentState()
        _ = ParentReducer.handle(incoming(WireMessage.appList, ["apps": [["p": "b.pkg", "l": "Zebra"], ["p": "a.pkg", "l": "alma"], ["p": "", "l": "x"], ["p": "c.pkg"]], "at": now]), state: &s, now: now)
        XCTAssertEqual(s.childApps.map(\.label), ["alma", "c.pkg", "Zebra"])

        var p = ScreenProtection()
        p.enabled = true; p.allApps = false; p.watchedApps = ["b.pkg", "a.pkg"]; p.frequency = .saver; p.familyDns = "bogus"
        let out = ParentReducer.updateProtection(p, state: &s, now: now)
        let body = roundTrip(out.body).object("protection")!
        XCTAssertEqual(body.bool("enabled"), true)
        XCTAssertEqual(body.bool("allApps"), false)
        XCTAssertEqual(JSONBody.strings(body.raw["apps"]), ["a.pkg", "b.pkg"])
        XCTAssertEqual(body.string("frequency"), "SAVER")
        XCTAssertEqual(body.string("familyDns"), "", "unknown provider is sent as off")
        XCTAssertEqual(body.int64("revision"), now)
        XCTAssertEqual(WireCodec.parseProtection(body).watchedApps, ["a.pkg", "b.pkg"])
    }

    func testLimitsBodyHasEveryAndroidKeyAndRoundTrips() {
        var s = ParentState()
        s.childName = "Bence"
        var l = Limits()
        l.dailyLimitMinutes = 90; l.weekendLimitMinutes = 150; l.downtimeWeekends = false
        l.blockedCategories = [.game, .social]
        l.school = Schedule(startMinute: 480, endMinute: 840, enabled: true); l.schoolBlocked = [.video]
        let out = ParentReducer.updateLimits(l, state: &s, now: now)
        XCTAssertEqual(out.type, "limits_update")
        let b = roundTrip(out.body)
        XCTAssertEqual(b.int64("revision"), now)
        let o = b.object("limits")!
        for key in ["dailyLimitMinutes", "downtime", "alwaysAllowed", "blockedCategories", "weekendLimitMinutes", "downtimeWeekends", "school", "schoolBlocked", "childName"] {
            XCTAssertTrue(o.has(key), key)
        }
        XCTAssertEqual(o.string("childName"), "Bence")
        XCTAssertEqual(o.object("downtime")?.int("startMinute"), 21 * 60)
        XCTAssertEqual(WireCodec.parseLimits(o), l)
    }

    func testQuickActionsMatchChildRules() {
        var s = ParentState()
        let out = ParentReducer.quick(.pauseNow, minutes: 30, state: &s, now: now)
        XCTAssertEqual(s.pauseUntil, now + 30 * 60_000)
        XCTAssertEqual(roundTrip(out.body).string("action"), "PAUSE_NOW")
        XCTAssertEqual(roundTrip(out.body).int("minutes"), 30)
        _ = ParentReducer.quick(.pauseNow, state: &s, now: now)
        XCTAssertEqual(s.pauseUntil, now + 12 * 3_600_000)
        XCTAssertFalse(roundTrip(ParentReducer.quick(.plus15, state: &s, now: now).body).has("minutes"))
        _ = ParentReducer.quick(.plus15, state: &s, now: now)
        XCTAssertEqual(LimitPolicy.bonusToday(s, now: now), 30)
        _ = ParentReducer.quick(.bedtimeNow, state: &s, now: now)
        XCTAssertEqual(s.bedtimeFrom, now)
        _ = ParentReducer.quick(.bedtimeEnd, state: &s, now: now)
        XCTAssertEqual(s.bedtimeFrom, 0)
    }

    func testAgreementSanitizedBothWays() {
        var s = ParentState()
        let out = ParentReducer.updateAgreement(Agreement(rules: ["  a   b ", "", String(repeating: "x", count: 300)], parentConfirmedAt: now), state: &s, now: now)
        XCTAssertEqual(s.agreement.rules.count, 2)
        XCTAssertEqual(s.agreement.rules[0], "a b")
        XCTAssertEqual(s.agreement.rules[1].count, 140)
        let back = WireCodec.parseAgreement(roundTrip(out.body).object("agreement")!)
        XCTAssertEqual(back, s.agreement)
        _ = ParentReducer.handle(incoming(WireMessage.agreementUpdate, ["agreement": ["rules": ["x"], "childConfirmedAt": now], "revision": now]), state: &s, now: now)
        XCTAssertEqual(s.agreement.childConfirmedAt, now)
    }

    func testChildOnlyTypesAreIgnored() {
        var s = ParentState()
        let before = s
        for t in [WireMessage.timeAnswer, WireMessage.pauseAnswer, WireMessage.limitsUpdate, WireMessage.quickAction, WireMessage.protectionUpdate, WireMessage.appListRequest] {
            XCTAssertTrue(ParentReducer.handle(incoming(t, ["limits": ["dailyLimitMinutes": 5], "action": "PLUS_15"]), state: &s, now: now).isEmpty)
        }
        XCTAssertEqual(s, before)
    }

    func testStateIsCodable() throws {
        var s = DemoChild.initialParentState(now: now)
        s.location = ChildLocation(latitude: 1, longitude: 2, accuracy: 3, speed: 4, atMillis: now)
        let back = try JSONDecoder().decode(ParentState.self, from: JSONEncoder().encode(s))
        XCTAssertEqual(back, s)
    }
}

final class PinTests: XCTestCase {
    func testPbkdf2Rfc7914Vector() {
        let out = Pbkdf2.sha256(password: Data("passwd".utf8), salt: Data("salt".utf8), iterations: 1, length: 64)
        XCTAssertEqual(out.map { String(format: "%02x", $0) }.joined(),
                       "55ac046e56e3089fec1691c22544b605f94185216dde0465e68b9d57c20dacbc49ca9cccf179b645991664b39d77ef317c71b845b1e30bd509112041d3a19783")
    }

    func testRecordMatchesAndNewestWins() {
        let r = PinRecord.make(pin: "4821", now: 1000, iterations: 10_000)
        XCTAssertTrue(r.matches("4821"))
        XCTAssertFalse(r.matches("4822"))
        XCTAssertEqual(r.salt.count, 32)
        let older = PinRecord(salt: r.salt, hash: r.hash, iterations: r.iterations, setAt: 999)
        XCTAssertNil(PinRecord.newest(current: r, incoming: older))
        XCTAssertNotNil(PinRecord.newest(current: older, incoming: r))
        XCTAssertNil(PinRecord.newest(current: nil, incoming: PinRecord(salt: Data(count: 4), hash: r.hash, iterations: 10_000, setAt: 5000)))
    }

    func testPinUpdateRoundTripsThroughWire() {
        let r = PinRecord.make(pin: "1234", now: 77, iterations: 10_000)
        var s = ParentState()
        let e = ParentReducer.handle(incoming(WireMessage.pinUpdate, ParentReducer.pin(r).body), state: &s, now: 100)
        XCTAssertEqual(e, [.pinUpdate(r)])
    }

    func testLockoutDoubles() {
        var l = PinLockout()
        for _ in 0..<4 { l.fail(now: 0) }
        XCTAssertEqual(l.remainingSeconds(now: 0), 0)
        l.fail(now: 0)
        XCTAssertEqual(l.remainingSeconds(now: 0), 30)
        l.fail(now: 0)
        XCTAssertEqual(l.remainingSeconds(now: 0), 60)
    }
}

final class LimitPolicyTests: XCTestCase {
    override func setUp() {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = TimeZone(identifier: "Europe/Budapest")!
        LimitPolicy.calendar = c
    }

    func millis(_ y: Int, _ m: Int, _ d: Int, _ h: Int, _ min: Int) -> Int64 {
        LimitPolicy.calendar.date(from: DateComponents(year: y, month: m, day: d, hour: h, minute: min))!.millis
    }

    func testWeekendLimitAndDowntimeWeekends() {
        var s = ParentState()
        s.limits.weekendLimitMinutes = 200
        let saturday = millis(2026, 11, 28, 12, 0), friday = millis(2026, 11, 27, 22, 0), thursday = millis(2026, 11, 26, 22, 0)
        XCTAssertEqual(LimitPolicy.dailyLimitFor(s.limits, now: saturday), 200)
        XCTAssertEqual(LimitPolicy.dailyLimitFor(s.limits, now: thursday), 120)
        XCTAssertTrue(LimitPolicy.isDowntime(s, now: friday))
        s.limits.downtimeWeekends = false
        XCTAssertFalse(LimitPolicy.isDowntime(s, now: friday))
        XCTAssertTrue(LimitPolicy.isDowntime(s, now: thursday))
        XCTAssertFalse(LimitPolicy.isDowntime(s, now: millis(2026, 11, 28, 6, 0)), "Saturday morning belongs to Friday night")
    }

    func testSchoolOnlyOnWeekdays() {
        var l = Limits()
        l.school.enabled = true
        XCTAssertTrue(LimitPolicy.isSchoolTime(l, now: millis(2026, 11, 26, 9, 0)))
        XCTAssertFalse(LimitPolicy.isSchoolTime(l, now: millis(2026, 11, 28, 9, 0)))
    }

    func testDayKeyMatchesAndroidShape() {
        XCTAssertEqual(LimitPolicy.dayKey(millis(2026, 1, 1, 0, 30)), 2026_001)
        XCTAssertEqual(LimitPolicy.dayKey(millis(2026, 12, 31, 23, 59)), 2026_365)
    }
}

final class AgePresetTests: XCTestCase {
    func testPresetsMatchAndroid() {
        let l = AgePreset.age6to9.apply(to: Limits())
        XCTAssertEqual(l.dailyLimitMinutes, 60)
        XCTAssertEqual(l.downtime, Schedule(startMinute: 19 * 60 + 30, endMinute: 7 * 60, enabled: true))
        XCTAssertEqual(l.blockedCategories, [.social])
        XCTAssertTrue(l.school.enabled)
        let p = AgePreset.age16plus.apply(to: ScreenProtection())
        XCTAssertTrue(p.enabled)
        XCTAssertTrue(p.allApps)
        XCTAssertEqual(p.frequency, .balanced)
        XCTAssertEqual(AgePreset.age13to15.apply(to: Limits()).downtime.endMinute, 6 * 60 + 30)
    }
}
