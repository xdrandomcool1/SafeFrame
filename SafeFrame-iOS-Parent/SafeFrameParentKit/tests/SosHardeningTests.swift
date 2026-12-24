import Foundation
import XCTest
@testable import SafeFrameParentKit

/// 4.0.2 review hardening for SOS 2.0 in the iOS parent kit. Regression tests for the reviewed
/// protocol fixes (no wire body change; shared vectors in docs/test-vectors/sos2.json unchanged,
/// that file is owned by the Android integration session):
/// 1. `sos_resolve` requires `incident.createdBy == authenticated incoming.sender`, matching
///    `sos_primary_accept` — another child in a legacy shared-key family cannot resolve it.
/// 2. `ParentReducer.sosChat` enforces the authenticated incident creator's free-text cap itself
///    (defense in depth, not only the app layer); quick replies stay allowed, another child's cap
///    never authorizes it, and an older child without the capability stays blocked.
/// 3. handle-level same-role/direction guards for `sos_incident` / `sos_chat` — the authenticated
///    role matrix and creator guard are preserved (fail closed on nil/unknown); local echo is untouched.
/// 4. `SafetySignal.location` (optional signal-bound ChildLocation) survives parsing, state-file
///    persistence (process restart) and replay/dedup.
final class SosHardeningTests: XCTestCase {

    let now: Int64 = 1_766_000_000_000
    let incidentId = "a1b2c3d4-e5f6-7890-abcd-ef1234567890"
    let childId = "child-device-0001"
    let otherChildId = "child-device-0002"
    let parentA = "parent-device-aaaa"

    private func incoming(_ type: String, _ body: [String: Any], sender: String, role: String?,
                          sentAt: Int64? = nil) -> Incoming {
        let data = try! JSONSerialization.data(withJSONObject: body)
        return Incoming(id: UUID().uuidString, sender: sender,
                        message: WireMessage(type: type, body: data, sentAt: sentAt ?? now),
                        senderRole: role)
    }

    /// A state with one active incident created by `creator`.
    private func stateWithIncident(createdBy creator: String) -> ParentState {
        var s = ParentState()
        s.sosIncidents = [SosIncidentState(incident: SosIncident(id: incidentId, createdBy: creator, createdAt: now))]
        return s
    }

    private func sosSignalBody(at: Int64) -> [String: Any] {
        ["category": SignalCategory.sos.rawValue, "severity": Severity.high.rawValue, "atMillis": at,
         "lat": 47.5, "lon": 19.04, "accuracy": 12.0, "speed": 1.2, "locAt": at]
    }

    // MARK: 1. sos_resolve only from the creating child

    func testResolveFromCreatingChildWorks() {
        var s = stateWithIncident(createdBy: childId)
        let effects = ParentReducer.handle(
            incoming(WireMessage.sosResolve, ["incidentId": incidentId, "resolvedAt": now + 1000],
                     sender: childId, role: SosRules.roleChild),
            state: &s, now: now + 1000)
        XCTAssertEqual(effects.count, 1)
        XCTAssertEqual(s.sosIncidents[0].incident.status, .resolved)
        XCTAssertEqual(s.sosIncidents[0].incident.resolvedBy, childId)
    }

    func testResolveFromAnotherChildIsRejected() {
        // 4.0.2: a second child in a legacy shared-key family cannot resolve another child's incident.
        var s = stateWithIncident(createdBy: childId)
        let effects = ParentReducer.handle(
            incoming(WireMessage.sosResolve, ["incidentId": incidentId, "resolvedAt": now + 1000],
                     sender: otherChildId, role: SosRules.roleChild),
            state: &s, now: now + 1000)
        XCTAssertTrue(effects.isEmpty)
        XCTAssertEqual(s.sosIncidents[0].incident.status, .active)
        XCTAssertNil(s.sosIncidents[0].incident.resolvedBy)
    }

    func testResolveFromParentRoleIsRejected() {
        var s = stateWithIncident(createdBy: childId)
        let effects = ParentReducer.handle(
            incoming(WireMessage.sosResolve, ["incidentId": incidentId], sender: parentA, role: SosRules.roleParent),
            state: &s, now: now + 1000)
        XCTAssertTrue(effects.isEmpty)
        XCTAssertEqual(s.sosIncidents[0].incident.status, .active)
    }

    func testResolveWithUnknownRoleIsRejected() {
        // The authenticated matrix stays fail-closed; the createdBy check must not weaken it.
        var s = stateWithIncident(createdBy: childId)
        let effects = ParentReducer.handle(
            incoming(WireMessage.sosResolve, ["incidentId": incidentId], sender: childId, role: nil),
            state: &s, now: now + 1000)
        XCTAssertTrue(effects.isEmpty)
        XCTAssertEqual(s.sosIncidents[0].incident.status, .active)
    }

    // MARK: 2. ParentReducer.sosChat — authenticated incident-creator capability gate

    func testSosChatFreeTextRequiresTheIncidentCreatorsCap() {
        var s = stateWithIncident(createdBy: childId)
        s.childCaps = [Caps.sos2FreeText]
        XCTAssertNil(ParentReducer.sosChat(incidentId: incidentId, kind: .freeText, text: "hello world",
                                           messageId: "m1", now: now, state: s),
                     "family-wide childCaps alone is not authority")
        s.sosFreeTextChildIds = [otherChildId]
        s.sosFreeTextHeartbeatAt = [otherChildId: 100]
        XCTAssertNil(ParentReducer.sosChat(incidentId: incidentId, kind: .freeText, text: "hello world",
                                           messageId: "m2", now: now, state: s),
                     "another child's cap never authorizes this incident")
        s.sosFreeTextChildIds = [childId]
        s.sosFreeTextHeartbeatAt = [childId: 100]
        XCTAssertNotNil(ParentReducer.sosChat(incidentId: incidentId, kind: .freeText, text: "hello world",
                                              messageId: "m3", now: now, state: s))
        s.sosFreeTextHeartbeatAt = [:]
        XCTAssertNil(ParentReducer.sosChat(incidentId: incidentId, kind: .freeText, text: "hello world",
                                           messageId: "m3-no-time", now: now, state: s),
                     "a set entry without high-water proof is not authority")
        s.sosFreeTextHeartbeatAt = [childId: 100]
        s.sosIncidents[0].incident.status = .resolved
        XCTAssertNil(ParentReducer.sosChat(incidentId: incidentId, kind: .freeText, text: "hello world",
                                           messageId: "m3-resolved", now: now, state: s),
                     "a resolved incident stays closed even while the creator cap remains")
    }

    func testSosChatQuickRepliesStayAllowedWithoutAnyCap() {
        // New builds announce free text; an older child without the cap stays blocked.
        // Quick replies are not capability-gated, but still require an active incident.
        let s = stateWithIncident(createdBy: childId)
        XCTAssertNotNil(ParentReducer.sosChat(incidentId: incidentId, kind: .quickReply, text: "ON_MY_WAY",
                                              messageId: "m4", now: now, state: s))
        XCTAssertNil(ParentReducer.sosChat(incidentId: incidentId, kind: .quickReply, text: "NOT_A_REPLY",
                                           messageId: "m5", now: now, state: s))
        XCTAssertNil(ParentReducer.sosChat(incidentId: incidentId, kind: .quickReply, text: "ON_MY_WAY",
                                           messageId: "m6", now: now, state: ParentState()),
                     "unknown incident must fail closed for quick replies too")
    }

    func testSosChatReceiveGateMatchesTheSendGateAndCreatorGuard() {
        var s = stateWithIncident(createdBy: childId)
        let body: [String: Any] = ["id": "c1", "incidentId": incidentId, "kind": "FREE_TEXT",
                                   "text": "hello", "atMillis": now]
        let refused = ParentReducer.handle(incoming(WireMessage.sosChat, body, sender: childId, role: SosRules.roleChild),
                                           state: &s, now: now)
        XCTAssertTrue(refused.isEmpty)
        s.childCaps = [Caps.sos2FreeText]
        s.sosFreeTextChildIds = [otherChildId]
        s.sosFreeTextHeartbeatAt = [otherChildId: 100]
        let wrongChildCap = ParentReducer.handle(incoming(WireMessage.sosChat, body, sender: childId, role: SosRules.roleChild),
                                                 state: &s, now: now)
        XCTAssertTrue(wrongChildCap.isEmpty)
        s.sosFreeTextChildIds = [childId, otherChildId]
        s.sosFreeTextHeartbeatAt = [childId: 100, otherChildId: 100]
        let forgedSender = ParentReducer.handle(incoming(WireMessage.sosChat, body, sender: otherChildId, role: SosRules.roleChild),
                                                state: &s, now: now)
        XCTAssertTrue(forgedSender.isEmpty, "a child cannot chat into another child's incident")
        XCTAssertTrue(s.sosIncidents[0].chat.isEmpty)
        let allowed = ParentReducer.handle(incoming(WireMessage.sosChat, body, sender: childId, role: SosRules.roleChild),
                                           state: &s, now: now)
        XCTAssertEqual(allowed.count, 1)
        XCTAssertEqual(s.sosIncidents[0].chat.count, 1)
    }

    func testHeartbeatTracksFreeTextCapPerAuthenticatedSenderAndRejectsStaleReports() {
        var s = ParentState()
        _ = ParentReducer.handle(incoming(WireMessage.heartbeat, ["caps": [Caps.sos2FreeText]],
                                         sender: childId, role: SosRules.roleChild, sentAt: 100), state: &s, now: now)
        _ = ParentReducer.handle(incoming(WireMessage.heartbeat, ["caps": [Caps.sos2FreeText]],
                                         sender: otherChildId, role: SosRules.roleChild, sentAt: 100), state: &s, now: now)
        XCTAssertEqual(s.sosFreeTextChildIds, [childId, otherChildId])
        _ = ParentReducer.handle(incoming(WireMessage.heartbeat, [:], sender: childId, role: SosRules.roleChild, sentAt: 300),
                                 state: &s, now: now)
        XCTAssertEqual(s.sosFreeTextChildIds, [otherChildId], "absent caps remove only that sender")
        XCTAssertEqual(s.sosFreeTextHeartbeatAt[childId], 300)
        _ = ParentReducer.handle(incoming(WireMessage.heartbeat, ["caps": [Caps.sos2FreeText]],
                                         sender: childId, role: SosRules.roleChild, sentAt: 200), state: &s, now: now)
        XCTAssertEqual(s.sosFreeTextChildIds, [otherChildId], "a delayed report cannot resurrect a grant")
        XCTAssertEqual(s.sosFreeTextHeartbeatAt[childId], 300)
        _ = ParentReducer.handle(incoming(WireMessage.heartbeat, ["caps": [Caps.sos2FreeText]],
                                         sender: childId, role: SosRules.roleChild, sentAt: 0), state: &s, now: now)
        XCTAssertEqual(s.sosFreeTextChildIds, [otherChildId], "raw zero sentAt must not become a fresh grant")
        XCTAssertEqual(s.sosFreeTextHeartbeatAt[childId], 300, "invalid time revokes without erasing high-water")
        _ = ParentReducer.handle(incoming(WireMessage.heartbeat, ["caps": [Caps.sos2FreeText]],
                                         sender: childId, role: SosRules.roleChild, sentAt: 200), state: &s, now: now)
        XCTAssertEqual(s.sosFreeTextChildIds, [otherChildId], "old reports stay stale after a zero timestamp")
        _ = ParentReducer.handle(incoming(WireMessage.heartbeat, ["caps": []], sender: otherChildId, role: SosRules.roleChild, sentAt: 400),
                                 state: &s, now: now)
        XCTAssertTrue(s.sosFreeTextChildIds.isEmpty)
        _ = ParentReducer.handle(incoming(WireMessage.heartbeat, ["caps": [Caps.sos2FreeText]],
                                         sender: childId, role: SosRules.roleChild, sentAt: 300), state: &s, now: now)
        XCTAssertTrue(s.sosFreeTextChildIds.isEmpty, "equal timestamps fail closed")
        _ = ParentReducer.handle(incoming(WireMessage.heartbeat, ["caps": [Caps.sos2FreeText]],
                                         sender: childId, role: SosRules.roleChild, sentAt: 500), state: &s, now: now)
        XCTAssertEqual(s.sosFreeTextChildIds, [childId])
        _ = ParentReducer.handle(incoming(WireMessage.heartbeat, ["caps": [Caps.sos2FreeText]],
                                         sender: childId, role: SosRules.roleChild, sentAt: 500), state: &s, now: now)
        XCTAssertTrue(s.sosFreeTextChildIds.isEmpty, "an equal duplicate cannot preserve a grant")
        _ = ParentReducer.handle(incoming(WireMessage.heartbeat, ["caps": [Caps.sos2FreeText]],
                                         sender: otherChildId, role: SosRules.roleChild, sentAt: 500), state: &s, now: now)
        _ = ParentReducer.handle(incoming(WireMessage.heartbeat, ["caps": [Caps.sos2FreeText]],
                                         sender: "  ", role: SosRules.roleChild, sentAt: 600), state: &s, now: now)
        XCTAssertTrue(s.sosFreeTextChildIds.isEmpty, "blank identity clears earlier grants")
        XCTAssertTrue(s.sosFreeTextHeartbeatAt.isEmpty)
    }

    func testFutureHeartbeatNeverGrantsOrPinsHighWater() {
        var s = ParentState()
        let future = now + 60_000
        _ = ParentReducer.handle(incoming(WireMessage.heartbeat, ["caps": [Caps.sos2FreeText]],
                                         sender: childId, role: SosRules.roleChild, sentAt: future), state: &s, now: now)
        XCTAssertTrue(s.sosFreeTextChildIds.isEmpty)
        XCTAssertNil(s.sosFreeTextHeartbeatAt[childId])
        _ = ParentReducer.handle(incoming(WireMessage.heartbeat, ["caps": [Caps.sos2FreeText]],
                                         sender: childId, role: SosRules.roleChild, sentAt: 100), state: &s, now: now)
        XCTAssertEqual(s.sosFreeTextChildIds, [childId])
        _ = ParentReducer.handle(incoming(WireMessage.heartbeat, ["caps": [Caps.sos2FreeText]],
                                         sender: childId, role: SosRules.roleChild, sentAt: future), state: &s, now: now)
        XCTAssertTrue(s.sosFreeTextChildIds.isEmpty, "a future report revokes without advancing high-water")
        XCTAssertEqual(s.sosFreeTextHeartbeatAt[childId], 100)
        _ = ParentReducer.handle(incoming(WireMessage.heartbeat, [:], sender: childId, role: SosRules.roleChild, sentAt: 200),
                                 state: &s, now: now)
        XCTAssertTrue(s.sosFreeTextChildIds.isEmpty)
        XCTAssertEqual(s.sosFreeTextHeartbeatAt[childId], 200)

        var forged = stateWithIncident(createdBy: childId)
        forged.sosFreeTextChildIds = [childId]
        forged.sosFreeTextHeartbeatAt = [childId: future]
        XCTAssertNil(ParentReducer.sosChat(incidentId: incidentId, kind: .freeText, text: "future proof",
                                           messageId: "future-send", now: now, state: forged),
                     "even a persisted future proof is denied at send")
        let body: [String: Any] = ["id": "future-receive", "incidentId": incidentId, "kind": "FREE_TEXT",
                                   "text": "future proof", "atMillis": now]
        let effects = ParentReducer.handle(incoming(WireMessage.sosChat, body, sender: childId, role: SosRules.roleChild),
                                           state: &forged, now: now)
        XCTAssertTrue(effects.isEmpty, "even a persisted future proof is denied at receive")
    }

    func testFreeTextChildIdsSurvivePersistenceAndLegacyStateFailsClosed() throws {
        var s = ParentState()
        s.sosFreeTextChildIds = [childId, otherChildId]
        s.sosFreeTextHeartbeatAt = [childId: 100, otherChildId: 200]
        let back = try JSONDecoder().decode(ParentState.self, from: JSONEncoder().encode(s))
        XCTAssertEqual(back.sosFreeTextChildIds, [childId, otherChildId])
        XCTAssertEqual(back.sosFreeTextHeartbeatAt, [childId: 100, otherChildId: 200])
        let legacy = try JSONDecoder().decode(ParentState.self, from: Data("{}".utf8))
        XCTAssertTrue(legacy.sosFreeTextChildIds.isEmpty)
        XCTAssertTrue(legacy.sosFreeTextHeartbeatAt.isEmpty)
    }

    // MARK: 3. handle-level same-role/direction guards (matrix preserved, local echo untouched)

    func testHandleRejectsForgedIncidentFromParentRole() {
        var s = ParentState()
        let effects = ParentReducer.handle(
            incoming(WireMessage.sosIncident, ["id": incidentId, "createdAt": now],
                     sender: parentA, role: SosRules.roleParent),
            state: &s, now: now)
        XCTAssertTrue(effects.isEmpty)
        XCTAssertTrue(s.sosIncidents.isEmpty)
    }

    func testHandleRejectsIncidentWithUnknownRole() {
        var s = ParentState()
        for role: String? in [nil, "UNKNOWN"] {
            let effects = ParentReducer.handle(
                incoming(WireMessage.sosIncident, ["id": incidentId, "createdAt": now],
                         sender: childId, role: role),
                state: &s, now: now)
            XCTAssertTrue(effects.isEmpty, "role \(role ?? "nil") must fail closed")
        }
        XCTAssertTrue(s.sosIncidents.isEmpty)
    }

    func testHandleAppliesIncidentFromConfirmedChild() {
        var s = ParentState()
        let effects = ParentReducer.handle(
            incoming(WireMessage.sosIncident, ["id": incidentId, "createdAt": now],
                     sender: childId, role: SosRules.roleChild),
            state: &s, now: now)
        XCTAssertEqual(effects.count, 1)
        XCTAssertEqual(s.sosIncidents.first?.incident.createdBy, childId)
    }

    func testHandleRejectsChatFromUnknownRole() {
        var s = stateWithIncident(createdBy: childId)
        let body: [String: Any] = ["id": "c9", "incidentId": incidentId, "kind": "QUICK_REPLY",
                                   "text": "ON_MY_WAY", "atMillis": now]
        for role: String? in [nil, "UNKNOWN"] {
            let effects = ParentReducer.handle(incoming(WireMessage.sosChat, body, sender: parentA, role: role),
                                               state: &s, now: now)
            XCTAssertTrue(effects.isEmpty, "role \(role ?? "nil") must fail closed")
        }
        XCTAssertTrue(s.sosIncidents[0].chat.isEmpty)
    }

    func testHandleAppliesChatFromBothConfirmedRoles() {
        // Chat is bidirectional between the two confirmed family roles.
        for (sender, role) in [(parentA, SosRules.roleParent), (childId, SosRules.roleChild)] {
            var s = stateWithIncident(createdBy: childId)
            let body: [String: Any] = ["id": "c-\(sender)", "incidentId": incidentId, "kind": "QUICK_REPLY",
                                       "text": "ON_MY_WAY", "atMillis": now]
            let effects = ParentReducer.handle(incoming(WireMessage.sosChat, body, sender: sender, role: role),
                                               state: &s, now: now)
            XCTAssertEqual(effects.count, 1, "sender \(sender) role \(role)")
            XCTAssertEqual(s.sosIncidents[0].chat.count, 1)
        }
    }

    func testLegacySignalStillAppliesWithUnknownRole() {
        // Local echo / older-relay preservation: legacy types keep working when the role is
        // unknown — the 4.0.2 guards must not touch that path.
        var s = ParentState()
        let effects = ParentReducer.handle(
            incoming(WireMessage.signal, sosSignalBody(at: now), sender: childId, role: nil),
            state: &s, now: now)
        XCTAssertEqual(effects.count, 1)
        XCTAssertEqual(s.signals.first?.location?.latitude, 47.5)
    }

    // MARK: 4. SafetySignal.location — parsing, persistence (restart), replay/dedup

    func testSignalLocationSurvivesStateRoundTrip() throws {
        // Process restart: StateFile saves ParentState as JSON and loads it back.
        var s = ParentState()
        s.signals = [SafetySignal(category: .sos, severity: .high, atMillis: now,
                                  location: ChildLocation(latitude: 47.5, longitude: 19.04, accuracy: 12,
                                                          speed: 1.2, atMillis: now - 1000))]
        let data = try JSONEncoder().encode(s)
        let back = try JSONDecoder().decode(ParentState.self, from: data)
        XCTAssertEqual(back.signals.count, 1)
        XCTAssertEqual(back.signals[0].location?.latitude, 47.5)
        XCTAssertEqual(back.signals[0].location?.longitude, 19.04)
        XCTAssertEqual(back.signals[0].location?.atMillis, now - 1000)
    }

    func testSignalWithoutLocationRoundTripsAsNil() throws {
        // Optional signal-bound location: absent stays absent, never fabricated.
        var s = ParentState()
        s.signals = [SafetySignal(category: .sos, severity: .high, atMillis: now, location: nil)]
        let data = try JSONEncoder().encode(s)
        let back = try JSONDecoder().decode(ParentState.self, from: data)
        XCTAssertEqual(back.signals.count, 1)
        XCTAssertNil(back.signals[0].location)
    }

    func testSosIncidentStateSurvivesRoundTrip() throws {
        var s = stateWithIncident(createdBy: childId)
        let data = try JSONEncoder().encode(s)
        let back = try JSONDecoder().decode(ParentState.self, from: data)
        XCTAssertEqual(back.sosIncidents.first?.incident.id, incidentId)
        XCTAssertEqual(back.sosIncidents.first?.incident.createdBy, childId)
        XCTAssertEqual(back.sosIncidents.first?.incident.status, .active)
    }

    func testReplayedSignalIsDedupedAndKeepsFirstLocation() {
        // Replay/dedup: the same (category, atMillis) signal applies once; the stored
        // signal-bound location stands and is never replaced or dropped by the replay.
        var s = ParentState()
        let first = ParentReducer.handle(
            incoming(WireMessage.signal, sosSignalBody(at: now), sender: childId, role: SosRules.roleChild),
            state: &s, now: now)
        XCTAssertEqual(first.count, 1)
        let replay = ParentReducer.handle(
            incoming(WireMessage.signal, sosSignalBody(at: now), sender: childId, role: SosRules.roleChild),
            state: &s, now: now + 5000)
        XCTAssertTrue(replay.isEmpty)
        XCTAssertEqual(s.signals.count, 1)
        XCTAssertEqual(s.signals[0].location?.longitude, 19.04)
        XCTAssertEqual(s.signals[0].location?.accuracy, 12.0)
    }

    func testSignalLocationParsingRejectsInvalidFix() {
        // The optional location is kept only when valid — never a fabricated position.
        var s = ParentState()
        var body = sosSignalBody(at: now)
        body["lat"] = 91.0 // invalid latitude
        let effects = ParentReducer.handle(incoming(WireMessage.signal, body, sender: childId, role: SosRules.roleChild),
                                           state: &s, now: now)
        XCTAssertEqual(effects.count, 1) // the signal itself still applies…
        XCTAssertNil(s.signals[0].location) // …without an invalid location
    }
}
