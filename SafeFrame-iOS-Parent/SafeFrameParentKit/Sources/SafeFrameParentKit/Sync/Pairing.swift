import Foundation

/// Contents of the child's QR code: `safeframe://pair?sid=…&k=…&c=…`.
public struct PairingInvite: Sendable, Equatable {
    public let sid: String
    public let childX25519: String
    public let code: String

    public init(sid: String, childX25519: String, code: String) {
        self.sid = sid; self.childX25519 = childX25519; self.code = code
    }

    public static func parse(_ uri: String) -> PairingInvite? {
        guard let c = URLComponents(string: uri.trimmingCharacters(in: .whitespacesAndNewlines)),
              c.scheme == "safeframe", c.host == "pair",
              let items = c.queryItems,
              let sid = items.first(where: { $0.name == "sid" })?.value, !sid.isEmpty,
              let k = items.first(where: { $0.name == "k" })?.value, Base64URL.decode(k)?.count == 32,
              let code = items.first(where: { $0.name == "c" })?.value,
              code.count == 6, code.allSatisfy({ $0.isASCII && $0.isNumber })
        else { return nil }
        return PairingInvite(sid: sid, childX25519: k, code: code)
    }
}

/// What both screens show: four emoji the parent compares before the child's phone asks for the PIN.
public struct PairingSecrets: Sendable {
    public let pairKey: Data
    public let sasEmoji: [String]
}

public enum Pairing {
    public static func secrets(own: WireCrypto.AgreementKey, peerX25519: String, sid: String) throws -> PairingSecrets {
        guard let peer = Base64URL.decode(peerX25519) else { throw WireCrypto.CryptoError.badEncoding }
        let shared = try own.sharedSecret(peerPublic: peer)
        return PairingSecrets(pairKey: WireCrypto.pairKey(shared: shared, sid: sid),
                              sasEmoji: WireCrypto.sasIndices(shared: shared, sid: sid).map { WireCrypto.sasEmoji[$0] })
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

public enum PairingError: Error, Equatable {
    case qrKeyMismatch, notClaimed, noFamilyKey, expired
    case relay(String)
}

/// Parent side: scan → `claim` (shows emoji) → wait until the child confirmed on its phone → `finish`.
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
        var r: JSONBody
        do {
            r = try await api.claimPairing(sid: invite.sid, code: invite.code,
                                           wrappedFamilyKey: try Pairing.wrap(pairKey: sec.pairKey, familyKey: key, sid: invite.sid,
                                                                              sender: api.identity.deviceId, now: now))
        } catch let e as RelayError where e.code == "child_supplies_key" {
            // The child already has a family and this phone does not: the child sends the key on confirm.
            r = try await api.claimPairing(sid: invite.sid, code: invite.code, wrappedFamilyKey: nil)
        }
        // The relay returns the child's key; it must be the one in the QR (MITM check).
        guard r.object("child")?.string("x25519Public") == invite.childX25519 else { throw PairingError.qrKeyMismatch }
        self.invite = invite
        secrets = sec
        familyId = r.string("familyId")
        familyKey = (r.bool("childSuppliesKey") ?? false) ? nil : key
        return sec.sasEmoji
    }

    /// The family once the child confirmed, else nil.
    public func finish() async throws -> FamilySecrets? {
        guard let invite, let sec = secrets, let familyId else { throw PairingError.notClaimed }
        let s: JSONBody
        do { s = try await api.pairingState(sid: invite.sid) } catch let e as RelayError where e.status == 404 { throw PairingError.expired }
        guard s.string("status") == "confirmed" else { return nil }
        if let familyKey { return FamilySecrets(familyId: familyId, familyKey: familyKey) }
        guard let wrapped = s.string("wrappedKeyFromChild") else { throw PairingError.noFamilyKey }
        return FamilySecrets(familyId: familyId, familyKey: try Pairing.unwrap(pairKey: sec.pairKey, wrapped: wrapped))
    }
}
