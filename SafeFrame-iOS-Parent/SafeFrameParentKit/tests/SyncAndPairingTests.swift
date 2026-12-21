import Foundation
import XCTest
@testable import SafeFrameParentKit

/// A tiny in-memory relay: just enough of SafeFrame-Backend for the client paths the parent uses.
final class FakeRelay: HTTPTransport, @unchecked Sendable {
    let lock = NSLock()
    var messages: [(cursor: Int64, envelope: [String: Any])] = []
    var members: [String] = []
    var acked: [String: Int64] = [:]
    var ackCalls = 0
    var staleOnce = false
    var serverTime: Int64 = 0
    var seenTimestamps: [Int64] = []
    var pairing: [String: Any] = [:]
    var claimBody: [String: Any] = [:]
    var childX25519 = ""
    // Relay 1.11.0 family PIN check: the child's PBKDF2 parameters and verifier.
    var pinSalt = Data(repeating: 3, count: 32)
    var pinIter = 10_000
    var pinVerifier: Data?
    var pinAttempts = 0
    var oldRelay = false
    // Relay 1.14.0, several children.
    var childHasFamily = false
    var separateFamilies = false
    var claimFamilyId = "f_test"
    var childSuppliesKey = false
    var roles: [String: String] = [:]

    func send(method: String, url: URL, headers: [String: String], body: Data?) async throws -> HTTPResponse {
        lock.withLock { handle(method: method, url: url, headers: headers, body: body) }
    }

    func handle(method: String, url: URL, headers: [String: String], body: Data?) -> HTTPResponse {
        let ts = Int64(headers["x-sf-timestamp"] ?? "0") ?? 0
        seenTimestamps.append(ts)
        if staleOnce {
            staleOnce = false
            return json(401, ["error": "stale", "serverTime": serverTime])
        }
        XCTAssertNotNil(headers["x-sf-signature"])
        let path = url.path
        let bodyObj = body.flatMap { try? JSONSerialization.jsonObject(with: $0) as? [String: Any] } ?? [:]
        if method == "POST", path.hasSuffix("/messages") {
            messages.append((Int64(messages.count + 1), bodyObj))
            return json(201, [:])
        }
        if method == "GET", path.hasSuffix("/messages") {
            let since = Int64(URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "since" }?.value ?? "0") ?? 0
            return json(200, ["messages": messages.filter { $0.cursor > since }.map { ["cursor": $0.cursor, "envelope": $0.envelope] }])
        }
        if method == "POST", path.hasSuffix("/ack") { ackCalls += 1; acked[headers["x-sf-device"]!] = JSONBody(bodyObj).int64("cursor"); return json(200, [:]) }
        if method == "GET", path.hasPrefix("/families/") {
            return json(200, ["members": members.map { id -> [String: Any] in roles[id].map { ["deviceId": id, "role": $0] } ?? ["deviceId": id] }])
        }
        if method == "POST", path.hasSuffix("/pin-params") {
            if oldRelay { return json(404, ["error": "not_found"]) }
            var r: [String: Any] = ["salt": Base64URL.encode(pinSalt), "iter": pinIter, "attemptsLeft": 5 - pinAttempts, "childHasFamily": childHasFamily]
            if separateFamilies { r["separateFamilies"] = true }
            return json(200, r)
        }
        if method == "POST", path.hasSuffix("/claim") {
            claimBody = bodyObj
            if !oldRelay, let v = pinVerifier {
                let given = (bodyObj["pinProof"] as? String).flatMap { Base64URL.decode($0) }
                if given != v {
                    pinAttempts += 1
                    return json(403, ["error": "wrong_pin", "attemptsLeft": 5 - pinAttempts])
                }
            }
            var r: [String: Any] = ["familyId": claimFamilyId, "childSuppliesKey": childSuppliesKey, "child": ["deviceId": "child", "x25519Public": childX25519]]
            if !oldRelay { r["pinVerified"] = pinVerifier != nil }
            return json(200, r)
        }
        if method == "GET", path.hasPrefix("/pairing/") { return json(200, pairing) }
        return json(404, ["error": "not_found"])
    }

    func json(_ status: Int, _ o: [String: Any]) -> HTTPResponse {
        HTTPResponse(status: status, body: try! JSONSerialization.data(withJSONObject: o))
    }
}

final class SyncAndPairingTests: XCTestCase {
    let base = URL(string: "https://relay.test")!

    func testParentToChildRoundTripThroughRelay() async throws {
        let relay = FakeRelay()
        let parent = DeviceIdentity.generate(), child = DeviceIdentity.generate()
        relay.members = [parent.deviceId, child.deviceId]
        let secrets = FamilySecrets(familyId: "f_test", familyKey: WireCrypto.randomBytes(32))
        let pe = SyncEngine(api: RelayClient(baseURL: base, identity: parent, transport: relay), secrets: { secrets }, store: MemorySyncStore())
        let ce = SyncEngine(api: RelayClient(baseURL: base, identity: child, transport: relay), secrets: { secrets }, store: MemorySyncStore())

        var s = ParentState()
        let out = ParentReducer.quick(.plus15, state: &s, now: 1000)
        try await pe.send(type: out.type, body: out.body)
        let left = await pe.flush()
        XCTAssertEqual(left, 0)

        let got = Locked<[Incoming]>([])
        let n = try await ce.pull { m in got.mutate { $0.append(m) } }
        XCTAssertEqual(n, 1)
        XCTAssertEqual(got.value.first?.message.type, "quick_action")
        XCTAssertEqual(got.value.first?.message.json.string("action"), "PLUS_15")
        XCTAssertEqual(relay.acked[child.deviceId], 1)

        // Pulled again: nothing new; the parent skips its own envelope.
        let again = try await ce.pull { _ in }
        XCTAssertEqual(again, 0)
        let own = try await pe.pull { _ in XCTFail("own message delivered") }
        XCTAssertEqual(own, 0)
    }

    /// 4.0.6: an empty poll does not ack the same cursor again (a third of the relay's sync calls).
    func testEmptyPollsDoNotAckAgain() async throws {
        let relay = FakeRelay()
        let parent = DeviceIdentity.generate(), child = DeviceIdentity.generate()
        relay.members = [parent.deviceId, child.deviceId]
        let secrets = FamilySecrets(familyId: "f_test", familyKey: WireCrypto.randomBytes(32))
        let ce = SyncEngine(api: RelayClient(baseURL: base, identity: child, transport: relay), secrets: { secrets }, store: MemorySyncStore())
        let pe = SyncEngine(api: RelayClient(baseURL: base, identity: parent, transport: relay), secrets: { secrets }, store: MemorySyncStore())

        _ = try await pe.pull { _ in }
        XCTAssertEqual(relay.ackCalls, 0) // nothing ever arrived: nothing to ack

        try await ce.send(type: "heartbeat", body: [:])
        await ce.flush()
        _ = try await pe.pull { _ in }
        XCTAssertEqual(relay.ackCalls, 1)
        for _ in 0..<5 { _ = try await pe.pull { _ in } }
        XCTAssertEqual(relay.ackCalls, 1)

        try await ce.send(type: "heartbeat", body: [:])
        await ce.flush()
        _ = try await pe.pull { _ in }
        XCTAssertEqual(relay.ackCalls, 2)
        XCTAssertEqual(relay.acked[parent.deviceId], 2)
    }

    func testEnvelopeFromStrangerIsDropped() async throws {
        let relay = FakeRelay()
        let parent = DeviceIdentity.generate(), stranger = DeviceIdentity.generate()
        relay.members = [parent.deviceId]
        let secrets = FamilySecrets(familyId: "f_test", familyKey: WireCrypto.randomBytes(32))
        let se = SyncEngine(api: RelayClient(baseURL: base, identity: stranger, transport: relay), secrets: { secrets }, store: MemorySyncStore())
        try await se.send(type: "signal", body: ["category": "SOS", "severity": "HIGH", "atMillis": 1])
        await se.flush()
        let pe = SyncEngine(api: RelayClient(baseURL: base, identity: parent, transport: relay), secrets: { secrets }, store: MemorySyncStore())
        let n = try await pe.pull { _ in }
        XCTAssertEqual(n, 0)
    }

    func testStaleClockIsLearntAndRetried() async throws {
        let relay = FakeRelay()
        relay.staleOnce = true
        relay.serverTime = 5_000_000
        let api = RelayClient(baseURL: base, identity: .generate(), transport: relay, clock: { 1_000_000 })
        relay.members = []
        _ = try await api.family("f_test")
        XCTAssertEqual(api.clockOffset.ms, 4_000_000)
        XCTAssertEqual(relay.seenTimestamps, [1_000_000, 5_000_000])
    }

    /// The child's side of the PIN check for the fake relay: the verifier for `pin`; returns the QR secret.
    private func childPin(_ relay: FakeRelay, _ pin: String) -> Data {
        let key = Data(repeating: 9, count: 16)
        relay.pinVerifier = PinProof.verifier(pinKey: key, hash: PinProof.hash(pin: pin, salt: relay.pinSalt, iterations: UInt32(relay.pinIter)))
        return key
    }

    func testParentPairingClaimAndFinish() async throws {
        let relay = FakeRelay()
        let parent = DeviceIdentity.generate(), child = DeviceIdentity.generate()
        relay.childX25519 = child.x25519Public
        let key = childPin(relay, "2580")
        let invite = try XCTUnwrap(PairingInvite.parse("safeframe://pair?sid=abc123&k=\(child.x25519Public)&c=012345&p=\(Base64URL.encode(key))"))
        let pairing = ParentPairing(api: RelayClient(baseURL: base, identity: parent, transport: relay), existing: nil)
        let challenge = try await pairing.prepare(invite)
        XCTAssertEqual(challenge.attemptsLeft, 5)
        let emoji = try await pairing.claim(invite, pin: "2580", now: 1)
        XCTAssertEqual(emoji.count, 4)
        // The child computes the same emoji from its side.
        let childSide = try Pairing.secrets(own: child.agreement, peerX25519: parent.x25519Public, sid: "abc123")
        XCTAssertEqual(childSide.sasEmoji, emoji)
        // The wrapped family key the parent sent opens with the child's pair key.
        let wrapped = try XCTUnwrap(relay.claimBody["wrappedFamilyKey"] as? String)
        let familyKey = try Pairing.unwrap(pairKey: childSide.pairKey, wrapped: wrapped)
        XCTAssertEqual(relay.claimBody["code"] as? String, "012345")
        // The confirmation the child checks is bound to this parent's key; the PIN never travels.
        let hash = PinProof.hash(pin: "2580", salt: relay.pinSalt, iterations: 10_000)
        XCTAssertEqual(relay.claimBody["pinConfirm"] as? String,
                       Base64URL.encode(PinProof.confirm(pinKey: key, sid: "abc123", parentX25519: parent.x25519Public, hash: hash)))
        let sent = String(data: try JSONSerialization.data(withJSONObject: relay.claimBody), encoding: .utf8) ?? ""
        XCTAssertFalse(sent.contains("2580"))

        relay.pairing = ["status": "claimed"]
        let notYet = try await pairing.finish()
        XCTAssertNil(notYet)
        relay.pairing = ["status": "confirmed"]
        let done = try await pairing.finish()
        XCTAssertEqual(done, FamilySecrets(familyId: "f_test", familyKey: familyKey))
    }

    func testWrongPinReportsAttemptsLeft() async throws {
        let relay = FakeRelay()
        let child = DeviceIdentity.generate()
        relay.childX25519 = child.x25519Public
        let key = childPin(relay, "2580")
        let invite = PairingInvite(sid: "s", childX25519: child.x25519Public, code: "111111", pinKey: Base64URL.encode(key))
        let pairing = ParentPairing(api: RelayClient(baseURL: base, identity: .generate(), transport: relay), existing: nil)
        do {
            _ = try await pairing.claim(invite, pin: "1111")
            XCTFail("accepted a wrong PIN")
        } catch let e as RelayError {
            XCTAssertEqual(e.code, "wrong_pin")
            XCTAssertEqual(e.attemptsLeft, 4)
        }
        let emoji = try await pairing.claim(invite, pin: "2580")
        XCTAssertEqual(emoji.count, 4)
    }

    func testNeverPairsWithoutTheRelayCheckingThePin() async throws {
        let relay = FakeRelay()
        let child = DeviceIdentity.generate()
        relay.childX25519 = child.x25519Public
        let key = childPin(relay, "2580")
        let pairing = ParentPairing(api: RelayClient(baseURL: base, identity: .generate(), transport: relay), existing: nil)
        // A 2.14.x child: no PIN secret in the QR code.
        let old = PairingInvite(sid: "s", childX25519: child.x25519Public, code: "111111")
        do { _ = try await pairing.prepare(old); XCTFail("old child accepted") } catch { XCTAssertEqual(error as? PairingError, .childAppTooOld) }
        // A relay older than 1.11.0: no pin-params route, and a claim answer without pinVerified.
        relay.oldRelay = true
        let invite = PairingInvite(sid: "s", childX25519: child.x25519Public, code: "111111", pinKey: Base64URL.encode(key))
        do { _ = try await pairing.prepare(invite); XCTFail("old relay accepted") } catch { XCTAssertEqual(error as? PairingError, .relayTooOld) }
        relay.oldRelay = false
        _ = try await pairing.prepare(invite)
        relay.oldRelay = true
        do { _ = try await pairing.claim(invite, pin: "2580"); XCTFail("unchecked claim accepted") } catch { XCTAssertEqual(error as? PairingError, .relayTooOld) }
    }

    func testPairingRejectsMismatchedKeyAndBadQr() async throws {
        let relay = FakeRelay()
        relay.childX25519 = DeviceIdentity.generate().x25519Public
        let key = childPin(relay, "2580")
        let child = DeviceIdentity.generate()
        let invite = PairingInvite(sid: "s", childX25519: child.x25519Public, code: "111111", pinKey: Base64URL.encode(key))
        let pairing = ParentPairing(api: RelayClient(baseURL: base, identity: .generate(), transport: relay), existing: nil)
        do { _ = try await pairing.claim(invite, pin: "2580"); XCTFail("accepted a different key") } catch { XCTAssertEqual(error as? PairingError, .qrKeyMismatch) }
        XCTAssertNil(PairingInvite.parse("safeframe://pair?sid=s&k=\(child.x25519Public)&c=12345"))
        XCTAssertNil(PairingInvite.parse("https://pair?sid=s&k=\(child.x25519Public)&c=123456"))
        XCTAssertNil(PairingInvite.parse("safeframe://pair?sid=s&k=short&c=123456"))
        XCTAssertNil(PairingInvite.parse("safeframe://pair?sid=s&k=\(child.x25519Public)&c=123456&p=short"))
    }
}

final class DemoChildTests: XCTestCase {
    func testScriptAndReactionsGoThroughTheReducer() throws {
        let t0: Int64 = 1_764_000_000_000
        var demo = DemoChild(now: t0)
        var s = DemoChild.initialParentState(now: t0)
        func run(_ msgs: [Incoming], _ now: Int64) -> [ParentEffect] { msgs.flatMap { ParentReducer.handle($0, state: &s, now: now) } }

        let first = run(demo.tick(now: t0), t0)
        XCTAssertTrue(first.contains(.appListUpdated))
        XCTAssertEqual(s.childApps.count, 12)
        XCTAssertNotNil(s.location)

        var now = t0
        var request: TimeRequest?
        for _ in 0..<10 {
            now += 3000
            for e in run(demo.tick(now: now), now) { if case .newRequest(let r) = e { request = r } }
        }
        let r = try XCTUnwrap(request, "scripted request after 20 s")
        let bonusBefore = LimitPolicy.bonusToday(s, now: now)
        demo.receive(try XCTUnwrap(ParentReducer.answer(requestId: r.id, approve: true, granted: 25, state: &s)), now: now)
        now += 3000
        _ = run(demo.tick(now: now), now)
        XCTAssertEqual(LimitPolicy.bonusToday(s, now: now), bonusBefore + 25, "the child's heartbeat reports the grant")

        demo.receive(ParentReducer.quick(.pauseNow, minutes: 30, state: &s, now: now), now: now)
        now += 3000
        _ = run(demo.tick(now: now), now)
        XCTAssertEqual(s.pauseUntil, now - 3000 + 30 * 60_000)

        var p = s.protection; p.enabled = false
        demo.receive(ParentReducer.updateProtection(p, state: &s, now: now), now: now)
        now += 3000
        _ = run(demo.tick(now: now), now)
        XCTAssertEqual(s.childProtectionRunning, false)

        let sos = run(demo.sos(now: now), now)
        XCTAssertTrue(sos.contains { if case .newSignal(let sig) = $0 { return sig.category == .sos && sig.location != nil } else { return false } })
    }
}

final class Locked<T>: @unchecked Sendable {
    private let lock = NSLock()
    private var v: T
    init(_ v: T) { self.v = v }
    var value: T { lock.lock(); defer { lock.unlock() }; return v }
    func mutate(_ f: (inout T) -> Void) { lock.lock(); f(&v); lock.unlock() }
}
