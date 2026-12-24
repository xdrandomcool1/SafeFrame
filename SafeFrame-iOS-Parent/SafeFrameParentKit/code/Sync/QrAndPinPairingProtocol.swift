import Foundation

/// Contents of the child's QR code: `safeframe://pair?sid=…&k=…&c=…&p=…`. `pinKey` (`p`, 16 random
/// bytes, Android 2.15.0+) keys the family PIN proof; it is only in the QR code and on the two phones,
/// never on the relay (docs/PAIRING_PROTOCOL.md §3a). A 2.14.x child's QR has no `p`.
public struct PairingInvite: Sendable, Equatable {
    public let sid: String
    public let childX25519: String
    public let code: String
    public let pinKey: String?

    public init(sid: String, childX25519: String, code: String, pinKey: String? = nil) {
        self.sid = sid; self.childX25519 = childX25519; self.code = code; self.pinKey = pinKey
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
        let p = items.first(where: { $0.name == "p" })?.value
        // A present but malformed `p` is a broken code, not an old one.
        if let p, p.count != 22 || Base64URL.decode(p)?.count != PinProof.keyBytes { return nil }
        return PairingInvite(sid: sid, childX25519: k, code: code, pinKey: p)
    }
}

/// What both screens show: four emoji the parent compares.
public struct PairingSecrets: Sendable {
    public let pairKey: Data
    public let sasEmoji: [String]
}

/// What the parent needs before the PIN pad: the child's PBKDF2 parameters and the attempts left.
public struct PinChallenge: Sendable, Equatable {
    public let salt: Data
    public let iterations: UInt32
    public let attemptsLeft: Int
    public let childHasFamily: Bool
    /// Relay 1.14.0+: it honours `newFamily`, so a second child gets a family of its own.
    public let separateFamilies: Bool

    public init(salt: Data, iterations: UInt32, attemptsLeft: Int, childHasFamily: Bool, separateFamilies: Bool = false) {
        self.salt = salt; self.iterations = iterations; self.attemptsLeft = attemptsLeft
        self.childHasFamily = childHasFamily; self.separateFamilies = separateFamilies
    }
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
    /// The relay does not check the family PIN (older than 1.11.0): never pair without it.
    case relayTooOld
    /// The child's QR code has no PIN secret: the child's phone runs SafeFrame 2.14.x.
    case childAppTooOld
    /// iOS parent 1.5.0: this iPhone already has a child and the relay is older than 1.14.0, which
    /// would put the new child into the sibling's family (shared key, limits and positions).
    case relayTooOldForChildren
    case relay(String)
}

/// Parent side: scan → `prepare` (checks the code, fetches the child's PBKDF2 parameters) → the
/// parent types the family PIN → `claim` (shows emoji) → wait until the child confirmed → `finish`.
///
/// iOS parent 1.5.0, `newFamily` (docs/PAIRING_PROTOCOL.md §3 "Several children"): every child gets
/// a family of its own. A child without a family gets a fresh key; one that has a family (another
/// parent's, or this iPhone's own child paired again) supplies its key. With a child already on this
/// iPhone the relay must be 1.14.0+ (`separateFamilies`), else the pairing stops before the claim.
public actor ParentPairing {
    let api: RelayClient
    let existing: FamilySecrets?
    let newFamily: Bool
    private var invite: PairingInvite?
    private var challenge: PinChallenge?
    private var secrets: PairingSecrets?
    private var familyKey: Data?
    private var familyId: String?

    public init(api: RelayClient, existing: FamilySecrets?, newFamily: Bool = false) {
        self.api = api; self.existing = existing; self.newFamily = newFamily
    }

    public func prepare(_ invite: PairingInvite) async throws -> PinChallenge {
        guard invite.pinKey != nil else { throw PairingError.childAppTooOld }
        let r: JSONBody
        do {
            r = try await api.pinParams(sid: invite.sid, code: invite.code)
        } catch let e as RelayError where e.status == 404 && e.code == "not_found" {
            // Before relay 1.11.0 the route does not exist (the generic not_found, not pairing_not_found).
            throw PairingError.relayTooOld
        } catch let e as RelayError where e.code == "child_app_too_old" {
            throw PairingError.childAppTooOld
        }
        guard let saltText = r.string("salt"), let salt = Base64URL.decode(saltText),
              let rawIter = r.int64("iter"), let iter = UInt32(exactly: rawIter),
              PinRecord.validIterations.contains(iter) else { throw PairingError.relay("bad_pin_params") }
        let ch = PinChallenge(salt: salt, iterations: iter, attemptsLeft: r.int("attemptsLeft") ?? -1,
                              childHasFamily: r.bool("childHasFamily") ?? false,
                              separateFamilies: r.bool("separateFamilies") ?? false)
        if newFamily, existing != nil, !ch.separateFamilies { throw PairingError.relayTooOldForChildren }
        self.invite = invite
        challenge = ch
        return ch
    }

    /// Proves `pin` and claims the session. A wrong PIN is a `RelayError` `wrong_pin` with
    /// `attemptsLeft`, or `pin_locked` with `retryAfter`.
    public func claim(_ invite: PairingInvite, pin: String, now: Int64 = Date().millis) async throws -> [String] {
        let ch: PinChallenge
        if let c = challenge, self.invite == invite { ch = c } else { ch = try await prepare(invite) }
        guard let keyText = invite.pinKey, let pinKey = Base64URL.decode(keyText) else { throw PairingError.childAppTooOld }
        let hash = PinProof.hash(pin: pin, salt: ch.salt, iterations: ch.iterations)
        let proof = Base64URL.encode(PinProof.verifier(pinKey: pinKey, hash: hash))
        let confirm = Base64URL.encode(PinProof.confirm(pinKey: pinKey, sid: invite.sid, parentX25519: api.identity.x25519Public, hash: hash))
        let sec = try Pairing.secrets(own: api.identity.agreement, peerX25519: invite.childX25519, sid: invite.sid)
        // newFamily: always a fresh key (the child's own family is never one this iPhone has).
        let key = (newFamily ? nil : existing?.familyKey) ?? WireCrypto.randomBytes(32)
        // The child supplies the key only if it already has a family and this phone does not
        // (newFamily: whenever the child has one).
        let childSupplies = ch.childHasFamily && (newFamily || existing == nil)
        let wrapped = childSupplies ? nil : try Pairing.wrap(pairKey: sec.pairKey, familyKey: key, sid: invite.sid, sender: api.identity.deviceId, now: now)
        var r: JSONBody
        do {
            r = try await api.claimPairing(sid: invite.sid, code: invite.code, wrappedFamilyKey: wrapped, pinProof: proof, pinConfirm: confirm, newFamily: newFamily)
        } catch let e as RelayError where e.code == "child_supplies_key" {
            r = try await api.claimPairing(sid: invite.sid, code: invite.code, wrappedFamilyKey: nil, pinProof: proof, pinConfirm: confirm, newFamily: newFamily)
        }
        // An older relay drops the proof without a word: never treat that as a checked PIN.
        guard r.bool("pinVerified") == true else { throw PairingError.relayTooOld }
        // The relay returns the child's key; it must be the one in the QR (MITM check).
        guard r.object("child")?.string("x25519Public") == invite.childX25519 else { throw PairingError.qrKeyMismatch }
        // An older relay ignores newFamily and answers with the family this iPhone already has.
        if newFamily, !ch.childHasFamily, let existing, r.string("familyId") == existing.familyId { throw PairingError.relayTooOldForChildren }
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
