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
        ScrollView {
            VStack(spacing: 0) {
                ArchStage(height: 220) { opening in
                    ShieldMark(width: opening * 0.74)
                        .padding(.bottom, 14)
                }
                .padding(.top, 8)

                VStack(alignment: .leading, spacing: 12) {
                    SfHeader("Szülői fiók")
                    Text("Ezt az appot a szülő használja; a gyerek telefonján az androidos SafeFrame fut. A folytatáshoz lépj be a Google-fiókoddal.")
                        .font(.body)
                        .foregroundStyle(SfPalette.ink2)
                        .fixedSize(horizontal: false, vertical: true)
                    Text("A belépés a szülői fiókot azonosítja; a család titkosító kulcsai ezen az iPhone-on maradnak. Az SOS és a háttérszinkron ezalatt is tovább fut.")
                        .font(.footnote)
                        .foregroundStyle(SfPalette.muted)
                        .fixedSize(horizontal: false, vertical: true)
                    if !configured {
                        Label {
                            Text("Ebben a buildben nincs beállítva a Google-belépés (üres Google client ID), ezért a belépés most nem működik – a kapu viszont zárva marad, csendben senki nem jut át. Szólj a készítőnek a GOOGLE_IOS_CLIENT_ID beállításáról.")
                                .font(.footnote)
                                .fixedSize(horizontal: false, vertical: true)
                        } icon: {
                            Image(systemName: "exclamationmark.triangle.fill")
                        }
                        .foregroundStyle(SfPalette.attention)
                    }
                    if busy {
                        HStack(spacing: 10) {
                            ProgressView().controlSize(.small)
                            Text("Egy pillanat…").font(.subheadline).foregroundStyle(SfPalette.ink2)
                        }
                    }
                    if let error {
                        Text(error)
                            .font(.footnote)
                            .foregroundStyle(SfPalette.attention)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
                .sfCard(padding: 20)
                .sfReveal(2)
                .padding(.horizontal, Sf.gutter)
                .padding(.top, 24)
            }
            .padding(.bottom, 24)
            .frame(maxWidth: 560)
            .frame(maxWidth: .infinity)
        }
        .scrollIndicators(.hidden)
        .sfPageBackground()
        .onboardingBar {
            PrimaryButton(title: "Belépés Google-lel", symbol: "person.crop.circle",
                          enabled: configured && !busy) { signIn() }
            SecondaryButton(title: "Kipróbálom bemutató módban", symbol: "play") { model.startDemo() }
            WipeEscapeButton()
        }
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

    init(initialLimits: Limits) {
        _draft = State(initialValue: initialLimits)
    }

    private var profile: ParentProfile { .shared }
    private var cleanName: String { ParentProfile.cleanedName(nameText) }

    var body: some View {
        Group {
            switch step {
            case .name: nameStep
            case .welcome: welcomeStep
            case .personalize: personalizeStep
            }
        }
        .animation(reduce ? .easeOut(duration: 0.15) : .smooth(duration: 0.35), value: step)
    }

    // MARK: NAME

    private var nameStep: some View {
        ScrollView {
            VStack(spacing: 20) {
                ShieldMark(width: 74)
                    .padding(.top, 36)
                    .sfReveal(0)

                VStack(alignment: .leading, spacing: 12) {
                    SfHeader("A te neved")
                    Text("Hogy szólíthatunk? Ez a név jelenik meg a személyes köszöntésben, és ez lesz a te neved az SOS-üzenetekben is. A gyerek nevét nem itt adod meg – azt később a Beállításokban állíthatod be.")
                        .font(.subheadline)
                        .foregroundStyle(SfPalette.ink2)
                        .fixedSize(horizontal: false, vertical: true)
                    TextField("", text: $nameText, prompt: Text("Pl. Kovács Anna").foregroundStyle(SfPalette.muted))
                        .font(.body)
                        .foregroundStyle(SfPalette.ink)
                        .textInputAutocapitalization(.words)
                        .autocorrectionDisabled()
                        .submitLabel(.done)
                        .onSubmit { if !cleanName.isEmpty { continueFromName() } }
                        .accessibilityLabel("A te neved")
                        .padding(.horizontal, 16)
                        .frame(minHeight: 50)
                        .background(SfPalette.row, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                        .overlay {
                            RoundedRectangle(cornerRadius: 16, style: .continuous)
                                .strokeBorder(SfPalette.hairline, lineWidth: 1)
                        }
                }
                .sfCard(padding: 20)
                .sfReveal(1)
                .padding(.horizontal, Sf.gutter)
            }
            .padding(.bottom, 24)
            .frame(maxWidth: 560)
            .frame(maxWidth: .infinity)
        }
        .scrollIndicators(.hidden)
        .scrollDismissesKeyboard(.interactively)
        .sfPageBackground()
        .onboardingBar {
            PrimaryButton(title: "Tovább", symbol: "arrow.right", enabled: !cleanName.isEmpty) { continueFromName() }
            WipeEscapeButton()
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
        ScrollView {
            VStack(spacing: 0) {
                ArchStage(height: 260) { opening in
                    ShieldMark(width: opening * 0.74)
                        .padding(.bottom, 16)
                }
                .padding(.top, 8)
                Text("Üdv, \(profile.name)!")
                    .sfNumeral(40)
                    .tracking(0.5)
                    .foregroundStyle(SfPalette.ink)
                    .multilineTextAlignment(.center)
                    .lineLimit(2)
                    .minimumScaleFactor(0.6)
                    .padding(.horizontal, 32)
                    .padding(.top, 24)
                    .accessibilityAddTraits(.isHeader)
                    .sfSheenOnce(delay: 1.2, tint: SfPalette.sandLight, strength: 0.7)
                    .sfReveal(1)
                HStack(spacing: 8) {
                    Capsule().fill(SfPalette.terra).frame(width: 18, height: 2)
                    Text("A te SafeFrame Szülő iPhone-od").font(.subheadline.weight(.semibold)).foregroundStyle(SfPalette.sand)
                }
                .accessibilityHidden(true)
                .sfReveal(2)
                Text("\(model.childName) telefonját innen irányítod: időkeret, időkérések, védelem, hely. Először nézzük át a korlátokat – utána bármikor átállíthatod őket a Beállításokban.")
                    .font(.body)
                    .foregroundStyle(SfPalette.ink2)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.horizontal, 32)
                    .padding(.top, 14)
                    .padding(.bottom, 26)
                    .sfReveal(3)
            }
            .frame(maxWidth: 560)
            .frame(maxWidth: .infinity)
        }
        .scrollIndicators(.hidden)
        .sfPageBackground()
        .onboardingBar {
            PrimaryButton(title: "Tovább", symbol: "arrow.right") { step = .personalize }
            WipeEscapeButton()
        }
        .transition(.opacity)
    }

    // MARK: PERSONALIZE

    private var personalizeStep: some View {
        ScrollView {
            VStack(spacing: 16) {
                VStack(alignment: .leading, spacing: 6) {
                    SfHeader("Korlátok áttekintése")
                    Text("Ezek a mostani beállítások. Átnézheted és mentheted, vagy kihagyhatod – kihagyáskor minden marad a régiben. Később a Beállítások → Korlátok alatt bármit átállíthatsz.")
                        .font(.footnote)
                        .foregroundStyle(SfPalette.muted)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .padding(.horizontal, Sf.gutter + 4)
                .padding(.top, 8)
                .sfReveal(0)

                VStack(alignment: .leading, spacing: 12) {
                    SfHeader("Napi időkeret")
                    Stepper(value: $draft.dailyLimitMinutes, in: 0...Limits.maxLimitMinutes, step: 15) {
                        HStack(spacing: 10) {
                            RowIcon(symbol: "hourglass")
                            Text("Napi keret").foregroundStyle(SfPalette.ink)
                            Spacer()
                            Text(draft.dailyLimitMinutes == 0 ? "Nincs keret" : Fmt.minutes(draft.dailyLimitMinutes))
                                .font(.subheadline.weight(.semibold))
                                .foregroundStyle(SfPalette.ink2)
                                .contentTransition(.numericText(value: Double(draft.dailyLimitMinutes)))
                                .animation(.snappy, value: draft.dailyLimitMinutes)
                        }
                    }
                    .tint(SfPalette.terra)
                    FlowLayout(spacing: 8, lineSpacing: 8) {
                        ForEach([60, 90, 120, 180], id: \.self) { m in
                            Chip(title: Fmt.minutes(m), selected: draft.dailyLimitMinutes == m) {
                                draft.dailyLimitMinutes = m
                            }
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .buttonStyle(.borderless)
                    Text("Az összes app együtt, a mindig engedélyezettek nélkül. 0 = nincs keret.")
                        .font(.footnote)
                        .foregroundStyle(SfPalette.muted)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .sfCard(padding: 18)
                .sfReveal(1)
                .padding(.horizontal, Sf.gutter)

                VStack(alignment: .leading, spacing: 12) {
                    SfHeader("Alvásidő")
                    Toggle(isOn: $draft.downtime.enabled) {
                        RowLabel(title: "Alvásidő", symbol: "moon")
                    }
                    .tint(SfPalette.terra)
                    if draft.downtime.enabled {
                        OnboardingTimeRow(title: "Kezdete", minute: $draft.downtime.startMinute)
                        OnboardingTimeRow(title: "Vége", minute: $draft.downtime.endMinute)
                    }
                    Text("Ilyenkor csak a mindig engedélyezett appok és a telefonhívás mennek.")
                        .font(.footnote)
                        .foregroundStyle(SfPalette.muted)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .sfCard(padding: 18)
                .sfReveal(2)
                .padding(.horizontal, Sf.gutter)

                VStack(alignment: .leading, spacing: 12) {
                    SfHeader("Iskolaidő")
                    Toggle(isOn: $draft.school.enabled) {
                        RowLabel(title: "Iskolaidő hétköznap", symbol: "graduationcap")
                    }
                    .tint(SfPalette.terra)
                    if draft.school.enabled {
                        OnboardingTimeRow(title: "Kezdete", minute: $draft.school.startMinute)
                        OnboardingTimeRow(title: "Vége", minute: $draft.school.endMinute)
                    }
                    Text("Hétfőtől péntekig ebben a sávban szünetelnek a kiválasztott apptípusok; a részletek később a Korlátok oldalon állíthatók.")
                        .font(.footnote)
                        .foregroundStyle(SfPalette.muted)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .sfCard(padding: 18)
                .sfReveal(3)
                .padding(.horizontal, Sf.gutter)
            }
            .padding(.bottom, 24)
            .frame(maxWidth: 560)
            .frame(maxWidth: .infinity)
        }
        .scrollIndicators(.hidden)
        .sfPageBackground()
        .onboardingBar {
            PrimaryButton(title: "Mentés", symbol: "checkmark") { saveAndFinish() }
            SecondaryButton(title: "Kihagyom, marad minden a régiben") { skipAndFinish() }
            WipeEscapeButton()
        }
        .transition(.opacity)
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

/// The confirmed full-wipe escape both gates offer (`AppModel.unpair`). Nothing is wiped without
/// the confirmation; the family's Keychain data goes only with it.
private struct WipeEscapeButton: View {
    @Environment(AppModel.self) private var model
    @State private var confirm = false

    var body: some View {
        Button("Minden adat törlése erről az iPhone-ról…") { confirm = true }
            .font(.footnote)
            .foregroundStyle(SfPalette.muted)
            .confirmationDialog("Minden adat törlése?", isPresented: $confirm, titleVisibility: .visible) {
                Button("Párosítás bontása és törlés", role: .destructive) { Task { await model.unpair() } }
            } message: {
                Text("A párosítás megszűnik, és minden adat törlődik erről a telefonról és a szerverről, a Keychainben tárolt családi kulcsokkal együtt. Ez nem vonható vissza.")
            }
    }
}

/// A time of day (minute of day) with the native compact picker, editing the onboarding draft.
private struct OnboardingTimeRow: View {
    let title: String
    @Binding var minute: Int

    var body: some View {
        DatePicker(selection: Binding(
            get: { Calendar.current.date(bySettingHour: minute / 60, minute: minute % 60, second: 0, of: Date()) ?? Date() },
            set: { d in
                let c = Calendar.current.dateComponents([.hour, .minute], from: d)
                minute = (c.hour ?? 0) * 60 + (c.minute ?? 0)
            }), displayedComponents: .hourAndMinute) {
            Text(title).foregroundStyle(SfPalette.ink)
        }
        .environment(\.locale, Fmt.hu)
        .tint(SfPalette.terra)
    }
}

/// The pinned bottom action bar of the onboarding pages, with the same forest fade as the
/// WelcomeScreen's bar.
private extension View {
    func onboardingBar<Content: View>(@ViewBuilder _ content: () -> Content) -> some View {
        safeAreaBar(edge: .bottom, spacing: 0) {
            VStack(spacing: 10) { content() }
                .environment(\.sfButtonSurface, .bar)
                .padding(.horizontal, Sf.gutter + 4)
                .padding(.top, 20)
                .padding(.bottom, 8)
                .frame(maxWidth: 560)
                .frame(maxWidth: .infinity)
                .background {
                    LinearGradient(stops: [.init(color: SfPalette.page.opacity(0), location: 0),
                                           .init(color: SfPalette.page.opacity(0.88), location: 0.35),
                                           .init(color: SfPalette.page, location: 1)],
                                   startPoint: .top, endPoint: .bottom)
                        .ignoresSafeArea(edges: .bottom)
                        .allowsHitTesting(false)
                }
        }
    }
}
