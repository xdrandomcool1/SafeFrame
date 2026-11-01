import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
import SafeFrameKit

/// The device's long-lived keys. The app keeps them in the Keychain
/// (kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly, shared access group for the extensions).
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

/// A decoded relay response. JSONSerialization output is immutable property-list data, so it is
/// safe to pass between actors.
public struct JSONObject: @unchecked Sendable {
    public let raw: [String: Any]
    public subscript(key: String) -> Any? { raw[key] }
}

public struct RelayError: Error, Sendable, Equatable {
    public let status: Int
    public let code: String
}

/// Ed25519-signed calls to the relay (docs/PAIRING_PROTOCOL.md §2). Every family payload
/// passed here is already an encrypted envelope; the server never sees plaintext.
public struct RelayClient: Sendable {
    public let baseURL: URL
    public let identity: DeviceIdentity
    let transport: HTTPTransport
    let clock: @Sendable () -> Int64

    public init(baseURL: URL, identity: DeviceIdentity, transport: HTTPTransport = URLSessionTransport(),
                clock: @escaping @Sendable () -> Int64 = { Date().millis }) {
        self.baseURL = baseURL; self.identity = identity; self.transport = transport; self.clock = clock
    }

    @discardableResult
    public func call(_ method: String, _ path: String, body: [String: Any]? = nil) async throws -> JSONObject {
        let bytes = try body.map { try JSONSerialization.data(withJSONObject: $0, options: [.sortedKeys]) }
        return try await call(method, path, raw: bytes)
    }

    @discardableResult
    public func call(_ method: String, _ path: String, raw bytes: Data?) async throws -> JSONObject {
        let ts = String(clock())
        let nonce = Base64URL.encode(WireCrypto.randomBytes(16))
        let canonical = WireCrypto.canonicalRequest(method: method, pathAndQuery: path, timestamp: ts, nonce: nonce, body: bytes ?? Data())
        let headers = [
            "x-sf-device": identity.deviceId,
            "x-sf-timestamp": ts,
            "x-sf-nonce": nonce,
            "x-sf-signature": Base64URL.encode(try identity.signing.sign(Data(canonical.utf8)))
        ]
        guard let url = URL(string: baseURL.absoluteString.trimmingCharacters(in: CharacterSet(charactersIn: "/")) + path) else {
            throw RelayError(status: 0, code: "bad_url")
        }
        let res = try await transport.send(method: method, url: url, headers: headers, body: bytes)
        let json = (try? JSONSerialization.jsonObject(with: res.body)) as? [String: Any] ?? [:]
        guard res.ok else { throw RelayError(status: res.status, code: json["error"] as? String ?? "") }
        return JSONObject(raw: json)
    }

    // MARK: Devices
    public func register(pushToken: String? = nil) async throws {
        var body: [String: Any] = ["ed25519Public": identity.ed25519Public, "x25519Public": identity.x25519Public, "platform": "ios"]
        if let pushToken { body["pushToken"] = pushToken }
        try await call("POST", "/devices", body: body)
    }

    public func setPushToken(_ token: String?) async throws {
        try await call("PUT", "/devices/\(identity.deviceId)/push-token", body: ["pushToken": token ?? NSNull()])
    }

    /// "Minden adat törlése": erases this device and its memberships on the server.
    public func eraseDevice() async throws { try await call("DELETE", "/devices/\(identity.deviceId)") }

    // MARK: Pairing
    public func createPairing() async throws -> JSONObject { try await call("POST", "/pairing") }
    public func claimPairing(sid: String, code: String, wrappedFamilyKey: String?) async throws -> JSONObject {
        var body: [String: Any] = ["code": code]
        if let wrappedFamilyKey { body["wrappedFamilyKey"] = wrappedFamilyKey }
        return try await call("POST", "/pairing/\(sid)/claim", body: body)
    }
    public func pairingState(sid: String) async throws -> JSONObject { try await call("GET", "/pairing/\(sid)") }
    public func confirmPairing(sid: String, wrappedFamilyKey: String?) async throws -> JSONObject {
        try await call("POST", "/pairing/\(sid)/confirm", body: wrappedFamilyKey.map { ["wrappedFamilyKey": $0] } ?? [:])
    }

    // MARK: Families
    public func family(_ familyId: String) async throws -> JSONObject { try await call("GET", "/families/\(familyId)") }
    public func removeMember(familyId: String, deviceId: String) async throws {
        try await call("DELETE", "/families/\(familyId)/members/\(deviceId)")
    }
    public func post(_ envelope: WireCrypto.Envelope) async throws {
        try await call("POST", "/families/\(envelope.familyId)/messages", raw: try JSONEncoder().encode(envelope))
    }
    public func fetch(familyId: String, since: Int64, limit: Int = 100) async throws -> JSONObject {
        try await call("GET", "/families/\(familyId)/messages?since=\(since)&limit=\(limit)")
    }
    public func ack(familyId: String, cursor: Int64) async throws {
        try await call("POST", "/families/\(familyId)/messages/ack", body: ["cursor": cursor])
    }

    // MARK: Parent account (optional Google sign-in, code-locked backup)
    /// Links this device to the Google account; returns `{accountId, backups: [{familyId, updatedAt}]}`.
    public func signInWithGoogle(idToken: String) async throws -> JSONObject {
        try await call("POST", "/accounts/google", body: ["idToken": idToken])
    }
    public func backups() async throws -> JSONObject { try await call("GET", "/accounts/backups") }
    public func putBackup(familyId: String, blob: String, verifier: String) async throws {
        try await call("PUT", "/accounts/backups/\(familyId)", body: ["blob": blob, "verifier": verifier])
    }
    public func restore(familyId: String, proof: String) async throws -> JSONObject {
        try await call("POST", "/accounts/restore", body: ["familyId": familyId, "proof": proof])
    }
    public func deleteAccount() async throws { try await call("DELETE", "/accounts/me") }
}
