import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// The device's long-lived keys. The app keeps them in the Keychain
/// (kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly).
public struct DeviceIdentity: Sendable {
    public let signing: WireCrypto.SigningKey
    public let agreement: WireCrypto.AgreementKey
    public var deviceId: String { WireCrypto.deviceId(ed25519Public: signing.publicKey) }
    public var ed25519Public: String { Base64URL.encode(signing.publicKey) }
    public var x25519Public: String { Base64URL.encode(agreement.publicKey) }

    public init(signing: WireCrypto.SigningKey, agreement: WireCrypto.AgreementKey) {
        self.signing = signing; self.agreement = agreement
    }

    public static func generate() -> DeviceIdentity { DeviceIdentity(signing: .init(), agreement: .init()) }
}

public struct HTTPResponse: Sendable {
    public let status: Int
    public let body: Data
    public var ok: Bool { (200..<300).contains(status) }
    public init(status: Int, body: Data) { self.status = status; self.body = body }
}

public protocol HTTPTransport: Sendable {
    func send(method: String, url: URL, headers: [String: String], body: Data?) async throws -> HTTPResponse
}

public struct URLSessionTransport: HTTPTransport {
    let session: URLSession
    public init(session: URLSession = .shared) { self.session = session }

    public func send(method: String, url: URL, headers: [String: String], body: Data?) async throws -> HTTPResponse {
        var request = URLRequest(url: url, timeoutInterval: 15)
        request.httpMethod = method
        request.httpBody = body
        headers.forEach { request.setValue($1, forHTTPHeaderField: $0) }
        if body != nil { request.setValue("application/json", forHTTPHeaderField: "content-type") }
        let (data, response) = try await session.data(for: request)
        return HTTPResponse(status: (response as? HTTPURLResponse)?.statusCode ?? 0, body: data)
    }
}

public struct RelayError: Error, Sendable, Equatable {
    public let status: Int
    public let code: String
    /// Relay 1.11.0 family PIN check: wrong PINs left in this session, and how long a locked-out
    /// child phone has to wait (seconds). nil when the answer did not carry them.
    public let attemptsLeft: Int?
    public let retryAfter: Int?
    public init(status: Int, code: String, attemptsLeft: Int? = nil, retryAfter: Int? = nil) {
        self.status = status; self.code = code; self.attemptsLeft = attemptsLeft; self.retryAfter = retryAfter
    }

    /// The relay no longer has this phone in the family (erased, replaced, stale install).
    public var meansUnpaired: Bool { (status == 403 && code == "not_member") || (status == 401 && code == "unknown_device") }
}

/// Server time minus this phone's clock, learnt from a "stale" answer (relay 1.2.0+).
public final class ClockOffset: @unchecked Sendable {
    private let lock = NSLock()
    private var value: Int64 = 0
    public init() {}
    public var ms: Int64 { lock.lock(); defer { lock.unlock() }; return value }
    func set(_ v: Int64) { lock.lock(); value = v; lock.unlock() }
}

/// Ed25519-signed calls to the relay (docs/PAIRING_PROTOCOL.md §2). Every family payload passed
/// here is already an encrypted envelope; the server never sees plaintext.
public struct RelayClient: Sendable {
    public let baseURL: URL
    public let identity: DeviceIdentity
    public let clockOffset: ClockOffset
    let transport: HTTPTransport
    let clock: @Sendable () -> Int64

    public init(baseURL: URL, identity: DeviceIdentity, transport: HTTPTransport = URLSessionTransport(),
                clockOffset: ClockOffset = ClockOffset(), clock: @escaping @Sendable () -> Int64 = { Date().millis }) {
        self.baseURL = baseURL; self.identity = identity; self.transport = transport
        self.clockOffset = clockOffset; self.clock = clock
    }

    @discardableResult
    public func call(_ method: String, _ path: String, body: [String: Any]? = nil) async throws -> JSONBody {
        let bytes = try body.map { try JSONSerialization.data(withJSONObject: $0, options: [.sortedKeys]) }
        return try await call(method, path, raw: bytes)
    }

    @discardableResult
    public func call(_ method: String, _ path: String, raw bytes: Data?) async throws -> JSONBody {
        var res = try await send(method, path, bytes)
        if res.status == 401 {
            let err = JSONBody(data: res.body)
            // A phone whose clock is wrong keeps syncing: learn the offset, re-sign once.
            if err.string("error") == "stale", let serverTime = err.int64("serverTime"), serverTime > 0 {
                clockOffset.set(serverTime - clock())
                res = try await send(method, path, bytes)
            }
        }
        let json = JSONBody(data: res.body)
        guard res.ok else {
            throw RelayError(status: res.status, code: json.string("error") ?? "", attemptsLeft: json.int("attemptsLeft"), retryAfter: json.int("retryAfter"))
        }
        return json
    }

    private func send(_ method: String, _ path: String, _ bytes: Data?) async throws -> HTTPResponse {
        let ts = String(clock() + clockOffset.ms)
        let nonce = Base64URL.encode(WireCrypto.randomBytes(16))
        let canonical = WireCrypto.canonicalRequest(method: method, pathAndQuery: path, timestamp: ts, nonce: nonce, body: bytes ?? Data())
        let headers = [
            "x-sf-device": identity.deviceId,
            "x-sf-timestamp": ts,
            "x-sf-nonce": nonce,
            "x-sf-signature": Base64URL.encode(try identity.signing.sign(Data(canonical.utf8)))
        ]
        var base = baseURL.absoluteString
        while base.hasSuffix("/") { base.removeLast() }
        guard let url = URL(string: base + path) else { throw RelayError(status: 0, code: "bad_url") }
        return try await transport.send(method: method, url: url, headers: headers, body: bytes)
    }

    // MARK: Devices
    public func register(pushToken: String? = nil) async throws {
        var body: [String: Any] = ["ed25519Public": identity.ed25519Public, "x25519Public": identity.x25519Public, "platform": "ios"]
        if let pushToken { body["pushToken"] = pushToken }
        try await call("POST", "/devices", body: body)
    }

    public func eraseDevice() async throws { try await call("DELETE", "/devices/\(identity.deviceId)") }

    // MARK: Pairing
    /// Relay 1.11.0: checks the code and returns the child's PBKDF2 salt/rounds and the PIN attempts left.
    public func pinParams(sid: String, code: String) async throws -> JSONBody {
        try await call("POST", "/pairing/\(sid)/pin-params", body: ["code": code])
    }
    public func claimPairing(sid: String, code: String, wrappedFamilyKey: String?, pinProof: String? = nil, pinConfirm: String? = nil) async throws -> JSONBody {
        var body: [String: Any] = ["code": code]
        if let wrappedFamilyKey { body["wrappedFamilyKey"] = wrappedFamilyKey }
        if let pinProof { body["pinProof"] = pinProof }
        if let pinConfirm { body["pinConfirm"] = pinConfirm }
        return try await call("POST", "/pairing/\(sid)/claim", body: body)
    }
    public func pairingState(sid: String) async throws -> JSONBody { try await call("GET", "/pairing/\(sid)") }

    // MARK: Families
    public func family(_ familyId: String) async throws -> JSONBody { try await call("GET", "/families/\(familyId)") }
    public func post(_ envelope: WireCrypto.Envelope) async throws {
        try await call("POST", "/families/\(envelope.familyId)/messages", raw: try JSONEncoder().encode(envelope))
    }
    public func fetch(familyId: String, since: Int64, limit: Int = 100) async throws -> JSONBody {
        try await call("GET", "/families/\(familyId)/messages?since=\(since)&limit=\(limit)")
    }
    public func ack(familyId: String, cursor: Int64) async throws {
        try await call("POST", "/families/\(familyId)/messages/ack", body: ["cursor": cursor])
    }
}
