import SafeFrameParentKit
import SwiftUI

/// First screen: what the app is, then pair with the child's Android phone or start the demo.
struct WelcomeView: View {
    @Environment(AppModel.self) private var model
    @State private var pairing = false
    @State private var relayText = ""
    @State private var relayError = false

    private var needsRelay: Bool { !RelayService.shared.isConfigured }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 28) {
                    VStack(alignment: .leading, spacing: 12) {
                        Image(systemName: "checkmark.shield.fill")
                            .font(.system(size: 56))
                            .foregroundStyle(Brand.accent)
                            .accessibilityHidden(true)
                        Text("SafeFrame Szülő")
                            .font(.largeTitle.bold())
                        Text("A gyerek androidos telefonján futó SafeFrame irányítása erről az iPhone-ról.")
                            .font(.title3)
                            .foregroundStyle(.secondary)
                    }

                    VStack(alignment: .leading, spacing: 18) {
                        Feature(icon: "hand.raised", title: "Időkérések egy koppintással", text: "Mehet, +15 perc vagy Most nem – akár az értesítésből.")
                        Feature(icon: "eye.slash", title: "AI képernyővédelem", text: "Te döntöd el, mely appokat figyelje és milyen gyakran.")
                        Feature(icon: "location", title: "Hol van?", text: "A gyerek utolsó helye térképen, érkezés és indulás jelzéssel.")
                        Feature(icon: "lock.shield", title: "Végponttól végpontig titkosítva", text: "A szerver csak titkosított csomagokat lát. A gyerek képernyőjéről soha nem jön kép.")
                    }

                    if needsRelay {
                        Card {
                            SectionTitle(text: "A SafeFrame szerver címe", systemImage: "server.rack")
                            Text("Ez a build nem tartalmaz szervercímet. Ugyanazt add meg, amit a gyerek telefonja használ.")
                                .font(.footnote).foregroundStyle(.secondary)
                            TextField("https://api.pelda.hu", text: $relayText)
                                .textInputAutocapitalization(.never)
                                .keyboardType(.URL)
                                .autocorrectionDisabled()
                                .padding(12)
                                .background(Color(.tertiarySystemFill), in: .rect(cornerRadius: 12, style: .continuous))
                            if relayError { Text("Ez nem érvényes cím.").font(.footnote).foregroundStyle(Brand.danger) }
                        }
                    }
                }
                .padding(24)
            }
            .safeAreaBar(edge: .bottom) {
                VStack(spacing: 12) {
                    Button {
                        if needsRelay {
                            relayError = !RelayService.shared.setCustomURL(relayText)
                            if relayError { return }
                        }
                        pairing = true
                    } label: {
                        Label("Párosítás a gyerek telefonjával", systemImage: "qrcode.viewfinder")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.glassProminent)
                    .controlSize(.large)

                    Button {
                        model.startDemo()
                    } label: {
                        Label("Bemutató mód", systemImage: "play.rectangle")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.glass)
                    .controlSize(.large)
                }
                .padding(.horizontal, 24)
                .padding(.bottom, 8)
            }
            .fullScreenCover(isPresented: $pairing) {
                PairingView()
            }
            .onChange(of: model.pendingInvite) { _, invite in if invite != nil { pairing = true } }
            .task { await Notifier.requestPermission() }
        }
    }
}

private struct Feature: View {
    let icon: String
    let title: String
    let text: String

    var body: some View {
        HStack(alignment: .top, spacing: 14) {
            Image(systemName: icon)
                .font(.title3)
                .foregroundStyle(Brand.accent)
                .frame(width: 32)
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.headline)
                Text(text).font(.subheadline).foregroundStyle(.secondary)
            }
        }
        .accessibilityElement(children: .combine)
    }
}
