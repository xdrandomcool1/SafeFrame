import SafeFrameParentKit
import SwiftUI

/// First start: the arch with the shield standing in it, the wordmark, what the app does, then pair
/// or try the demo. The two actions stay pinned above the home indicator.
struct WelcomeScreen: View {
    @Environment(AppModel.self) private var model
    @State private var pairing = false
    @State private var restoring = false
    @State private var relayText = ""
    @State private var relayError = false

    private var needsRelay: Bool { !RelayService.shared.isConfigured }

    var body: some View {
        ScrollView {
            VStack(spacing: 0) {
                WelcomeHero()
                VStack(alignment: .leading, spacing: 18) {
                    feature(0, "clock.badge.checkmark", "Időkérések egy koppintással", "Mehet, +15 perc vagy Most nem, akár az értesítésből.")
                    feature(1, "checkmark.shield", "AI képernyővédelem", "Mely appokat nézze és milyen gyakran. Kép nem hagyja el a gyerek telefonját.")
                    feature(2, "map", "Térkép", "Az utolsó helye a térképen, és szólunk, ha megérkezik vagy elindul.")
                    feature(3, "iphone.gen3", "A gyerek telefonja innen", "Korlátok, billentyűzet, engedélyek állapota.")
                    feature(4, "lock", "Végponttól végpontig titkosítva", "A szerver csak titkosított csomagokat lát.")
                }
                .sfCard(padding: 20)
                .sfReveal(4)
                .padding(.horizontal, Sf.gutter)

                if needsRelay {
                    VStack(alignment: .leading, spacing: 8) {
                        SfHeader("A SafeFrame szerver címe")
                        TextField("", text: $relayText, prompt: Text(verbatim: "https://api.pelda.hu").foregroundStyle(SfPalette.muted))
                            .font(SfFont.mono(15))
                            .foregroundStyle(SfPalette.ink)
                            .textInputAutocapitalization(.never)
                            .keyboardType(.URL)
                            .autocorrectionDisabled()
                            .submitLabel(.done)
                            .padding(.horizontal, 16)
                            .frame(minHeight: 50)
                            .background(SfPalette.row, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
                            .overlay {
                                RoundedRectangle(cornerRadius: 16, style: .continuous)
                                    .strokeBorder(relayError ? SfPalette.negative : SfPalette.hairline, lineWidth: 1)
                            }
                        Text(relayError ? "Ez nem érvényes cím. Például: https://api.pelda.hu" : "Ugyanaz a cím, amit a gyerek telefonja használ.")
                            .font(.footnote).foregroundStyle(relayError ? SfPalette.negative : SfPalette.muted)
                    }
                    .padding(.horizontal, Sf.gutter + 4)
                    .padding(.top, 24)
                }
            }
            .padding(.bottom, 24)
            .frame(maxWidth: 560)
            .frame(maxWidth: .infinity)
        }
        .scrollIndicators(.hidden)
        .scrollDismissesKeyboard(.interactively)
        .sfPageBackground()
        .overlay(alignment: .top) { StatusBarScrim() }
        // A bar, not an inset: the scroll view gets the system's edge effect under the buttons, and
        // the forest fade behind them keeps the list from running through them (1.4.0 screenshot 00).
        .safeAreaBar(edge: .bottom, spacing: 0) {
            VStack(spacing: 10) {
                PrimaryButton(title: "Párosítás QR-kóddal", symbol: "qrcode.viewfinder") {
                    if needsRelay {
                        relayError = !RelayService.shared.setCustomURL(relayText)
                        if relayError { Haptics.warn(); return }
                    }
                    pairing = true
                }
                SecondaryButton(title: "Kipróbálom bemutató módban", symbol: "play") { model.startDemo() }
                // 1.5.0: only when the build has a Google client id (docs/OPERATIONS_AND_DEPLOY_GUIDE.md).
                if ParentAccount.shared.isConfigured {
                    Button("Visszaállítás Google-fiókból") {
                        if needsRelay {
                            relayError = !RelayService.shared.setCustomURL(relayText)
                            if relayError { Haptics.warn(); return }
                        }
                        restoring = true
                    }
                    .font(.subheadline.weight(.medium))
                    .foregroundStyle(SfPalette.ink2)
                    .padding(.top, 2)
                }
            }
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
        .fullScreenCover(isPresented: $pairing) { PairingView() }
        .sheet(isPresented: $restoring) { RestoreView() }
        .onChange(of: model.pendingInvite) { _, invite in if invite != nil { pairing = true } }
        .onAppear { if UserDefaults.standard.string(forKey: "sfPage") == "pairing" { pairing = true } } // screenshots
    }

    private func feature(_ index: Int, _ symbol: String, _ title: String, _ text: String) -> some View {
        HStack(alignment: .top, spacing: 14) {
            RowIcon(symbol: symbol, tint: SfPalette.terra, fill: SfPalette.terra.opacity(0.14))
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.body.weight(.semibold)).foregroundStyle(SfPalette.ink)
                Text(text).font(.subheadline).foregroundStyle(SfPalette.ink2).fixedSize(horizontal: false, vertical: true)
            }
        }
        .accessibilityElement(children: .combine)
        .sfReveal(5 + index)
    }
}

/// The site's hero, for the iPhone: the sandstone arch, the shield standing in its opening, the
/// Anton wordmark under it and the lede.
private struct WelcomeHero: View {
    var body: some View {
        VStack(spacing: 0) {
            ArchStage(height: 300) { opening in
                ShieldMark(width: opening * 0.74)
                    .padding(.bottom, 18)
            }
            .padding(.top, 8)
            Text(verbatim: "SAFEFRAME")
                .sfNumeral(58)
                .tracking(1.5)
                .foregroundStyle(SfPalette.ink)
                .lineLimit(1).minimumScaleFactor(0.5)
                .padding(.top, 26)
                .accessibilityLabel("SafeFrame Szülő")
                .accessibilityAddTraits(.isHeader)
                .sfSheenOnce(delay: 1.6, tint: SfPalette.sandLight, strength: 0.9)
                .sfReveal(1)
            HStack(spacing: 8) {
                Capsule().fill(SfPalette.terra).frame(width: 18, height: 2)
                Text("Szülő iPhone-ra").font(.subheadline.weight(.semibold)).foregroundStyle(SfPalette.sand)
            }
            .accessibilityHidden(true)
            .sfReveal(2)
            Text("A gyerek androidos telefonján futó SafeFrame-et irányítod innen: időkeret, kérések, védelem, hely.")
                .font(.body).foregroundStyle(SfPalette.ink2)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.horizontal, 32)
                .padding(.top, 14)
                .padding(.bottom, 26)
                .sfReveal(3)
        }
    }
}

/// The welcome page has no navigation bar, so nothing gives it a scroll edge effect under the status
/// bar and the Dynamic Island: this forest fade does (1.4.0 screenshot 01).
private struct StatusBarScrim: View {
    var body: some View {
        GeometryReader { g in
            let top = g.safeAreaInsets.top
            LinearGradient(stops: [.init(color: SfPalette.forest, location: 0),
                                   .init(color: SfPalette.forest.opacity(0.92), location: 0.55),
                                   .init(color: SfPalette.forest.opacity(0), location: 1)],
                           startPoint: .top, endPoint: .bottom)
                .frame(height: top + 22)
        }
        // Ignoring the top safe area puts the reader's origin at the screen edge and makes it report
        // the status bar's height as its inset.
        .ignoresSafeArea(edges: .top)
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

/// The SafeFrame shield on sand, with the black plate across it (the protection's signature).
struct ShieldMark: View {
    var width: CGFloat = 80
    @Environment(\.accessibilityReduceMotion) private var reduce
    @State private var shown = false
    @State private var plated = false

    var body: some View {
        let still = reduce || MotionPolicy.shared.lowPower
        ZStack {
            ShieldShape()
                .fill(LinearGradient(colors: [SfPalette.cream, SfPalette.sand], startPoint: .top, endPoint: .bottom))
                .shadow(color: SfPalette.sandLight.opacity(0.35), radius: 18)
            RoundedRectangle(cornerRadius: width * 0.04)
                .fill(SfPalette.plate)
                .frame(width: width * 0.46, height: width * 0.28)
                .offset(y: -width * 0.04)
                .scaleEffect(x: still || plated ? 1 : 0.001, anchor: .leading)
        }
        .frame(width: width, height: width * 704 / 624)
        .scaleEffect(still || shown ? 1 : 0.9, anchor: .bottom)
        .opacity(still || shown ? 1 : 0)
        .onAppear {
            guard !still, !shown else { return }
            withAnimation(SfEase.outExpo(1.0).delay(0.45)) { shown = true }
            withAnimation(SfEase.outExpo(0.8).delay(1.15)) { plated = true }
        }
        .accessibilityHidden(true)
    }
}
