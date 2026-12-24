import Foundation
import XCTest
@testable import SafeFrameParentKit

/// Regression tests covering the 2026-12-24 iOS Parent audit fixes in `SafeFrameParentKit`:
/// 1. `JSONBody.int64` / `JSONBody.int` and heartbeat `week` parsing never trap on `Int64.max` or out-of-range floats.
/// 3. `ParentReducer.resumeAllProtection` restores protection, keyboard nudges, and pre-pause limits.
/// 4. `WidgetSnapshotBuilder` respects `sos_resolve` and includes active `sosIncidents`.
/// 5. `ParentPairing.claim` allows re-pairing a child that already belongs to `existing.familyId`.
/// 6. `ParentReducer.sosRespond` and `ParentReducer.sosChat(.quickReply)` fail closed on unknown/resolved incidents.
/// 11. `ParentPairing.prepare` and `FamilyBackup.parse` reject overflowing / out-of-bounds PBKDF2 iterations without trapping.
/// 12. `DaySummary.of` drops stale `coveredToday` after midnight.
/// 13. `DispatcherRules` rejects whitespace-only ids / senderIds / reportIds.
final class AuditRegressionTests: XCTestCase {

    let now: Int64 = 1_766_000_000_000
    let incidentId = "a1b2c3d4-e5f6-7890-abcd-ef1234567890"
    let secondIncidentId = "b2c3d4e5-f6a7-8901-bcde-f12345678901"
    let childId = "child-device-0001"
    let base = URL(string: "https://relay.test")!

    private func incoming(_ type: String, _ body: [String: Any], sender: String = "child-device-0001",
                          role: String? = "CHILD", sentAt: Int64? = nil) -> Incoming {
        let data = try! JSONSerialization.data(withJSONObject: body)
        return Incoming(id: UUID().uuidString, sender: sender,
                        message: WireMessage(type: type, body: data, sentAt: sentAt ?? now),
                        senderRole: role)
    }

    private func stateWithActiveIncident(id: String? = nil, createdAt: Int64? = nil) -> ParentState {
        var s = ParentState()
        s.sosIncidents = [SosIncidentState(incident: SosIncident(id: id ?? incidentId,
                                                                 createdBy: childId,
                                                                 createdAt: createdAt ?? now))]
        return s
    }

    // MARK: 1. JSONBody Int64.max & out-of-range float safety

    func testJsonBodyHandlesInt64ExtremesWithoutTrapping() {
        let rawJson = """
        {
            "max": 9223372036854775807,
            "min": -9223372036854775808,
            "tooBigInt": 18446744073709551615,
            "twoTo63": 9223372036854775808,
            "hugeFloat": 1e30,
            "negHugeFloat": -1e30,
            "floatOk": 42.9,
            "boolTrue": true,
            "boolFalse": false,
            "nullVal": null,
            "strVal": "123"
        }
        """
        let body = JSONBody(data: Data(rawJson.utf8))
        XCTAssertEqual(body.int64("max"), Int64.max)
        XCTAssertEqual(body.int64("min"), Int64.min)
        XCTAssertEqual(body.int("max"), Int(clamping: Int64.max))
        XCTAssertEqual(body.int("min"), Int(clamping: Int64.min))
        XCTAssertNil(body.int64("tooBigInt"))
        XCTAssertNil(body.int64("twoTo63"))
        XCTAssertNil(body.int64("hugeFloat"))
        XCTAssertNil(body.int64("negHugeFloat"))
        XCTAssertNil(body.int("hugeFloat"))
        XCTAssertEqual(body.int64("floatOk"), 42)
        XCTAssertNil(body.int64("boolTrue"))
        XCTAssertNil(body.int64("boolFalse"))
        XCTAssertNil(body.int64("nullVal"))
        XCTAssertNil(body.int64("strVal"))

        let inMemory = JSONBody([
            "nan": Double.nan,
            "inf": Double.infinity,
            "negInf": -Double.infinity,
            "u64Max": UInt64.max,
            "i64Max": Int64.max,
            "i64Min": Int64.min
        ])
        XCTAssertNil(inMemory.int64("nan"))
        XCTAssertNil(inMemory.int64("inf"))
        XCTAssertNil(inMemory.int64("negInf"))
        XCTAssertNil(inMemory.int64("u64Max"))
        XCTAssertEqual(inMemory.int64("i64Max"), Int64.max)
        XCTAssertEqual(inMemory.int64("i64Min"), Int64.min)
    }

    func testHeartbeatHandlesInt64MaxAndHugeWeekWithoutTrapping() {
        var s = ParentState()
        let raw = Data("""
        {
            "bonusMinutes": 9223372036854775807,
            "bonusDay": 9223372036854775807,
            "pauseUntil": 9223372036854775807,
            "bedtimeFrom": 9223372036854775807,
            "week": [9223372036854775807, -10, 0, 30, 60, 120, 1500]
        }
        """.utf8)
        let msg = Incoming(id: "hb-max", sender: childId,
                           message: WireMessage(type: WireMessage.heartbeat, body: raw, sentAt: now),
                           senderRole: SosRules.roleChild)
        _ = ParentReducer.handle(msg, state: &s, now: now)
        XCTAssertEqual(s.bonusMinutes, Limits.maxLimitMinutes)
        XCTAssertEqual(s.bonusDay, Int64.max)
        XCTAssertEqual(s.pauseUntil, now + 24 * 3_600_000)
        XCTAssertEqual(s.bedtimeFrom, now + 3_600_000)
        XCTAssertEqual(s.child.week, [24 * 60, 0, 0, 30, 60, 120, 24 * 60])

        // Out-of-range float in `week` must not trap; malformed entry is dropped so week is ignored.
        var s2 = ParentState()
        let rawHuge = Data(#"{"week": [1e30, 1, 2, 3, 4, 5, 6]}"#.utf8)
        let msg2 = Incoming(id: "hb-huge", sender: childId,
                            message: WireMessage(type: WireMessage.heartbeat, body: rawHuge, sentAt: now),
                            senderRole: SosRules.roleChild)
        _ = ParentReducer.handle(msg2, state: &s2, now: now)
        XCTAssertTrue(s2.child.week.isEmpty)
    }

    // MARK: 3. resumeAllProtection

    func testResumeAllProtectionRestoresProtectionSettingsAndPrePauseLimits() {
        var s = ParentState()
        s.childName = "Bence"
        s.limits.dailyLimitMinutes = 90
        s.limits.downtime.enabled = true
        s.protection.enabled = true
        s.childSettings.keyboardNudges = true
        s.requests = [TimeRequest(id: 7, minutes: 0, requestedAt: now - 1000, kind: .protectionPause)]

        // Approve protection pause -> protectionPauseActive becomes true, protection off.
        let pauseOut = ParentReducer.answerAll(requestId: 7, approve: true, granted: nil, state: &s, now: now)
        XCTAssertEqual(pauseOut.map(\.type), [WireMessage.pauseAnswer, WireMessage.protectionUpdate])
        XCTAssertTrue(s.protectionPauseActive)
        XCTAssertFalse(s.protection.enabled)

        // Child reports paused state (zeroed limits + keyboardNudges off + protection off).
        var pausedProt = ScreenProtection(); pausedProt.enabled = false; pausedProt.revision = now
        var pausedSettings = ChildSettings(); pausedSettings.keyboardNudges = false; pausedSettings.revision = now
        let pausedHb: [String: Any] = [
            "caps": Array(Caps.all),
            "applied": ["limits": 0, "protection": now, "settings": now],
            "limitsNow": WireCodec.limits(s.limits.pausedForProtectionStop(), childName: "", withAllowedApps: true),
            "protectionNow": WireCodec.protection(pausedProt),
            "settingsNow": WireCodec.settings(pausedSettings),
            "limitMinutes": 0
        ]
        _ = ParentReducer.handle(incoming(WireMessage.heartbeat, pausedHb), state: &s, now: now + 1000)
        XCTAssertTrue(s.protectionPauseActive)
        XCTAssertEqual(s.limits.dailyLimitMinutes, 90, "pre-pause limits preserved")
        XCTAssertFalse(s.childSettings.keyboardNudges)

        // Parent resumes all protection (even at same timestamp -> revisions strictly advance).
        let resumeOut = ParentReducer.resumeAllProtection(state: &s, now: now)
        XCTAssertEqual(resumeOut.map(\.type), [
            WireMessage.protectionUpdate,
            WireMessage.childSettings,
            WireMessage.limitsUpdate
        ])
        XCTAssertFalse(s.protectionPauseActive)
        XCTAssertTrue(s.protection.enabled)
        XCTAssertTrue(s.childSettings.keyboardNudges)
        XCTAssertTrue(s.childSettings.detectionLog)
        XCTAssertEqual(s.limits.dailyLimitMinutes, 90)
        XCTAssertGreaterThan(s.sent.protection, now)
        XCTAssertGreaterThan(s.sent.settings, now)

        let protBody = JSONBody(resumeOut[0].body).object("protection")
        XCTAssertEqual(protBody?.bool("enabled"), true)
        let settingsBody = JSONBody(resumeOut[1].body).object("settings")
        XCTAssertEqual(settingsBody?.bool("keyboardNudges"), true)
        XCTAssertEqual(settingsBody?.bool("detectionLog"), true)
        let limitsBody = JSONBody(resumeOut[2].body).object("limits")
        XCTAssertEqual(limitsBody?.int("dailyLimitMinutes"), 90)

        // A stale pre-resume heartbeat arriving late must NOT re-enable protectionPauseActive or zero limits.
        _ = ParentReducer.handle(incoming(WireMessage.heartbeat, pausedHb), state: &s, now: now + 2000)
        XCTAssertFalse(s.protectionPauseActive)
        XCTAssertTrue(s.protection.enabled)
        XCTAssertEqual(s.limits.dailyLimitMinutes, 90)
    }

    // MARK: 4. WidgetSnapshotBuilder SOS 2.0 & sos_resolve

    func testWidgetSnapshotExcludesResolvedSosAndIncludesActiveIncident() {
        var s = ParentState()
        // Dual-sent legacy SOS + SOS 2.0 incident.
        s.signals = [SafetySignal(category: .sos, severity: .high, atMillis: now - 60_000)]
        s.sosIncidents = [SosIncidentState(incident: SosIncident(id: incidentId, createdBy: childId, createdAt: now - 60_000))]
        XCTAssertNotNil(WidgetSnapshotBuilder.child(.init(id: "f", name: "Bence", state: s), now: now).sos)

        // Child resolves the incident -> widget clears SOS immediately instead of waiting an hour.
        _ = ParentReducer.handle(
            incoming(WireMessage.sosResolve, ["incidentId": incidentId, "resolvedAt": now - 10_000],
                     sender: childId, role: SosRules.roleChild),
            state: &s, now: now
        )
        XCTAssertNil(WidgetSnapshotBuilder.child(.init(id: "f", name: "Bence", state: s), now: now).sos,
                     "resolved dual-sent SOS must disappear from widgets immediately")

        // Active SOS 2.0 incident WITHOUT any legacy SOS signal must still surface on widgets.
        var incidentOnly = ParentState()
        incidentOnly.sosIncidents = [SosIncidentState(incident: SosIncident(id: secondIncidentId,
                                                                            createdBy: childId,
                                                                            createdAt: now - 30_000))]
        let built = WidgetSnapshotBuilder.child(.init(id: "f", name: "Bence", state: incidentOnly), now: now)
        XCTAssertEqual(built.sos, WidgetSos(at: now - 30_000, hasLocation: false))
    }

    // MARK: 5. ParentPairing.claim allows re-pairing child with existing family

    func testParentPairingAllowsRePairingChildInSameFamily() async throws {
        let relay = FakeRelay()
        relay.separateFamilies = true
        relay.childHasFamily = true
        relay.childSuppliesKey = true
        relay.claimFamilyId = "f_anna"
        let parent = DeviceIdentity.generate(), child = DeviceIdentity.generate()
        relay.childX25519 = child.x25519Public
        let key = Data(repeating: 9, count: 16)
        relay.pinVerifier = PinProof.verifier(pinKey: key, hash: PinProof.hash(pin: "2580", salt: relay.pinSalt, iterations: UInt32(relay.pinIter)))
        let invite = try XCTUnwrap(PairingInvite.parse("safeframe://pair?sid=abc123&k=\(child.x25519Public)&c=012345&p=\(Base64URL.encode(key))"))

        let anna = FamilySecrets(familyId: "f_anna", familyKey: WireCrypto.randomBytes(32))
        let pairing = ParentPairing(api: RelayClient(baseURL: base, identity: parent, transport: relay),
                                    existing: anna, newFamily: true)
        let emoji = try await pairing.claim(invite, pin: "2580", now: 1)
        XCTAssertEqual(emoji.count, 4, "re-pairing a child that already belongs to existing.familyId must succeed")
    }

    // MARK: 6. ParentReducer.sosRespond & sosChat(.quickReply) fail closed

    func testSosRespondAndQuickReplyFailClosedOnUnknownOrResolvedIncident() {
        let empty = ParentState()
        XCTAssertNil(ParentReducer.sosRespond(incidentId: incidentId, response: .going,
                                              eventId: "e1", now: now, state: empty))
        XCTAssertNil(ParentReducer.sosChat(incidentId: incidentId, kind: .quickReply,
                                           text: SosQuickReply.onMyWay.rawValue,
                                           messageId: "m1", now: now, state: empty))

        var resolved = stateWithActiveIncident()
        resolved.sosIncidents[0].incident.status = .resolved
        resolved.sosIncidents[0].incident.resolvedAt = now
        XCTAssertNil(ParentReducer.sosRespond(incidentId: incidentId, response: .seen,
                                              eventId: "e2", now: now, state: resolved))
        XCTAssertNil(ParentReducer.sosChat(incidentId: incidentId, kind: .quickReply,
                                           text: SosQuickReply.onMyWay.rawValue,
                                           messageId: "m2", now: now, state: resolved))

        let active = stateWithActiveIncident()
        let resp = ParentReducer.sosRespond(incidentId: incidentId, response: .going,
                                            eventId: "e3", now: now, state: active)
        XCTAssertEqual(resp?.type, WireMessage.sosResponse)
        let quick = ParentReducer.sosChat(incidentId: incidentId, kind: .quickReply,
                                          text: SosQuickReply.onMyWay.rawValue,
                                          messageId: "m3", now: now, state: active)
        XCTAssertEqual(quick?.type, WireMessage.sosChat)
    }

    // MARK: 11. PBKDF2 iteration overflow & bounds

    private final class CustomPinParamsRelay: HTTPTransport, @unchecked Sendable {
        let iterJson: String
        init(iterJson: String) { self.iterJson = iterJson }
        func send(method: String, url: URL, headers: [String: String], body: Data?) async throws -> HTTPResponse {
            let salt = Base64URL.encode(Data(repeating: 3, count: 32))
            let payload = "{\"salt\":\"\(salt)\",\"iter\":\(iterJson),\"attemptsLeft\":5,\"childHasFamily\":false,\"separateFamilies\":true}"
            return HTTPResponse(status: 200, body: Data(payload.utf8))
        }
    }

    func testParentPairingRejectsOverflowAndOutOfRangeIterations() async throws {
        let child = DeviceIdentity.generate()
        let key = Data(repeating: 9, count: 16)
        let invite = try XCTUnwrap(PairingInvite.parse("safeframe://pair?sid=s1&k=\(child.x25519Public)&c=012345&p=\(Base64URL.encode(key))"))

        for badIter in ["5000000000", "9223372036854775807", "2000001", "9999", "0", "-100"] {
            let pairing = ParentPairing(
                api: RelayClient(baseURL: base, identity: .generate(), transport: CustomPinParamsRelay(iterJson: badIter)),
                existing: nil
            )
            do {
                _ = try await pairing.prepare(invite)
                XCTFail("expected bad_pin_params for iter=\(badIter)")
            } catch {
                XCTAssertEqual(error as? PairingError, .relay("bad_pin_params"), "iter=\(badIter)")
            }
        }
    }

    func testFamilyBackupRejectsOverflowAndOutOfRangeIterations() {
        let salt = Base64URL.encode(Data(repeating: 1, count: 16))
        let nonce = Base64URL.encode(Data(repeating: 2, count: 12))
        let ct = Base64URL.encode(Data(repeating: 3, count: 32))
        for badIter in ["5000000000", "9223372036854775807", "5000001", "999", "0", "-1"] {
            let json = "{\"v\":1,\"iter\":\(badIter),\"salt\":\"\(salt)\",\"nonce\":\"\(nonce)\",\"ct\":\"\(ct)\"}"
            let blob = Base64URL.encode(Data(json.utf8))
            XCTAssertThrowsError(try FamilyBackup.parse(blob), "iter=\(badIter)") { error in
                XCTAssertEqual(error as? FamilyBackup.BackupError, .badIterations, "iter=\(badIter)")
            }
        }
    }

    // MARK: 12. DaySummary stale coveredToday after midnight

    func testDaySummaryDropsStaleCoveredTodayAfterMidnight() {
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = TimeZone(identifier: "Europe/Budapest")!
        LimitPolicy.calendar = cal
        let yesterday = cal.date(from: DateComponents(year: 2026, month: 12, day: 3, hour: 21, minute: 0))!.millis
        let today = cal.date(from: DateComponents(year: 2026, month: 12, day: 4, hour: 8, minute: 0))!.millis

        // Case 1: usedDayKey belongs to yesterday.
        var s1 = ParentState()
        s1.child.coveredToday = 4
        s1.usedDayKey = LimitPolicy.dayKey(yesterday)
        s1.child.lastSeenAt = today - 60_000
        XCTAssertNil(DaySummary.of(s1, now: today).covered)

        // Case 2: usedDayKey is 0 (no usage access), but lastSeenAt was before today's midnight.
        var s2 = ParentState()
        s2.child.coveredToday = 4
        s2.child.lastSeenAt = yesterday
        XCTAssertNil(DaySummary.of(s2, now: today).covered)

        // Case 3: today's heartbeat -> coveredToday is shown.
        var s3 = ParentState()
        s3.child.coveredToday = 4
        s3.usedDayKey = LimitPolicy.dayKey(today)
        s3.child.lastSeenAt = today - 60_000
        XCTAssertEqual(DaySummary.of(s3, now: today).covered, 4)
    }

    // MARK: 13. DispatcherModels whitespace-only IDs

    func testDispatcherRulesRejectsWhitespaceOnlyIds() {
        XCTAssertNil(DispatcherRules.parseChat(id: "   ", incidentId: incidentId, senderId: "disp-1",
                                               senderName: "Központ", senderRole: "DISPATCHER",
                                               message: "Érkezünk", atMillis: now, now: now))
        XCTAssertNil(DispatcherRules.parseChat(id: "\t\n", incidentId: incidentId, senderId: "disp-1",
                                               senderName: "Központ", senderRole: "DISPATCHER",
                                               message: "Érkezünk", atMillis: now, now: now))
        XCTAssertNil(DispatcherRules.parseRequest(id: incidentId, active: true, at: now,
                                                  lat: 47.5, lon: 19.04, senderId: "   ", now: now))
        XCTAssertNil(DispatcherRules.parseWitnessReport(incidentId: incidentId, reportId: "  \t ",
                                                        hasPhoto: false, description: "Láttam",
                                                        lat: nil, lon: nil, atMillis: now, now: now))
    }
}
