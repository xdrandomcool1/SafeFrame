import Foundation
#if canImport(CryptoKit)
import CryptoKit
#else
import Crypto
#endif

/// Wire primitives from docs/PAIRING_PROTOCOL.md. Mirrored in SafeFrame-Android/core
/// `EndToEndMessageCrypto.kt` and SafeFrame-Backend `src/api/signature-crypto.ts`; all three reproduce
/// docs/test-vectors/envelope.json.
public enum WireCrypto {

    public static func randomBytes(_ n: Int) -> Data {
        var g = SystemRandomNumberGenerator()
        return Data((0..<n).map { _ in UInt8.random(in: .min ... .max, using: &g) })
    }

    public static func sha256(_ data: Data) -> Data { Data(SHA256.hash(data: data)) }

    /// First 22 chars of base64url(SHA-256(ed25519 public key)).
    public static func deviceId(ed25519Public: Data) -> String { String(Base64URL.encode(sha256(ed25519Public)).prefix(22)) }

    // MARK: Keys

    /// Ed25519. Note: CryptoKit signs with added randomness, so signatures are not
    /// byte-reproducible on Apple platforms; verification is what the protocol relies on.
    public struct SigningKey: Sendable {
        /// Raw 32-byte seed; the key object is rebuilt per use (CryptoKit keys are not Sendable on Linux).
        public let seed: Data
        public let publicKey: Data
        public init(seed: Data) throws {
            let k = try Curve25519.Signing.PrivateKey(rawRepresentation: seed)
            self.seed = seed; publicKey = k.publicKey.rawRepresentation
        }
        public init() {
            let k = Curve25519.Signing.PrivateKey()
            seed = k.rawRepresentation; publicKey = k.publicKey.rawRepresentation
        }
        public func sign(_ message: Data) throws -> Data {
            try Curve25519.Signing.PrivateKey(rawRepresentation: seed).signature(for: message)
        }
    }

    public struct AgreementKey: Sendable {
        public let privateKey: Data
        public let publicKey: Data
        public init(privateKey: Data) throws {
            let k = try Curve25519.KeyAgreement.PrivateKey(rawRepresentation: privateKey)
            self.privateKey = privateKey; publicKey = k.publicKey.rawRepresentation
        }
        public init() {
            let k = Curve25519.KeyAgreement.PrivateKey()
            privateKey = k.rawRepresentation; publicKey = k.publicKey.rawRepresentation
        }

        public func sharedSecret(peerPublic: Data) throws -> Data {
            let peer = try Curve25519.KeyAgreement.PublicKey(rawRepresentation: peerPublic)
            return try Curve25519.KeyAgreement.PrivateKey(rawRepresentation: privateKey)
                .sharedSecretFromKeyAgreement(with: peer).withUnsafeBytes { Data($0) }
        }
    }

    public static func verify(ed25519Public: Data, message: Data, signature: Data) -> Bool {
        guard let key = try? Curve25519.Signing.PublicKey(rawRepresentation: ed25519Public) else { return false }
        return key.isValidSignature(signature, for: message)
    }

    // MARK: Signed requests

    public static func canonicalRequest(method: String, pathAndQuery: String, timestamp: String, nonce: String, body: Data) -> String {
        ["SF1", method.uppercased(), pathAndQuery, timestamp, nonce, sha256(body).hex].joined(separator: "\n")
    }

    // MARK: Envelope

    public struct Header: Hashable, Sendable {
        public var familyId: String, sender: String, id: String, ts: Int64
        public init(familyId: String, sender: String, id: String, ts: Int64) {
            self.familyId = familyId; self.sender = sender; self.id = id; self.ts = ts
        }
        public var aad: Data { Data("SF1|\(familyId)|\(sender)|\(id)|\(ts)".utf8) }
    }

    public struct Envelope: Codable, Hashable, Sendable {
        public var v: Int = 1
        public var id: String
        public var familyId: String
        public var sender: String
        public var ts: Int64
        public var nonce: String
        public var ct: String
        public var header: Header { Header(familyId: familyId, sender: sender, id: id, ts: ts) }
    }

    public enum CryptoError: Error { case badLength, badEncoding }

    public static func seal(key: Data, header: Header, plaintext: Data, nonce: Data = randomBytes(12)) throws -> Envelope {
        guard key.count == 32, nonce.count == 12 else { throw CryptoError.badLength }
        let box = try ChaChaPoly.seal(plaintext, using: SymmetricKey(data: key), nonce: ChaChaPoly.Nonce(data: nonce), authenticating: header.aad)
        return Envelope(id: header.id, familyId: header.familyId, sender: header.sender, ts: header.ts,
                        nonce: Base64URL.encode(nonce), ct: Base64URL.encode(box.ciphertext + box.tag))
    }

    /// Throws if the tag does not verify (tampered ciphertext or header, wrong key).
    public static func open(key: Data, envelope e: Envelope) throws -> Data {
        guard let nonce = Base64URL.decode(e.nonce), let data = Base64URL.decode(e.ct), data.count >= 16 else {
            throw CryptoError.badEncoding
        }
        let box = try ChaChaPoly.SealedBox(nonce: ChaChaPoly.Nonce(data: nonce), ciphertext: data.prefix(data.count - 16), tag: data.suffix(16))
        return try ChaChaPoly.open(box, using: SymmetricKey(data: key), authenticating: e.header.aad)
    }

    // MARK: Pairing

    public static func hkdf(_ ikm: Data, salt: Data, info: String, length: Int) -> Data {
        HKDF<SHA256>.deriveKey(inputKeyMaterial: SymmetricKey(data: ikm), salt: salt, info: Data(info.utf8), outputByteCount: length)
            .withUnsafeBytes { Data($0) }
    }

    public static func pairKey(shared: Data, sid: String) -> Data {
        hkdf(shared, salt: Data(sid.utf8), info: "safeframe/pair/v1", length: 32)
    }

    /// 24 SAS bits → four 6-bit indices into `sasEmoji`.
    public static func sasIndices(shared: Data, sid: String) -> [Int] {
        let b = [UInt8](hkdf(shared, salt: Data(sid.utf8), info: "safeframe/sas/v1", length: 3))
        let bits = Int(b[0]) << 16 | Int(b[1]) << 8 | Int(b[2])
        return [18, 12, 6, 0].map { (bits >> $0) & 0x3F }
    }

    public static let sasEmoji: [String] = [
        "🐶", "🐱", "🐭", "🐹", "🐰", "🦊", "🐻", "🐼", "🐨", "🐯", "🦁", "🐮", "🐷", "🐸", "🐵", "🐔",
        "🐧", "🐦", "🐤", "🦆", "🦉", "🐴", "🦄", "🐝", "🐛", "🦋", "🐌", "🐞", "🐢", "🐍", "🐙", "🦀",
        "🐬", "🐳", "🐟", "🦈", "🐊", "🦒", "🐘", "🦔", "🌵", "🌲", "🌴", "🍀", "🍁", "🍄", "🌻", "🌙",
        "⭐", "🔥", "🌈", "⛄", "🍎", "🍋", "🍉", "🍇", "🍓", "🥕", "🌽", "🍩", "🎈", "🎁", "⚽", "🚀"
    ]
}

public enum Base64URL {
    public static func encode(_ data: Data) -> String {
        data.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    public static func decode(_ text: String) -> Data? {
        var s = text.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        while s.count % 4 != 0 { s += "=" }
        return Data(base64Encoded: s)
    }
}

extension Data {
    var hex: String { map { String(format: "%02x", $0) }.joined() }
}
