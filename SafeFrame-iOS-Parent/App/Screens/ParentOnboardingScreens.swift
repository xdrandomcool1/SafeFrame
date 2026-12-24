import AuthenticationServices
import SafeFrameParentKit
import SwiftUI

// Parent onboarding gates (app-level UX policy, not relay enforcement — SOS and background sync
// keep running behind them): a real, non-demo parent signs in with Google first
// (ParentGoogleRequiredView), then — newly paired or already paired — gives their OWN name, sees a
// personalized one-shot welcome and reviews the limits (ParentProfileOnboardingView). Demo mode
// bypasses both gates; an unconfigured Google client id blocks honestly, never silently.

/// The Google gate (RootView shows it whenever a non-demo user is not signed in). Sign-in is
/// `ParentAccount.shared.signIn` over SwiftUI's `webAuthenticationSession`; no backup or restore
/// code is required here. The bottom bar keeps the explicit demo action and the confirmed
/// full-wipe escape.
struct ParentGoogleRequiredView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.webAuthenticationSession) private var webAuth
    @State private var busy = false
    @State private var error: String?

    private var account: ParentAccount { .shared }
    /// The build has no iOS Google client id (project.yml `GOOGLE_IOS_CLIENT_ID` empty): the gate
    /// says so honestly and stays closed instead of silently letting anyone past.
    private var configured: Bool { account.isConfigured }

    var body: some View {
        NavigationStack {
            StepPage(spacing: 0) {
                AuraDisc(size: 210, mood: .dawn) { ShieldMark(width: 92) }
                    .padding(.top, 60)
                StepHeadline("Szülői belépés", "A gyerek telefonján az androidos SafeFrame fut. Te innen irányítod.")
                    .padding(.top, 76)
                    .sfReveal(1)
                Label("A család titkosító kulcsai ezen az iPhone-on maradnak. Az SOS és a szinkron közben is fut.", systemImage: "lock.fill")
                    .font(.footnote)
                    .foregroundStyle(SfPalette.muted)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.horizontal, 16)
                    .padding(.top, 20)
                    .sfReveal(2)
                if !configured {
                    notice("Ebben a buildben nincs beállítva a Google-belépés (üres Google client ID), ezért most nem lehet belépni, és a kapu zárva marad. Szólj a készítőnek a GOOGLE_IOS_CLIENT_ID beállításáról.")
                }
                if let error { notice(error) }
            } actions: {
                if busy { WaitingLine("Egy pillanat…") }
                PrimaryButton(title: "Belépés Google-lel", symbol: "person.crop.circle",
                              enabled: configured && !busy) { signIn() }
                SecondaryButton(title: "Kipróbálom bemutató módban", symbol: "play") { model.startDemo() }
            }
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .topBarTrailing) { WipeEscapeMenu() } }
        }
    }

    private func notice(_ text: String) -> some View {
        Label(text, systemImage: "exclamationmark.triangle.fill")
            .font(.footnote)
            .foregroundStyle(SfPalette.attention)
            .fixedSize(horizontal: false, vertical: true)
            .padding(.top, 16)
    }

    private func signIn() {
        error = nil
        busy = true
        Task {
            defer { busy = false }
            do {
                let session = webAuth
                _ = try await ParentAccount.shared.signIn { url, scheme in
                    try await session.authenticate(using: url, callbackURLScheme: scheme)
                }
                Haptics.notify()
                // RootView sees signedIn and moves on: pairing (phase .welcome) or the profile.
            } catch {
                if case ParentAccount.AccountError.notConfigured = error {
                    self.error = "A Google-belépés nincs beállítva ebben a buildben (üres Google client ID). Szólj a készítőnek – a kapu addig is zárva marad."
                } else {
                    // nil = the parent closed Google's page: back to the button, no scolding.
                    self.error = AccountMessage.text(error)
                }
                if self.error != nil { Haptics.warn() }
            }
        }
    }
}

/// The signed-in parent's own onboarding: NAME (the parent's own name, required) → WELCOME (a
/// personalized welcome, one-shot animation) → PERSONALIZE (the current limits copied into a local
/// draft: daily limit stepper + presets, downtime and school toggles with start/end pickers; Save
/// sends `limits_update` through `model.updateLimits`, Skip sends nothing). Either finish marks
/// `ParentProfile.completed`, and RootView shows MainTabs. Existing paired parents land here too —
/// they do NOT pair again.
struct ParentProfileOnboardingView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.accessibilityReduceMotion) private var reduce

    enum Step: Equatable { case name, welcome, personalize }

    @State private var step: Step = .name
    // Pre-filled from the profile: if the lock screen interrupted the onboarding, the saved name
    // is still here and the parent only taps through again.
    @State private var nameText = ParentProfile.shared.name
    @State private var draft: Limits
    @State private var editedDraft = false

    init(initialLimits: Limits, step: Step = .name) {
        _draft = State(initialValue: initialLimits)
        _step = State(initialValue: step)
    }

    private var profile: ParentProfile { .shared }
    private var cleanName: String { ParentProfile.cleanedName(nameText) }

    var body: some View {
        NavigationStack {
            Group {
                switch step {
                case .name: nameStep
                case .welcome: welcomeStep
                case .personalize: personalizeStep
                }
            }
            .animation(reduce ? .easeOut(duration: 0.15) : .smooth(duration: 0.35), value: step)
            .onChange(of: step) { _, newStep in
                if newStep == .personalize, !editedDraft { draft = model.state.limits }
            }
            .onChange(of: model.state.limits) { _, fresh in
                if !editedDraft { draft = fresh }
            }
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .principal) { StepDots(current: stepIndex, count: 3) }
                ToolbarItem(placement: .topBarTrailing) { WipeEscapeMenu() }
            }
        }
    }

    private var stepIndex: Int {
        switch step { case .name: 0; case .welcome: 1; case .personalize: 2 }
    }

    // MARK: NAME

    private var nameStep: some View {
        StepPage(spacing: 28) {
            ShieldMark(width: 84).sfReveal(0)
            StepHeadline("Hogy szólíthatunk?", "A te neved, nem a gyereké. SOS esetén is ezt látja a család.")
                .sfReveal(1)
            TextField("", text: $nameText, prompt: Text("Pl. Kovács Anna").foregroundStyle(SfPalette.paperMuted.opacity(0.8)))
                .sfDisplay(24, relativeTo: .title2)
                .foregroundStyle(SfPalette.paperInk)
                .tint(SfPalette.terraButton)
                .multilineTextAlignment(.center)
                .textInputAutocapitalization(.words)
                .autocorrectionDisabled()
                .submitLabel(.done)
                .onSubmit { if !cleanName.isEmpty { continueFromName() } }
                .accessibilityLabel("A te neved")
                .sfPaper(padding: 20)
                .sfReveal(2)
        } actions: {
            PrimaryButton(title: "Tovább", symbol: "arrow.right", enabled: !cleanName.isEmpty) { continueFromName() }
        }
        .transition(.opacity)
    }

    private func continueFromName() {
        let clean = ParentProfile.cleanedName(nameText)
        guard !clean.isEmpty else { Haptics.warn(); return }
        profile.saveName(clean)
        step = .welcome
    }

    // MARK: WELCOME

    private var welcomeStep: some View {
        StepPage(spacing: 0) {
            AuraDisc(size: 230, mood: .dawn) { ShieldMark(width: 100) }
            Text("Üdv, \(profile.name)!")
                .sfDisplay(48, relativeTo: .largeTitle, tracking: -0.06)
                .foregroundStyle(SfPalette.ink)
                .multilineTextAlignment(.center)
                .lineLimit(2)
                .minimumScaleFactor(0.6)
                .padding(.top, 84)
                .accessibilityAddTraits(.isHeader)
                .sfSheenOnce(delay: 1.2, tint: SfPalette.sandLight, strength: 0.7)
                .sfReveal(1)
            Text("\(model.childName) telefonját innen irányítod. Nézzük át együtt a korlátokat.")
                .font(.body)
                .foregroundStyle(SfPalette.ink2)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.horizontal, 24)
                .padding(.top, 12)
                .sfReveal(2)
        } actions: {
            PrimaryButton(title: "Tovább", symbol: "arrow.right") { step = .personalize }
        }
        .transition(.opacity)
    }

    // MARK: PERSONALIZE

    private var personalizeStep: some View {
        StepPage(spacing: 18) {
            StepHeadline("Így jó lesz?", "Ezek a mostani korlátok. Később a Beállításokban bármit átállíthatsz.")
                .padding(.bottom, 4)
                .sfReveal(0)

            VStack(spacing: 16) {
                Text("Napi időkeret").font(.subheadline.weight(.semibold)).foregroundStyle(SfPalette.paperSec)
                HStack(spacing: 12) {
                    limitButton("minus", -15, "15 perccel kevesebb")
                    Text(draft.dailyLimitMinutes == 0 ? "Nincs keret" : Fmt.minutes(draft.dailyLimitMinutes))
                        .sfNumeral(54)
                        .foregroundStyle(SfPalette.paperInk)
                        .lineLimit(1).minimumScaleFactor(0.5)
                        .contentTransition(.numericText(value: Double(draft.dailyLimitMinutes)))
                        .animation(reduce ? nil : .snappy, value: draft.dailyLimitMinutes)
                        .frame(maxWidth: .infinity)
                        .accessibilityLabel("Napi időkeret: \(draft.dailyLimitMinutes == 0 ? "nincs keret" : Fmt.minutes(draft.dailyLimitMinutes))")
                    limitButton("plus", 15, "15 perccel több")
                }
                Text("Minden app együtt, a mindig engedélyezettek nélkül.")
                    .font(.footnote).foregroundStyle(SfPalette.paperMuted)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity)
            .sfPaper()
            .sfReveal(1)

            VStack(alignment: .leading, spacing: 14) {
                OnboardingWindowRow(title: "Alvásidő", text: "Csak hívás és a mindig engedélyezett appok",
                                    symbol: "moon.fill",
                                    window: Binding(get: { draft.downtime }, set: { editedDraft = true; draft.downtime = $0 }))
                Divider().overlay(SfPalette.hairline)
                OnboardingWindowRow(title: "Iskolaidő", text: "Hétköznap a kiválasztott apptípusok szünetelnek",
                                    symbol: "graduationcap.fill",
                                    window: Binding(get: { draft.school }, set: { editedDraft = true; draft.school = $0 }))
            }
            .sfCard()
            .sfReveal(2)
        } actions: {
            PrimaryButton(title: "Mentés", symbol: "checkmark") { saveAndFinish() }
            SecondaryButton(title: "Kihagyom, nem változik semmi") { skipAndFinish() }
        }
        .transition(.opacity)
    }

    private func limitButton(_ symbol: String, _ delta: Int, _ label: String) -> some View {
        let next = min(max(draft.dailyLimitMinutes + delta, 0), Limits.maxLimitMinutes)
        return Button {
            Haptics.selection()
            editedDraft = true
            draft.dailyLimitMinutes = next
        } label: {
            Image(systemName: symbol).font(.title3.weight(.semibold)).frame(width: 34, height: 34)
        }
        .buttonStyle(.bordered)
        .buttonBorderShape(.circle)
        .tint(SfPalette.terraButton)
        .buttonRepeatBehavior(.enabled)
        .disabled(next == draft.dailyLimitMinutes)
        .accessibilityLabel(label)
    }

    /// Finishing requires the parent's name: `ParentProfile.markCompleted` refuses while it is
    /// blank (the required-name invariant). On refusal: back to the NAME step, nothing sent.
    @discardableResult
    private func finish() -> Bool {
        guard profile.markCompleted() else {
            model.toast = "A folytatáshoz add meg a neved."
            step = .name
            return false
        }
        return true
    }

    /// Save sends the reviewed limits as `limits_update` (the same action as the Korlátok page).
    private func saveAndFinish() {
        guard finish() else { return }
        model.updateLimits(draft)
    }

    /// Skip preserves the current limits: nothing is sent.
    private func skipAndFinish() {
        _ = finish()
    }
}

/// The confirmed full-wipe escape both gates offer (`AppModel.unpair`), in the corner menu: it is
/// rare, so it is not a line under every step. Nothing is wiped without the confirmation; the
/// family's Keychain data goes only with it.
private struct WipeEscapeMenu: View {
    @Environment(AppModel.self) private var model
    @State private var confirm = false

    var body: some View {
        Menu("Egyebek", systemImage: "ellipsis") {
            Button("Minden adat törlése erről az iPhone-ról…", systemImage: "trash", role: .destructive) { confirm = true }
        }
        .tint(SfPalette.ink)
        .confirmationDialog("Minden adat törlése?", isPresented: $confirm, titleVisibility: .visible) {
            Button("Párosítás bontása és törlés", role: .destructive) { Task { await model.unpair() } }
        } message: {
            Text("A párosítás megszűnik, és minden adat törlődik erről a telefonról és a szerverről, a Keychainben tárolt családi kulcsokkal együtt. Ez nem vonható vissza.")
        }
    }
}

/// Bedtime or school time in the onboarding draft: the switch, and from–to on one line while it is on.
private struct OnboardingWindowRow: View {
    let title: String
    let text: String
    let symbol: String
    @Binding var window: Schedule

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Toggle(isOn: $window.enabled) { RowLabel(title: title, subtitle: text, symbol: symbol) }
            if window.enabled {
                AdaptiveStack(spacing: 8) {
                    time("\(title) kezdete", $window.startMinute)
                    Text("–").foregroundStyle(SfPalette.muted).accessibilityHidden(true)
                    time("\(title) vége", $window.endMinute)
                }
                .padding(.leading, 44)
                .transition(.opacity)
            }
        }
    }

    private func time(_ label: String, _ minute: Binding<Int>) -> some View {
        DatePicker(label, selection: Binding(
            get: { Calendar.current.date(bySettingHour: minute.wrappedValue / 60, minute: minute.wrappedValue % 60, second: 0, of: Date()) ?? Date() },
            set: { d in
                let c = Calendar.current.dateComponents([.hour, .minute], from: d)
                minute.wrappedValue = (c.hour ?? 0) * 60 + (c.minute ?? 0)
            }), displayedComponents: .hourAndMinute)
            .labelsHidden()
            .environment(\.locale, Fmt.hu)
            .tint(SfPalette.terra)
    }
}
