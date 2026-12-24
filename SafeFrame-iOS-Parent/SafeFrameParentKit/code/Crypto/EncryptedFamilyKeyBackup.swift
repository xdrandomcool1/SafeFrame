import Foundation
#if canImport(CryptoKit)
import CryptoKit
#else
import Crypto
#endif

/// The parent's code-locked family backup for "Visszaállítás Google-fiókból"
/// (docs/PAIRING_PROTOCOL.md "Restore with Google", vectors in docs/test-vectors/backup.json; the
/// same format as Android core `crypto/FamilyBackup.kt`).
///
/// - The restore code: 12 Crockford base32 characters (60 bits), shown as XXXX-XXXX-XXXX, known
///   only to the parent.
/// - Key: PBKDF2-HMAC-SHA256(code, 16-byte salt, 600 000 rounds) → ChaCha20-Poly1305 over
///   {"familyId","key"} with AAD "safeframe-backup-v1|<familyId>".
/// - Proof: HKDF(familyKey, info "safeframe/restore-proof/v1"). The relay keeps SHA-256(proof) and
///   only re-admits a phone that opened the backup.
/// - Several children: one backup per family, all under one code. The iPhone keeps the derived key
///   and its salt (`SealingKey`, in the Keychain), so a new child's family is backed up without
///   asking for the code; `openAll` derives once per salt.
public enum FamilyBackup {
    public static let defaultIterations: UInt32 = 600_000
    static let alphabet = Array("0123456789ABCDEFGHJKMNPQRSTVWXYZ")
    static let codeLength = 12

    public struct WrongCode: Error, Equatable { public init() {} }
    public enum BackupError: Error, Equatable { case invalidCode, unknownVersion, badBlob, familyMismatch, badIterations }

    public static func newCode() -> String {
        String(WireCrypto.randomBytes(codeLength).map { alphabet[Int($0) % 32] })
    }

    public static func display(_ code: String) -> String {
        var parts: [String] = []
        var rest = Substring(code)
        while !rest.isEmpty { parts.append(String(rest.prefix(4))); rest = rest.dropFirst(4) }
        return parts.joined(separator: "-")
    }

    /// Accepts what a person types: lower case, spaces, dashes, O for 0, I/L for 1.
    public static func normalize(_ input: String) -> String? {
        let s = String(input.uppercased().filter { $0 != "-" && !$0.isWhitespace }.map { c -> Character in
            switch c { case "O": "0"; case "I", "L": "1"; default: c }
        })
        guard s.count == codeLength, s.allSatisfy({ alphabet.contains($0) }) else { return nil }
        return s
    }

    /// The code-derived key with its salt and rounds; the blob carries the salt, never the key.
    /// Codable as {"k","s","i"} (base64url), like Android `SealingKey.toJson`.
    public struct SealingKey: Codable, Equatable, Sendable {
        public let key: Data
        public let salt: Data
        public let iterations: UInt32

        public init(key: Data, salt: Data, iterations: UInt32) { self.key = key; self.salt = salt; self.iterations = iterations }

        enum CodingKeys: String, CodingKey { case k, s, i }

        public init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            guard let k = Base64URL.decode(try c.decode(String.self, forKey: .k)),
                  let s = Base64URL.decode(try c.decode(String.self, forKey: .s)) else { throw BackupError.badBlob }
            key = k; salt = s; iterations = try c.decode(UInt32.self, forKey: .i)
        }

        public func encode(to encoder: Encoder) throws {
            var c = encoder.container(keyedBy: CodingKeys.self)
            try c.encode(Base64URL.encode(key), forKey: .k)
            try c.encode(Base64URL.encode(salt), forKey: .s)
            try c.encode(iterations, forKey: .i)
        }
    }

    /// ~1 s of PBKDF2 at `defaultIterations`: call off the main thread.
    public static func sealingKey(code: String, iterations: UInt32 = FamilyBackup.defaultIterations, salt: Data = WireCrypto.randomBytes(16)) throws -> SealingKey {
        guard let normalized = normalize(code) else { throw BackupError.invalidCode }
        return SealingKey(key: try derive(normalized, salt: salt, iterations: iterations), salt: salt, iterations: iterations)
    }

    public static func seal(code: String, family: FamilySecrets, iterations: UInt32 = FamilyBackup.defaultIterations,
                            salt: Data = WireCrypto.randomBytes(16), nonce: Data = WireCrypto.randomBytes(12)) throws -> String {
        try seal(key: try sealingKey(code: code, iterations: iterations, salt: salt), family: family, nonce: nonce)
    }

    /// Seals with a key derived earlier (same salt, fresh nonce): no PBKDF2, no code needed.
    public static func seal(key: SealingKey, family: FamilySecrets, nonce: Data = WireCrypto.randomBytes(12)) throws -> String {
        let plain = try JSONSerialization.data(withJSONObject: ["familyId": family.familyId, "key": Base64URL.encode(family.familyKey)], options: [.sortedKeys])
        let box = try ChaChaPoly.seal(plain, using: SymmetricKey(data: key.key), nonce: ChaChaPoly.Nonce(data: nonce), authenticating: aad(family.familyId))
        // The same key order as the Kotlin JSONObject, so both platforms write identical blobs.
        let blob = "{\"v\":1,\"iter\":\(key.iterations),\"salt\":\"\(Base64URL.encode(key.salt))\",\"nonce\":\"\(Base64URL.encode(nonce))\",\"ct\":\"\(Base64URL.encode(box.ciphertext + box.tag))\"}"
        return Base64URL.encode(Data(blob.utf8))
    }

    /// A backup that opened with the code, and the derived key that opened it.
    public struct Opened: Sendable, Equatable {
        public let secrets: FamilySecrets
        public let key: SealingKey
    }

    /// Opens every backup (family id to blob) the code opens, deriving once per salt. Blobs sealed
    /// under another code are skipped; throws `WrongCode` when none opens.
    public static func openAll(code: String, blobs: [(familyId: String, blob: String)]) throws -> [Opened] {
        guard let normalized = normalize(code) else { throw WrongCode() }
        var keys: [String: SealingKey] = [:]
        var out: [Opened] = []
        for (familyId, blob) in blobs {
            guard let b = try? parse(blob) else { continue }
            let id = "\(b.saltText)|\(b.iter)"
            let key: SealingKey
            if let k = keys[id] {
                key = k
            } else {
                guard let derived = try? derive(normalized, salt: b.salt, iterations: b.iter) else { continue }
                key = SealingKey(key: derived, salt: b.salt, iterations: b.iter)
                keys[id] = key
            }
            if let s = try? openWith(key.key, familyId: familyId, b) { out.append(Opened(secrets: s, key: key)) }
        }
        if out.isEmpty { throw WrongCode() }
        return out
    }

    /// Throws `WrongCode` when the code does not open the backup.
    public static func open(code: String, familyId: String, blob: String) throws -> FamilySecrets {
        guard let normalized = normalize(code) else { throw WrongCode() }
        let b = try parse(blob)
        return try openWith(try derive(normalized, salt: b.salt, iterations: b.iter), familyId: familyId, b)
    }

    public static func proof(familyKey: Data) -> Data {
        WireCrypto.hkdf(familyKey, salt: Data(), info: "safeframe/restore-proof/v1", length: 32)
    }

    public static func verifier(familyKey: Data) -> String { Base64URL.encode(WireCrypto.sha256(proof(familyKey: familyKey))) }

    // MARK: Internals

    struct Blob { let iter: UInt32; let salt: Data; let saltText: String; let nonce: Data; let ct: Data }

    static func parse(_ blob: String) throws -> Blob {
        guard let data = Base64URL.decode(blob),
              let o = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { throw BackupError.badBlob }
        let j = JSONBody(o)
        guard j.int("v") == 1 else { throw BackupError.unknownVersion }
        guard let rawIter = j.int64("iter"), let saltText = j.string("salt"), let salt = Base64URL.decode(saltText),
              let nonce = j.string("nonce").flatMap(Base64URL.decode), nonce.count == 12,
              let ct = j.string("ct").flatMap(Base64URL.decode), ct.count >= 16 else { throw BackupError.badBlob }
        guard let iter = UInt32(exactly: rawIter), (1000...5_000_000).contains(iter) else { throw BackupError.badIterations }
        return Blob(iter: iter, salt: salt, saltText: saltText, nonce: nonce, ct: ct)
    }

    static func openWith(_ key: Data, familyId: String, _ b: Blob) throws -> FamilySecrets {
        let plain: Data
        do {
            let box = try ChaChaPoly.SealedBox(nonce: ChaChaPoly.Nonce(data: b.nonce), ciphertext: b.ct.prefix(b.ct.count - 16), tag: b.ct.suffix(16))
            plain = try ChaChaPoly.open(box, using: SymmetricKey(data: key), authenticating: aad(familyId))
        } catch {
            throw WrongCode()
        }
        guard let o = try? JSONSerialization.jsonObject(with: plain) as? [String: Any] else { throw BackupError.badBlob }
        let p = JSONBody(o)
        guard p.string("familyId") == familyId else { throw BackupError.familyMismatch }
        guard let k = p.string("key").flatMap(Base64URL.decode), k.count == 32 else { throw BackupError.badBlob }
        return FamilySecrets(familyId: familyId, familyKey: k)
    }

    static func derive(_ normalizedCode: String, salt: Data, iterations: UInt32) throws -> Data {
        guard (1000...5_000_000).contains(iterations) else { throw BackupError.badIterations }
        return Pbkdf2.sha256(password: Data(normalizedCode.utf8), salt: salt, iterations: iterations)
    }

    static func aad(_ familyId: String) -> Data { Data("safeframe-backup-v1|\(familyId)".utf8) }
}
