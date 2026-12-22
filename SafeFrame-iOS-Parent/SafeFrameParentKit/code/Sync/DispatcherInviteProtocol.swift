import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

// Dispatcher invite (4.1.0, relay 1.20.0, docs/PAIRING_PROTOCOL.md §11a). DEMO ONLY: the
// "dispatcher" is a simulated service for a competition demo, never a real emergency service.
//
// A parent invites the dispatcher explicitly, per child (= per family), by scanning the
// dashboard's QR code / opening its `safeframe://dispatcher?...` link; it can remove it at any time.
// Vectors: docs/test-vectors/dispatcher-invite.json (link, shared secret, dispatcherKey,
// wrappedFamilyKey, join body).

/// The parsed `safeframe://dispatcher?u=&d=&k=&i=&s=&e=` link.
public struct DispatcherInvite: Sendable, Equatable {
    /// Decoded `u`: the dispatcher dashboard's base URL (https, or local http in debug builds).
    public let baseUrl: URL
    /// `d`: the dispatcher's relay device id.
    public let dispatcherDeviceId: String
    /// `k`: the dispatcher's x25519 public key (base64url, 32 bytes).
    public let dispatcherX25519: String
    /// `i`: invite id (base64url, 16 random bytes; 16…64 accepted).
    public let inviteId: String
    /// `s`: invite secret (base64url, 16 random bytes; 16…64 accepted).
    public let inviteSecret: String
    /// `e`: expiry, epoch millis.
    public let expiresAt: Int64

    public init(baseUrl: URL, dispatcherDeviceId: String, dispatcherX25519: String,
                inviteId: String, inviteSecret: String, expiresAt: Int64) {
        self.baseUrl = baseUrl; self.dispatcherDeviceId = dispatcherDeviceId
        self.dispatcherX25519 = dispatcherX25519; self.inviteId = inviteId
        self.inviteSecret = inviteSecret; self.expiresAt = expiresAt
    }

    public enum ParseError: Error, Equatable, Sendable {
        /// Not a `safeframe://dispatcher` link at all.
        case notDispatcherLink
        /// A field is missing or malformed (the query name).
        case badField(String)
        /// `u` is not https (local http only in debug builds).
        case insecureBaseUrl
        /// `e` has passed.
        case expired
    }

    /// Hosts allowed over plain http in debug builds (§11a step 1).
    public static let debugHttpHosts: Set<String> = ["localhost", "127.0.0.1", "10.0.2.2"]

    /// Is this string a dispatcher link (whether or not it is valid)?
    public static func looksLikeInvite(_ uri: String) -> Bool {
        guard let c = URLComponents(string: uri.trimmingCharacters(in: .whitespacesAndNewlines)) else { return false }
        return c.scheme?.lowercased() == "safeframe" && c.host?.lowercased() == "dispatcher"
    }

    /// Parses and validates the link. `allowLocalHttp` is true only in debug builds.
    public static func parse(_ uri: String, now: Int64, allowLocalHttp: Bool) -> Result<DispatcherInvite, ParseError> {
        guard let c = URLComponents(string: uri.trimmingCharacters(in: .whitespacesAndNewlines)),
              c.scheme?.lowercased() == "safeframe", c.host?.lowercased() == "dispatcher"
        else { return .failure(.notDispatcherLink) }
        let items = c.queryItems ?? []
        func field(_ name: String) -> String? {
            guard let v = items.first(where: { $0.name == name })?.value?.trimmingCharacters(in: .whitespaces),
                  !v.isEmpty else { return nil }
            return v
        }
        // u: base64url of the base URL.
        guard let u = field("u"), let uData = Base64URL.decode(u), let uText = String(data: uData, encoding: .utf8),
              let base = URL(string: uText), let scheme = base.scheme?.lowercased(),
              let host = base.host?.lowercased(), !host.isEmpty
        else { return .failure(.badField("u")) }
        if scheme == "https" {
            // fine
        } else if scheme == "http", allowLocalHttp, debugHttpHosts.contains(host) {
            // debug-only local dashboard
        } else {
            return .failure(.insecureBaseUrl)
        }
        guard let d = field("d"), d.count <= 64, isBase64URL(d) else { return .failure(.badField("d")) }
        guard let k = field("k"), Base64URL.decode(k)?.count == 32 else { return .failure(.badField("k")) }
        // §11a says 16 bytes; the shared vector's invite id is 17 ("invite-fixture-01"), so accept
        // 16…64 random bytes instead of an exact length.
        guard let i = field("i"), isBase64URL(i), let iData = Base64URL.decode(i), (16...64).contains(iData.count)
        else { return .failure(.badField("i")) }
        guard let s = field("s"), isBase64URL(s), let sData = Base64URL.decode(s), (16...64).contains(sData.count)
        else { return .failure(.badField("s")) }
        guard let eText = field("e"), let e = Int64(eText), e > 0 else { return .failure(.badField("e")) }
        guard now < e else { return .failure(.expired) }
        return .success(DispatcherInvite(baseUrl: base, dispatcherDeviceId: d, dispatcherX25519: k,
                                         inviteId: i, inviteSecret: s, expiresAt: e))
    }

    public func isExpired(now: Int64) -> Bool { now >= expiresAt }

    static func isBase64URL(_ s: String) -> Bool {
        s.allSatisfy { $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "-" || $0 == "_") }
    }
}

/// Pure crypto and body building for the join (§11a steps 3, 4, 6).
public enum DispatcherJoin {
    public static let hkdfInfo = "safeframe/dispatcher/v1"
    /// The §4 envelope `familyId` of the wrapped key.
    public static let wrapFamilyId = "dispatcher"
    public static let maxChildNameChars = 40
    public static let defaultChildName = "A gyerek"

    /// `HKDF-SHA256(X25519(own, k), salt = UTF-8(inviteId), info = "safeframe/dispatcher/v1", 32)`.
    public static func dispatcherKey(own: WireCrypto.AgreementKey, dispatcherX25519: String, inviteId: String) throws -> Data {
        guard let peer = Base64URL.decode(dispatcherX25519), peer.count == 32 else { throw WireCrypto.CryptoError.badEncoding }
        return dispatcherKey(shared: try own.sharedSecret(peerPublic: peer), inviteId: inviteId)
    }

    public static func dispatcherKey(shared: Data, inviteId: String) -> Data {
        WireCrypto.hkdf(shared, salt: Data(inviteId.utf8), info: hkdfInfo, length: 32)
    }

    /// The family key wrapped as a §4 envelope (`familyId = "dispatcher"`, `id = inviteId`).
    public static func wrapFamilyKey(dispatcherKey: Data, familyKey: Data, inviteId: String, sender: String,
                                     now: Int64, nonce: Data = WireCrypto.randomBytes(12)) throws -> WireCrypto.Envelope {
        try WireCrypto.seal(key: dispatcherKey,
                            header: .init(familyId: wrapFamilyId, sender: sender, id: inviteId, ts: now),
                            plaintext: familyKey, nonce: nonce)
    }

    /// The child name the dispatcher sees: one line, ≤ 40 characters, "A gyerek" when blank.
    public static func cleanChildName(_ raw: String) -> String {
        DispatcherRules.cleanText(raw, max: maxChildNameChars) ?? defaultChildName
    }

    /// The plain-JSON body of `POST <u>/api/dispatcher/bridge/join`.
    public static func joinBody(invite: DispatcherInvite, familyId: String, parentDeviceId: String,
                                parentX25519: String, childName: String, wrapped: WireCrypto.Envelope) throws -> [String: Any] {
        let envJSON = try JSONSerialization.jsonObject(with: JSONEncoder().encode(wrapped))
        return [
            "inviteId": invite.inviteId,
            "inviteSecret": invite.inviteSecret,
            "familyId": familyId,
            "parentDeviceId": parentDeviceId,
            "parentX25519": parentX25519,
            "childName": cleanChildName(childName),
            "wrappedFamilyKey": envJSON
        ]
    }
}

/// Plain-JSON client for the dispatcher dashboard (no relay signature).
public struct DispatcherBridgeClient: Sendable {
    let transport: HTTPTransport
    public init(transport: HTTPTransport = URLSessionTransport()) { self.transport = transport }

    /// `POST <baseUrl>/api/dispatcher/bridge/join` → `201 {"ok": true, "dispatcherName": string}`.
    /// Returns the dispatcher's display name ("Diszpécser" when the answer has none).
    public func join(baseUrl: URL, body: [String: Any]) async throws -> String {
        var base = baseUrl.absoluteString
        while base.hasSuffix("/") { base.removeLast() }
        guard let url = URL(string: base + "/api/dispatcher/bridge/join") else { throw DispatcherInviteError.join("bad_url") }
        let bytes = try JSONSerialization.data(withJSONObject: body, options: [.sortedKeys])
        let res = try await transport.send(method: "POST", url: url, headers: [:], body: bytes)
        let json = JSONBody(data: res.body)
        guard res.ok, json.bool("ok") != false else {
            throw DispatcherInviteError.join(json.string("error") ?? "http_\(res.status)")
        }
        return DispatcherRules.cleanSenderName(json.string("dispatcherName")) ?? "Diszpécser"
    }
}

public enum DispatcherInviteError: Error, Equatable, Sendable {
    /// The link expired before (or while) the parent confirmed.
    case expired
    /// `409 dispatcher_exists`: the family already has a dispatcher; offer to remove it first.
    case dispatcherExists
    /// The relay refused adding the dispatcher member (error code).
    case relay(String)
    /// The dashboard refused the join (error code); the dispatcher member was removed again.
    case join(String)
}

/// What the app keeps per family while a dispatcher is invited (local only, in `ParentState`).
public struct DispatcherLink: Codable, Hashable, Sendable {
    public var dispatcherName: String
    public var dispatcherDeviceId: String
    public var baseUrl: String
    public var invitedAt: Int64

    public init(dispatcherName: String, dispatcherDeviceId: String, baseUrl: String, invitedAt: Int64) {
        self.dispatcherName = dispatcherName; self.dispatcherDeviceId = dispatcherDeviceId
        self.baseUrl = baseUrl; self.invitedAt = invitedAt
    }
}

/// §11a steps 3–6 with the rollback: add the dispatcher member on the relay, then join on the
/// dashboard; a failed join removes the member again.
public enum DispatcherInviteFlow {
    public static func run(invite: DispatcherInvite, family: FamilySecrets, childName: String,
                           api: RelayClient, bridge: DispatcherBridgeClient,
                           now: Int64 = Date().millis, nonce: Data = WireCrypto.randomBytes(12)) async throws -> DispatcherLink {
        guard !invite.isExpired(now: now) else { throw DispatcherInviteError.expired }
        let key = try DispatcherJoin.dispatcherKey(own: api.identity.agreement, dispatcherX25519: invite.dispatcherX25519,
                                                   inviteId: invite.inviteId)
        let wrapped = try DispatcherJoin.wrapFamilyKey(dispatcherKey: key, familyKey: family.familyKey, inviteId: invite.inviteId,
                                                       sender: api.identity.deviceId, now: now, nonce: nonce)
        let body = try DispatcherJoin.joinBody(invite: invite, familyId: family.familyId, parentDeviceId: api.identity.deviceId,
                                               parentX25519: api.identity.x25519Public, childName: childName, wrapped: wrapped)
        do {
            try await api.addDispatcher(familyId: family.familyId, deviceId: invite.dispatcherDeviceId)
        } catch let e as RelayError where e.status == 409 && e.code == "dispatcher_exists" {
            throw DispatcherInviteError.dispatcherExists
        } catch let e as RelayError {
            throw DispatcherInviteError.relay(e.code.isEmpty ? "http_\(e.status)" : e.code)
        }
        let name: String
        do {
            name = try await bridge.join(baseUrl: invite.baseUrl, body: body)
        } catch {
            try? await api.removeDispatcher(familyId: family.familyId)
            if let e = error as? DispatcherInviteError { throw e }
            throw DispatcherInviteError.join("network")
        }
        return DispatcherLink(dispatcherName: name, dispatcherDeviceId: invite.dispatcherDeviceId,
                              baseUrl: invite.baseUrl.absoluteString, invitedAt: now)
    }
}
