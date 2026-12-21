import Foundation
import XCTest
@testable import SafeFrameParentKit

/// 4.0.7 audit fixes (2026-12-21): fail-closed hardening and Android-parity guards.
/// Regression tests for:
/// A2. `ParentReducer.sosShareLocation` validates incident active + coordinates + expiry (fail closed).
/// B3. Heartbeat mirror fields are clamped (bonusMinutes/pauseUntil/bedtimeFrom).
/// B4. `answerAll` refuses to answer an already-answered request (canBeAnswered guard).
/// C7. SOS signal embedded fix: missing accuracy → rejected; locAt clamped to not-future.
/// C8. `parent_hello` carries the real versionCode passed by the app layer.
final class AuditFailClosedTests: XCTestCase {

    let now: Int64 = 1_766_000_000_000
    let incidentId = "a1b2c3d4-e5f6-7890-abcd-ef1234567890"
    let childId = "child-device-0001"

    private func incoming(_ type: String, _ body: [String: Any], sender: String = "child-device-0001",
                          role: String? = "CHILD", sentAt: Int64? = nil) -> Incoming {
        let data = try! JSONSerialization.data(withJSONObject: body)
        return Incoming(id: UUID().uuidString, sender: sender,
                        message: WireMessage(type: type, body: data, sentAt: sentAt ?? now),
                        senderRole: role)
    }

    private func stateWithActiveIncident() -> ParentState {
        var s = ParentState()
        s.sosIncidents = [SosIncidentState(incident: SosIncident(id: incidentId, createdBy: childId, createdAt: now))]
        return s
    }

    // MARK: A2. sosShareLocation reducer validation (fail closed)

    func testSosShareLocationUnknownIncidentSendsNothing() {
        var s = ParentState() // no incidents at all
        let out = ParentReducer.sosShareLocation(incidentId: incidentId, latitude: 47.5, longitude: 19.04,
                                                 accuracy: 10, atMillis: now, expiresAt: now + 60_000,
                                                 shareId: "share-1", now: now, state: s)
        XCTAssertNil(out, "unknown incident must fail closed")
    }

    func testSosShareLocationResolvedIncidentSendsNothing() {
        var s = stateWithActiveIncident()
        s.sosIncidents[0].incident.status = .resolved
        s.sosIncidents[0].incident.resolvedAt = now
        let out = ParentReducer.sosShareLocation(incidentId: incidentId, latitude: 47.5, longitude: 19.04,
                                                 accuracy: 10, atMillis: now, expiresAt: now + 60_000,
                                                 shareId: "share-1", now: now, state: s)
        XCTAssertNil(out, "resolved incident must fail closed")
    }

    func testSosShareLocationInvalidCoordinatesSendNothing() {
        let s = stateWithActiveIncident()
        // Latitude out of range
        XCTAssertNil(ParentReducer.sosShareLocation(incidentId: incidentId, latitude: 91, longitude: 19.04,
                                                    accuracy: 10, atMillis: now, expiresAt: now + 60_000,
                                                    shareId: "s1", now: now, state: s))
        // Longitude out of range
        XCTAssertNil(ParentReducer.sosShareLocation(incidentId: incidentId, latitude: 47.5, longitude: 181,
                                                    accuracy: 10, atMillis: now, expiresAt: now + 60_000,
                                                    shareId: "s2", now: now, state: s))
        // Negative accuracy
        XCTAssertNil(ParentReducer.sosShareLocation(incidentId: incidentId, latitude: 47.5, longitude: 19.04,
                                                    accuracy: -1, atMillis: now, expiresAt: now + 60_000,
                                                    shareId: "s3", now: now, state: s))
        // NaN latitude
        XCTAssertNil(ParentReducer.sosShareLocation(incidentId: incidentId, latitude: .nan, longitude: 19.04,
                                                    accuracy: 10, atMillis: now, expiresAt: now + 60_000,
                                                    shareId: "s4", now: now, state: s))
    }

    func testSosShareLocationExpiredOrExcessiveTtlSendsNothing() {
        let s = stateWithActiveIncident()
        // Already expired
        XCTAssertNil(ParentReducer.sosShareLocation(incidentId: incidentId, latitude: 47.5, longitude: 19.04,
                                                    accuracy: 10, atMillis: now - 120_000, expiresAt: now - 60_000,
                                                    shareId: "s1", now: now, state: s))
        // TTL exceeds maxTtlMs (1 hour)
        XCTAssertNil(ParentReducer.sosShareLocation(incidentId: incidentId, latitude: 47.5, longitude: 19.04,
                                                    accuracy: 10, atMillis: now,
                                                    expiresAt: now + SosLocationShare.maxTtlMs + 1,
                                                    shareId: "s2", now: now, state: s))
    }

    func testSosShareLocationValidShareProducesOutgoing() {
        let s = stateWithActiveIncident()
        let out = ParentReducer.sosShareLocation(incidentId: incidentId, latitude: 47.5, longitude: 19.04,
                                                 accuracy: 10, atMillis: now, expiresAt: now + 30 * 60_000,
                                                 shareId: "share-1", now: now, state: s)
        XCTAssertNotNil(out)
        XCTAssertEqual(out?.type, WireMessage.sosLocation)
        XCTAssertEqual(out?.body["incidentId"] as? String, incidentId)
    }

    // MARK: B3. Heartbeat mirror clamp

    func testHeartbeatClampsAbsurdMirrorValues() {
        var s = ParentState()
        // Large enough to exceed every clamp bound, small enough to survive Double round-trip.
        let absurd: Int64 = 9_000_000_000_000_000
        let hb: [String: Any] = [
            "bonusMinutes": 999_999,
            "pauseUntil": absurd,
            "bedtimeFrom": absurd,
        ]
        _ = ParentReducer.handle(incoming(WireMessage.heartbeat, hb), state: &s, now: now)
        XCTAssertEqual(s.bonusMinutes, Limits.maxLimitMinutes, "bonusMinutes clamped to 720")
        XCTAssertEqual(s.pauseUntil, now + 24 * 3_600_000, "pauseUntil clamped to now+24h")
        XCTAssertEqual(s.bedtimeFrom, now + 3_600_000, "bedtimeFrom clamped to now+1h")
    }

    func testHeartbeatClampsNegativeMirrorValues() {
        var s = ParentState()
        let hb: [String: Any] = [
            "bonusMinutes": -50,
            "pauseUntil": -1,
            "bedtimeFrom": -999,
        ]
        _ = ParentReducer.handle(incoming(WireMessage.heartbeat, hb), state: &s, now: now)
        XCTAssertEqual(s.bonusMinutes, 0)
        XCTAssertEqual(s.pauseUntil, 0)
        XCTAssertEqual(s.bedtimeFrom, 0)
    }

    func testHeartbeatKeepsSaneMirrorValues() {
        var s = ParentState()
        let hb: [String: Any] = [
            "bonusMinutes": 30,
            "pauseUntil": now + 3_600_000,
            "bedtimeFrom": now + 1_800_000,
        ]
        _ = ParentReducer.handle(incoming(WireMessage.heartbeat, hb), state: &s, now: now)
        XCTAssertEqual(s.bonusMinutes, 30)
        XCTAssertEqual(s.pauseUntil, now + 3_600_000)
        XCTAssertEqual(s.bedtimeFrom, now + 1_800_000)
    }

    // MARK: B4. answerAll canBeAnswered guard

    func testAnswerAllRefusesAlreadyAnsweredRequest() {
        var s = ParentState()
        s.requests = [TimeRequest(id: 1, minutes: 15, requestedAt: now, status: .approved)]
        let out = ParentReducer.answerAll(requestId: 1, approve: true, granted: nil, state: &s, now: now)
        XCTAssertTrue(out.isEmpty, "already-approved request must not emit a wire message")
        XCTAssertEqual(s.requests[0].status, .approved, "status must not change")
    }

    func testAnswerAllRefusesDeniedRequest() {
        var s = ParentState()
        s.requests = [TimeRequest(id: 1, minutes: 15, requestedAt: now, status: .denied)]
        let out = ParentReducer.answerAll(requestId: 1, approve: false, granted: nil, state: &s, now: now)
        XCTAssertTrue(out.isEmpty, "already-denied request must not emit a wire message")
    }

    func testAnswerAllStillAnswersPendingRequest() {
        var s = ParentState()
        s.requests = [TimeRequest(id: 1, minutes: 15, requestedAt: now, status: .pending)]
        let out = ParentReducer.answerAll(requestId: 1, approve: true, granted: 20, state: &s, now: now)
        XCTAssertEqual(out.count, 1)
        XCTAssertEqual(out[0].type, WireMessage.timeAnswer)
        XCTAssertEqual(s.requests[0].status, .approved)
    }

    func testAnswerAllStillAnswersExpiredRequest() {
        // Android canBeAnswered = PENDING || EXPIRED
        var s = ParentState()
        s.requests = [TimeRequest(id: 1, minutes: 15, requestedAt: now - 3 * 3_600_000, status: .expired)]
        let out = ParentReducer.answerAll(requestId: 1, approve: false, granted: nil, state: &s, now: now)
        XCTAssertEqual(out.count, 1)
        XCTAssertEqual(s.requests[0].status, .denied)
    }

    // MARK: C7. SOS signal embedded fix parse

    func testSosSignalMissingAccuracyRejected() {
        var s = ParentState()
        let body: [String: Any] = [
            "category": SignalCategory.sos.rawValue,
            "severity": Severity.high.rawValue,
            "atMillis": now,
            "lat": 47.5, "lon": 19.04,
            // accuracy deliberately absent
            "locAt": now,
        ]
        let effects = ParentReducer.handle(incoming(WireMessage.signal, body), state: &s, now: now)
        guard case .newSignal(let signal)? = effects.first else {
            return XCTFail("expected .newSignal")
        }
        XCTAssertNil(signal.location, "missing accuracy must reject the embedded fix (Android parity)")
    }

    func testSosSignalFutureLocAtClamped() {
        var s = ParentState()
        let body: [String: Any] = [
            "category": SignalCategory.sos.rawValue,
            "severity": Severity.high.rawValue,
            "atMillis": now,
            "lat": 47.5, "lon": 19.04, "accuracy": 10.0,
            "locAt": now + 3_600_000, // 1 hour in the future
        ]
        let effects = ParentReducer.handle(incoming(WireMessage.signal, body), state: &s, now: now)
        guard case .newSignal(let signal)? = effects.first, let loc = signal.location else {
            return XCTFail("expected .newSignal with location")
        }
        XCTAssertLessThanOrEqual(loc.atMillis, now + SosIncident.futureToleranceMs,
                                 "future locAt must be clamped")
    }

    func testSosSignalValidFixAccepted() {
        var s = ParentState()
        let body: [String: Any] = [
            "category": SignalCategory.sos.rawValue,
            "severity": Severity.high.rawValue,
            "atMillis": now,
            "lat": 47.5, "lon": 19.04, "accuracy": 10.0, "speed": 1.2,
            "locAt": now - 5000,
        ]
        let effects = ParentReducer.handle(incoming(WireMessage.signal, body), state: &s, now: now)
        guard case .newSignal(let signal)? = effects.first, let loc = signal.location else {
            return XCTFail("expected .newSignal with location")
        }
        XCTAssertEqual(loc.latitude, 47.5)
        XCTAssertEqual(loc.accuracy, 10.0)
        XCTAssertEqual(loc.atMillis, now - 5000)
    }

    // MARK: C8. parent_hello versionCode

    func testHelloCarriesRealVersionCode() {
        var s = ParentState()
        let out = ParentReducer.hello(versionName: "4.0.6", versionCode: 24, state: &s, now: now)
        let body = out.body
        XCTAssertEqual(body["versionCode"] as? Int, 24)
        XCTAssertEqual(body["versionName"] as? String, "4.0.6")
        XCTAssertEqual(body["platform"] as? String, "ios")
    }

    func testHelloZeroVersionCodeStillSerializes() {
        // The app layer falls back to 0 when CFBundleVersion is absent; the wire shape is unchanged.
        var s = ParentState()
        let out = ParentReducer.hello(versionName: "4.0.6", versionCode: 0, state: &s, now: now)
        XCTAssertEqual(out.body["versionCode"] as? Int, 0)
    }

    // MARK: B5/B6. Sync engine guards

    /// A relay that always fails POST /messages with a given status, for flush tests.
    private final class FailingPostRelay: HTTPTransport, @unchecked Sendable {
        let status: Int
        let lock = NSLock()
        var postCalls = 0
        init(status: Int) { self.status = status }
        func send(method: String, url: URL, headers: [String: String], body: Data?) async throws -> HTTPResponse {
            lock.withLock {
                if method == "POST", url.path.hasSuffix("/messages") {
                    postCalls += 1
                    return HTTPResponse(status: status, body: Data("{\"error\":\"x\"}".utf8))
                }
                if method == "GET", url.path.hasPrefix("/families/") {
                    return HTTPResponse(status: 200, body: Data("{\"members\":[]}".utf8))
                }
                return HTTPResponse(status: 200, body: Data("{}".utf8))
            }
        }
    }

    /// A relay whose GET /messages always returns a full page of rows with NO usable cursor.
    private final class NoCursorRelay: HTTPTransport, @unchecked Sendable {
        let lock = NSLock()
        var fetchCalls = 0
        let pageSize: Int
        init(pageSize: Int) { self.pageSize = pageSize }
        func send(method: String, url: URL, headers: [String: String], body: Data?) async throws -> HTTPResponse {
            lock.withLock {
                if method == "GET", url.path.hasSuffix("/messages") {
                    fetchCalls += 1
                    // Full page of rows, none carrying a "cursor" field.
                    let rows = (0..<pageSize).map { _ in ["envelope": ["id": "x"]] as [String: Any] }
                    let body = try! JSONSerialization.data(withJSONObject: ["messages": rows])
                    return HTTPResponse(status: 200, body: body)
                }
                if method == "GET", url.path.hasPrefix("/families/") {
                    return HTTPResponse(status: 200, body: Data("{\"members\":[]}".utf8))
                }
                return HTTPResponse(status: 200, body: Data("{}".utf8))
            }
        }
    }

    func testFlushKeepsOutboxItemOn4xx() async throws {
        // B6: a 4xx (not 401/429) must NOT drop the outbox item on iOS.
        let relay = FailingPostRelay(status: 413)
        let identity = DeviceIdentity.generate()
        let secrets = FamilySecrets(familyId: "f_test", familyKey: WireCrypto.randomBytes(32))
        let store = MemorySyncStore()
        let se = SyncEngine(api: RelayClient(baseURL: URL(string: "https://relay.test")!, identity: identity, transport: relay),
                            secrets: { secrets }, store: store, clock: { 1_000_000 })
        try await se.send(type: "heartbeat", body: [:])
        let queuedBefore = await se.queued
        XCTAssertEqual(queuedBefore, 1)
        let left = await se.flush()
        XCTAssertEqual(left, 1, "4xx must keep the item queued (no silent drop)")
        let queuedAfter = await se.queued
        XCTAssertEqual(queuedAfter, 1)
        XCTAssertEqual(relay.postCalls, 1)
    }

    func testFlushKeepsOutboxItemOn500() async throws {
        let relay = FailingPostRelay(status: 500)
        let identity = DeviceIdentity.generate()
        let secrets = FamilySecrets(familyId: "f_test", familyKey: WireCrypto.randomBytes(32))
        let store = MemorySyncStore()
        let se = SyncEngine(api: RelayClient(baseURL: URL(string: "https://relay.test")!, identity: identity, transport: relay),
                            secrets: { secrets }, store: store, clock: { 1_000_000 })
        try await se.send(type: "heartbeat", body: [:])
        let left = await se.flush()
        XCTAssertEqual(left, 1, "5xx must keep the item queued with backoff")
    }

    func testPullBreaksWhenFullPageHasNoCursorAdvance() async throws {
        // B5: a full page (100 rows) with no usable cursor must break the loop, not spin forever.
        let relay = NoCursorRelay(pageSize: 100)
        let identity = DeviceIdentity.generate()
        let secrets = FamilySecrets(familyId: "f_test", familyKey: WireCrypto.randomBytes(32))
        let se = SyncEngine(api: RelayClient(baseURL: URL(string: "https://relay.test")!, identity: identity, transport: relay),
                            secrets: { secrets }, store: MemorySyncStore())
        _ = try await se.pull { _ in }
        XCTAssertEqual(relay.fetchCalls, 1, "must stop after one full page with no cursor advance")
    }
}
