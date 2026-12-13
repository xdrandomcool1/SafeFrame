import Foundation
import Observation
import SafeFrameParentKit

/// 1.5.0: the optional parent account, "Belépés Google-lel", so a new iPhone gets every child back
/// (docs/PAIRING_PROTOCOL.md "Restore with Google"; the same relay calls and backup format as
/// Android `sync/ParentAccount.kt`). The relay keeps a hash of the Google subject and each child's
/// family key sealed under a 12-character restore code that only the parent knows. Off unless the
/// build has an iOS Google client id (Info.plist `SFGoogleClientId`, docs/OPERATIONS_AND_DEPLOY_GUIDE.md).
///
/// Several children: one backup per child's family, all under one code. The code-derived key stays
/// in the Keychain (`sf.backup.key`), so a child added later is backed up without asking for it.
@MainActor
@Observable
final class ParentAccount {
    static let shared = ParentAccount()

    struct Backup: Sendable, Equatable {
        let familyId: String
        let blob: String
        let updatedAt: Int64
    }

    enum AccountError: Error { case notConfigured, notPaired }

    /// Opens Google's page and returns the redirect (SwiftUI's `webAuthenticationSession`).
    typealias WebAuth = @MainActor (URL, String) async throws -> URL

    static var oauth: GoogleOAuth? { GoogleOAuth(clientId: Bundle.main.object(forInfoDictionaryKey: "SFGoogleClientId") as? String) }
    var isConfigured: Bool { Self.oauth != nil }

    private(set) var signedIn: Bool
    /// When the backup was last made (millis), 0 = off.
    private(set) var backupAt: Int64
    /// A child added later could not be backed up under the kept key: the parent makes a new code.
    private(set) var needsNewCode: Bool

    private init() {
        let d = UserDefaults.standard
        signedIn = d.bool(forKey: "account_signed_in")
        backupAt = (d.object(forKey: "account_backup_at") as? NSNumber)?.int64Value ?? 0
        needsNewCode = d.bool(forKey: "account_needs_new_code")
    }

    private func persist() {
        let d = UserDefaults.standard
        d.set(signedIn, forKey: "account_signed_in")
        d.set(NSNumber(value: backupAt), forKey: "account_backup_at")
        d.set(needsNewCode, forKey: "account_needs_new_code")
    }

    private var api: RelayClient {
        get throws {
            guard let api = RelayService.shared.api else { throw RelayError(status: 0, code: "no_relay") }
            return api
        }
    }

    /// Google's page (openid only) → ID token → the relay links this iPhone to the account.
    /// Returns the families that have a backup.
    @discardableResult
    func signIn(_ webAuth: WebAuth) async throws -> [String] {
        guard let oauth = Self.oauth else { throw AccountError.notConfigured }
        let api = try self.api
        let attempt = oauth.attempt()
        let callback = try await webAuth(attempt.url, oauth.callbackScheme)
        let code = try oauth.code(from: callback, attempt: attempt)
        let idToken = try await oauth.exchange(code: code, attempt: attempt)
        try await RelayService.shared.register()
        let r = try await api.signInWithGoogle(idToken: idToken)
        signedIn = true
        persist()
        return (r.array("backups") as? [[String: Any]] ?? []).compactMap { $0["familyId"] as? String }
    }

    /// Seals every child's family key under a new restore code; returns the code to show once.
    func enableBackup() async throws -> String {
        let families = RelayService.families
        guard !families.isEmpty else { throw AccountError.notPaired }
        let api = try self.api
        let code = FamilyBackup.newCode()
        // ~1 s of PBKDF2: off the main thread.
        let key = try await Task.detached(priority: .userInitiated) { try FamilyBackup.sealingKey(code: code) }.value
        for f in families {
            let blob = try FamilyBackup.seal(key: key, family: f)
            try await api.putBackup(familyId: f.familyId, blob: blob, verifier: FamilyBackup.verifier(familyKey: f.familyKey))
        }
        Keychain.put(key, .backupKey)
        backupAt = Date().millis
        needsNewCode = false
        persist()
        return FamilyBackup.display(code)
    }

    /// A child added after the backup was switched on goes under the same code, without asking for
    /// it. Without a kept key, or when the relay refuses, the account page asks for a new code.
    func backupNewFamily(_ family: FamilySecrets) async {
        guard signedIn, backupAt > 0 else { return }
        var ok = false
        if let key = Keychain.get(FamilyBackup.SealingKey.self, .backupKey), let api = try? self.api,
           let blob = try? FamilyBackup.seal(key: key, family: family) {
            ok = (try? await api.putBackup(familyId: family.familyId, blob: blob, verifier: FamilyBackup.verifier(familyKey: family.familyKey))) != nil
        }
        needsNewCode = !ok
        persist()
    }

    func backups() async throws -> [Backup] {
        let rows = (try await self.api.backups()).array("backups") as? [[String: Any]] ?? []
        return rows.compactMap { o in
            let j = JSONBody(o)
            guard let id = j.string("familyId"), let blob = j.string("blob") else { return nil }
            return Backup(familyId: id, blob: blob, updatedAt: j.int64("updatedAt") ?? 0)
        }
    }

    /// Opens every backup the code opens (`FamilyBackup.WrongCode` when none does), proves each to
    /// the relay, which then admits this iPhone to that family in place of the old phone. Returns the
    /// families, oldest backup first; one the relay refused (older relay, full) is skipped, unless
    /// none came back.
    func restore(_ backups: [Backup], code: String) async throws -> [FamilySecrets] {
        let api = try self.api
        let blobs = backups.map { (familyId: $0.familyId, blob: $0.blob) }
        let opened = try await Task.detached(priority: .userInitiated) { try FamilyBackup.openAll(code: code, blobs: blobs) }.value
        let order = backups.sorted { $0.updatedAt < $1.updatedAt }.map(\.familyId)
        func rank(_ o: FamilyBackup.Opened) -> Int { order.firstIndex(of: o.secrets.familyId) ?? order.count }
        var out: [FamilySecrets] = []
        var firstError: Error?
        for o in opened.sorted(by: { rank($0) < rank($1) }) {
            do {
                let proof = Base64URL.encode(FamilyBackup.proof(familyKey: o.secrets.familyKey))
                _ = try await api.restore(familyId: o.secrets.familyId, proof: proof, addFamily: true)
                out.append(o.secrets)
            } catch {
                if firstError == nil { firstError = error }
            }
        }
        guard !out.isEmpty else { throw firstError ?? FamilyBackup.WrongCode() }
        if let first = opened.first { Keychain.put(first.key, .backupKey) }
        backupAt = backups.map(\.updatedAt).max() ?? Date().millis
        needsNewCode = false
        persist()
        return out
    }

    /// "Kilépés": the relay forgets the account and its backups.
    func signOut() async {
        if let api = try? self.api { try? await api.deleteAccount() }
        forgetLocally()
    }

    /// This iPhone forgets the account (the relay keeps it): after erasing everything here.
    func forgetLocally() {
        Keychain.delete(.backupKey)
        signedIn = false
        backupAt = 0
        needsNewCode = false
        persist()
    }

    /// The message for an account error, in the app's words.
    nonisolated static func message(_ error: Error) -> String? {
        if error is FamilyBackup.WrongCode { return "Ez a kód nem nyitja a mentést. Nézd meg még egyszer." }
        if let g = error as? GoogleOAuth.SignInError {
            switch g {
            case .cancelled: return nil
            default: return "A Google-belépés nem sikerült. Próbáld újra."
            }
        }
        if let r = error as? RelayError {
            switch r.code {
            case "accounts_disabled": return "A szerveren nincs bekapcsolva a Google-belépés."
            case "bad_id_token": return "A szerver nem fogadta el a Google-belépést. Az iPhone-os Google-kliens nincs felvéve a szerveren."
            case "too_many_children": return "Ezen az iPhone-on már \(Household.maxChildren) gyerek van."
            case "different_families": return "Ez az iPhone egy másik családhoz tartozik. Előbb töröld rajta az adatokat."
            case "no_backup", "not_found": return "Ehhez a Google-fiókhoz nincs mentés."
            case "no_relay": return "Nincs beállítva a SafeFrame szerver címe."
            default: return "A szerver hibát adott (\(r.status)). Próbáld újra."
            }
        }
        return "Nem sikerült kapcsolódni. Ellenőrizd az internetet, és próbáld újra."
    }
}
