import Foundation
import SafeFrameKit
import SafeFrameSync
import UIKit
#if canImport(GoogleSignIn)
import GoogleSignIn
#endif

/// Optional parent account (parent app only): "Belépés Google-lel" so a new phone can restore the
/// family. The relay keeps a hash of the Google subject and the family key sealed under a
/// 12-character restore code that only the parent knows (SafeFrameSync `FamilyBackup`).
/// Only the parent app links GoogleSignIn; in the child app this compiles to "not configured".
@MainActor
final class ParentAccount: ObservableObject {
    static let shared = ParentAccount()

    struct Backup: Sendable { let familyId: String; let blob: String; let updatedAt: Int64 }
    enum Failure: Error { case notConfigured, noRelay, notPaired, noToken }

    @Published private(set) var signedIn = AppGroup.defaults.bool(forKey: "account_signed_in")
    @Published private(set) var backupAt = AppGroup.defaults.object(forKey: "account_backup_at") as? Int64 ?? 0

    /// GIDClientID in Info.plist comes from the build (SF_GOOGLE_IOS_CLIENT_ID); empty = hidden.
    static var isConfigured: Bool {
        #if canImport(GoogleSignIn)
        return !((Bundle.main.object(forInfoDictionaryKey: "GIDClientID") as? String) ?? "").isEmpty
        #else
        return false
        #endif
    }

    static func handle(_ url: URL) -> Bool {
        #if canImport(GoogleSignIn)
        return GIDSignIn.sharedInstance.handle(url)
        #else
        return false
        #endif
    }

    /// Google's sign-in sheet; returns the ID token.
    func googleIdToken() async throws -> String {
        #if canImport(GoogleSignIn)
        guard Self.isConfigured else { throw Failure.notConfigured }
        guard let root = UIApplication.shared.connectedScenes.compactMap({ ($0 as? UIWindowScene)?.keyWindow?.rootViewController }).first
        else { throw Failure.noToken }
        var top = root
        while let presented = top.presentedViewController { top = presented }
        let result = try await GIDSignIn.sharedInstance.signIn(withPresenting: top)
        guard let token = result.user.idToken?.tokenString else { throw Failure.noToken }
        return token
        #else
        throw Failure.notConfigured
        #endif
    }

    /// Links this phone to the Google account; returns the family ids that have a backup.
    @discardableResult
    func signIn(idToken: String) async throws -> [String] {
        guard let api = SyncService.shared.api else { throw Failure.noRelay }
        try await api.register()
        let res = try await api.signInWithGoogle(idToken: idToken)
        signedIn = true
        AppGroup.defaults.set(true, forKey: "account_signed_in")
        return (res.raw["backups"] as? [[String: Any]] ?? []).compactMap { $0["familyId"] as? String }
    }

    /// Seals the family key under a new restore code and stores it; returns the code to show once.
    func enableBackup() async throws -> String {
        guard let api = SyncService.shared.api else { throw Failure.noRelay }
        guard let family = SyncService.family else { throw Failure.notPaired }
        let code = FamilyBackup.newCode()
        // ~1 s of PBKDF2: off the main actor.
        let blob = try await Task.detached(priority: .userInitiated) { try FamilyBackup.seal(code: code, family: family) }.value
        try await api.putBackup(familyId: family.familyId, blob: blob, verifier: FamilyBackup.verifier(familyKey: family.familyKey))
        backupAt = Date().millis
        AppGroup.defaults.set(backupAt, forKey: "account_backup_at")
        return FamilyBackup.display(code)
    }

    func backups() async throws -> [Backup] {
        guard let api = SyncService.shared.api else { throw Failure.noRelay }
        let res = try await api.backups()
        return (res.raw["backups"] as? [[String: Any]] ?? []).compactMap { o in
            guard let id = o["familyId"] as? String, let blob = o["blob"] as? String else { return nil }
            return Backup(familyId: id, blob: blob, updatedAt: (o["updatedAt"] as? NSNumber)?.int64Value ?? 0)
        }
    }

    /// Opens the backup with the code (throws `FamilyBackup.WrongCode`), proves it to the relay,
    /// which then admits this phone in place of the old one, and returns the family key.
    func restore(_ backup: Backup, code: String) async throws -> FamilySecrets {
        guard let api = SyncService.shared.api else { throw Failure.noRelay }
        let secrets = try await Task.detached(priority: .userInitiated) {
            try FamilyBackup.open(code: code, familyId: backup.familyId, blob: backup.blob)
        }.value
        _ = try await api.restore(familyId: backup.familyId, proof: Base64URL.encode(FamilyBackup.proof(familyKey: secrets.familyKey)))
        backupAt = backup.updatedAt
        AppGroup.defaults.set(backupAt, forKey: "account_backup_at")
        return secrets
    }

    /// "Kilépés": the relay forgets the account and its backups.
    func signOut() async {
        try? await SyncService.shared.api?.deleteAccount()
        #if canImport(GoogleSignIn)
        GIDSignIn.sharedInstance.signOut()
        #endif
        signedIn = false
        backupAt = 0
        AppGroup.defaults.removeObject(forKey: "account_signed_in")
        AppGroup.defaults.removeObject(forKey: "account_backup_at")
    }

    /// Words a parent can act on; nil when the user just closed Google's sheet.
    static func message(_ error: Error) -> String? {
        #if canImport(GoogleSignIn)
        if (error as NSError).domain == kGIDSignInErrorDomain, (error as NSError).code == GIDSignInError.canceled.rawValue { return nil }
        #endif
        if error is FamilyBackup.WrongCode { return L("Ez a kód nem nyitja a mentést. Nézd meg még egyszer.") }
        if let e = error as? RelayError {
            if e.code == "accounts_disabled" { return L("A szerveren nincs bekapcsolva a Google-belépés.") }
            if e.code == "bad_id_token" { return L("A Google-belépés nem sikerült. Próbáld újra.") }
        }
        return PairingFailure.message(error)
    }
}
