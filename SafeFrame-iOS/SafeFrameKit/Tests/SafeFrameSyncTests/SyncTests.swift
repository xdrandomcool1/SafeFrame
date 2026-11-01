import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
import XCTest
import SafeFrameKit
@testable import SafeFrameSync

/// Scripted relay: answers by method + path prefix, records what was posted.
final class FakeTransport: HTTPTransport, @unchecked Sendable {
    var handler: (String, String, Data?) throws -> HTTPResponse
    private(set) var posted: [Data] = []
    private let lock = NSLock()

    init(_ handler: @escaping (String, String, Data?) throws -> HTTPResponse) { self.handler = handler }

    func send(method: String, url: URL, headers: [String: String], body: Data?) async throws -> HTTPResponse {
        XCTAssertNotNil(headers["x-sf-signature"])
        let path = url.path + (url.query.map { "?" + $0 } ?? "")
        return try lock.withLock {
            if method == "POST", url.path.hasSuffix("/messages"), let body { posted.append(body) }
            return try handler(method, path, body)
        }
    }
}

final class MemoryStore: SyncStore, @unchecked Sendable {
    private var state = SyncState()
    private let lock = NSLock()
    func load() -> SyncState { lock.lock(); defer { lock.unlock() }; return state }
    func save(_ s: SyncState) { lock.lock(); state = s; lock.unlock() }
}

private func ok(_ object: Any = [String: Any]()) -> HTTPResponse {
    HTTPResponse(status: 200, body: try! JSONSerialization.data(withJSONObject: object))
}

final class SyncEngineTests: XCTestCase {
    let secrets = FamilySecrets(familyId: "f_test", familyKey: WireCrypto.randomBytes(32))

    func testOutboxRetriesWithBackoffThenDelivers() async throws {
        var fail = true
        let transport = FakeTransport { _, _, _ in
            if fail { throw URLError(.notConnectedToInternet) }
            return HTTPResponse(status: 201, body: Data(#"{"cursor":1}"#.utf8))
        }
        let time = TestClock(1_000_000)
        let clock: @Sendable () -> Int64 = { time.now }
        let store = MemoryStore()
        let api = RelayClient(baseURL: URL(string: "https://relay.test")!, identity: .generate(), transport: transport, clock: clock)
        let s = secrets
        let engine = SyncEngine(api: api, secrets: { s }, store: store, clock: clock)

        let id = try await engine.send(type: WireMessage.timeRequest, body: ["minutes": 25])
        XCTAssertNotNil(id)
        let left = await engine.flush()
        XCTAssertEqual(left, 1)
        let item = try XCTUnwrap(store.load().outbox.first)
        XCTAssertEqual(item.attempts, 1)
        XCTAssertGreaterThanOrEqual(item.nextAttemptAt, time.now + 1000)

        fail = false
        let tooEarly = await engine.flush()
        XCTAssertEqual(tooEarly, 1, "must wait for the backoff")
        time.now += SyncEngine.maxBackoffMs + 60_000
        let afterBackoff = await engine.flush()
        XCTAssertEqual(afterBackoff, 0)
        // The retry resent the identical envelope (same id), so the server can dedup it.
        let sent = try JSONDecoder().decode(WireCrypto.Envelope.self, from: XCTUnwrap(transport.posted.last))
        XCTAssertEqual(sent.id, id)
    }

    func testPermanentClientErrorsAreDropped() async throws {
        let transport = FakeTransport { _, _, _ in HTTPResponse(status: 403, body: Data(#"{"error":"not_member"}"#.utf8)) }
        let store = MemoryStore()
        let api = RelayClient(baseURL: URL(string: "https://relay.test")!, identity: .generate(), transport: transport)
        let s = secrets
        let engine = SyncEngine(api: api, secrets: { s }, store: store)
        try await engine.send(type: WireMessage.heartbeat, body: [:])
        let left = await engine.flush()
        XCTAssertEqual(left, 0)
    }

    func testBackoffIsCapped() {
        XCTAssertGreaterThanOrEqual(SyncEngine.backoffMs(1), 1000)
        XCTAssertLessThanOrEqual(SyncEngine.backoffMs(1), 1250)
        XCTAssertLessThanOrEqual(SyncEngine.backoffMs(50), SyncEngine.maxBackoffMs * 5 / 4)
    }

    func testPullDecryptsDedupsAndIgnoresStrangers() async throws {
        let member = DeviceIdentity.generate()
        let stranger = DeviceIdentity.generate()
        func envelope(_ from: DeviceIdentity, id: String) throws -> [String: Any] {
            let plain = try WireMessage(type: WireMessage.timeAnswer, body: Data(#"{"granted":20}"#.utf8), sentAt: 1).encode()
            let env = try WireCrypto.seal(key: secrets.familyKey, header: .init(familyId: secrets.familyId, sender: from.deviceId, id: id, ts: 1), plaintext: plain)
            return try XCTUnwrap(JSONSerialization.jsonObject(with: JSONEncoder().encode(env)) as? [String: Any])
        }
        let rows: [[String: Any]] = [
            ["cursor": 1, "envelope": try envelope(member, id: "a")],
            ["cursor": 2, "envelope": try envelope(member, id: "a")], // duplicate id
            ["cursor": 3, "envelope": try envelope(stranger, id: "b")] // not a family member
        ]
        var acked: Int64 = -1
        let transport = FakeTransport { method, path, body in
            if path.hasPrefix("/families/f_test/messages/ack") {
                acked = ((try JSONSerialization.jsonObject(with: body!) as? [String: Any])?["cursor"] as? NSNumber)?.int64Value ?? -1
                return ok()
            }
            if path.hasPrefix("/families/f_test/messages") { return ok(["messages": path.contains("since=0") ? rows : []]) }
            if path == "/families/f_test" { return ok(["members": [["deviceId": member.deviceId]]]) }
            XCTFail("unexpected \(method) \(path)")
            return ok()
        }
        let store = MemoryStore()
        let api = RelayClient(baseURL: URL(string: "https://relay.test")!, identity: .generate(), transport: transport)
        let s = secrets
        let engine = SyncEngine(api: api, secrets: { s }, store: store)
        let got = Counter()
        let n = try await engine.pull { incoming in
            XCTAssertEqual(incoming.message.type, WireMessage.timeAnswer)
            await got.increment()
        }
        XCTAssertEqual(n, 1)
        let count = await got.value
        XCTAssertEqual(count, 1)
        XCTAssertEqual(store.load().cursor, 3)
        XCTAssertEqual(acked, 3)
    }

    func testInviteRoundTrip() throws {
        let invite = PairingInvite(sid: "c2lkLWZpeHR1cmUtMDAwMQ", childX25519: "2J47rXlDfb7Z-ENBgwT0YP8Fx_6B_kqVd6gEy5Nn_2Y", code: "042517")
        XCTAssertEqual(PairingInvite.parse(invite.uri), invite)
        XCTAssertNil(PairingInvite.parse("safeframe://pair?sid=x&k=y&c=12ab56"))
        XCTAssertNil(PairingInvite.parse("https://pair?sid=x&k=y&c=123456"))
    }
}

/// Mutable test clock readable from @Sendable closures.
final class TestClock: @unchecked Sendable {
    private let lock = NSLock()
    private var value: Int64
    init(_ start: Int64) { value = start }
    var now: Int64 {
        get { lock.withLock { value } }
        set { lock.withLock { value = newValue } }
    }
}

actor Counter {
    private(set) var value = 0
    func increment() { value += 1 }
}

/// Child ↔ parent against a real relay (SafeFrame-Backend). Set SAFEFRAME_TEST_RELAY, e.g.
/// `http://host.docker.internal:8787`; skipped otherwise.
final class LiveRelayTests: XCTestCase {
    func testPairAndExchangeMessages() async throws {
        guard let base = ProcessInfo.processInfo.environment["SAFEFRAME_TEST_RELAY"], let url = URL(string: base) else {
            throw XCTSkip("SAFEFRAME_TEST_RELAY not set")
        }
        let childApi = RelayClient(baseURL: url, identity: .generate())
        let parentApi = RelayClient(baseURL: url, identity: .generate())
        try await childApi.register()
        try await parentApi.register()

        let child = ChildPairing(api: childApi, existing: nil)
        let parent = ParentPairing(api: parentApi, existing: nil)
        let invite = try await child.start()
        let scanned = try XCTUnwrap(PairingInvite.parse(invite.uri))
        let parentEmoji = try await parent.claim(scanned)
        let childEmoji = try await child.poll()
        XCTAssertEqual(childEmoji, parentEmoji, "both phones must show the same four emoji")
        let childFamily = try await child.confirm()
        let parentFamily = try await parent.finish()
        let pf = try XCTUnwrap(parentFamily)
        XCTAssertEqual(childFamily.familyId, pf.familyId)
        XCTAssertEqual(childFamily.familyKey, pf.familyKey)

        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        let childSync = SyncEngine(api: childApi, secrets: { childFamily }, store: FileSyncStore(url: dir.appendingPathComponent("c.json")))
        let parentSync = SyncEngine(api: parentApi, secrets: { pf }, store: FileSyncStore(url: dir.appendingPathComponent("p.json")))

        try await childSync.send(type: WireMessage.timeRequest, body: ["id": 1, "minutes": 25, "reason": "FINISH_GAME"])
        let queued = await childSync.flush()
        XCTAssertEqual(queued, 0)

        let received = Box()
        _ = try await parentSync.pull { await received.add($0.message) }
        let first = await received.items.first
        XCTAssertEqual(first?.type, WireMessage.timeRequest)
        let body = try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(first).body) as? [String: Any])
        XCTAssertEqual(body["minutes"] as? Int, 25)

        try await parentSync.send(type: WireMessage.timeAnswer, body: ["requestId": 1, "granted": 20])
        _ = await parentSync.flush()
        let answers = Box()
        _ = try await childSync.pull { await answers.add($0.message) }
        let answer = await answers.items.first
        XCTAssertEqual(answer?.type, WireMessage.timeAnswer)

        // Pulling again delivers nothing new (cursor + ack + seen ids).
        let again = try await childSync.pull { _ in }
        XCTAssertEqual(again, 0)

        try await childApi.eraseDevice()
        try await parentApi.eraseDevice()
    }
}

actor Box {
    private(set) var items: [WireMessage] = []
    func add(_ m: WireMessage) { items.append(m) }
}
