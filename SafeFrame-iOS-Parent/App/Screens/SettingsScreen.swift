import SafeFrameParentKit
import SwiftUI

/// "Beállítások": 4.0.0 — Szabályok first (Korlátok, Védelem, Mindig engedélyezett; they were tabs),
/// then Család (the child, their phone, the children), Ez az iPhone, Kapcsolat és fiók, and the
/// rare/dangerous actions last. The demo controls stay at the top in demo mode.
struct SettingsScreen: View {
    @Environment(AppModel.self) private var model
    @State private var editingName = false
    @State private var name = ""
    @State private var confirmWipe = false
    @State private var confirmRemove = false
    @AppStorage("lock_enabled") private var lockEnabled = true
    @AppStorage("haptics") private var haptics = true

    var body: some View {
        let s = model.state
        let todo = s.childNeedsAttentionCount
        List {
            if model.isDemo {
                Section {
                    AdaptiveStack(spacing: 8) {
                        demoButton("Időkérés", "clock.badge.questionmark", SfPalette.sageLight, spoken: "Időkérés a gyerektől") { model.demoAskForTime() }
                        demoButton("SOS", "sos", SfPalette.negative, spoken: "SOS a gyerektől") { model.demoSOS() }
                        demoButton("Újraindítás", "arrow.counterclockwise", SfPalette.sageLight, spoken: "Bemutató újraindítása") { model.restartDemo() }
                    }
                } header: {
                    SfHeader("Bemutató mód")
                } footer: {
                    SfFooter("Szimulált gyerek telefon: 20 mp után magától időt kér, 50 mp után zaklatást jelez.")
                }
                .sfRows()
            }

            // 4.0.0: the rules that travel to the child's phone, one clear group at the top.
            // (Watched apps stay in the Védelem page's own flow; Korlátok and Védelem were tabs.)
            Section {
                NavigationLink(value: Route.limits) {
                    LabeledContent {
                        Text(s.limits.dailyLimitMinutes == 0 ? "Nincs keret" : Fmt.minutes(s.limits.dailyLimitMinutes))
                            .foregroundStyle(SfPalette.ink2)
                    } label: {
                        RowLabel(title: "Korlátok", subtitle: "Napi keret, alvásidő, iskolaidő", symbol: "hourglass")
                    }
                }
                NavigationLink(value: Route.protection) {
                    LabeledContent {
                        Text(s.protection.enabled ? "Be" : "Ki")
                            .foregroundStyle(s.protection.enabled ? SfPalette.positive : SfPalette.attention)
                    } label: {
                        RowLabel(title: "Védelem", subtitle: "Képernyő, appok, DNS-szűrő",
                                 symbol: "checkmark.shield",
                                 tint: s.protection.enabled ? SfPalette.sageLight : SfPalette.attention)
                    }
                }
                NavigationLink(value: Route.allowedApps) {
                    LabeledContent {
                        Text(s.limits.alwaysAllowed.isEmpty ? "Nincs" : Labels.apps(s.limits.alwaysAllowed.count))
                            .foregroundStyle(SfPalette.ink2)
                    } label: {
                        RowLabel(title: "Mindig engedélyezett",
                                 subtitle: s.childTakesAllowedApps ? nil : "A gyerek appját frissíteni kell hozzá",
                                 symbol: "checkmark.seal")
                    }
                }
            } header: {
                SfHeader("Szabályok")
            }
            .sfRows()

            // 4.0.0: the family — the child, their phone (one clear entrance), the children here.
            Section {
                Button {
                    name = s.childName
                    editingName = true
                } label: {
                    LabeledContent {
                        Text(s.childName.isEmpty ? "Nincs megadva" : s.childName).foregroundStyle(SfPalette.ink2)
                    } label: {
                        RowLabel(title: "A gyerek neve", symbol: "person")
                    }
                }
                NavigationLink(value: Route.childPhone) {
                    LabeledContent {
                        if todo > 0 { Text("\(todo) teendő").foregroundStyle(SfPalette.attention) }
                    } label: {
                        RowLabel(title: "A gyerek telefonja", subtitle: "Billentyűzet, engedélyek",
                                 symbol: "iphone.gen3", tint: todo > 0 ? SfPalette.attention : SfPalette.sageLight)
                    }
                }
                // 4.1.0: the simulated dispatcher, per child (SIMULÁCIÓ – DEMÓ).
                NavigationLink(value: Route.dispatcher) {
                    LabeledContent {
                        Text(s.dispatcherLink == nil ? "Nincs" : "Bevonva")
                            .foregroundStyle(s.dispatcherLink == nil ? SfPalette.ink2 : SfPalette.positive)
                    } label: {
                        RowLabel(title: "Diszpécser (DEMÓ)", subtitle: "Szimuláció az SOS-hez", symbol: "light.beacon.max")
                    }
                }
                if !model.isDemo {
                    let kids = model.children
                    if kids.count > 1 {
                        ForEach(kids) { c in
                            Button { model.select(c.familyId) } label: {
                                HStack {
                                    RowLabel(title: c.name, symbol: "person")
                                    Spacer()
                                    if c.familyId == model.selectedFamilyId {
                                        Image(systemName: "checkmark").fontWeight(.semibold).foregroundStyle(SfPalette.terra)
                                    }
                                }
                            }
                            .accessibilityAddTraits(c.familyId == model.selectedFamilyId ? .isSelected : [])
                        }
                    }
                    Button { model.addingChild = true } label: {
                        RowLabel(title: "Gyerek hozzáadása",
                                 subtitle: model.canAddChild ? "QR-kód és családi PIN, mint az első párosításnál" : "Legfeljebb \(Household.maxChildren) gyerek lehet egy iPhone-on",
                                 symbol: "person.badge.plus")
                    }
                    .disabled(!model.canAddChild)
                }
            } header: {
                SfHeader("Család")
            } footer: {
                if model.children.count > 1 {
                    SfFooter("Minden gyerek külön családban van, a testvérek nem látják egymást. A családi PIN-kód közös.")
                }
            }
            .sfRows()

            Section {
                NavigationLink(value: Route.notifications) {
                    LabeledContent {
                        Text(s.notify.onlyHigh ? "Csak magas kockázat" : s.notify.quietHours ? "Csendes órák" : "Minden").foregroundStyle(SfPalette.ink2)
                    } label: {
                        RowLabel(title: "Értesítések", symbol: "bell.badge")
                    }
                }
                Toggle(isOn: $haptics) { RowLabel(title: "Rezgés", symbol: "iphone.radiowaves.left.and.right") }
                if !model.isDemo {
                    NavigationLink(value: Route.changePin) { RowLabel(title: "Családi PIN-kód módosítása", symbol: "lock") }
                    Toggle(isOn: $lockEnabled) {
                        RowLabel(title: "Zárolás megnyitáskor", subtitle: PinVault.biometryName.map { "\($0)-szel is feloldható" }, symbol: "faceid")
                    }
                }
            } header: {
                SfHeader("Ez az iPhone")
            }
            .sfRows()

            Section {
                NavigationLink(value: Route.connection) {
                    LabeledContent {
                        Text(model.offline ? "Nincs kapcsolat" : s.lastSyncAt > 0 ? Fmt.relative(s.lastSyncAt, now: model.now) : "Még nem")
                            .foregroundStyle(model.offline ? SfPalette.attention : SfPalette.ink2)
                    } label: {
                        RowLabel(title: "Kapcsolat", symbol: "arrow.triangle.2.circlepath", tint: model.offline ? SfPalette.attention : SfPalette.sageLight)
                    }
                }
                NavigationLink(value: Route.pairing) {
                    LabeledContent {
                        Text(model.isDemo ? "Bemutató" : "Összekötve").foregroundStyle(SfPalette.ink2)
                    } label: {
                        RowLabel(title: "Párosítás", symbol: "link")
                    }
                }
                if !model.isDemo, ParentAccount.shared.isConfigured {
                    let account = ParentAccount.shared
                    NavigationLink(value: Route.account) {
                        LabeledContent {
                            Text(!account.signedIn ? "Ki" : account.backupAt > 0 ? "Mentés be" : "Belépve")
                                .foregroundStyle(account.needsNewCode ? SfPalette.attention : SfPalette.ink2)
                        } label: {
                            RowLabel(title: "Fiók és mentés", symbol: "person.crop.circle.badge.checkmark",
                                     tint: account.needsNewCode ? SfPalette.attention : SfPalette.sageLight)
                        }
                    }
                }
            } header: {
                SfHeader("Kapcsolat és fiók")
            }
            .sfRows()

            // 4.0.0: rare and dangerous actions last.
            Section {
                if !model.isDemo, model.children.count > 1 {
                    Button(role: .destructive) { confirmRemove = true } label: {
                        RowLabel(title: "\(model.childName) eltávolítása", symbol: "person.badge.minus", tint: SfPalette.negative, titleColor: SfPalette.negative)
                    }
                }
                Button(role: .destructive) { confirmWipe = true } label: {
                    RowLabel(title: model.isDemo ? "Kilépés a bemutatóból" : "Minden adat törlése",
                             symbol: model.isDemo ? "rectangle.portrait.and.arrow.right" : "trash", tint: SfPalette.negative, titleColor: SfPalette.negative)
                }
            } footer: {
                Text("SafeFrame Szülő \(Self.version)")
                    .font(.footnote).foregroundStyle(SfPalette.muted)
                    .frame(maxWidth: .infinity).padding(.top, 12)
            }
            .sfRows()
        }
        .sfPageBackground()
        .navigationTitle("Beállítások")
        .toolbarTitleDisplayMode(.inlineLarge)
        .childSwitcher(model)
        .alert("A gyerek neve", isPresented: $editingName) {
            TextField("Név", text: $name).textInputAutocapitalization(.words)
            Button("Mentés") { model.setChildName(name) }
            Button("Mégse", role: .cancel) {}
        } message: {
            Text("A gyerek telefonján is ez a név jelenik meg.")
        }
        .confirmationDialog("\(model.childName) eltávolítása?", isPresented: $confirmRemove, titleVisibility: .visible) {
            Button("Eltávolítás", role: .destructive) {
                if let id = model.selectedFamilyId { Task { _ = await model.removeChild(id) } }
            }
        } message: {
            Text("\(model.childName) adatai törlődnek erről az iPhone-ról. Ha nincs más szülő, a gyerek telefonja is kilép a családból, és a védelem a gyerek telefonján újrapárosításig a saját beállításaival fut tovább. A többi gyereket ez nem érinti.")
        }
        .confirmationDialog(model.isDemo ? "Kilépsz a bemutatóból?" : "Minden adat törlése?", isPresented: $confirmWipe, titleVisibility: .visible) {
            Button(model.isDemo ? "Kilépés" : "Párosítás bontása és törlés", role: .destructive) { Task { await model.unpair() } }
        } message: {
            Text(model.isDemo ? "A szimulált adatok eltűnnek." : "A párosítás megszűnik, és minden adat törlődik erről a telefonról és a szerverről. Ez nem vonható vissza.")
        }
    }

    private func demoButton(_ title: String, _ symbol: String, _ tint: Color, spoken: String, action: @escaping () -> Void) -> some View {
        Button { Haptics.tap(); action() } label: {
            VStack(spacing: 6) {
                Image(systemName: symbol).font(.title3.weight(.semibold)).foregroundStyle(tint).frame(height: 24)
                Text(title).font(.footnote.weight(.semibold)).foregroundStyle(SfPalette.ink).lineLimit(1).minimumScaleFactor(0.8)
            }
            .padding(.vertical, 8)
            .frame(maxWidth: .infinity, minHeight: 60)
            .background(SfPalette.raised, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
            .contentShape(.rect)
        }
        .buttonStyle(SfPressStyle())
        .accessibilityLabel(spoken)
    }

    static var version: String {
        let v = Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? ""
        let b = Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? ""
        return b.isEmpty ? v : "\(v) (\(b))"
    }
}

/// Beállítások → Értesítések: what may ring on this iPhone.
struct NotificationsScreen: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        let n = model.state.notify
        List {
            Section {
                Toggle(isOn: Binding(get: { n.quietHours }, set: { v in var x = n; x.quietHours = v; model.setNotify(x) })) {
                    RowLabel(title: "Csendes órák", subtitle: "22:00 és 7:00 között csak a magas kockázatú jelzés szól", symbol: "moon.zzz")
                }
                Toggle(isOn: Binding(get: { n.onlyHigh }, set: { v in var x = n; x.onlyHigh = v; model.setNotify(x) })) {
                    RowLabel(title: "Csak magas kockázat", subtitle: "A többi jelzés csendben a listába kerül", symbol: "exclamationmark.triangle")
                }
            } footer: {
                SfFooter("A magas kockázatú jelzés és az időkérés mindig megérkezik. Ez a beállítás csak ezen az iPhone-on érvényes. Ingyenes Apple ID-vel nincs push: az értesítések nyitott appnál vagy háttérfrissítéskor jönnek.")
            }
            .sfRows()
        }
        .sfPageBackground(quiet: true)
        .navigationTitle("Értesítések")
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// Beállítások → Kapcsolat: when the last sync was, the relay, the outbox, sync now.
struct ConnectionScreen: View {
    @Environment(AppModel.self) private var model
    @State private var syncing = false

    var body: some View {
        let s = model.state
        List {
            Section {
                FactRow(title: "Frissítve", value: s.lastSyncAt > 0 ? Fmt.relative(s.lastSyncAt, now: model.now) : "Még nem", symbol: "clock")
                FactRow(title: "Állapot", value: model.offline ? "A szerver nem érhető el" : "Rendben", symbol: "dot.radiowaves.left.and.right",
                        tint: model.offline ? SfPalette.attention : SfPalette.sageLight,
                        valueColor: model.offline ? SfPalette.attention : SfPalette.ink2)
                if !model.isDemo {
                    FactRow(title: "Szerver", value: RelayService.shared.baseURL?.host ?? "Nincs beállítva", symbol: "server.rack")
                    FactRow(title: "Küldésre vár", value: "\(model.queued)", symbol: "tray.and.arrow.up")
                    FactRow(title: "Eszköz", value: RelayService.shared.identity.map { String($0.deviceId.prefix(8)) } ?? "–", symbol: "number")
                }
            } footer: {
                SfFooter("Nyitott appnál 5 másodpercenként frissül. Az üzenetek végponttól végpontig titkosítva mennek.")
            }
            .sfRows()

            Section {
                Button {
                    Task {
                        syncing = true
                        await model.syncOnce()
                        syncing = false
                    }
                } label: {
                    HStack {
                        RowLabel(title: "Szinkronizálás most", symbol: "arrow.triangle.2.circlepath", tint: SfPalette.terra, titleColor: SfPalette.terra)
                        Spacer()
                        if syncing { ProgressView().controlSize(.small) }
                    }
                }
                .disabled(syncing)
            }
            .sfRows()
        }
        .sfPageBackground(quiet: true)
        .navigationTitle("Kapcsolat")
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// Beállítások → Párosítás: the connection, and unpairing.
struct PairingStatusScreen: View {
    @Environment(AppModel.self) private var model
    @State private var confirm = false

    var body: some View {
        List {
            Section {
                VStack(alignment: .leading, spacing: 10) {
                    HStack(spacing: 12) {
                        Image(systemName: "iphone.gen3").font(.title2)
                        Image(systemName: "lock.fill").font(.footnote).foregroundStyle(SfPalette.terraButton)
                        Image(systemName: "iphone.gen3").font(.title2)
                    }
                    .foregroundStyle(SfPalette.paperInk)
                    .accessibilityHidden(true)
                    Text(model.isDemo ? "Bemutató mód" : "Összekötve").sfDisplay(24, relativeTo: .title2).foregroundStyle(SfPalette.paperInk)
                    Text(model.isDemo ? "\(DemoChild.childName) telefonját az app szimulálja."
                         : "\(model.childName) androidos telefonjával. A kérések, jelzések és beállítások végponttól végpontig titkosítva mennek; a szerver csak titkosított csomagokat lát.")
                        .font(.subheadline).foregroundStyle(SfPalette.paperSec)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .sfPaper()
                .listRowInsets(EdgeInsets())
                .listRowBackground(Color.clear)
            }
            if !model.isDemo {
                Section {
                    Button(role: .destructive) { confirm = true } label: {
                        RowLabel(title: "Párosítás bontása", symbol: "link.badge.plus", tint: SfPalette.negative, titleColor: SfPalette.negative)
                    }
                } footer: {
                    SfFooter("A bontás után ez az iPhone nem kap több adatot, és nem irányíthatja a gyerek telefonját.")
                }
                .sfRows()
            }
        }
        .sfPageBackground(quiet: true)
        .navigationTitle("Párosítás")
        .navigationBarTitleDisplayMode(.inline)
        .confirmationDialog("Bontod a párosítást?", isPresented: $confirm, titleVisibility: .visible) {
            Button("Bontás", role: .destructive) { Task { await model.unpair() } }
        } message: {
            Text("Minden adat törlődik erről a telefonról. Ez nem vonható vissza.")
        }
    }
}

/// Beállítások → PIN-kód módosítása: current PIN, new PIN, again. The new PIN is the family's: it
/// travels to the child's phone as `pin_update`.
struct ChangePinScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    enum Step { case current, new, again }
    @State private var step: Step = .current
    @State private var pin = ""
    @State private var first = ""
    @State private var message: String?
    @State private var errors = 0
    @State private var checking = false

    var body: some View {
        VStack {
            Spacer(minLength: 8)
            PinPad(title: title, entered: $pin, message: message, isError: message != nil, enabled: !checking, errors: errors)
                .id(step)
                .transition(.push(from: .trailing))
            Spacer(minLength: 8)
        }
        .padding(.horizontal, Sf.gutter)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background { NightBackground(quiet: true) }
        .animation(.smooth, value: step)
        .navigationTitle("PIN-kód módosítása")
        // A keypad page: the tab bar would sit right under the bottom row of keys.
        .toolbarVisibility(.hidden, for: .tabBar)
        .navigationBarTitleDisplayMode(.inline)
        .onAppear { if !PinVault.isSet { step = .new } }
        .onChange(of: pin) { _, p in
            guard p.count == PinPad.length, !checking else { if !p.isEmpty { message = nil }; return }
            next(p)
        }
    }

    private var title: String {
        switch step {
        case .current: "Add meg a mostani PIN-kódot"
        case .new: "Új családi PIN-kód"
        case .again: "Írd be még egyszer"
        }
    }

    private func next(_ p: String) {
        pin = ""
        switch step {
        case .current:
            checking = true
            Task {
                defer { checking = false }
                switch await PinVault.check(p) {
                case .ok, .noPin: step = .new; message = nil
                case .wrong: message = "Hibás PIN-kód"; errors += 1; Haptics.warn()
                case .locked(let s): message = "Túl sok próbálkozás. Próbáld újra \(s) mp múlva."; errors += 1; Haptics.warn()
                case .unavailable: message = "A kulcstartó nem érhető el. Próbáld újra."; errors += 1; Haptics.warn()
                }
            }
        case .new:
            first = p
            message = nil
            step = .again
        case .again:
            if p == first {
                Task {
                    await model.changePin(p)
                    dismiss()
                }
            } else {
                message = "A két kód nem egyezik. Kezdd újra."
                first = ""
                errors += 1
                step = .new
                Haptics.warn()
            }
        }
    }
}
