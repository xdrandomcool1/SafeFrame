import Foundation
import SafeFrameKit

/// Contents of the child's QR code: `safeframe://pair?sid=…&k=…&c=…`.
public struct PairingInvite: Sendable, Equatable {
    public let sid: String
    public let childX25519: String
    public let code: String

    public init(sid: String, childX25519: String, code: String) {
        self.sid = sid; self.childX25519 = childX25519; self.code = code
    }

    public var uri: String {
        var c = URLComponents()
        c.scheme = "safeframe"
        c.host = "pair"
        c.queryItems = [.init(name: "sid", value: sid), .init(name: "k", value: childX25519), .init(name: "c", value: code)]
        return c.string ?? ""
    }

    public static func parse(_ uri: String) -> PairingInvite? {
        guard let c = URLComponents(string: uri), c.scheme == "safeframe", c.host == "pair",
              let items = c.queryItems,
              let sid = items.first(where: { $0.name == "sid" })?.value,
              let k = items.first(where: { $0.name == "k" })?.value,
              let code = items.first(where: { $0.name == "c" })?.value,
              code.count == 6, code.allSatisfy(\.isASCII), code.allSatisfy(\.isNumber)
        else { return nil }
        return PairingInvite(sid: sid, childX25519: k, code: code)
    }
}

/// What both screens show: four emoji the parent compares before entering the PIN.
public struct PairingSecrets: Sendable {
    public let pairKey: Data
    public let sasEmoji: [String]
}

public enum Pairing {
    public static func secrets(own: WireCrypto.AgreementKey, peerX25519: String, sid: String) throws -> PairingSecrets {
        guard let peer = Base64URL.decode(peerX25519) else { throw WireCrypto.CryptoError.badEncoding }
        let shared = try own.sharedSecret(peerPublic: peer)
        return PairingSecrets(
            pairKey: WireCrypto.pairKey(shared: shared, sid: sid),
            sasEmoji: WireCrypto.sasIndices(shared: shared, sid: sid).map { WireCrypto.sasEmoji[$0] }
        )
    }

    /// Family key wrapped as an envelope under the pair key (docs/PAIRING_PROTOCOL.md §4).
    public static func wrap(pairKey: Data, familyKey: Data, sid: String, sender: String, now: Int64) throws -> String {
        let env = try WireCrypto.seal(key: pairKey, header: .init(familyId: "pairing", sender: sender, id: sid, ts: now), plaintext: familyKey)
        return Base64URL.encode(try JSONEncoder().encode(env))
    }

    public static func unwrap(pairKey: Data, wrapped: String) throws -> Data {
        guard let json = Base64URL.decode(wrapped) else { throw WireCrypto.CryptoError.badEncoding }
        return try WireCrypto.open(key: pairKey, envelope: JSONDecoder().decode(WireCrypto.Envelope.self, from: json))
    }
}

public enum PairingError: Error, Equatable { case qrKeyMismatch, notClaimed, noFamilyKey }

/// Child side: `start` → show QR; `poll` until a parent claimed → show emoji; after the parent
/// confirms the match and enters the PIN on this phone, `confirm`.
public actor ChildPairing {
    let api: RelayClient
    let existing: FamilySecrets?
    public private(set) var invite: PairingInvite?
    private var secrets: PairingSecrets?

    public init(api: RelayClient, existing: FamilySecrets?) { self.api = api; self.existing = existing }

    public func start() async throws -> PairingInvite {
        let r = try await api.createPairing()
        let invite = PairingInvite(sid: r["sid"] as? String ?? "", childX25519: api.identity.x25519Public, code: r["code"] as? String ?? "")
        self.invite = invite
        return invite
    }

    /// The emoji once a parent has claimed the session, else nil.
    public func poll() async throws -> [String]? {
        guard let invite else { throw PairingError.notClaimed }
        let s = try await api.pairingState(sid: invite.sid)
        guard s["status"] as? String == "claimed", let parent = s["parent"] as? [String: Any],
              let x = parent["x25519Public"] as? String else { return nil }
        let sec = try Pairing.secrets(own: api.identity.agreement, peerX25519: x, sid: invite.sid)
        secrets = sec
        return sec.sasEmoji
    }

    /// Call only after the emoji matched and the parent PIN was entered here.
    public func confirm(now: Int64 = Date().millis) async throws -> FamilySecrets {
        guard let invite, let sec = secrets else { throw PairingError.notClaimed }
        let state = try await api.pairingState(sid: invite.sid)
        if let fromParent = state["wrappedKeyFromParent"] as? String {
            let r = try await api.confirmPairing(sid: invite.sid, wrappedFamilyKey: nil)
            return FamilySecrets(familyId: r["familyId"] as? String ?? "", familyKey: try Pairing.unwrap(pairKey: sec.pairKey, wrapped: fromParent))
        }
        guard let family = existing else { throw PairingError.noFamilyKey }
        _ = try await api.confirmPairing(sid: invite.sid, wrappedFamilyKey: try Pairing.wrap(
            pairKey: sec.pairKey, familyKey: family.familyKey, sid: invite.sid, sender: api.identity.deviceId, now: now))
        return family
    }
}

/// Parent side: scan → `claim` (shows emoji) → wait for the child to confirm → `finish`.
public actor ParentPairing {
    let api: RelayClient
    let existing: FamilySecrets?
    private var invite: PairingInvite?
    private var secrets: PairingSecrets?
    private var familyKey: Data?
    private var familyId: String?

    public init(api: RelayClient, existing: FamilySecrets?) { self.api = api; self.existing = existing }

    public func claim(_ invite: PairingInvite, now: Int64 = Date().millis) async throws -> [String] {
        let sec = try Pairing.secrets(own: api.identity.agreement, peerX25519: invite.childX25519, sid: invite.sid)
        let key = existing?.familyKey ?? WireCrypto.randomBytes(32)
        var r: [String: Any]
        do {
            r = try await api.claimPairing(sid: invite.sid, code: invite.code,
                                           wrappedFamilyKey: try Pairing.wrap(pairKey: sec.pairKey, familyKey: key, sid: invite.sid, sender: api.identity.deviceId, now: now))
        } catch let e as RelayError where e.code == "child_supplies_key" {
            // The child already has a family and we do not: it will send the key on confirm.
            r = try await api.claimPairing(sid: invite.sid, code: invite.code, wrappedFamilyKey: nil)
        }
        // The server returns the child's key; it must be the one in the QR (MITM check).
        guard (r["child"] as? [String: Any])?["x25519Public"] as? String == invite.childX25519 else { throw PairingError.qrKeyMismatch }
        self.invite = invite
        secrets = sec
        familyId = r["familyId"] as? String
        familyKey = (r["childSuppliesKey"] as? Bool ?? false) ? nil : key
        return sec.sasEmoji
    }

    /// The family once the child confirmed, else nil.
    public func finish() async throws -> FamilySecrets? {
        guard let invite, let sec = secrets, let familyId else { throw PairingError.notClaimed }
        let s = try await api.pairingState(sid: invite.sid)
        guard s["status"] as? String == "confirmed" else { return nil }
        if let familyKey { return FamilySecrets(familyId: familyId, familyKey: familyKey) }
        guard let wrapped = s["wrappedKeyFromChild"] as? String else { throw PairingError.noFamilyKey }
        return FamilySecrets(familyId: familyId, familyKey: try Pairing.unwrap(pairKey: sec.pairKey, wrapped: wrapped))
    }
}
