import SafeFrameParentKit
import SwiftUI

/// "Védelem": the AI screen protection on the child's Android phone — on/off, which apps it
/// watches, how often it looks, and the family DNS filter. Sent as `protection_update`.
struct ProtectionView: View {
    @Environment(AppModel.self) private var model
    @State private var draft = ScreenProtection()
    @State private var loaded = false
    @State private var pickingApps = false

    private var dirty: Bool {
        guard loaded else { return false }
        var a = draft, b = model.state.protection
        a.revision = 0; b.revision = 0
        return a != b
    }

    var body: some View {
        let s = model.state
        NavigationStack {
            Form {
                Section {
                    Toggle(isOn: $draft.enabled) {
                        Label("AI képernyővédelem", systemImage: "eye.slash")
                    }
                    if draft.enabled, s.childProtectionRunning == false {
                        Label("Most nem fut \(model.childName) telefonján. Bekapcsoláskor a telefon kérni fogja a képernyőrögzítés engedélyét – ezt csak ott lehet megadni.",
                              systemImage: "exclamationmark.triangle")
                            .font(.footnote)
                            .foregroundStyle(Brand.warn)
                    }
                } footer: {
                    Text("A gyerek telefonja a képernyőn megjelenő felnőtt tartalmat a készüléken futó AI-jal felismeri és fekete lappal eltakarja. Kép soha nem hagyja el a telefont.")
                }

                if draft.enabled {
                    Section {
                        Picker("Mit figyeljen?", selection: $draft.allApps) {
                            Text("Minden appot").tag(true)
                            Text("Kiválasztottakat").tag(false)
                        }
                        .pickerStyle(.segmented)
                        if !draft.allApps {
                            Button {
                                pickingApps = true
                            } label: {
                                LabeledContent("Figyelt appok", value: "\(draft.watchedApps.count)")
                            }
                            if s.childUsageAccess == false {
                                Text("A gyerek telefonján nincs használati hozzáférés, ezért ott most minden app figyelve van.")
                                    .font(.footnote).foregroundStyle(Brand.warn)
                            }
                        }
                    } header: {
                        SectionTitle(text: "Appok", systemImage: "square.grid.2x2")
                    }

                    Section {
                        ForEach(ScanFrequency.allCases, id: \.self) { f in
                            let l = Labels.frequency(f)
                            choiceRow(l.0, l.1, selected: draft.frequency == f) { draft.frequency = f }
                        }
                    } header: {
                        SectionTitle(text: "Milyen gyakran nézze?", systemImage: "metronome")
                    } footer: {
                        Text("A ritkább ellenőrzés kevesebb akkut fogyaszt, de lassabban takar, amikor új kép jelenik meg.")
                    }
                }

                Section {
                    ForEach(FamilyDns.allCases, id: \.self) { d in
                        let l = Labels.dns(d)
                        choiceRow(l.0, l.1, selected: draft.familyDns == d.rawValue) { draft.familyDns = d.rawValue }
                    }
                } header: {
                    SectionTitle(text: "Családi DNS-szűrő", systemImage: "network.badge.shield.half.filled")
                } footer: {
                    Text("Weboldalak szűrése a gyerek telefonján, az AI-védelemtől függetlenül.")
                }

                if let covered = s.child.coveredToday {
                    Section("Ma") {
                        LabeledContent("Eltakart képek", value: "\(covered)")
                        LabeledContent("Állapot", value: s.childProtectionRunning == true ? "Fut" : s.childProtectionRunning == false ? "Nem fut" : "Nincs adat")
                    }
                }
            }
            .navigationTitle("Védelem")
            .toolbar {
                if dirty {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Elvetés") { draft = model.state.protection }
                    }
                    ToolbarItem(placement: .confirmationAction) {
                        Button("Küldés") {
                            model.updateProtection(draft)
                            model.toast = "Védelem beállítva \(model.childName) telefonján"
                        }
                        .buttonStyle(.glassProminent)
                    }
                }
            }
            .sheet(isPresented: $pickingApps) { AppPicker(selection: $draft.watchedApps) }
            .onAppear { if !loaded { draft = model.state.protection; loaded = true } }
        }
    }

    private func choiceRow(_ title: String, _ subtitle: String, selected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).foregroundStyle(.primary)
                    Text(subtitle).font(.caption).foregroundStyle(.secondary)
                }
                Spacer()
                if selected { Image(systemName: "checkmark").foregroundStyle(Brand.accent).fontWeight(.semibold) }
            }
            .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }
}

/// The child's launcher apps (names only, from `app_list`), searchable.
private struct AppPicker: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @Binding var selection: Set<String>
    @State private var query = ""

    var body: some View {
        let apps = model.state.childApps.filter { query.isEmpty || $0.label.localizedCaseInsensitiveContains(query) }
        NavigationStack {
            List {
                if model.state.childApps.isEmpty {
                    ContentUnavailableView("Még nincs applista", systemImage: "square.grid.2x2",
                                           description: Text("\(model.childName) telefonja a következő szinkronnál küldi el."))
                }
                ForEach(apps) { app in
                    Button {
                        if selection.contains(app.packageName) { selection.remove(app.packageName) } else { selection.insert(app.packageName) }
                    } label: {
                        HStack {
                            VStack(alignment: .leading) {
                                Text(app.label).foregroundStyle(.primary)
                                Text(app.packageName).font(.caption2).foregroundStyle(.secondary)
                            }
                            Spacer()
                            Image(systemName: selection.contains(app.packageName) ? "checkmark.circle.fill" : "circle")
                                .foregroundStyle(selection.contains(app.packageName) ? Brand.accent : Color.secondary)
                                .font(.title3)
                        }
                    }
                }
            }
            .searchable(text: $query, prompt: "Keresés az appok között")
            .navigationTitle("Figyelt appok")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    Button("Frissítés", systemImage: "arrow.clockwise") { model.requestAppList() }
                }
                ToolbarItem(placement: .confirmationAction) { Button("Kész") { dismiss() } }
            }
        }
    }
}
