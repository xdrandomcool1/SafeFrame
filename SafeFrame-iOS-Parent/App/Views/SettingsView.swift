import SafeFrameParentKit
import SwiftUI

struct SettingsView: View {
    @Environment(AppModel.self) private var model
    @State private var name = ""
    @State private var changingPin = false
    @State private var confirmUnpair = false
    @AppStorage("lock_enabled") private var lockEnabled = true

    var body: some View {
        let s = model.state
        NavigationStack {
            Form {
                if model.isDemo {
                    Section {
                        Button("Időkérés küldése a gyerektől", systemImage: "hand.raised") { model.demoAskForTime() }
                        Button("SOS a gyerektől", systemImage: "sos") { model.demoSOS() }
                        Button("Bemutató újraindítása", systemImage: "arrow.counterclockwise") { model.restartDemo() }
                        Button("Kilépés a bemutatóból", systemImage: "rectangle.portrait.and.arrow.right", role: .destructive) { model.exitDemo() }
                    } header: {
                        SectionTitle(text: "Bemutató mód", systemImage: "theatermask.and.paintbrush")
                    } footer: {
                        Text("A szimulált gyerek telefon ugyanazokat az üzeneteket küldi és fogadja, mint egy valódi androidos SafeFrame. 20 másodperc után kér időt, 50 után jelez egy zaklatást.")
                    }
                }

                Section("Gyerek") {
                    TextField("Név", text: $name)
                        .onSubmit { model.setChildName(name) }
                        .submitLabel(.done)
                    if let v = s.child.versionName { LabeledContent("SafeFrame a telefonján", value: v) }
                    if s.child.lastSeenAt > 0 { LabeledContent("Utolsó jelentkezés", value: Fmt.relative(s.child.lastSeenAt)) }
                }

                Section {
                    Toggle("Csendes órák (22:00–07:00)", isOn: Binding(get: { s.notify.quietHours }, set: { var n = s.notify; n.quietHours = $0; model.setNotify(n) }))
                    Toggle("Csak a súlyos jelzések", isOn: Binding(get: { s.notify.onlyHigh }, set: { var n = s.notify; n.onlyHigh = $0; model.setNotify(n) }))
                } header: {
                    Text("Értesítések")
                } footer: {
                    Text("Az SOS és a súlyos jelzések mindig szólnak. Az iPhone akkor kap értesítést, amikor az app nyitva van, vagy amikor az iOS a háttérben frissíteni engedi.")
                }

                if !model.isDemo {
                    Section {
                        Toggle("Zárolás megnyitáskor", isOn: $lockEnabled)
                        Button("PIN-kód módosítása", systemImage: "key") { changingPin = true }
                    } header: {
                        Text("Biztonság")
                    } footer: {
                        Text("Ugyanaz a családi PIN, mint a gyerek telefonján. \(PinVault.biometryName.map { "\($0)-szel is feloldható." } ?? "")")
                    }
                }

                Section("Kapcsolat") {
                    LabeledContent("Frissítve", value: s.lastSyncAt > 0 ? Fmt.relative(s.lastSyncAt) : "még nem")
                    if !model.isDemo {
                        LabeledContent("Szerver", value: RelayService.shared.baseURL?.host ?? "nincs beállítva")
                        LabeledContent("Küldésre vár", value: "\(model.queued)")
                        LabeledContent("Eszköz", value: String(RelayService.shared.identity.deviceId.prefix(8)))
                    }
                    Button("Szinkronizálás most", systemImage: "arrow.triangle.2.circlepath") { Task { await model.syncOnce() } }
                }

                Section {
                    Button(model.isDemo ? "Kilépés a bemutatóból" : "Párosítás bontása", role: .destructive) { confirmUnpair = true }
                } footer: {
                    Text("A párosítás bontása után ez az iPhone nem kap több adatot, és nem irányíthatja \(model.childName) telefonját.")
                }

                Section {
                    LabeledContent("Verzió", value: Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "")
                } footer: {
                    Text("SafeFrame Szülő · végponttól végpontig titkosítva (X25519, Ed25519, ChaCha20-Poly1305).")
                }
            }
            .navigationTitle("Beállítások")
            .onAppear { name = s.childName }
            .onChange(of: s.childName) { _, n in name = n }
            .sheet(isPresented: $changingPin) { ChangePinSheet() }
            .confirmationDialog("Biztosan?", isPresented: $confirmUnpair, titleVisibility: .visible) {
                Button(model.isDemo ? "Kilépés" : "Párosítás bontása", role: .destructive) { Task { await model.unpair() } }
            }
        }
    }
}

private struct ChangePinSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    enum Step { case current, new, repeatNew }
    @State private var step: Step = .current
    @State private var pin = ""
    @State private var first = ""
    @State private var message: String?

    var body: some View {
        NavigationStack {
            VStack(spacing: 24) {
                Text(title).font(.title2.bold())
                PinDots(count: pin.count)
                Text(message ?? "4–8 számjegy").font(.subheadline).foregroundStyle(message == nil ? Color.secondary : Brand.danger)
                PinPad(pin: $pin, maxLength: 8, onSubmit: next)
            }
            .padding()
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Mégse") { dismiss() } } }
            .onAppear { if !PinVault.isSet { step = .new } }
        }
    }

    private var title: String {
        switch step {
        case .current: "Jelenlegi PIN"
        case .new: "Új PIN"
        case .repeatNew: "Új PIN még egyszer"
        }
    }

    private func next() {
        switch step {
        case .current:
            let entered = pin
            pin = ""
            Task {
                switch await PinVault.check(entered) {
                case .ok, .noPin: step = .new; message = nil
                case .wrong: message = "Hibás PIN"
                case .locked(let s): message = "Várj \(s) mp-et"
                }
            }
        case .new:
            first = pin
            pin = ""
            step = .repeatNew
        case .repeatNew:
            if pin == first {
                let p = pin
                Task { await model.changePin(p); dismiss() }
            } else {
                message = "A két PIN nem egyezik"
                pin = ""; first = ""
                step = .new
            }
        }
    }
}
