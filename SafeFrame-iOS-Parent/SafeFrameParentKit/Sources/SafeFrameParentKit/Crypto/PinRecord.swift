import Foundation
#if canImport(CommonCrypto)
import CommonCrypto
#endif
#if canImport(CryptoKit)
import CryptoKit
#else
import Crypto
#endif

/// The family PIN's PBKDF2-HMAC-SHA256 record (salt, hash, iterations, when it was set). This is
/// what travels as `pin_update`; the PIN itself never leaves the phone it was typed on. A record
/// made on Android (100 000 rounds, 32-byte salt) verifies here unchanged.
public struct PinRecord: Codable, Hashable, Sendable {
    public static let defaultIterations: UInt32 = 100_000
    public static let validIterations: ClosedRange<UInt32> = 10_000...2_000_000

    public var salt: Data
    public var hash: Data
    public var iterations: UInt32
    public var setAt: Int64

    public init(salt: Data, hash: Data, iterations: UInt32, setAt: Int64) {
        self.salt = salt; self.hash = hash; self.iterations = iterations; self.setAt = setAt
    }

    /// A new record for `pin` (same parameters as Android's ParentalSecurityManager).
    public static func make(pin: String, now: Int64, iterations: UInt32 = defaultIterations) -> PinRecord {
        let salt = WireCrypto.randomBytes(32)
        return PinRecord(salt: salt, hash: Pbkdf2.sha256(password: Data(pin.utf8), salt: salt, iterations: iterations), iterations: iterations, setAt: now)
    }

    public var isWellFormed: Bool { salt.count >= 16 && hash.count == 32 && PinRecord.validIterations.contains(iterations) }

    public func matches(_ pin: String) -> Bool {
        guard isWellFormed else { return false }
        return Pbkdf2.constantTimeEqual(Pbkdf2.sha256(password: Data(pin.utf8), salt: salt, iterations: iterations), hash)
    }

    /// The incoming record replaces `current` only if it is newer and well-formed.
    public static func newest(current: PinRecord?, incoming: PinRecord) -> PinRecord? {
        guard incoming.isWellFormed, incoming.setAt > (current?.setAt ?? 0) else { return nil }
        return incoming
    }
}

/// Wrong-PIN lockout: after 5 failures 30 s, doubling up to an hour (Android rule).
public struct PinLockout: Codable, Hashable, Sendable {
    public static let maxAttempts = 5
    public var failures = 0
    public var lockedUntil: Int64 = 0
    public init() {}

    public func remainingSeconds(now: Int64) -> Int { lockedUntil > now ? Int((lockedUntil - now + 999) / 1000) : 0 }

    public mutating func fail(now: Int64) {
        failures += 1
        if failures >= PinLockout.maxAttempts {
            let steps = failures - PinLockout.maxAttempts
            lockedUntil = now + Int64(min(3600.0, 30 * pow(2.0, Double(steps))) * 1000)
        }
    }
}

public enum Pbkdf2 {
    public static func sha256(password: Data, salt: Data, iterations: UInt32, length: Int = 32) -> Data {
        #if canImport(CommonCrypto)
        var out = Data(count: length)
        let pw = [UInt8](password)
        let status = out.withUnsafeMutableBytes { o in
            salt.withUnsafeBytes { s in
                CCKeyDerivationPBKDF(CCPBKDFAlgorithm(kCCPBKDF2), pw.map { Int8(bitPattern: $0) }, pw.count,
                                     s.bindMemory(to: UInt8.self).baseAddress, salt.count,
                                     CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256), iterations,
                                     o.bindMemory(to: UInt8.self).baseAddress, length)
            }
        }
        precondition(status == kCCSuccess)
        return out
        #else
        // RFC 8018 with HMAC-SHA256; only used off Apple platforms (tests).
        let key = SymmetricKey(data: password)
        var result = Data()
        var block: UInt32 = 1
        while result.count < length {
            var u = Data(HMAC<SHA256>.authenticationCode(for: salt + withUnsafeBytes(of: block.bigEndian) { Data($0) }, using: key))
            var t = [UInt8](u)
            if iterations > 1 {
                for _ in 1..<iterations {
                    u = Data(HMAC<SHA256>.authenticationCode(for: u, using: key))
                    for (i, b) in u.enumerated() { t[i] ^= b }
                }
            }
            result += t
            block += 1
        }
        return result.prefix(length)
        #endif
    }

    public static func constantTimeEqual(_ a: Data, _ b: Data) -> Bool {
        guard a.count == b.count else { return false }
        return zip(a, b).reduce(UInt8(0)) { $0 | ($1.0 ^ $1.1) } == 0
    }
}
