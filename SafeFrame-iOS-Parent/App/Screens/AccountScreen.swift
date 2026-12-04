import AuthenticationServices
import SafeFrameParentKit
import SwiftUI

/// Beállítások → Fiók és mentés (1.5.0): the optional Google sign-in and the code-locked backup of
/// every child's family, so a new iPhone gets them back without pairing again.
struct AccountScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.webAuthenticationSession) private var webAuth
    @State private var busy = false
    @State private var error: String?
    @State private var code: String?
    @State private var confirmNewCode = false
    @State private var confirmSignOut = false

    var body: some View {
        let account = ParentAccount.shared
        List {
            Section {
                if !account.signedIn {
                    Button { run { _ = try await account.signIn(authenticate) } } label: {
                        RowLabel(title: "Belépés Google-lel", subtitle: "A család visszaállításához új telefonon", symbol: "person.crop.circle.badge.plus")
                    }
                } else if account.backupAt == 0 {
                    Button { run { code = try await account.enableBackup() } } label: {
                        RowLabel(title: "Mentés bekapcsolása", subtitle: "Egy visszaállító kódot kapsz, amit csak te ismersz", symbol: "lock.shield")
                    }
                } else {
                    FactRow(title: "Mentés bekapcsolva", value: Fmt.relative(account.backupAt, now: model.now), symbol: "checkmark.shield")
                    if account.needsNewCode {
                        RowLabel(title: "Egy gyerek kimaradt a mentésből",
                                 subtitle: "Később hozzáadott gyerek. Készíts új visszaállító kódot, és az mindegyiküket menti.",
                                 symbol: "exclamationmark.triangle", tint: SfPalette.attention)
                    }
                    Button { confirmNewCode = true } label: {
                        RowLabel(title: "Új visszaállító kód", symbol: "arrow.triangle.2.circlepath")
                    }
                }
                if busy {
                    HStack(spacing: 10) {
                        ProgressView().controlSize(.small)
                        Text("Egy pillanat…").font(.subheadline).foregroundStyle(SfPalette.ink2)
                    }
                }
                if let error {
                    Text(error).font(.footnote).foregroundStyle(SfPalette.attention).fixedSize(horizontal: false, vertical: true)
                }
            } header: {
                SfHeader("Fiók és mentés")
            } footer: {
                SfFooter("Új telefonon a Google-fiókkal és a visszaállító kóddal minden gyereket visszakapsz, újrapárosítás nélkül. A szerver csak titkosított mentést lát; a kódot nem ismeri. A Google-től csak egy azonosítót kérünk, e-mail-címet és nevet nem.")
            }
            .sfRows()
            .disabled(busy)

            if account.signedIn {
                Section {
                    Button(role: .destructive) { confirmSignOut = true } label: {
                        RowLabel(title: "Kilépés és mentés törlése", symbol: "rectangle.portrait.and.arrow.right", tint: SfPalette.negative, titleColor: SfPalette.negative)
                    }
                }
                .sfRows()
                .disabled(busy)
            }
        }
        .sfPageBackground(branch: false)
        .navigationTitle("Fiók és mentés")
        .navigationBarTitleDisplayMode(.inline)
        .alert("Visszaállító kód", isPresented: Binding(get: { code != nil }, set: { if !$0 { code = nil } })) {
            Button("Felírtam") { code = nil }
        } message: {
            Text("\(code ?? "")\n\nÚj telefonon a Google-belépés után ezt kell megadnod. Írd fel, és tedd el biztos helyre. Mi nem tudjuk visszaadni.")
        }
        .confirmationDialog("Új visszaállító kód?", isPresented: $confirmNewCode, titleVisibility: .visible) {
            Button("Új kód") { run { code = try await account.enableBackup() } }
        } message: {
            Text("A régi kód ezután nem nyitja a mentést.")
        }
        .confirmationDialog("Kilépsz?", isPresented: $confirmSignOut, titleVisibility: .visible) {
            Button("Kilépés és mentés törlése", role: .destructive) { run { await account.signOut() } }
        } message: {
            Text("A szerver törli a fiókot és a mentést. A párosítás és a gyerekek maradnak ezen az iPhone-on.")
        }
    }

    private func authenticate(_ url: URL, _ scheme: String) async throws -> URL {
        try await webAuth.authenticate(using: url, callbackURLScheme: scheme)
    }

    private func run(_ work: @escaping @MainActor () async throws -> Void) {
        error = nil
        busy = true
        Task {
            do { try await work() } catch { self.error = AccountMessage.text(error) }
            busy = false
        }
    }
}

/// Account errors in the app's words; nil when the person just closed Google's page.
enum AccountMessage {
    static func text(_ error: Error) -> String? {
        if let e = error as? ASWebAuthenticationSessionError, e.code == .canceledLogin { return nil }
        return ParentAccount.message(error)
    }
}

/// Welcome → "Visszaállítás Google-fiókból" (1.5.0): sign in with the Google account the old phone
/// used, type the restore code, and every child comes back.
struct RestoreView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @Environment(\.webAuthenticationSession) private var webAuth
    enum Step: Equatable { case signIn, empty, code }
    @State private var step: Step = .signIn
    @State private var backups: [ParentAccount.Backup] = []
    @State private var code = ""
    @State private var busy = false
    @State private var error: String?

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 20) {
                    switch step {
                    case .signIn:
                        lede("Lépj be ugyanazzal a Google-fiókkal, amivel a régi telefonon a mentést bekapcsoltad.")
                        PrimaryButton(title: "Belépés Google-lel", symbol: "person.crop.circle", enabled: !busy) { signIn() }
                    case .empty:
                        lede("Ehhez a Google-fiókhoz nincs mentés. Állítsd be az iPhone-t újként, és párosítsd a gyerek telefonjával.")
                        SecondaryButton(title: "Bezárás", symbol: "xmark") { dismiss() }
                    case .code:
                        lede(backups.count > 1 ? "Megvan a mentés, \(backups.count) gyerekkel. Add meg a 12 karakteres visszaállító kódot."
                             : "Megvan a mentés. Add meg a 12 karakteres visszaállító kódot.")
                        TextField("", text: $code, prompt: Text(verbatim: "XXXX-XXXX-XXXX").foregroundStyle(SfPalette.muted))
                            .font(SfFont.mono(20))
                            .multilineTextAlignment(.center)
                            .foregroundStyle(SfPalette.ink)
                            .textInputAutocapitalization(.characters)
                            .autocorrectionDisabled()
                            .textContentType(.oneTimeCode)
                            .submitLabel(.done)
                            .onSubmit(restore)
                            .padding(.horizontal, 16)
                            .frame(minHeight: 54)
                            .background(SfPalette.row, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                        PrimaryButton(title: "Visszaállítás", symbol: "arrow.down.circle",
                                      enabled: !busy && FamilyBackup.normalize(code) != nil) { restore() }
                    }
                    if busy {
                        HStack(spacing: 10) {
                            ProgressView().tint(SfPalette.sand)
                            Text("Egy pillanat…").font(.subheadline).foregroundStyle(SfPalette.ink2)
                        }
                    }
                    if let error {
                        Text(error).font(.footnote).foregroundStyle(SfPalette.attention).multilineTextAlignment(.center)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .padding(.horizontal, 20)
                .padding(.top, 16)
                .frame(maxWidth: 560)
                .frame(maxWidth: .infinity)
            }
            .scrollBounceBehavior(.basedOnSize)
            .scrollDismissesKeyboard(.interactively)
            .background { ForestBackground() }
            .navigationTitle("Visszaállítás")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Mégse", systemImage: "xmark") { dismiss() } }
            }
        }
        .preferredColorScheme(.dark)
        .onChange(of: model.phase) { _, p in if p == .ready { dismiss() } }
    }

    private func lede(_ text: String) -> some View {
        Text(text).font(.body).foregroundStyle(SfPalette.ink2).multilineTextAlignment(.center)
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity)
    }

    private func signIn() {
        error = nil
        busy = true
        Task {
            do {
                let account = ParentAccount.shared
                let session = webAuth
                _ = try await account.signIn { url, scheme in
                    try await session.authenticate(using: url, callbackURLScheme: scheme)
                }
                backups = try await account.backups()
                step = backups.isEmpty ? .empty : .code
            } catch {
                self.error = AccountMessage.text(error)
            }
            busy = false
        }
    }

    private func restore() {
        guard !busy, FamilyBackup.normalize(code) != nil else { return }
        error = nil
        busy = true
        Task {
            do {
                let families = try await ParentAccount.shared.restore(backups, code: code)
                Haptics.notify()
                await model.restored(families)
            } catch {
                Haptics.warn()
                self.error = AccountMessage.text(error)
            }
            busy = false
        }
    }
}
