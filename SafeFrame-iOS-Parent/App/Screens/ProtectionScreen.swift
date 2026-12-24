import SafeFrameParentKit
import SwiftUI

/// "Védelem" (its own tab since 1.4.0; it was two levels down under Korlátok): the AI screen
/// protection on the child's phone, how often it looks, in which apps, and the family DNS filter.
/// Every change goes out as `protection_update` at once and shows whether the child's phone applied it.
struct ProtectionScreen: View {
    @Environment(AppModel.self) private var model

    private func change(_ f: (inout ScreenProtection) -> Void) {
        var p = model.state.protection
        f(&p)
        guard p != model.state.protection else { return }
        model.updateProtection(p)
    }

    var body: some View {
        let s = model.state
        let p = s.protection
        List {
            Section {
                ProtectionHero(state: s, name: model.childName)
                    .listRowInsets(EdgeInsets())
                    .listRowBackground(Color.clear)
                    .sfReveal(0)
            }

            ApplyStatusSection(area: .protection)

            Section {
                Toggle(isOn: Binding(get: { p.enabled }, set: { on in
                    if on, model.state.protectionPauseActive {
                        model.resumeAllProtection()
                    } else {
                        change { $0.enabled = on }
                    }
                })) {
                    RowLabel(title: "AI képernyővédelem", subtitle: "A felnőtt tartalmat fekete négyzet takarja, más appok felett is.",
                             symbol: "checkmark.shield")
                }
            } footer: {
                SfFooter("Az Android a gyerek telefonján egyszer engedélyt kér a képernyő elemzéséhez, újraindítás után újra. Ha a védelem leáll, jelzést kapsz.")
            }
            .sfRows()

            if p.enabled {
                Section {
                    // One row that opens a menu; the four choices as open rows made the page twice as long.
                    Picker(selection: Binding(get: { p.frequency }, set: { f in change { $0.frequency = f } })) {
                        ForEach(ScanFrequency.allCases, id: \.self) { f in
                            VStack {
                                Text(Labels.frequency(f).title)
                                Text(Labels.frequency(f).sub)
                            }
                            .tag(f)
                        }
                    } label: {
                        RowLabel(title: "Milyen gyakran", symbol: "timer")
                    } currentValueLabel: {
                        Text(Labels.frequency(p.frequency).title)
                    }
                    .pickerStyle(.menu)
                    .tint(SfPalette.ink2)
                    Toggle(isOn: Binding(get: { p.allApps }, set: { on in change { $0.allApps = on } })) {
                        RowLabel(title: "Minden app", subtitle: "A SafeFrame saját képernyőit kivéve", symbol: "square.grid.2x2")
                    }
                    if !p.allApps {
                        NavigationLink(value: Route.watchedApps) {
                            LabeledContent {
                                Text(p.watchedApps.isEmpty ? "Egy sem" : Labels.apps(p.watchedApps.count))
                                    .foregroundStyle(p.watchedApps.isEmpty ? SfPalette.attention : SfPalette.ink2)
                            } label: {
                                RowLabel(title: "Kiválasztott appok", symbol: "checklist")
                            }
                        }
                    }
                } header: {
                    SfHeader("Mikor és hol nézze?")
                } footer: {
                    SfFooter(p.allApps ? "\(Labels.frequency(p.frequency).sub) néz. Ritkább ellenőrzésnél kevesebb akku fogy, de az új képet lassabban takarja el."
                             : p.watchedApps.isEmpty ? "Egy app sincs kiválasztva, így a védelem sehol nem néz. Jelölj be legalább egyet."
                             : "Amelyik app nincs kiválasztva, abban az AI semmit nem néz.")
                }
                .sfRows()
            }

            Section {
                Picker(selection: Binding(get: { FamilyDns(rawValue: p.familyDns) ?? .off }, set: { d in change { $0.familyDns = d.rawValue } })) {
                    ForEach(FamilyDns.allCases, id: \.self) { d in
                        VStack {
                            Text(Labels.dns(d).title)
                            Text(Labels.dns(d).sub)
                        }
                        .tag(d)
                    }
                } label: {
                    RowLabel(title: "Szűrő", symbol: "network")
                } currentValueLabel: {
                    Text(Labels.dns(FamilyDns(rawValue: p.familyDns) ?? .off).title)
                }
                .pickerStyle(.menu)
                .tint(SfPalette.ink2)
            } header: {
                SfHeader("Családi DNS-szűrő")
            } footer: {
                SfFooter("\(Labels.dns(FamilyDns(rawValue: p.familyDns) ?? .off).sub). Weboldalak szűrése a gyerek telefonján, az AI-védelemtől függetlenül. Az Android ott egyszer engedélyt kér hozzá.")
            }
            .sfRows()

            Section {
                let c = s.child
                FactRow(title: "Utolsó jelentés", value: c.lastSeenAt > 0 ? Fmt.relative(c.lastSeenAt, now: model.now) : "Nincs adat", symbol: "dot.radiowaves.left.and.right")
                FactRow(title: "Ma eltakart", value: c.coveredToday.map { "\($0) alkalommal" } ?? "Nincs adat", symbol: "eye.slash")
                FactRow(title: "Akku", value: c.batteryPct.map { c.charging == true ? "\($0)% · töltőn" : "\($0)%" } ?? "Nincs adat", symbol: "battery.75percent")
                FactRow(title: "SafeFrame a gyerek telefonján", value: c.versionName ?? "Nincs adat", symbol: "iphone.gen3")
            } header: {
                SfHeader("A gyerek telefonja jelentette")
            }
            .sfRows()
        }
        .sfPageBackground()
        .navigationTitle("Védelem")
        .childSwitcher(model)
        .refreshable { await model.syncOnce() }
    }
}

/// The preview phone with the plate sweeping over a picture, and the protection's state in words.
private struct ProtectionHero: View {
    let state: ParentState
    let name: String

    var body: some View {
        let p = state.protection
        let running = p.enabled && state.childProtectionRunning == true
        let (title, color): (String, Color) = {
            if !p.enabled { return ("Ki van kapcsolva", SfPalette.muted) }
            switch state.childProtectionRunning {
            case true?: return ("Fut", SfPalette.positive)
            case false?: return ("Engedélyre vár", SfPalette.attention)
            case nil: return ("Még nincs válasz", SfPalette.muted)
            }
        }()
        AdaptiveStack(spacing: 18) {
            // A list row clips to its card, so here the light stands around the phone inside it.
            ProtectionPreview(width: 112, covered: p.enabled)
                .sfAura(running ? .ember : .ash, radius: 24, spread: 34)
            VStack(alignment: .leading, spacing: 8) {
                Text("\(name) telefonján").font(.subheadline).foregroundStyle(SfPalette.ink2)
                HStack(spacing: 8) {
                    StatusDot(color: color, size: 10)
                    Text(title).sfDisplay(32, relativeTo: .title1).foregroundStyle(SfPalette.ink)
                        .contentTransition(.opacity)
                }
                Text(!p.enabled ? "Kapcsold be, és válaszd ki, mely appokat és milyen gyakran nézze."
                     : running ? "A modell a telefonon fut. Kép soha nem hagyja el a telefont."
                     : state.childProtectionRunning == false ? "\(name) telefonján egyszer engedélyezni kell a képernyő elemzését."
                     : "Amint a gyerek telefonja jelentkezik, itt látszik, hogy fut-e.")
                    .font(.footnote).foregroundStyle(SfPalette.ink2)
                    .fixedSize(horizontal: false, vertical: true)
                if p.enabled && state.childUsageAccess == false {
                    Text("Nincs használati hozzáférés, ezért a kiválasztott appok helyett mindet nézi.")
                        .font(.footnote.weight(.medium)).foregroundStyle(SfPalette.attention)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            Spacer(minLength: 0)
        }
        .sfCard(padding: 20)
        .clipShape(RoundedRectangle(cornerRadius: Sf.cardRadius, style: .continuous))
        .accessibilityElement(children: .combine)
    }
}

/// Védelem → "Kiválasztott appok": the child's own app list, searchable.
struct WatchedAppsScreen: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        AppPickerList(
            title: "Kiválasztott appok",
            footer: "Amelyik app nincs kiválasztva, abban az AI semmit nem néz. A gyerek telefonjáról csak az appok neve jön át.",
            selected: model.state.protection.watchedApps
        ) { pkg, on in
            var p = model.state.protection
            if on { p.watchedApps.insert(pkg) } else { p.watchedApps.remove(pkg) }
            model.updateProtection(p)
        }
        .navigationBarTitleDisplayMode(.inline)
    }
}

/// The child's app list with a check per app, searchable, refreshable from the child's phone.
struct AppPickerList: View {
    @Environment(AppModel.self) private var model
    let title: String
    let footer: String
    let selected: Set<String>
    let toggle: (String, Bool) -> Void
    @State private var query = ""

    var body: some View {
        let apps = model.state.childApps
        let q = query.trimmingCharacters(in: .whitespaces).lowercased()
        let shown = apps.filter { q.isEmpty || $0.label.lowercased().contains(q) }
            .sorted { (selected.contains($0.packageName) ? 0 : 1, $0.label.lowercased()) < (selected.contains($1.packageName) ? 0 : 1, $1.label.lowercased()) }
        List {
            Section {
                if apps.isEmpty {
                    ContentUnavailableView {
                        Label("Még nincs applista", systemImage: "square.grid.3x3")
                    } description: {
                        Text("A gyerek telefonja a következő szinkronnál küldi el.")
                    } actions: {
                        Button("Kérés most") { model.requestAppList() }.buttonStyle(.bordered).tint(SfPalette.sand)
                    }
                    .foregroundStyle(SfPalette.ink2)
                } else if shown.isEmpty {
                    ContentUnavailableView.search(text: query)
                }
                ForEach(shown) { app in
                    let on = selected.contains(app.packageName)
                    Button {
                        Haptics.selection()
                        toggle(app.packageName, !on)
                    } label: {
                        HStack {
                            Text(app.label).foregroundStyle(SfPalette.ink)
                            Spacer()
                            Image(systemName: on ? "checkmark.circle.fill" : "circle")
                                .font(.title3)
                                .foregroundStyle(on ? SfPalette.terra : SfPalette.muted)
                                .contentTransition(.symbolEffect(.replace))
                        }
                        .contentShape(.rect)
                    }
                    .accessibilityAddTraits(on ? .isSelected : [])
                }
            } footer: {
                SfFooter(footer)
            }
            .sfRows()
        }
        .sfPageBackground(quiet: true)
        .navigationTitle(title)
        .searchable(text: $query, placement: .navigationBarDrawer(displayMode: .automatic), prompt: "Keresés az appok között")
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button("Lista frissítése", systemImage: "arrow.clockwise") { model.requestAppList() }
            }
        }
        .refreshable { model.requestAppList(); await model.syncOnce() }
    }
}
