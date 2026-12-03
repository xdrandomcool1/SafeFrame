import SafeFrameParentKit
import SwiftUI

/// "Beállítások" (Android SettingsScreen, parent role): name, this phone, pairing, notifications,
/// vibration, connection, PIN, privacy, version — plus the demo controls in demo mode.
struct SettingsScreen: View {
    @Environment(AppModel.self) private var model
    @State private var page: SubPage?
    @State private var editingName = false
    @State private var name = ""
    @State private var confirmWipe = false
    @AppStorage("lock_enabled") private var lockEnabled = true
    @AppStorage("haptics") private var haptics = true

    enum SubPage { case pairing, pin, childPhone }

    var body: some View {
        switch page {
        case .pairing: PairingStatusScreen { page = nil }
        case .pin: ChangePinScreen { page = nil }
        case .childPhone: ChildPhoneScreen { page = nil }
        case nil: main
        }
    }

    private var main: some View {
        let s = model.state
        return Page(title: "Beállítások") {
            if model.isDemo {
                InsetGroup(header: "Bemutató mód",
                           footer: "A szimulált gyerek telefon ugyanazokat az üzeneteket küldi és fogadja, mint egy valódi androidos SafeFrame. 20 mp után időt kér, 50 mp után zaklatást jelez.") {
                    GroupRow("Időkérés a gyerektől", glyph: .sf(.clock), action: { model.demoAskForTime() })
                    RowDivider()
                    GroupRow("SOS a gyerektől", glyph: .sf(.phone), action: { model.demoSOS() })
                    RowDivider()
                    GroupRow("Bemutató újraindítása", glyph: .symbol("arrow.counterclockwise"), action: { model.restartDemo() })
                    RowDivider()
                    GroupRow("Kilépés a bemutatóból", glyph: .symbol("rectangle.portrait.and.arrow.right"),
                             iconTint: SfPalette.negative, titleColor: SfPalette.negative, action: { model.exitDemo() })
                }
            }

            InsetGroup {
                GroupRow("A gyerek neve", glyph: .symbol("pencil"), value: s.childName.isEmpty ? "—" : s.childName, showChevron: true,
                         action: { name = s.childName; editingName = true })
                RowDivider()
                GroupRow("Ez a telefon", glyph: .symbol("lightbulb"), value: "Szülő telefonja")
            }

            InsetGroup(footer: "Amit eddig a gyerek telefonján, a szülői módban kellett állítani, innen megy, titkosítva.") {
                let todo = s.childNeedsAttentionCount
                GroupRow("A gyerek telefonja", subtitle: todo > 0 ? "\(todo) dolog vár beállításra a gyerek telefonján" : "Billentyűzet, rezgés, hibakeresés, engedélyek",
                         glyph: .sf(.phone), iconTint: todo > 0 ? SfPalette.attention : nil, showChevron: true, action: { page = .childPhone })
            }

            InsetGroup {
                GroupRow("Párosítás", subtitle: model.isDemo ? "Bemutató mód" : "Összekötve, titkosítva", glyph: .sf(.phone),
                         showChevron: true, action: { page = .pairing })
            }

            InsetGroup(header: "Értesítések",
                       footer: "A magas kockázatú jelzés csendes órákban is mindig megérkezik. A többi csendben a listába kerül. Ez a beállítás ezen a telefonon érvényes.") {
                ToggleRow(title: "Csendes órák", subtitle: "22:00 és 07:00 között csak a magas kockázatú jelzés szól",
                          glyph: .symbol("moon.zzz"), isOn: s.notify.quietHours) { v in var n = s.notify; n.quietHours = v; model.setNotify(n) }
                RowDivider()
                ToggleRow(title: "Csak magas kockázat", subtitle: "Csak a magas kockázatú jelzésekről kapsz értesítést",
                          glyph: .symbol("bell.badge"), isOn: s.notify.onlyHigh) { v in var n = s.notify; n.onlyHigh = v; model.setNotify(n) }
            }

            InsetGroup {
                ToggleRow(title: "Rezgés", subtitle: "Rövid, halk rezgés gombnyomásra és válaszra", glyph: .symbol("iphone.radiowaves.left.and.right"),
                          isOn: haptics) { haptics = $0 }
            }

            InsetGroup(header: "Kapcsolat") {
                HealthLine(label: "Frissítve", value: s.lastSyncAt > 0 ? Fmt.relative(s.lastSyncAt) : "még nem")
                if !model.isDemo {
                    RowDivider(inset: false)
                    HealthLine(label: "Szerver", value: RelayService.shared.baseURL?.host ?? "nincs beállítva")
                    RowDivider(inset: false)
                    HealthLine(label: "Küldésre vár", value: "\(model.queued)")
                    RowDivider(inset: false)
                    HealthLine(label: "Eszköz", value: String(RelayService.shared.identity.deviceId.prefix(8)))
                }
                RowDivider(inset: false)
                GroupRow("Szinkronizálás most", glyph: .symbol("arrow.triangle.2.circlepath"), action: { Task { await model.syncOnce() } })
            }

            if !model.isDemo {
                InsetGroup(header: "Szülői hozzáférés", footer: "5 hibás próbálkozás után a PIN egy időre zárolódik.") {
                    GroupRow("PIN-kód módosítása", glyph: .symbol("lock"), showChevron: true, action: { page = .pin })
                    RowDivider()
                    ToggleRow(title: "Zárolás megnyitáskor", subtitle: PinVault.biometryName.map { "\($0)-szel is feloldható" },
                              glyph: .symbol("faceid"), isOn: lockEnabled) { lockEnabled = $0 }
                }
            }

            InsetGroup(header: "Adatvédelem") {
                GroupRow(model.isDemo ? "Kilépés a bemutatóból" : "Minden adat törlése", glyph: .symbol("trash"),
                         iconTint: SfPalette.negative, titleColor: SfPalette.negative, action: { confirmWipe = true })
            }

            Text("SafeFrame Szülő \(Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "") (iOS)")
                .font(SfFont.bodySmall).foregroundStyle(SfPalette.ink2)
                .frame(maxWidth: .infinity).padding(.top, 4)
        }
        .onAppear { if UserDefaults.standard.string(forKey: "sfPage") == "child" { page = .childPhone } } // CI screenshots: `-sfPage child`
        .alert("A gyerek neve", isPresented: $editingName) {
            TextField("Név", text: $name)
            Button("Mentés") { model.setChildName(name) }
            Button("Mégse", role: .cancel) {}
        }
        .alert(model.isDemo ? "Kilépsz a bemutatóból?" : "Minden adat törlése?", isPresented: $confirmWipe) {
            Button(model.isDemo ? "Kilépés" : "Törlés", role: .destructive) { Task { await model.unpair() } }
            Button("Mégse", role: .cancel) {}
        } message: {
            Text(model.isDemo ? "A szimulált adatok eltűnnek." : "A párosítás megszűnik, és minden adat törlődik erről a telefonról. Ez nem vonható vissza.")
        }
    }
}

/// Settings → Párosítás: the connection, and unpairing.
private struct PairingStatusScreen: View {
    @Environment(AppModel.self) private var model
    let onBack: () -> Void
    @State private var confirm = false

    var body: some View {
        Page(title: "Párosítás", subtitle: "A kérések, jelzések és beállítások végponttól végpontig titkosítva mennek a két telefon között.",
             backLabel: "Beállítások", onBack: onBack) {
            SurfaceCard {
                IconTile(glyph: .sf(.phone), size: 40, iconSize: 20)
                Spacer().frame(height: 16)
                Text(model.isDemo ? "Bemutató mód" : "Összekötve").font(SfFont.headlineSmall).foregroundStyle(SfPalette.ink)
                Spacer().frame(height: 8)
                Text(model.isDemo ? "\(DemoChild.childName) telefonját az app szimulálja." : "\(model.childName) androidos telefonjával. A szerver csak titkosított csomagokat lát.")
                    .font(SfFont.bodyMedium).foregroundStyle(SfPalette.ink2)
            }
            Spacer().frame(height: Sf.groupGap)
            InsetGroup(footer: "A bontás után ez az iPhone nem kap több adatot, és nem irányíthatja a gyerek telefonját.") {
                GroupRow("Párosítás bontása", glyph: .symbol("link.badge.plus"), iconTint: SfPalette.negative, titleColor: SfPalette.negative,
                         action: { confirm = true })
            }
        }
        .alert("Bontod a párosítást?", isPresented: $confirm) {
            Button("Bontás", role: .destructive) { Task { await model.unpair() } }
            Button("Mégse", role: .cancel) {}
        }
    }
}

/// Settings → PIN-kód módosítása: current PIN, new PIN, again (Android ChangePinScreen).
private struct ChangePinScreen: View {
    @Environment(AppModel.self) private var model
    let onBack: () -> Void
    enum Step { case current, new, again }
    @State private var step: Step = .current
    @State private var pin = ""
    @State private var first = ""
    @State private var message: String?

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Button(action: onBack) {
                    HStack(spacing: 2) {
                        Image(systemName: "chevron.left").font(.system(size: 17, weight: .medium))
                        Text("Beállítások").font(SfFont.bodyLarge)
                    }
                    .foregroundStyle(SfPalette.ink)
                    .frame(minHeight: Sf.minTouch)
                }
                .buttonStyle(.plain)
                Spacer()
            }
            .padding(.horizontal, Sf.gutter)
            Text("PIN-kód módosítása").font(SfFont.headlineSmall).foregroundStyle(SfPalette.ink).padding(.top, 24)
            Spacer()
            PinPad(title: title, entered: $pin, message: message, isError: message != nil)
            Spacer().frame(height: 24)
        }
        .onAppear { if !PinVault.isSet { step = .new } }
        .onChange(of: pin) { _, p in
            guard p.count == PinPad.length else { if !p.isEmpty { message = nil }; return }
            next(p)
        }
    }

    private var title: String {
        switch step {
        case .current: "Add meg a PIN-kódot"
        case .new: "Új PIN-kód"
        case .again: "Írd be még egyszer"
        }
    }

    private func next(_ p: String) {
        pin = ""
        switch step {
        case .current:
            Task {
                switch await PinVault.check(p) {
                case .ok, .noPin: step = .new; message = nil
                case .wrong: message = "Hibás PIN-kód"; Haptics.warn()
                case .locked(let s): message = "Túl sok próbálkozás. Próbáld újra \(s) mp múlva."; Haptics.warn()
                }
            }
        case .new:
            first = p
            step = .again
        case .again:
            if p == first {
                Task { await model.changePin(p); onBack() }
            } else {
                message = "A két kód nem egyezik. Próbáld újra."
                first = ""
                step = .new
                Haptics.warn()
            }
        }
    }
}
