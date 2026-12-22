import SafeFrameParentKit
import SwiftUI

/// First start: the eclipse with the shield standing in it, the wordmark over its foot, what the app does in three
/// words, then pair or try the demo. The two actions stay pinned above the home indicator.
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
                HStack(alignment: .top, spacing: 8) {
                    feature("hourglass", "Időkeret")
                    feature("checkmark.shield.fill", "Képvédelem")
                    feature("location.fill", "Hely és SOS")
                }
                .padding(.horizontal, Sf.gutter)
                .sfReveal(4)
                Label("Kép nem hagyja el a gyerek telefonját", systemImage: "lock.fill")
                    .font(.footnote.weight(.medium)).foregroundStyle(SfPalette.muted)
                    .padding(.top, 22)
                    .sfReveal(5)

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
                            .background(SfPalette.raised, in: RoundedRectangle(cornerRadius: 20, style: .continuous))
                            .overlay {
                                RoundedRectangle(cornerRadius: 20, style: .continuous)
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
        .defaultScrollAnchor(.center, for: .alignment)
        .scrollIndicators(.hidden)
        .scrollDismissesKeyboard(.interactively)
        .sfPageBackground()
        .modifier(StatusBarScrim())
        .sfActionBar {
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
        .fullScreenCover(isPresented: $pairing) { PairingView() }
        .sheet(isPresented: $restoring) { RestoreView() }
        .onChange(of: model.pendingInvite) { _, invite in if invite != nil { pairing = true } }
        .onAppear { if UserDefaults.standard.string(forKey: "sfPage") == "pairing" { pairing = true } } // screenshots
    }

    private func feature(_ symbol: String, _ title: String) -> some View {
        VStack(spacing: 10) {
            Image(systemName: symbol)
                .font(.title3.weight(.semibold))
                .foregroundStyle(SfPalette.amber)
                .frame(width: 54, height: 54)
                .background(SfPalette.page.opacity(0.55), in: Circle())
                .sfRim(Circle(), strength: 1.4)
                .accessibilityHidden(true)
            Text(title).font(.subheadline.weight(.semibold)).foregroundStyle(SfPalette.ink)
                .multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity)
        .accessibilityElement(children: .combine)
    }
}

/// The site's last picture, for the iPhone: the eclipse, the shield standing in it, the Anton wordmark
/// across its foot and the lede.
private struct WelcomeHero: View {
    var body: some View {
        VStack(spacing: 0) {
            AuraDisc(size: 224, mood: .dawn) {
                ShieldMark(width: 84).padding(.bottom, 26)
            }
            .padding(.top, 56)
            Text(verbatim: "SAFEFRAME")
                .sfNumeral(92)
                .foregroundStyle(Color(hex: 0xFFF4E2))
                .lineLimit(1).minimumScaleFactor(0.5)
                .padding(.horizontal, Sf.gutter)
                .padding(.top, -74)
                .accessibilityLabel("SafeFrame Szülő")
                .accessibilityAddTraits(.isHeader)
                .sfSheenOnce(delay: 1.6, tint: SfPalette.sandLight, strength: 0.9)
                .sfReveal(1)
            Text("Szülő iPhone-ra").sfDisplay(24, relativeTo: .title2).foregroundStyle(SfPalette.ink)
                .padding(.top, 2)
                .accessibilityHidden(true)
                .sfReveal(2)
            Text("Innen irányítod a SafeFrame-et a gyerek androidos telefonján.")
                .font(.body).foregroundStyle(SfPalette.ink)
                .multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.horizontal, 32)
                .padding(.top, 8)
                .padding(.bottom, 24)
                .sfReveal(3)
        }
    }
}

/// The welcome page has no navigation bar, so nothing gives it a scroll edge effect under the status
/// bar and the Dynamic Island: this fade does (1.4.0 screenshot 01), once the page has scrolled.
private struct StatusBarScrim: ViewModifier {
    @State private var scrolled = false

    func body(content: Content) -> some View {
        content
            .onScrollGeometryChange(for: Bool.self) { $0.contentOffset.y + $0.contentInsets.top > 6 } action: { _, now in scrolled = now }
            .overlay(alignment: .top) {
                Color.clear.frame(height: 0)
                    .background(alignment: .bottom) {
                        LinearGradient(colors: [SfPalette.page, SfPalette.page.opacity(0.85), SfPalette.page.opacity(0)],
                                       startPoint: .top, endPoint: .bottom)
                            .frame(height: 100).offset(y: 22)
                    }
                    .opacity(scrolled ? 1 : 0)
                    .animation(.easeOut(duration: 0.2), value: scrolled)
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
            }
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
