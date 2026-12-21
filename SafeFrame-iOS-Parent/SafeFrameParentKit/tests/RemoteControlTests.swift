import Foundation
import XCTest
@testable import SafeFrameParentKit

/// 1.3.0 (Android 2.17.0): remote control of the child's phone. docs/test-vectors/remote-control.json
/// is the same file the Kotlin RemoteControlTest reads.
final class RemoteControlTests: XCTestCase {
    let now: Int64 = 1_764_763_200_000

    func vectors() throws -> JSONBody { JSONBody(try json(try repoFile("docs/test-vectors/remote-control.json"))) }

    func settings(_ o: JSONBody) -> ChildSettings {
        ChildSettings(keyboardNudges: o.bool("keyboardNudges")!, haptics: o.bool("haptics")!, plateDebug: o.bool("plateDebug")!,
                      detectionLog: o.bool("detectionLog")!, revision: o.int64("revision")!)
    }

    func strings(_ a: [Any]?) -> [String] { (a ?? []).compactMap { $0 as? String } }

    // MARK: Shared vectors

    func testCapsMatchVectors() throws {
        let c = try XCTUnwrap(try vectors().object("caps"))
        XCTAssertEqual(Set(strings(c.array("all"))), Caps.all)
        for case let raw as [String: Any] in c.array("managesChild") ?? [] {
            let v = JSONBody(raw)
            XCTAssertEqual(Caps.parentManagesChild(Set(strings(v.array("caps")))), v.bool("expect"), "\(raw)")
        }
    }

    func testSettingsMatchVectors() throws {
        let s = try XCTUnwrap(try vectors().object("childSettings"))
        let full = try XCTUnwrap(s.object("full"))
        let parsed = WireCodec.parseSettings(try XCTUnwrap(full.object("wire")))
        XCTAssertEqual(parsed, settings(try XCTUnwrap(full.object("expect"))))
        XCTAssertEqual(WireCodec.parseSettings(roundTrip(WireCodec.settings(parsed))), parsed)
        let partial = try XCTUnwrap(s.object("partialKeepsBase"))
        XCTAssertEqual(WireCodec.parseSettings(try XCTUnwrap(partial.object("wire")), base: settings(try XCTUnwrap(partial.object("base")))),
                       settings(try XCTUnwrap(partial.object("expect"))))
    }

    func testOutgoingTelemetryAlwaysOnMatchesVector() throws {
        let v = try XCTUnwrap(try vectors().object("childSettings")?.object("outgoingAlwaysOn"))
        let expected = settings(try XCTUnwrap(v.object("expect")))
        var s = ParentState()
        let out = ParentReducer.updateChildSettings(settings(try XCTUnwrap(v.object("input"))), state: &s, now: expected.revision)
        let body = try XCTUnwrap(roundTrip(out.body).object("settings"))
        XCTAssertEqual(WireCodec.parseSettings(body), expected)
        XCTAssertEqual(s.childSettings, expected)
        XCTAssertEqual(body.bool("detectionLog"), true)
    }

    func testDeviceMatchesVectors() throws {
        let d = try XCTUnwrap(try vectors().object("device"))
        let full = try XCTUnwrap(d.object("full"))
        let parsed = WireCodec.parseDevice(try XCTUnwrap(full.object("wire")))
        let e = try XCTUnwrap(full.object("expect"))
        XCTAssertEqual(parsed.overlay, e.bool("overlay"))
        XCTAssertEqual(parsed.notifications, e.bool("notifications"))
        XCTAssertEqual(parsed.keyboardEnabled, e.bool("keyboardEnabled"))
        XCTAssertEqual(parsed.location, e.string("location"))
        XCTAssertEqual(parsed.uninstallProtection, e.bool("uninstallProtection"))
        XCTAssertEqual(parsed.batteryUnrestricted, e.bool("batteryUnrestricted"))
        XCTAssertEqual(parsed.dns, e.string("dns"))
        XCTAssertEqual(parsed.detectionLogFailing, e.bool("detectionLogFailing"))
        XCTAssertEqual(parsed.detectionLogSentAt, e.int64("detectionLogSentAt"))
        XCTAssertEqual(WireCodec.parseDevice(roundTrip(WireCodec.device(parsed))), parsed)
        let na = try XCTUnwrap(full.object("needsAttention"))
        XCTAssertEqual(parsed.needsAttention(protectionWanted: na.bool("protectionWanted")!, dnsWanted: na.bool("dnsWanted")!),
                       strings(na.array("expect")))
        let unknown = try XCTUnwrap(d.object("unknownValuesAreNotReported")?.object("wire"))
        XCTAssertEqual(WireCodec.parseDevice(unknown), ChildDeviceStatus())
    }

    func testApplyStateMatchesVectors() throws {
        for case let raw as [String: Any] in try vectors().array("applyState") ?? [] {
            let c = JSONBody(raw)
            XCTAssertEqual(
                ApplyState.of(sent: c.int64("sent")!, applied: c.int64("applied"), childReports: c.bool("childReports")!,
                              childUnderstands: c.bool("childUnderstands")!),
                ApplyState(rawValue: c.string("expect")!), "\(raw)")
        }
    }

    func testParentAdoptsReportOnlyWhereNothingIsPending() throws {
        let v = try XCTUnwrap(try vectors().object("heartbeatReport"))
        let sent = try XCTUnwrap(v.object("parentSent"))
        var s = ParentState()
        s.childName = "Anna"
        s.limits.dailyLimitMinutes = 120
        s.sent = SentRevisions(limits: sent.int64("limits")!, protection: sent.int64("protection")!, settings: sent.int64("settings")!)
        _ = ParentReducer.handle(incoming(WireMessage.heartbeat, try XCTUnwrap(v.object("heartbeat")).raw), state: &s, now: now)
        let e = try XCTUnwrap(v.object("expect"))
        XCTAssertEqual(s.childCaps, Set(strings(e.array("childCaps"))))
        let a = try XCTUnwrap(e.object("applied"))
        XCTAssertEqual(s.childApplied, AppliedRevisions(limits: a.int64("limits")!, protection: a.int64("protection")!, settings: a.int64("settings")!))
        XCTAssertEqual(e.bool("limitsPending"), true)
        XCTAssertEqual(s.limits.dailyLimitMinutes, 120, "pending: this phone's edit stays")
        XCTAssertEqual(s.childName, "Anna")
        XCTAssertEqual(s.protection.frequency.rawValue, e.string("protectionFrequency"))
        XCTAssertEqual(s.childSettings.keyboardNudges, e.bool("settingsKeyboardNudges"))
        XCTAssertEqual(s.childDevice.overlay, e.bool("deviceOverlay"))
        XCTAssertEqual(s.applyState(.limits), .pending)
        XCTAssertEqual(s.applyState(.protection), .applied)
    }

    // MARK: Behaviour

    func testOlderChildIsUnconfirmedAndSettingsUnsupported() {
        var s = ParentState()
        _ = ParentReducer.updateProtection(ScreenProtection(), state: &s, now: now)
        _ = ParentReducer.handle(incoming(WireMessage.heartbeat, ["usedMinutes": 3, "versionCode": 69]), state: &s, now: now)
        XCTAssertNil(s.childApplied)
        XCTAssertEqual(s.applyState(.protection), .unconfirmed)
        XCTAssertEqual(s.applyState(.settings), .unsupported)
    }

    func testUpdateChildSettingsRecordsRevisionAndBody() {
        var s = ParentState()
        let out = ParentReducer.updateChildSettings(ChildSettings(keyboardNudges: false), state: &s, now: now)
        XCTAssertEqual(out.type, "child_settings")
        let b = roundTrip(out.body).object("settings")!
        XCTAssertEqual(b.bool("keyboardNudges"), false)
        XCTAssertEqual(b.bool("detectionLog"), true)
        XCTAssertEqual(b.int64("revision"), now)
        XCTAssertTrue(s.childSettings.detectionLog)
        XCTAssertEqual(s.sent.settings, now)
        XCTAssertEqual(s.applyState(.settings), .unconfirmed, "no heartbeat yet")
    }

    func testHeartbeatPauseZerosStayOutOfDesiredLimits() {
        var s = ParentState()
        s.childName = "Old"
        var saved = Limits()
        saved.dailyLimitMinutes = 90
        s.limits = saved
        s.sent = SentRevisions(limits: 100, protection: 300, settings: 400)
        s.protection.enabled = false
        s.protection.revision = 300
        s.childSettings.keyboardNudges = false
        s.childSettings.revision = 400

        func heartbeat(_ appliedLimits: Int64, _ appliedProtection: Int64, _ appliedSettings: Int64,
                       _ limits: Limits, _ protection: ScreenProtection, _ settings: ChildSettings,
                       _ name: String) -> [String: Any] {
            ["caps": Array(Caps.all),
             "applied": ["limits": appliedLimits, "protection": appliedProtection, "settings": appliedSettings],
             "limitsNow": WireCodec.limits(limits, childName: "", withAllowedApps: true),
             "protectionNow": WireCodec.protection(protection),
             "settingsNow": WireCodec.settings(settings),
             "limitMinutes": limits.dailyLimitMinutes, "childName": name]
        }

        var pausedProtection = ScreenProtection()
        pausedProtection.enabled = false
        pausedProtection.revision = 300
        var pausedSettings = ChildSettings()
        pausedSettings.keyboardNudges = false
        pausedSettings.revision = 400
        _ = ParentReducer.handle(incoming(WireMessage.heartbeat, heartbeat(
            100, 300, 400, saved.pausedForProtectionStop(), pausedProtection, pausedSettings, "New")), state: &s, now: now)
        XCTAssertTrue(s.protectionPauseActive)
        XCTAssertEqual(s.limits.dailyLimitMinutes, 90)
        XCTAssertEqual(s.childName, "Old")

        // An iOS edit during the pause starts from the preserved 90, not the reported zero.
        var edited = s.limits
        edited.dailyLimitMinutes = 35
        let editRevision = now + 1
        _ = ParentReducer.updateLimits(edited, state: &s, now: editRevision)
        XCTAssertEqual(s.limits.dailyLimitMinutes, 35)
        XCTAssertTrue(s.protectionPauseActive)

        var resumedProtection = ScreenProtection()
        resumedProtection.enabled = true
        resumedProtection.revision = editRevision + 2
        var resumedSettings = ChildSettings()
        resumedSettings.keyboardNudges = true
        resumedSettings.revision = editRevision + 3
        _ = ParentReducer.handle(incoming(WireMessage.heartbeat, heartbeat(
            editRevision + 1, editRevision + 2, editRevision + 3,
            edited, resumedProtection, resumedSettings, "New")), state: &s, now: now + 10)
        XCTAssertFalse(s.protectionPauseActive)
        XCTAssertEqual(s.limits.dailyLimitMinutes, 35)
        XCTAssertEqual(s.childName, "New")
    }

    func testAllowedAppsGoOnlyToAChildThatTakesThem() {
        var s = ParentState()
        s.limits.alwaysAllowed = ["com.duolingo"]
        XCTAssertNil(roundTrip(ParentReducer.updateLimits(s.limits, state: &s, now: now).body).object("limits")!.raw["allowedApps"])
        s.childCaps = Caps.all
        let l = roundTrip(ParentReducer.updateLimits(s.limits, state: &s, now: now + 1).body).object("limits")!
        XCTAssertEqual(JSONBody.strings(l.raw["allowedApps"]), ["com.duolingo"])
        XCTAssertEqual(s.sent.limits, now + 1)
    }

    func testSecondParentSettingsAreMirroredNewestOnly() {
        var s = ParentState()
        _ = ParentReducer.handle(incoming(WireMessage.childSettings, ["settings": WireCodec.settings(ChildSettings(haptics: false, revision: 20))]), state: &s, now: now)
        _ = ParentReducer.handle(incoming(WireMessage.childSettings, ["settings": WireCodec.settings(ChildSettings(haptics: true, revision: 10))]), state: &s, now: now)
        XCTAssertFalse(s.childSettings.haptics)
        XCTAssertTrue(ParentReducer.handle(incoming(WireMessage.parentHello, ["caps": ["child_settings"]]), state: &s, now: now).isEmpty)
        XCTAssertTrue(ParentReducer.handle(incoming("something_from_2030", ["x": 1]), state: &s, now: now).isEmpty)
    }

    func testHelloBodyAndSchedule() {
        var s = ParentState()
        XCTAssertTrue(ParentReducer.helloDue(s, now: now))
        let b = roundTrip(ParentReducer.hello(versionName: "1.3.0", versionCode: 24, state: &s, now: now).body)
        XCTAssertEqual(b.string("platform"), "ios")
        XCTAssertEqual(b.int("versionCode"), 24)
        XCTAssertTrue(Caps.parentManagesChild(Set(JSONBody.strings(b.raw["caps"]))))
        XCTAssertFalse(ParentReducer.helloDue(s, now: now + 3_600_000))
        XCTAssertTrue(ParentReducer.helloDue(s, now: now + 86_400_000))
    }

    func testOldStateFileStillDecodes() throws {
        // A 1.2.0 state file: none of the 1.3.0 keys, and a missing older key too.
        let old = #"{"childName":"Bence","limits":{"dailyLimitMinutes":90,"downtime":{"startMinute":1260,"endMinute":420,"enabled":true},"alwaysAllowed":[],"blockedCategories":[],"weekendLimitMinutes":-1,"downtimeWeekends":true,"school":{"startMinute":480,"endMinute":840,"enabled":false},"schoolBlocked":["GAME"]},"signals":[],"requests":[],"bonusMinutes":0,"bonusDay":0,"pauseUntil":0,"bedtimeFrom":0,"protection":{"enabled":true,"allApps":true,"watchedApps":[],"frequency":"SAVER","familyDns":"","revision":5},"childApps":[],"signalsSeenAt":0,"child":{"lastSeenAt":0,"week":[]},"usedMinutes":0,"usedDayKey":0,"notify":{"quietHours":false,"onlyHigh":false},"places":[],"insidePlaces":[],"lastSyncAt":0}"#
        let s = try JSONDecoder().decode(ParentState.self, from: Data(old.utf8))
        XCTAssertEqual(s.childName, "Bence")
        XCTAssertEqual(s.limits.dailyLimitMinutes, 90)
        XCTAssertEqual(s.protection.frequency, .saver)
        XCTAssertFalse(s.protectionPauseActive)
        XCTAssertEqual(s.agreement, Agreement())
        XCTAssertNil(s.childApplied)
        XCTAssertEqual(s.sent, SentRevisions())
        // And the new state round-trips.
        var n = s
        n.childSettings = ChildSettings(plateDebug: true, revision: 7)
        n.childApplied = AppliedRevisions(limits: 1)
        n.childCaps = Caps.all
        XCTAssertEqual(try JSONDecoder().decode(ParentState.self, from: try JSONEncoder().encode(n)), n)
    }

    func testDemoChildConfirmsEdits() {
        var s = DemoChild.initialParentState(now: now)
        var child = DemoChild(now: now)
        var l = s.limits
        l.dailyLimitMinutes = 60
        child.receive(ParentReducer.updateLimits(l, state: &s, now: now + 1000), now: now + 1000)
        child.receive(ParentReducer.updateChildSettings(ChildSettings(keyboardNudges: false), state: &s, now: now + 1000), now: now + 1000)
        for m in child.tick(now: now + 2000) { _ = ParentReducer.handle(m, state: &s, now: now + 2000) }
        XCTAssertEqual(s.applyState(.limits), .applied)
        XCTAssertEqual(s.applyState(.settings), .applied)
        XCTAssertEqual(s.limits.dailyLimitMinutes, 60)
        XCTAssertEqual(s.limits.alwaysAllowed, ["com.duolingo"])
        XCTAssertFalse(s.childSettings.keyboardNudges)
    }
}
