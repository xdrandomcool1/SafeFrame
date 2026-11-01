import SafeFrameKit
import SafeFrameSync
import SwiftUI

/// Settings → "Fiók és mentés" in the parent app (shown only when Google sign-in is configured).
struct AccountSection: View {
    @ObservedObject private var account = ParentAccount.shared
    @State private var busy = false
    @State private var error: String?
    @State private var code: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(L("Fiók és mentés")).font(SFFont.footnoteMedium).foregroundStyle(SF.text60).padding(.leading, 6)
            ListGroup {
                if !account.signedIn {
                    ListRow(title: L("Belépés Google-lel"), subtitle: L("A család visszaállításához új telefonon"),
                            icon: "id", iconColor: SF.auroraBlue, chevron: !busy, action: busy ? nil : {
                        run {
                            try await account.signIn(idToken: try await account.googleIdToken())
                            code = try await account.enableBackup()
                        }
                    }) { if busy { ProgressView().tint(.white) } }
                } else {
                    ListRow(title: L("Mentés bekapcsolva"),
                            subtitle: account.backupAt > 0 ? Date(millis: account.backupAt).formatted(.relative(presentation: .named)) : nil,
                            icon: "check", iconColor: SF.mint)
                    RowSeparator()
                    ListRow(title: L("Új visszaállító kód"), icon: "lock", iconColor: SF.lilac, chevron: true,
                            action: busy ? nil : { run { code = try await account.enableBackup() } })
                    RowSeparator()
                    ListRow(title: L("Kilépés és mentés törlése"), icon: "x", iconColor: SF.rose,
                            action: busy ? nil : { run { await account.signOut() } })
                }
            }
            if let error { Text(error).font(SFFont.footnote).foregroundStyle(SF.sunset).padding(.horizontal, 6) }
            Text(L("Új telefonon a Google-fiókkal és a visszaállító kóddal visszakapod a családot, újrapárosítás nélkül. A szerver csak titkosított mentést lát; a kódot nem ismeri."))
                .font(SFFont.footnote).foregroundStyle(SF.text60).padding(.horizontal, 6)
        }
        .fullScreenCover(item: Binding(get: { code.map(IdentifiedCode.init) }, set: { code = $0?.code })) { item in
            BackupCodeView(code: item.code) { code = nil }
        }
    }

    private func run(_ work: @escaping () async throws -> Void) {
        Task {
            busy = true
            error = nil
            do { try await work() } catch { self.error = ParentAccount.message(error) }
            busy = false
        }
    }
}

private struct IdentifiedCode: Identifiable {
    let code: String
    var id: String { code }
}

/// The restore code, shown once after turning the backup on.
struct BackupCodeView: View {
    let code: String
    let done: () -> Void
    @State private var saved = false
    @State private var shown = false

    var body: some View {
        ZStack {
            AuroraBackground(kind: .parent)
            VStack(alignment: .leading, spacing: 18) {
                Text(L("Visszaállító kód")).font(SFFont.largeTitle(30)).foregroundStyle(.white).padding(.top, 40)
                Text(L("Új telefonon a Google-belépés után ezt kell megadnod. Írd fel, és tedd el biztos helyre. Mi nem tudjuk visszaadni."))
                    .font(.system(size: 17)).foregroundStyle(SF.text75)
                Text(code).font(.system(size: 30, weight: .semibold, design: .monospaced)).foregroundStyle(.white)
                    .frame(maxWidth: .infinity).padding(.vertical, 26)
                    .sfCard(RoundedRectangle(cornerRadius: 28, style: .continuous), fill: 0.14)
                    .overlay { RoundedRectangle(cornerRadius: 28, style: .continuous).strokeBorder(SF.primary, lineWidth: 1) }
                    .accessibilityLabel(code.map(String.init).joined(separator: " "))
                Toggle(L("Felírtam, és eltettem"), isOn: $saved)
                    .font(SFFont.headline).foregroundStyle(.white).tint(SF.mint)
                    .padding(.horizontal, 18).frame(minHeight: 56)
                    .sfCard(Capsule(), fill: 0.1, shadow: false)
                Spacer()
                PrimaryButton(title: L("Kész"), action: done).disabled(!saved).opacity(saved ? 1 : 0.45)
            }
            .padding(20)
        }
        .onAppear { shown = true }
        .sensoryFeedback(.success, trigger: shown) { _, new in new }
        .sensoryFeedback(.selection, trigger: saved)
    }
}

/// New parent phone: sign in with Google, type the restore code, and the family is back
/// (the relay swaps the old phone out). Pairing again is not needed.
struct RestoreView: View {
    let restored: (FamilySecrets) -> Void
    let cancel: () -> Void
    @ObservedObject private var account = ParentAccount.shared
    @State private var backups: [ParentAccount.Backup]?
    @State private var code = ""
    @State private var busy = false
    @State private var error: String?

    var body: some View {
        ZStack {
            AuroraBackground(kind: .parent)
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    Text(L("Visszaállítás")).font(SFFont.largeTitle(32)).foregroundStyle(.white).padding(.top, 40)
                    if let backups {
                        if let newest = backups.max(by: { $0.updatedAt < $1.updatedAt }) {
                            Text(L("Megvan a mentés. Add meg a 12 karakteres visszaállító kódot.")).font(.system(size: 17)).foregroundStyle(SF.text75)
                            TextField("", text: $code, prompt: Text("XXXX-XXXX-XXXX").foregroundStyle(SF.text60))
                                .font(.system(size: 22, weight: .semibold, design: .monospaced)).foregroundStyle(.white)
                                .multilineTextAlignment(.center)
                                .textInputAutocapitalization(.characters).autocorrectionDisabled()
                                .padding(.horizontal, 18).frame(height: 60)
                                .sfCard(Capsule(), fill: 0.12, shadow: false)
                            PrimaryButton(title: L("Visszaállítás")) {
                                run { restored(try await account.restore(newest, code: code)) }
                            }
                            .disabled(busy || FamilyBackup.normalize(code) == nil)
                            .opacity(busy || FamilyBackup.normalize(code) == nil ? 0.45 : 1)
                        } else {
                            Text(L("Ehhez a Google-fiókhoz nincs mentés. Állítsd be a telefont újként, és párosítsd a gyerek telefonjával."))
                                .font(.system(size: 17)).foregroundStyle(SF.text75)
                        }
                    } else {
                        Text(L("Lépj be ugyanazzal a Google-fiókkal, amivel a régi telefonon a mentést bekapcsoltad."))
                            .font(.system(size: 17)).foregroundStyle(SF.text75)
                        PrimaryButton(title: L("Belépés Google-lel")) {
                            run {
                                try await account.signIn(idToken: try await account.googleIdToken())
                                backups = try await account.backups()
                            }
                        }
                        .disabled(busy)
                    }
                    if busy { ProgressView().tint(.white).frame(maxWidth: .infinity) }
                    if let error { Text(error).font(SFFont.footnote).foregroundStyle(SF.sunset) }
                    CapsuleButton(title: L("Mégsem, új beállítás"), action: cancel)
                }
                .padding(20)
            }
        }
        .sensoryFeedback(.error, trigger: error) { _, new in new != nil }
    }

    private func run(_ work: @escaping () async throws -> Void) {
        Task {
            busy = true
            error = nil
            do { try await work() } catch { self.error = ParentAccount.message(error) }
            busy = false
        }
    }
}
