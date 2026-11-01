import CommonCrypto
import Foundation

/// Parent PIN: PBKDF2-SHA256 (210 000 rounds, 16-byte salt) in the Keychain, lockout after 5
/// wrong tries (30 s, doubling to 1 h), and a one-time-shown recovery code hashed the same way.
/// Same rules as Android's ParentalSecurityManager. The PIN is shared by the family's phones:
/// its record (salt, hash, rounds, time — never the PIN) travels E2E-encrypted as `pin_update`,
/// and the newest one wins, so a record made on Android (100 000 rounds) verifies here too.
enum PinVault {
    struct Stored: Codable {
        var salt: Data
        var hash: Data
        var recoverySalt: Data
        var recoveryHash: Data
        /// Absent in records made before PIN sync: 210 000.
        var rounds: UInt32?
        /// When this PIN was set (millis); the newest record wins across the family.
        var setAt: Int64?
    }

    /// The part of the PIN record other family phones receive.
    struct Record: Equatable {
        let salt: Data
        let hash: Data
        let rounds: UInt32
        let setAt: Int64
    }

    struct Lockout: Codable {
        var failures = 0
        var lockedUntil: Date = .distantPast
    }

    enum Check: Equatable { case ok, wrong, locked(seconds: Int) }

    static let rounds: UInt32 = 210_000
    static let maxAttempts = 5

    static var isSet: Bool { Keychain.data(Keychain.Account.pin) != nil }

    /// Stores a new PIN and returns the recovery code to show once ("ABCD-EFGH").
    static func set(pin: String) -> String {
        let code = recoveryCode()
        let salt = random(16), rsalt = random(16)
        Keychain.put(Stored(salt: salt, hash: derive(pin, salt), recoverySalt: rsalt, recoveryHash: derive(normalize(code), rsalt),
                            rounds: rounds, setAt: Int64(Date().timeIntervalSince1970 * 1000)),
                     Keychain.Account.pin)
        Keychain.put(Lockout(), Keychain.Account.pinLockout)
        return code
    }

    static func check(_ pin: String, now: Date = Date()) -> Check {
        guard let stored = Keychain.get(Stored.self, Keychain.Account.pin) else { return .wrong }
        var lock = Keychain.get(Lockout.self, Keychain.Account.pinLockout) ?? Lockout()
        if lock.lockedUntil > now { return .locked(seconds: Int(lock.lockedUntil.timeIntervalSince(now).rounded(.up))) }
        if constantTimeEqual(derive(pin, stored.salt, rounds: stored.rounds ?? rounds), stored.hash) {
            Keychain.put(Lockout(), Keychain.Account.pinLockout)
            return .ok
        }
        lock.failures += 1
        if lock.failures >= maxAttempts {
            let steps = lock.failures - maxAttempts
            lock.lockedUntil = now.addingTimeInterval(min(3600, 30 * pow(2, Double(steps))))
        }
        Keychain.put(lock, Keychain.Account.pinLockout)
        return lock.lockedUntil > now ? .locked(seconds: Int(lock.lockedUntil.timeIntervalSince(now).rounded(.up))) : .wrong
    }

    static func checkRecovery(_ code: String) -> Bool {
        guard let stored = Keychain.get(Stored.self, Keychain.Account.pin) else { return false }
        return constantTimeEqual(derive(normalize(code), stored.recoverySalt), stored.recoveryHash)
    }

    static var record: Record? {
        guard var s = Keychain.get(Stored.self, Keychain.Account.pin) else { return nil }
        if s.setAt == nil { // records from before PIN sync
            s.setAt = Int64(Date().timeIntervalSince1970 * 1000)
            Keychain.put(s, Keychain.Account.pin)
        }
        return Record(salt: s.salt, hash: s.hash, rounds: s.rounds ?? rounds, setAt: s.setAt ?? 0)
    }

    /// Makes this phone's PIN the newest (pairing: the child's PIN becomes the family's).
    static func restamp() {
        guard var s = Keychain.get(Stored.self, Keychain.Account.pin) else { return }
        s.setAt = Int64(Date().timeIntervalSince1970 * 1000)
        Keychain.put(s, Keychain.Account.pin)
    }

    /// A PIN set on another family phone. Keeps this phone's recovery code; returns false when
    /// the record is older than the one here (or malformed).
    @discardableResult
    static func adopt(_ r: Record) -> Bool {
        guard r.salt.count >= 16, r.hash.count == 32, (10_000...2_000_000).contains(r.rounds) else { return false }
        let current = Keychain.get(Stored.self, Keychain.Account.pin)
        guard r.setAt > (current?.setAt ?? 0) else { return false }
        let rsalt = current?.recoverySalt ?? random(16)
        // Without a local recovery code yet, an unguessable one: recovery stays on the phone that set it.
        let rhash = current?.recoveryHash ?? derive(UUID().uuidString, rsalt)
        Keychain.put(Stored(salt: r.salt, hash: r.hash, recoverySalt: rsalt, recoveryHash: rhash, rounds: r.rounds, setAt: r.setAt),
                     Keychain.Account.pin)
        Keychain.put(Lockout(), Keychain.Account.pinLockout)
        return true
    }

    static func wipe() {
        Keychain.delete(Keychain.Account.pin)
        Keychain.delete(Keychain.Account.pinLockout)
    }

    // MARK: Helpers

    private static func normalize(_ code: String) -> String {
        code.uppercased().filter { $0.isLetter || $0.isNumber }
    }

    private static func recoveryCode() -> String {
        let alphabet = Array("ABCDEFGHJKLMNPQRSTUVWXYZ23456789") // no 0/O, 1/I
        let chars = (0..<8).map { _ in alphabet[Int.random(in: 0..<alphabet.count)] }
        return String(chars[0..<4]) + "-" + String(chars[4..<8])
    }

    private static func random(_ n: Int) -> Data {
        var d = Data(count: n)
        _ = d.withUnsafeMutableBytes { SecRandomCopyBytes(kSecRandomDefault, n, $0.baseAddress!) }
        return d
    }

    static func derive(_ secret: String, _ salt: Data, rounds: UInt32 = PinVault.rounds) -> Data {
        let password = Array(secret.utf8)
        var out = Data(count: 32)
        let status = out.withUnsafeMutableBytes { outPtr in
            salt.withUnsafeBytes { saltPtr in
                CCKeyDerivationPBKDF(
                    CCPBKDFAlgorithm(kCCPBKDF2),
                    password.map { Int8(bitPattern: $0) }, password.count,
                    saltPtr.bindMemory(to: UInt8.self).baseAddress, salt.count,
                    CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256), rounds,
                    outPtr.bindMemory(to: UInt8.self).baseAddress, 32)
            }
        }
        precondition(status == kCCSuccess)
        return out
    }

    private static func constantTimeEqual(_ a: Data, _ b: Data) -> Bool {
        guard a.count == b.count else { return false }
        return zip(a, b).reduce(UInt8(0)) { $0 | ($1.0 ^ $1.1) } == 0
    }
}
