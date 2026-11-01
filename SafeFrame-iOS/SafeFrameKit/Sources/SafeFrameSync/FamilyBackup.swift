import Foundation
#if canImport(CryptoKit)
import CryptoKit
#else
import Crypto
#endif
import SafeFrameKit

/// The parent's code-locked family backup for "Visszaállítás Google-fiókból"
/// (docs/PAIRING_PROTOCOL.md, vectors in docs/test-vectors/backup.json; mirrored in
/// SafeFrame-Android/core `FamilyBackup.kt`).
///
/// - Restore code: 12 Crockford base32 characters (60 bits), shown as XXXX-XXXX-XXXX.
/// - Key: PBKDF2-HMAC-SHA256(code, 16-byte salt, 600 000 rounds) → ChaCha20-Poly1305 over
///   {"familyId","key"} with AAD "safeframe-backup-v1|<familyId>".
/// - Proof: HKDF(familyKey, info "safeframe/restore-proof/v1"); the relay keeps SHA-256(proof).
public enum FamilyBackup {
    public static let iterations = 600_000
    static let alphabet = Array("0123456789ABCDEFGHJKMNPQRSTVWXYZ")
    static let codeLength = 12

    public struct WrongCode: Error {}

    public static func newCode() -> String {
        String(WireCrypto.randomBytes(codeLength).map { alphabet[Int($0) % 32] })
    }

    public static func display(_ code: String) -> String {
        stride(from: 0, to: code.count, by: 4).map { i in
            let start = code.index(code.startIndex, offsetBy: i)
            return String(code[start..<code.index(start, offsetBy: min(4, code.count - i))])
        }.joined(separator: "-")
    }

    /// Accepts what a person types: lower case, spaces, dashes, O for 0, I/L for 1.
    public static func normalize(_ input: String) -> String? {
        let s = String(input.uppercased().filter { $0 != "-" && !$0.isWhitespace }.map { c -> Character in
            switch c {
            case "O": "0"
            case "I", "L": "1"
            default: c
            }
        })
        guard s.count == codeLength, s.allSatisfy({ alphabet.contains($0) }) else { return nil }
        return s
    }

    public static func seal(code: String, family: FamilySecrets, iterations: Int = FamilyBackup.iterations,
                            salt: Data = WireCrypto.randomBytes(16), nonce: Data = WireCrypto.randomBytes(12)) throws -> String {
        guard let normalized = normalize(code) else { throw WrongCode() }
        let key = derive(normalized, salt: salt, iterations: iterations)
        let plain = try JSONSerialization.data(withJSONObject: ["familyId": family.familyId, "key": Base64URL.encode(family.familyKey)],
                                               options: [.sortedKeys])
        let box = try ChaChaPoly.seal(plain, using: SymmetricKey(data: key), nonce: ChaChaPoly.Nonce(data: nonce),
                                      authenticating: aad(family.familyId))
        let blob: [String: Any] = ["v": 1, "iter": iterations, "salt": Base64URL.encode(salt),
                                   "nonce": Base64URL.encode(nonce), "ct": Base64URL.encode(box.ciphertext + box.tag)]
        return Base64URL.encode(try JSONSerialization.data(withJSONObject: blob, options: [.sortedKeys]))
    }

    /// Throws `WrongCode` when the code does not open the backup.
    public static func open(code: String, familyId: String, blob: String) throws -> FamilySecrets {
        guard let normalized = normalize(code) else { throw WrongCode() }
        guard let raw = Base64URL.decode(blob),
              let o = try JSONSerialization.jsonObject(with: raw) as? [String: Any],
              (o["v"] as? Int) == 1, let iter = o["iter"] as? Int, (1000...5_000_000).contains(iter),
              let salt = (o["salt"] as? String).flatMap(Base64URL.decode),
              let nonce = (o["nonce"] as? String).flatMap(Base64URL.decode),
              let ct = (o["ct"] as? String).flatMap(Base64URL.decode), ct.count >= 16
        else { throw WireCrypto.CryptoError.badEncoding }
        let key = derive(normalized, salt: salt, iterations: iter)
        let plain: Data
        do {
            let box = try ChaChaPoly.SealedBox(nonce: ChaChaPoly.Nonce(data: nonce), ciphertext: ct.prefix(ct.count - 16), tag: ct.suffix(16))
            plain = try ChaChaPoly.open(box, using: SymmetricKey(data: key), authenticating: aad(familyId))
        } catch {
            throw WrongCode()
        }
        guard let p = try JSONSerialization.jsonObject(with: plain) as? [String: Any], (p["familyId"] as? String) == familyId,
              let familyKey = (p["key"] as? String).flatMap(Base64URL.decode)
        else { throw WireCrypto.CryptoError.badEncoding }
        return FamilySecrets(familyId: familyId, familyKey: familyKey)
    }

    public static func proof(familyKey: Data) -> Data {
        WireCrypto.hkdf(familyKey, salt: Data(), info: "safeframe/restore-proof/v1", length: 32)
    }

    public static func verifier(familyKey: Data) -> String { Base64URL.encode(WireCrypto.sha256(proof(familyKey: familyKey))) }

    /// PBKDF2-HMAC-SHA256 with a 32-byte output (one block), on CryptoKit's HMAC so it also runs
    /// on Linux CI. 600 000 rounds take about a second on a phone; callers run it off the main actor.
    static func derive(_ normalizedCode: String, salt: Data, iterations: Int) -> Data {
        let key = SymmetricKey(data: Data(normalizedCode.utf8))
        var u = Data(HMAC<SHA256>.authenticationCode(for: salt + Data([0, 0, 0, 1]), using: key))
        var t = [UInt8](u)
        for _ in 1..<iterations {
            u = Data(HMAC<SHA256>.authenticationCode(for: u, using: key))
            u.withUnsafeBytes { bytes in
                for i in 0..<32 { t[i] ^= bytes[i] }
            }
        }
        return Data(t)
    }

    private static func aad(_ familyId: String) -> Data { Data("safeframe-backup-v1|\(familyId)".utf8) }
}
