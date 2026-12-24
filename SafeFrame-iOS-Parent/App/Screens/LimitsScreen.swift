import SafeFrameParentKit
import SwiftUI

/// "Korlátok": the daily and weekend limit, bedtime, school time, always-allowed apps, blocked app
/// types and the age presets. Every change goes out as `limits_update`
/// (time pickers after the wheel stops) and shows whether the child's phone applied it.
struct LimitsScreen: View {
    @Environment(AppModel.self) private var model
    @State private var preset: AgePreset?

    private func edit(_ f: (inout Limits) -> Void) {
        var l = model.state.limits
        f(&l)
        guard l != model.state.limits else { return }
        model.updateLimits(l)
    }

    var body: some View {
        let s = model.state
        let l = s.limits
        let separateWeekend = l.weekendLimitMinutes != Limits.sameAsWeekday
        List {
            ApplyStatusSection(area: .limits)

            Section {
                LimitRow(title: separateWeekend ? "Hétköznap" : "Minden nap", symbol: "hourglass", minutes: l.dailyLimitMinutes) { v in
                    edit { $0.dailyLimitMinutes = v }
                }
                QuickLimits(current: l.dailyLimitMinutes) { m in edit { $0.dailyLimitMinutes = m } }
                Toggle(isOn: Binding(get: { separateWeekend }, set: { on in
                    edit { $0.weekendLimitMinutes = on ? min($0.dailyLimitMinutes + 60, Limits.maxLimitMinutes) : Limits.sameAsWeekday }
                })) {
                    RowLabel(title: "Külön hétvégi keret", symbol: "sofa")
                }
                if separateWeekend {
                    LimitRow(title: "Szombat és vasárnap", symbol: "calendar", minutes: l.weekendLimitMinutes) { v in
                        edit { $0.weekendLimitMinutes = v }
                    }
                }
            } header: {
                SfHeader("Napi időkeret")
            } footer: {
                SfFooter("Az összes app együtt, a mindig engedélyezettek nélkül. Éjfélkor újraindul. 0 = nincs keret.")
            }
            .sfRows()

            Section {
                Toggle(isOn: Binding(get: { l.downtime.enabled }, set: { on in edit { $0.downtime.enabled = on } })) {
                    RowLabel(title: "Alvásidő", symbol: "moon")
                }
                if l.downtime.enabled {
                    TimeRow(title: "Kezdete", minute: l.downtime.startMinute, familyId: model.selectedFamilyId) { m, fid in
                        model.editLimits(for: fid) { $0.downtime.startMinute = m }
                    }
                    TimeRow(title: "Vége", minute: l.downtime.endMinute, familyId: model.selectedFamilyId) { m, fid in
                        model.editLimits(for: fid) { $0.downtime.endMinute = m }
                    }
                    Toggle(isOn: Binding(get: { l.downtimeWeekends }, set: { on in edit { $0.downtimeWeekends = on } })) {
                        RowLabel(title: "Péntek és szombat este is", subtitle: "Kikapcsolva hétvége előtt nincs alvásidő")
                    }
                }
            } header: {
                SfHeader("Alvásidő")
            } footer: {
                SfFooter("Ilyenkor csak a mindig engedélyezett appok nyílnak meg, és a telefonhívás.")
            }
            .sfRows()

            Section {
                Toggle(isOn: Binding(get: { l.school.enabled }, set: { on in edit { $0.school.enabled = on } })) {
                    RowLabel(title: "Iskolaidő hétköznap", symbol: "graduationcap")
                }
                if l.school.enabled {
                    TimeRow(title: "Kezdete", minute: l.school.startMinute, familyId: model.selectedFamilyId) { m, fid in
                        model.editLimits(for: fid) { $0.school.startMinute = m }
                    }
                    TimeRow(title: "Vége", minute: l.school.endMinute, familyId: model.selectedFamilyId) { m, fid in
                        model.editLimits(for: fid) { $0.school.endMinute = m }
                    }
                    CategoryPicker(title: "Ilyenkor szünetel", selected: l.schoolBlocked) { c, on in
                        edit { if on { $0.schoolBlocked.insert(c) } else { $0.schoolBlocked.remove(c) } }
                    }
                }
            } header: {
                SfHeader("Iskolaidő")
            } footer: {
                SfFooter("Hétfőtől péntekig ebben a sávban a kiválasztott apptípusok szünetelnek, minden más megy tovább. A napi keretet nem rövidíti.")
            }
            .sfRows()

            Section {
                NavigationLink(value: Route.allowedApps) {
                    LabeledContent {
                        Text(l.alwaysAllowed.isEmpty ? "Nincs" : Labels.apps(l.alwaysAllowed.count)).foregroundStyle(SfPalette.ink2)
                    } label: {
                        RowLabel(title: "Mindig engedélyezett", subtitle: s.childTakesAllowedApps ? nil : "A gyerek appját frissíteni kell hozzá",
                                 symbol: "checkmark.seal")
                    }
                }
            } header: {
                SfHeader("Appok")
            } footer: {
                SfFooter("A mindig engedélyezett appok a keret, az alvásidő és a szünet alatt is megnyílnak.")
            }
            .sfRows()

            Section {
                ForEach(AgePreset.allCases, id: \.title) { p in
                    Button { preset = p } label: {
                        HStack {
                            RowLabel(title: p.title, subtitle: "\(Fmt.minutes(p.dailyMinutes)) naponta · alvás \(Fmt.clock(p.bedtimeStart))-tól")
                            Spacer()
                            Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(SfPalette.muted)
                        }
                        .contentShape(.rect)
                    }
                }
            } header: {
                SfHeader("Gyors beállítás kor szerint")
            } footer: {
                SfFooter("Egy koppintás megmutatja, mit állít be; utána bármit átállíthatsz.")
            }
            .sfRows()
        }
        .sfPageBackground()
        .navigationTitle("Korlátok")
        .childSwitcher(model)
        .sheet(item: Binding(get: { preset.map(PresetBox.init) }, set: { preset = $0?.preset })) { box in
            PresetSheet(preset: box.preset)
        }
    }
}

private struct PresetBox: Identifiable {
    let preset: AgePreset
    var id: String { preset.title }
}

/// "2 óra" with a native stepper in 15-minute steps.
private struct LimitRow: View {
    let title: String
    let symbol: String
    let minutes: Int
    let change: (Int) -> Void

    var body: some View {
        Stepper(value: Binding(get: { minutes }, set: { v in Haptics.selection(); change(v) }), in: 0...Limits.maxLimitMinutes, step: 15) {
            HStack(spacing: 14) {
                RowIcon(symbol: symbol)
                VStack(alignment: .leading, spacing: 1) {
                    Text(title).font(.footnote).foregroundStyle(SfPalette.ink2)
                    Text(minutes == 0 ? "Nincs keret" : Fmt.minutes(minutes))
                        .sfDisplay(20, relativeTo: .title3)
                        .foregroundStyle(SfPalette.ink)
                        .contentTransition(.numericText(value: Double(minutes)))
                        .animation(.snappy, value: minutes)
                }
            }
        }
        .accessibilityValue(minutes == 0 ? "Nincs keret" : Fmt.minutes(minutes))
    }
}

/// 1, 1½, 2 and 3 hours as chips.
private struct QuickLimits: View {
    let current: Int
    let pick: (Int) -> Void

    var body: some View {
        // Wraps onto a second line at large text sizes instead of truncating to "1…".
        FlowLayout(spacing: 8, lineSpacing: 8) {
            ForEach([60, 90, 120, 180], id: \.self) { m in
                Chip(title: Fmt.minutes(m), selected: current == m) { pick(m) }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .buttonStyle(.borderless)
    }
}

/// A time of day with the native compact picker. The change is sent when the wheel has been still
/// for a moment, not on every tick. Bound to the originating `familyId` so switching children
/// mid-debounce flushes to the original child and never overwrites the newly selected child.
private struct TimeRow: View {
    let title: String
    let minute: Int
    let familyId: String?
    let commit: (Int, String?) -> Void
    @State private var draft: Int?
    @State private var draftFamilyId: String?
    @State private var pending: Task<Void, Never>?

    var body: some View {
        let shown = (draftFamilyId == familyId ? draft : nil) ?? minute
        DatePicker(selection: Binding(
            get: { Calendar.current.date(bySettingHour: shown / 60, minute: shown % 60, second: 0, of: Date()) ?? Date() },
            set: { d in
                let c = Calendar.current.dateComponents([.hour, .minute], from: d)
                let m = (c.hour ?? 0) * 60 + (c.minute ?? 0)
                let targetFamily = familyId
                draft = m
                draftFamilyId = targetFamily
                pending?.cancel()
                pending = Task {
                    try? await Task.sleep(nanoseconds: 900_000_000)
                    guard !Task.isCancelled else { return }
                    commit(m, targetFamily)
                    if draftFamilyId == targetFamily {
                        draft = nil
                        draftFamilyId = nil
                    }
                }
            }), displayedComponents: .hourAndMinute) {
            Text(title).foregroundStyle(SfPalette.ink).padding(.leading, 44)
        }
        .environment(\.locale, Fmt.hu)
        .onChange(of: familyId) { _, _ in
            flushDraft()
        }
        .onDisappear {
            flushDraft()
        }
    }

    private func flushDraft() {
        pending?.cancel()
        pending = nil
        if let d = draft {
            let target = draftFamilyId
            draft = nil
            draftFamilyId = nil
            commit(d, target)
        }
    }
}

/// App types as a disclosure group of checkmarks.
private struct CategoryPicker: View {
    let title: String
    let selected: Set<AppCategory>
    let change: (AppCategory, Bool) -> Void

    var body: some View {
        DisclosureGroup {
            ForEach(AppCategory.allCases, id: \.self) { c in
                let on = selected.contains(c)
                Button {
                    Haptics.selection()
                    change(c, !on)
                } label: {
                    HStack {
                        Text(Labels.category(c)).foregroundStyle(SfPalette.ink)
                        Spacer()
                        Image(systemName: on ? "checkmark.circle.fill" : "circle")
                            .foregroundStyle(on ? SfPalette.terra : SfPalette.muted)
                            .contentTransition(.symbolEffect(.replace))
                    }
                    .contentShape(.rect)
                }
                .accessibilityAddTraits(on ? .isSelected : [])
            }
        } label: {
            LabeledContent {
                Text(selected.isEmpty ? "Egy sem" : selected.count == AppCategory.allCases.count ? "Mind" : "\(selected.count)")
                    .foregroundStyle(SfPalette.ink2)
            } label: {
                RowLabel(title: title, symbol: "square.stack.3d.up.slash")
            }
        }
        .tint(SfPalette.ink2)
    }
}

/// The age preset: every value it writes, before anything changes.
private struct PresetSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let preset: AgePreset

    var body: some View {
        let l = model.state.limits
        let blocked = preset.blocked.isEmpty ? "nincs" : preset.blocked.map { Labels.category($0) }.sorted().joined(separator: ", ")
        NavigationStack {
            List {
                Section {
                    FactRow(title: "Napi keret", value: Fmt.minutes(preset.dailyMinutes), symbol: "hourglass")
                    FactRow(title: "Alvásidő", value: "\(Fmt.clock(preset.bedtimeStart))–\(Fmt.clock(preset.bedtimeEnd))", symbol: "moon")
                    FactRow(title: "Iskolaidő", value: "\(Fmt.clock(l.school.startMinute))–\(Fmt.clock(l.school.endMinute))", symbol: "graduationcap")
                    FactRow(title: "Letiltva", value: blocked, symbol: "square.stack.3d.up.slash")
                    FactRow(title: "AI-védelem", value: "be, minden app, \(Labels.frequency(preset.frequency).title.lowercased())", symbol: "checkmark.shield")
                } footer: {
                    SfFooter("A mindig engedélyezett appokat nem változtatja meg.")
                }
                .listRowBackground(Color.white.opacity(0.06))
            }
            .scrollContentBackground(.hidden)
            .safeAreaBar(edge: .bottom) {
                PrimaryButton(title: "Beállítom", symbol: "checkmark") {
                    model.updateLimits(preset.apply(to: model.state.limits))
                    model.updateProtection(preset.apply(to: model.state.protection))
                    model.toast = "\(preset.title): beállítva"
                    dismiss()
                }
                .padding(.horizontal, 20)
                .padding(.bottom, 8)
            }
            .navigationTitle(preset.title)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Mégse", systemImage: "xmark") { dismiss() } }
            }
        }
        .presentationDetents([.fraction(0.68), .large])
    }
}

/// Korlátok → "Mindig engedélyezett": picked from the child's own app list. Sent as `allowedApps`
/// only to a child that announced it can take it; an older child keeps its own list and this page
/// says so instead of pretending.
struct AllowedAppsScreen: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        let s = model.state
        Group {
            if s.childTakesAllowedApps {
                AppPickerList(
                    title: "Mindig engedélyezett",
                    footer: "Ezek az appok a keret, az alvásidő és a szünet alatt is megnyílnak. A telefonhívás mindig működik.",
                    selected: s.limits.alwaysAllowed
                ) { pkg, on in
                    var l = model.state.limits
                    if on { l.alwaysAllowed.insert(pkg) } else { l.alwaysAllowed.remove(pkg) }
                    model.updateLimits(l)
                }
            } else {
                ContentUnavailableView {
                    Label("Frissítsd a gyerek appját", systemImage: "arrow.down.app")
                } description: {
                    Text("A gyerek telefonján 2.17-nél régebbi SafeFrame fut, ezért ez a lista még nem állítható innen. Addig a gyerek telefonján, a szülői módban állítható.")
                }
                .foregroundStyle(SfPalette.ink2)
                .sfPageBackground(quiet: true)
                .navigationTitle("Mindig engedélyezett")
            }
        }
        .navigationBarTitleDisplayMode(.inline)
    }
}
