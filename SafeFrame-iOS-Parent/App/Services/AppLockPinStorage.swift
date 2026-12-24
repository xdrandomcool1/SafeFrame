import Foundation
import LocalAuthentication
import os
import SafeFrameParentKit

/// The family PIN on this iPhone. Only the PBKDF2 record is kept (Keychain); the child's Android
/// phone sends it right after pairing, so the iPhone opens with the same PIN. Face ID can stand in
/// for the PIN on this phone; changing the PIN always needs the PIN.
enum PinVault {
    static var record: PinRecord? { Keychain.get(PinRecord.self, .pin) }
    static var isSet: Bool { record != nil }

    enum Check: Equatable { case ok, wrong, locked(seconds: Int), noPin, unavailable }

    static func check(_ pin: String, now: Int64 = Date().millis) async -> Check {
        let pinRes = Keychain.read(.pin)
        guard pinRes.definitive else { return .unavailable }
        guard let data = pinRes.data else { return .noPin }
        guard let r = try? JSONDecoder().decode(PinRecord.self, from: data) else { return .unavailable }
        let lockRes = Keychain.read(.pinLockout)
        guard lockRes.definitive else { return .unavailable }
        var lock = lockRes.data.flatMap { try? JSONDecoder().decode(PinLockout.self, from: $0) } ?? PinLockout()
        let left = lock.remainingSeconds(now: now)
        if left > 0 { return .locked(seconds: left) }
        let ok = await Task.detached(priority: .userInitiated) { r.matches(pin) }.value
        if ok {
            Keychain.put(PinLockout(), .pinLockout)
            return .ok
        }
        lock.fail(now: now)
        Keychain.put(lock, .pinLockout)
        let wait = lock.remainingSeconds(now: now)
        return wait > 0 ? .locked(seconds: wait) : .wrong
    }

    /// Sets a new PIN here; returns the record to send to the family.
    static func set(_ pin: String) async -> PinRecord {
        let r = await Task.detached(priority: .userInitiated) { PinRecord.make(pin: pin, now: Date().millis) }.value
        Keychain.put(r, .pin)
        Keychain.put(PinLockout(), .pinLockout)
        return r
    }

    /// A PIN set on another family phone; kept only if it is newer.
    @discardableResult
    static func adopt(_ incoming: PinRecord) -> Bool {
        guard let newest = PinRecord.newest(current: record, incoming: incoming) else { return false }
        Keychain.put(newest, .pin)
        Keychain.put(PinLockout(), .pinLockout)
        return true
    }

    static func wipe() {
        Keychain.delete(.pin)
        Keychain.delete(.pinLockout)
    }

    // MARK: Face ID

    /// Asked once per visit (`forgetBiometry` when the app becomes active): the answer comes from
    /// another process, and Beállítások shows it on every redraw.
    static var biometryName: String? {
        biometry.withLock { cached in
            if let cached { return cached.name }
            let name = askBiometryName()
            cached = Biometry(name: name)
            return name
        }
    }

    static func forgetBiometry() { biometry.withLock { $0 = nil } }

    private struct Biometry { let name: String? }
    private static let biometry = OSAllocatedUnfairLock<Biometry?>(initialState: nil)

    private static func askBiometryName() -> String? {
        let ctx = LAContext()
        guard ctx.canEvaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, error: nil) else { return nil }
        switch ctx.biometryType {
        case .faceID: return "Face ID"
        case .touchID: return "Touch ID"
        case .opticID: return "Optic ID"
        default: return nil
        }
    }

    static func unlockWithBiometrics() async -> Bool {
        let ctx = LAContext()
        ctx.localizedFallbackTitle = "PIN-kód"
        guard ctx.canEvaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, error: nil) else { return false }
        return (try? await ctx.evaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, localizedReason: "A szülői nézet megnyitása")) ?? false
    }
}
