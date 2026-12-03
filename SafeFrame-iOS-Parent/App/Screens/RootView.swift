import SafeFrameParentKit
import SwiftUI

/// Android `AppRoot` for the parent role: the curtain behind everything, the page with its edge
/// fade, and the floating pill tab bar (Ma, Hol van?, Korlátok, Megállapodás, Beállítások).
struct RootView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        @Bindable var model = model
        ZStack {
            CurtainBackground()
            switch model.phase {
            case .welcome: WelcomeScreen().transition(.opacity)
            case .ready: TabbedApp().transition(.opacity)
            }
            if model.locked {
                UnlockScreen().transition(.opacity).zIndex(1)
            }
        }
        .overlay(alignment: .top) { Toast(text: $model.toast) }
        .animation(.smooth, value: model.phase)
        .animation(.smooth, value: model.locked)
        .tint(SfPalette.primary)
        .preferredColorScheme(.dark)
    }
}

enum AppTab: Int, CaseIterable {
    case today, location, limits, agreement, settings

    var label: String {
        switch self {
        case .today: "Ma"
        case .location: "Hol van?"
        case .limits: "Korlátok"
        case .agreement: "Megállapodás"
        case .settings: "Beállítások"
        }
    }

    var glyph: Glyph {
        switch self {
        case .today: .sf(.sun)
        case .location: .sf(.pin)
        case .limits: .sf(.hourglass)
        case .agreement: .sf(.doc)
        case .settings: .sf(.gear)
        }
    }
}

struct TabbedApp: View {
    @Environment(AppModel.self) private var model
    @State private var selected = AppTab.today.rawValue

    var body: some View {
        let unread = selected != AppTab.today.rawValue && model.state.unreadSignals() > 0
        VStack(spacing: 0) {
            Group {
                switch AppTab(rawValue: selected) ?? .today {
                case .today: TodayScreen()
                case .location: LocationScreen()
                case .limits: LimitsScreen()
                case .agreement: AgreementScreen()
                case .settings: SettingsScreen()
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .sfEdgeFade(top: 20, bottom: 24)
            TabBar(items: AppTab.allCases.map { TabBar.Item(label: $0.label, glyph: $0.glyph, badge: unread && $0 == .today) },
                   selected: $selected)
        }
        .onAppear(perform: applyLaunchTab)
        .onChange(of: model.openRequestId) { _, id in if id != nil { selected = AppTab.today.rawValue } }
    }

    /// Screenshots on CI: `-sfTab limits` opens that tab.
    private func applyLaunchTab() {
        guard let name = UserDefaults.standard.string(forKey: "sfTab") else { return }
        let map: [String: AppTab] = ["today": .today, "location": .location, "limits": .limits, "agreement": .agreement, "settings": .settings]
        if let t = map[name] { selected = t.rawValue }
    }
}

/// One-line message after an action, a white pill under the status bar.
struct Toast: View {
    @Binding var text: String?

    var body: some View {
        Group {
            if let text {
                Text(text)
                    .font(SfFont.labelLarge)
                    .foregroundStyle(SfPalette.onButton)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 18).padding(.vertical, 12)
                    .background(SfPalette.button, in: Capsule())
                    .shadow(color: .black.opacity(0.3), radius: 12, y: 4)
                    .padding(.horizontal, 24)
                    .padding(.top, 8)
                    .transition(.move(edge: .top).combined(with: .opacity))
                    .task(id: text) {
                        try? await Task.sleep(nanoseconds: 2_600_000_000)
                        withAnimation { self.text = nil }
                    }
            }
        }
        .animation(.spring(duration: 0.35), value: text)
    }
}

/// Android `ParentUnlockScreen`: "Szülői mód", the keypad, Face ID as a shortcut on the iPhone.
struct UnlockScreen: View {
    @Environment(AppModel.self) private var model
    @State private var pin = ""
    @State private var message: String?
    @State private var lockedFor = 0

    var body: some View {
        ZStack {
            CurtainBackground()
            VStack(spacing: 0) {
                Spacer().frame(height: 48)
                Text("Szülői mód").font(SfFont.headlineSmall).foregroundStyle(SfPalette.ink)
                    .frame(maxWidth: .infinity).accessibilityAddTraits(.isHeader)
                Spacer()
                PinPad(title: "Add meg a PIN-kódot", entered: $pin,
                       message: lockedFor > 0 ? "Túl sok próbálkozás. Próbáld újra \(lockedFor) mp múlva." : message,
                       isError: lockedFor > 0 || message != nil, enabled: lockedFor == 0)
                Spacer().frame(height: 8)
                VStack(spacing: 4) {
                    if let bio = PinVault.biometryName {
                        SecondaryButton(title: "Feloldás \(bio)-szel") { Task { await biometry() } }
                    }
                }
                .padding(.horizontal, Sf.gutter)
                .padding(.vertical, 12)
            }
        }
        .task { await biometry() }
        .task(id: lockedFor) {
            guard lockedFor > 0 else { return }
            try? await Task.sleep(nanoseconds: 1_000_000_000)
            lockedFor -= 1
        }
        .onChange(of: pin) { _, p in
            if p.count == PinPad.length { check(p) } else if !p.isEmpty { message = nil }
        }
    }

    private func biometry() async {
        if await PinVault.unlockWithBiometrics() { model.locked = false }
    }

    private func check(_ p: String) {
        Task {
            switch await PinVault.check(p) {
            case .ok, .noPin: model.locked = false
            case .wrong: message = "Hibás PIN-kód"; Haptics.warn()
            case .locked(let s): lockedFor = s; Haptics.warn()
            }
            pin = ""
        }
    }
}

/// Android `PinPad`: title, four dots, message, 3×4 keys (72 pt circles on the navy card colour).
struct PinPad: View {
    static let length = 4
    let title: String
    @Binding var entered: String
    var message: String?
    var isError = false
    var enabled = true

    var body: some View {
        VStack(spacing: 0) {
            Text(title).font(SfFont.titleMedium).foregroundStyle(SfPalette.ink).multilineTextAlignment(.center)
            Spacer().frame(height: 20)
            HStack(spacing: 18) {
                ForEach(0..<Self.length, id: \.self) { i in
                    let filled = i < entered.count
                    Circle()
                        .fill(filled ? SfPalette.ink : SfPalette.card)
                        .overlay { Circle().strokeBorder(SfPalette.ink.opacity(filled ? 1 : 0.35), lineWidth: 1.5) }
                        .frame(width: 14, height: 14)
                }
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("\(entered.count) / \(Self.length) számjegy")
            Spacer().frame(height: 14)
            Text(message ?? " ")
                .font(SfFont.bodySmall)
                .foregroundStyle(isError ? SfPalette.negative : SfPalette.ink2)
                .multilineTextAlignment(.center)
                .padding(.horizontal, 24)
            Spacer().frame(height: 18)
            ForEach([["1", "2", "3"], ["4", "5", "6"], ["7", "8", "9"], ["", "0", "<"]], id: \.self) { row in
                HStack(spacing: 24) {
                    ForEach(row, id: \.self) { key in keyView(key) }
                }
                .padding(.vertical, 7)
            }
        }
        .frame(maxWidth: .infinity)
    }

    @ViewBuilder private func keyView(_ key: String) -> some View {
        switch key {
        case "": Color.clear.frame(width: 72, height: 72)
        case "<":
            Button {
                Haptics.tap()
                if !entered.isEmpty { entered.removeLast() }
            } label: {
                Image(systemName: "delete.backward").font(.system(size: 22)).foregroundStyle(SfPalette.ink)
                    .frame(width: 72, height: 72).contentShape(Circle())
            }
            .buttonStyle(.plain)
            .disabled(!enabled || entered.isEmpty)
            .accessibilityLabel("Törlés")
        default:
            Button {
                guard entered.count < Self.length else { return }
                Haptics.tap()
                entered.append(key)
            } label: {
                Text(key).font(.system(size: 28)).foregroundStyle(SfPalette.ink)
                    .frame(width: 72, height: 72)
                    .background(SfPalette.card, in: Circle())
            }
            .buttonStyle(.plain)
            .disabled(!enabled)
        }
    }
}

/// First start: what this app is, then pair or start the demo. Burner style like Android's onboarding.
struct WelcomeScreen: View {
    @Environment(AppModel.self) private var model
    @State private var pairing = false
    @State private var relayText = ""
    @State private var relayError = false

    private var needsRelay: Bool { !RelayService.shared.isConfigured }

    var body: some View {
        VStack(spacing: 0) {
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    WelcomeHero()
                    Spacer().frame(height: 8)
                    InsetGroup(header: "Mit tud?") {
                        GroupRow("Időkérések egy koppintással", subtitle: "Mehet, +15 perc vagy Most nem, akár az értesítésből", glyph: .sf(.clock))
                        RowDivider()
                        GroupRow("AI képernyővédelem", subtitle: "Mely appokat nézze és milyen gyakran", leading: { PlateMark() })
                        RowDivider()
                        GroupRow("Hol van?", subtitle: "A gyerek utolsó helye, érkezés és indulás", glyph: .sf(.pin))
                        RowDivider()
                        GroupRow("A gyerek telefonja innen", subtitle: "Engedélyek állapota, engedélyezett appok, billentyűzet", glyph: .sf(.phone))
                        RowDivider()
                        GroupRow("Végponttól végpontig titkosítva", subtitle: "A szerver csak titkosított csomagokat lát", glyph: .symbol("lock"))
                    }
                    if needsRelay {
                        InsetGroup(header: "A SafeFrame szerver címe", footer: "Ugyanaz a cím, amit a gyerek telefonja használ.") {
                            TextField("", text: $relayText, prompt: Text("https://api.pelda.hu").foregroundStyle(SfPalette.muted))
                                .font(SfFont.mono(14, .regular))
                                .foregroundStyle(SfPalette.ink)
                                .textInputAutocapitalization(.never)
                                .keyboardType(.URL)
                                .autocorrectionDisabled()
                                .padding(Sf.rowPadding)
                                .frame(minHeight: Sf.rowHeight)
                            if relayError {
                                RowDivider(inset: false)
                                GroupRow("Ez nem érvényes cím.", titleColor: SfPalette.negative)
                            }
                        }
                    }
                }
                .padding(.horizontal, Sf.gutter)
                .padding(.bottom, 24)
                .frame(maxWidth: 640)
                .frame(maxWidth: .infinity)
            }
            .scrollIndicators(.hidden)
            VStack(spacing: 12) {
                PrimaryButton(title: "QR-kód beolvasása", glyph: .symbol("qrcode.viewfinder")) {
                    if needsRelay {
                        relayError = !RelayService.shared.setCustomURL(relayText)
                        if relayError { return }
                    }
                    pairing = true
                }
                CapsuleButton(title: "Bemutató mód", glyph: .symbol("play"), height: 52, fullWidth: true) { model.startDemo() }
            }
            .padding(.horizontal, Sf.gutter)
            .padding(.vertical, 12)
        }
        .fullScreenCover(isPresented: $pairing) { PairingView() }
        .onChange(of: model.pendingInvite) { _, invite in if invite != nil { pairing = true } }
        .task { await Notifier.requestPermission() }
    }
}

/// The welcome hero: the arch with the Anton wordmark standing in it, the eyebrow and the lede.
private struct WelcomeHero: View {
    var body: some View {
        VStack(spacing: 0) {
            ArchStage(height: 300) {
                VStack(spacing: 6) {
                    Text("SAFEFRAME")
                        .font(SfFont.numeral(64))
                        .tracking(1)
                        .foregroundStyle(SfPalette.ink)
                        .shadow(color: .black.opacity(0.45), radius: 16, y: 6)
                        .lineLimit(1).minimumScaleFactor(0.6)
                        .accessibilityAddTraits(.isHeader)
                        .accessibilityLabel("SafeFrame")
                    Eyebrow(text: "Szülő", color: SfPalette.sand)
                }
            }
            Text("Szülői app iPhone-ra. A gyerek androidos telefonján futó SafeFrame-et irányítod innen, végponttól végpontig titkosítva.")
                .font(SfFont.inter(16)).lineSpacing(4)
                .foregroundStyle(SfPalette.ink2)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity)
                .padding(.horizontal, 8)
                .sfEntrance(2)
            Spacer().frame(height: 22)
        }
    }
}
