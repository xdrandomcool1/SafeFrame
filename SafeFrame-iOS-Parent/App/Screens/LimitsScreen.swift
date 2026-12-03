import SafeFrameParentKit
import SwiftUI

/// "Korlátok" (Android LimitsScreen): AI protection row, age presets, daily and weekend limit,
/// downtime, school time, blocked categories. Every change is sent at once, like on Android.
struct LimitsScreen: View {
    @Environment(AppModel.self) private var model
    @State private var aiOpen = false
    @State private var allowedOpen = false
    @State private var preset: AgePreset?
    @State private var editingTime: TimeField?

    enum TimeField: String, Identifiable {
        case downtimeStart, downtimeEnd, schoolStart, schoolEnd
        var id: String { rawValue }
        var title: String {
            switch self {
            case .downtimeStart, .schoolStart: "Kezdete"
            case .downtimeEnd, .schoolEnd: "Vége"
            }
        }
    }

    var body: some View {
        if aiOpen {
            AiProtectionScreen { aiOpen = false }
        } else if allowedOpen {
            AllowedAppsScreen { allowedOpen = false }
        } else {
            page
        }
    }

    private func edit(_ f: (inout Limits) -> Void) {
        var l = model.state.limits
        f(&l)
        model.updateLimits(l)
    }

    private var page: some View {
        let s = model.state
        let openAi = UserDefaults.standard.string(forKey: "sfPage") == "ai"
        let l = s.limits
        let p = s.protection
        return Page(title: "Korlátok") {
            ApplyStatusLine(area: .limits)

            InsetGroup(header: "Képernyővédelem", footer: "Melyik appokban és milyen gyakran nézze az AI a gyerek képernyőjét.") {
                GroupRow("AI képernyővédelem",
                         subtitle: p.enabled ? "\(Labels.frequency(p.frequency).title) · \(p.allApps ? "Minden app" : Labels.apps(p.watchedApps.count))" : nil,
                         value: p.enabled ? "Be" : "Ki", showChevron: true, action: { aiOpen = true }, leading: { PlateMark() })
            }

            InsetGroup(header: "Kezdés kor szerint",
                       footer: "Egy koppintás beállítja a napi keretet, az alvást, az iskolaidőt és a védelmet. Utána bármit átállíthatsz.") {
                ForEach(Array(AgePreset.allCases.enumerated()), id: \.offset) { pair in
                    if pair.offset > 0 { RowDivider(inset: false) }
                    GroupRow(pair.element.title, subtitle: "\(Fmt.minutes(pair.element.dailyMinutes)) naponta · alvás \(Fmt.clock(pair.element.bedtimeStart))-tól",
                             showChevron: true, action: { preset = pair.element })
                }
            }

            InsetGroup(header: "Napi időkeret", footer: "Az összes app együtt, a mindig engedélyezettek nélkül. Éjfélkor újraindul.") {
                GroupRow("Időkeret", glyph: .symbol("timer"), value: l.dailyLimitMinutes == 0 ? "Nincs" : Fmt.minutes(l.dailyLimitMinutes), trailing: {
                    StepButtons(value: l.dailyLimitMinutes) { v in edit { $0.dailyLimitMinutes = v } }
                })
                RowDivider(inset: false)
                LimitPresets(current: l.dailyLimitMinutes) { m in edit { $0.dailyLimitMinutes = m } }
            }

            InsetGroup(header: "Hétvége", footer: "Szombaton és vasárnap. Kikapcsolva a hétköznapi keret érvényes.") {
                let separate = l.weekendLimitMinutes != Limits.sameAsWeekday
                ToggleRow(title: "Külön hétvégi keret", glyph: .symbol("sofa"), isOn: separate) { on in
                    edit { $0.weekendLimitMinutes = on ? min($0.dailyLimitMinutes + 60, Limits.maxLimitMinutes) : Limits.sameAsWeekday }
                }
                if separate {
                    RowDivider()
                    GroupRow("Hétvégi keret", value: l.weekendLimitMinutes == 0 ? "Nincs" : Fmt.minutes(l.weekendLimitMinutes), trailing: {
                        StepButtons(value: l.weekendLimitMinutes) { v in edit { $0.weekendLimitMinutes = v } }
                    })
                    RowDivider(inset: false)
                    LimitPresets(current: l.weekendLimitMinutes) { m in edit { $0.weekendLimitMinutes = m } }
                }
            }

            InsetGroup(header: "Mindig engedélyezett", footer: "Ezek az appok a keret, a pihenőidő és a szünet alatt is megnyílnak. A telefonhívás mindig működik.") {
                GroupRow("Mindig engedélyezett appok", subtitle: s.childTakesAllowedApps ? nil : "A gyerek appját frissíteni kell hozzá",
                         glyph: .symbol("checkmark.seal"), value: l.alwaysAllowed.isEmpty ? "Nincs" : Labels.apps(l.alwaysAllowed.count),
                         showChevron: true, action: { allowedOpen = true })
            }

            InsetGroup(header: "Pihenőidő", footer: "Ilyenkor csak a mindig engedélyezett appok nyílnak meg, és a telefonhívás.") {
                ToggleRow(title: "Pihenőidő", glyph: .sf(.moon), isOn: l.downtime.enabled) { on in edit { $0.downtime.enabled = on } }
                if l.downtime.enabled {
                    RowDivider()
                    GroupRow("Kezdete", value: Fmt.clock(l.downtime.startMinute), showChevron: true, action: { editingTime = .downtimeStart })
                    RowDivider()
                    GroupRow("Vége", value: Fmt.clock(l.downtime.endMinute), showChevron: true, action: { editingTime = .downtimeEnd })
                    RowDivider(inset: false)
                    ToggleRow(title: "Péntek és szombat este is", subtitle: "Kikapcsolva a hétvége előtti estéken nincs pihenőidő",
                              isOn: l.downtimeWeekends) { on in edit { $0.downtimeWeekends = on } }
                }
            }

            InsetGroup(header: "Iskolaidő", footer: "Hétköznap ebben az időben a kiválasztott apptípusok szünetelnek. Szombaton és vasárnap nem. A napi keretet és az alvásidőt nem rövidíti.") {
                ToggleRow(title: "Iskolaidő hétköznap", subtitle: "Hétfőtől péntekig, a lenti sávban", glyph: .symbol("graduationcap"),
                          isOn: l.school.enabled) { on in edit { $0.school.enabled = on } }
                if l.school.enabled {
                    RowDivider()
                    GroupRow("Kezdete", value: Fmt.clock(l.school.startMinute), showChevron: true, action: { editingTime = .schoolStart })
                    RowDivider()
                    GroupRow("Vége", value: Fmt.clock(l.school.endMinute), showChevron: true, action: { editingTime = .schoolEnd })
                }
            }

            if l.school.enabled {
                InsetGroup(header: "Iskolaidő alatt szünetel", footer: "Minden más megy tovább. A típus nélküli appot ez nem érinti.") {
                    categoryToggles(l.schoolBlocked) { c, on in edit { if on { $0.schoolBlocked.insert(c) } else { $0.schoolBlocked.remove(c) } } }
                }
            }

            InsetGroup(header: "Letiltott kategóriák", footer: "Az Android az app saját besorolását használja. Nem minden app sorolja be magát, ezért ez nem teljes lista.") {
                categoryToggles(l.blockedCategories) { c, on in edit { if on { $0.blockedCategories.insert(c) } else { $0.blockedCategories.remove(c) } } }
            }
        }
        .onAppear { if openAi { aiOpen = true } } // CI screenshots: `-sfPage ai`
        .sheet(item: $editingTime) { field in
            TimeSheet(title: field.title, minute: minute(for: field, l)) { m in
                edit {
                    switch field {
                    case .downtimeStart: $0.downtime.startMinute = m
                    case .downtimeEnd: $0.downtime.endMinute = m
                    case .schoolStart: $0.school.startMinute = m
                    case .schoolEnd: $0.school.endMinute = m
                    }
                }
            }
            .presentationDetents([.height(380)])
        }
        .sheet(item: Binding(get: { preset.map(PresetBox.init) }, set: { preset = $0?.preset })) { box in
            PresetSheet(preset: box.preset)
        }
    }

    private func minute(for f: TimeField, _ l: Limits) -> Int {
        switch f {
        case .downtimeStart: l.downtime.startMinute
        case .downtimeEnd: l.downtime.endMinute
        case .schoolStart: l.school.startMinute
        case .schoolEnd: l.school.endMinute
        }
    }

    @ViewBuilder
    private func categoryToggles(_ set: Set<AppCategory>, _ change: @escaping (AppCategory, Bool) -> Void) -> some View {
        ForEach(Array(AppCategory.allCases.enumerated()), id: \.offset) { pair in
            if pair.offset > 0 { RowDivider(inset: false) }
            ToggleRow(title: Labels.category(pair.element), isOn: set.contains(pair.element)) { on in change(pair.element, on) }
        }
    }
}

private struct PresetBox: Identifiable {
    let preset: AgePreset
    var id: String { preset.title }
}

/// − / + in 15-minute steps, raised round buttons.
private struct StepButtons: View {
    let value: Int
    let change: (Int) -> Void
    var body: some View {
        HStack(spacing: 6) {
            button("minus", "Csökkentés 15 perccel", enabled: value > 0) { change(max(value - 15, 0)) }
            button("plus", "Növelés 15 perccel", enabled: value < Limits.maxLimitMinutes) { change(min(value + 15, Limits.maxLimitMinutes)) }
        }
        .padding(.leading, 8)
    }

    private func button(_ symbol: String, _ label: String, enabled: Bool, _ action: @escaping () -> Void) -> some View {
        Button { Haptics.tap(); action() } label: {
            Image(systemName: symbol).font(.system(size: 16, weight: .medium)).foregroundStyle(SfPalette.ink)
                .frame(width: 40, height: 40).background(SfPalette.raised, in: Circle())
        }
        .buttonStyle(.plain)
        .disabled(!enabled)
        .opacity(enabled ? 1 : 0.4)
        .accessibilityLabel(label)
    }
}

/// 1, 1½, 2 and 3 hours as chips.
private struct LimitPresets: View {
    let current: Int
    let pick: (Int) -> Void
    var body: some View {
        FlowLayout {
            ForEach([60, 90, 120, 180], id: \.self) { m in GlassChip(title: Fmt.minutes(m), selected: current == m) { pick(m) } }
        }
        .padding(.horizontal, Sf.rowPadding)
        .padding(.vertical, 12)
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// Hour and minute wheel in the sheet style.
private struct TimeSheet: View {
    @Environment(\.dismiss) private var dismiss
    let title: String
    @State var minute: Int
    let save: (Int) -> Void

    var body: some View {
        SfSheet {
            Text(title).font(SfFont.serif(24)).foregroundStyle(SfPalette.ink)
            DatePicker("", selection: Binding(
                get: { Calendar.current.date(bySettingHour: minute / 60, minute: minute % 60, second: 0, of: Date()) ?? Date() },
                set: { d in
                    let c = Calendar.current.dateComponents([.hour, .minute], from: d)
                    minute = (c.hour ?? 0) * 60 + (c.minute ?? 0)
                }), displayedComponents: .hourAndMinute)
                .datePickerStyle(.wheel)
                .labelsHidden()
                .environment(\.locale, Fmt.hu)
                .frame(maxWidth: .infinity)
            PrimaryButton(title: "Mentés") { save(minute); dismiss() }
        }
    }
}

/// The age preset: every value it will write, before anything changes.
private struct PresetSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let preset: AgePreset

    var body: some View {
        let l = model.state.limits
        let blocked = preset.blocked.isEmpty ? "Nincs letiltott kategória"
            : "Letiltva: " + preset.blocked.map { Labels.category($0) }.sorted().joined(separator: ", ")
        let lines = [
            "Napi keret: \(Fmt.minutes(preset.dailyMinutes))",
            "Alvásidő: \(Fmt.clock(preset.bedtimeStart)) – \(Fmt.clock(preset.bedtimeEnd))",
            "Iskolaidő bekapcsolva: \(Fmt.clock(l.school.startMinute)) – \(Fmt.clock(l.school.endMinute))",
            blocked,
            "AI-védelem: bekapcsolva, minden app, \(Labels.frequency(preset.frequency).title)"
        ]
        SfSheet {
            Text(preset.title).font(SfFont.serif(28)).foregroundStyle(SfPalette.ink)
            Spacer().frame(height: 16)
            VStack(alignment: .leading, spacing: 8) {
                ForEach(lines, id: \.self) { Text($0).font(SfFont.bodyLarge).foregroundStyle(SfPalette.ink) }
                Text("A mindig engedélyezett appokat és a megállapodást nem változtatja meg.")
                    .font(SfFont.bodySmall).foregroundStyle(SfPalette.ink2)
            }
            Spacer().frame(height: 24)
            PrimaryButton(title: "Beállítom") {
                model.updateLimits(preset.apply(to: model.state.limits))
                model.updateProtection(preset.apply(to: model.state.protection))
                model.toast = "\(preset.title): beállítva"
                dismiss()
            }
            Spacer().frame(height: 8)
            SecondaryButton(title: "Mégse", color: SfPalette.ink2) { dismiss() }
        }
        .presentationDetents([.medium, .large])
    }
}

/// "AI képernyővédelem" (Android AiProtectionScreen): health, the preview with the status,
/// on/off, frequency, apps, DNS filter, "why not masked".
struct AiProtectionScreen: View {
    @Environment(AppModel.self) private var model
    let onBack: () -> Void
    @State private var query = ""

    private func change(_ f: (inout ScreenProtection) -> Void) {
        var p = model.state.protection
        f(&p)
        model.updateProtection(p)
    }

    var body: some View {
        let s = model.state
        let p = s.protection
        let name = model.childName
        let running = p.enabled && s.childProtectionRunning == true
        Page(title: "AI képernyővédelem",
             subtitle: "A gyerek telefonján egy AI modell fekete takarással eltakarja a felnőtt tartalmat, más appok felett is.",
             backLabel: "Korlátok", onBack: onBack) {
            ApplyStatusLine(area: .protection)
            HealthCard(state: s)

            SurfaceCard(paper: true, padding: .all(16)) {
                HStack(spacing: 20) {
                    ProtectionPreview(width: 132)
                    VStack(alignment: .leading, spacing: 8) {
                        Text("\(name) telefonján").font(SfFont.bodyMedium).foregroundStyle(SfPalette.paperSec)
                        HStack(spacing: 8) {
                            StatusDot(color: running ? SfColors.paper.ok : p.enabled ? SfColors.paper.attention : SfColors.paper.muted)
                            Text(!p.enabled ? "Ki" : s.childProtectionRunning == true ? "Fut" : s.childProtectionRunning == false ? "Engedélyre vár" : "Még nincs válasz")
                                .font(SfFont.headlineSmall).foregroundStyle(SfPalette.paperInk)
                        }
                        Text(!p.enabled ? "Kapcsold be, és válaszd ki, mely appokat és milyen gyakran nézze."
                             : running ? "A modell a telefonon fut. Kép soha nem hagyja el a telefont."
                             : "\(name) telefonján értesítés jelent meg: a képernyő elemzését ott kell egyszer engedélyezni.")
                            .font(SfFont.bodyMedium).foregroundStyle(SfPalette.paperSec)
                        if p.enabled && s.childUsageAccess == false {
                            Text("\(name) telefonján nincs használati hozzáférés, ezért a kiválasztott appok helyett mindet nézi.")
                                .font(SfFont.bodyMedium).foregroundStyle(SfColors.paper.attention)
                        }
                        if p.enabled {
                            Text("\(Labels.frequency(p.frequency).title) · \(p.allApps ? "Minden app" : Labels.apps(p.watchedApps.count))")
                                .font(SfFont.mono(12, .medium)).foregroundStyle(SfColors.paper.muted)
                        }
                    }
                }
            }
            Spacer().frame(height: Sf.groupGap)

            InsetGroup(footer: "Az Android a gyerek telefonján kér engedélyt a képernyő elemzéséhez, újraindítás után újra. Ha a védelem használat közben leáll, jelzést kapsz.") {
                ToggleRow(title: "Bekapcsolva", subtitle: "A felnőtt tartalmat fekete négyzet takarja", glyph: .symbol("shield"), isOn: p.enabled) { on in
                    change { $0.enabled = on }
                }
            }

            if p.enabled {
                InsetGroup(header: "Milyen gyakran nézze?", footer: "A ritkább ellenőrzés kevesebb akkut fogyaszt, de lassabban takar, amikor új kép jelenik meg.") {
                    ForEach(Array(ScanFrequency.allCases.enumerated()), id: \.offset) { pair in
                        if pair.offset > 0 { RowDivider(inset: false) }
                        let f = pair.element
                        GroupRow(Labels.frequency(f).title, subtitle: Labels.frequency(f).sub, action: { if p.frequency != f { change { $0.frequency = f } } }, trailing: {
                            Radio(selected: p.frequency == f)
                        })
                    }
                }
                apps(s, p)
            }

            InsetGroup(header: "Családi DNS-szűrő", footer: "Weboldalak szűrése a gyerek telefonján, az AI-védelemtől függetlenül.") {
                ForEach(Array(FamilyDns.allCases.enumerated()), id: \.offset) { pair in
                    if pair.offset > 0 { RowDivider(inset: false) }
                    let d = pair.element
                    GroupRow(Labels.dns(d).title, subtitle: Labels.dns(d).sub, action: { change { $0.familyDns = d.rawValue } }, trailing: {
                        Radio(selected: p.familyDns == d.rawValue)
                    })
                }
            }

            if p.enabled {
                InsetGroup(header: "Miért nem takart?", footer: "A gyerek telefonja az okokat még nem küldi át, ezért nem tippelünk. Amint az appja támogatja, itt megjelennek.") {
                    if let c = s.child.coveredToday {
                        HealthLine(label: "Ma eltakart", value: "\(c) alkalom")
                        RowDivider(inset: false)
                    }
                    ForEach(Array(["Eltakarva", "A küszöb alatt", "Bőrszín-szűrő", "Méret-szabály", "Alak-szabály", "Megerősítésre vár"].enumerated()), id: \.offset) { pair in
                        if pair.offset > 0 { RowDivider(inset: false) }
                        HealthLine(label: pair.element, value: "nincs adat")
                    }
                }
            }
        }
    }

    @ViewBuilder private func apps(_ s: ParentState, _ p: ScreenProtection) -> some View {
        InsetGroup(header: "Mely appokat nézze?", footer: "Amelyik app nincs kiválasztva, abban az AI semmit nem néz.") {
            ToggleRow(title: "Minden app", subtitle: "A SafeFrame saját képernyőit kivéve", glyph: .symbol("square.grid.2x2"), isOn: p.allApps) { on in
                change { $0.allApps = on }
            }
            if !p.allApps {
                RowDivider(inset: false)
                GroupRow("Kiválasztva", value: Labels.apps(p.watchedApps.count))
            }
        }
        if !p.allApps {
            if p.watchedApps.isEmpty {
                InsetGroup {
                    GroupRow("Nincs kiválasztott app", subtitle: "Így a védelem egyik appban sem néz. Jelölj be legalább egyet.",
                             glyph: .symbol("exclamationmark.triangle"), iconTint: SfPalette.attention)
                }
            }
            if s.childApps.count > 8 {
                HStack(spacing: 10) {
                    Image(systemName: "magnifyingglass").foregroundStyle(SfPalette.ink2)
                    TextField("", text: $query, prompt: Text("Keresés az appok között").foregroundStyle(SfPalette.ink2))
                        .foregroundStyle(SfPalette.ink)
                        .autocorrectionDisabled()
                }
                .padding(.horizontal, 16)
                .frame(minHeight: 56)
                .background(SfPalette.card, in: RoundedRectangle(cornerRadius: Sf.cardRadius, style: .continuous))
                .overlay { RoundedRectangle(cornerRadius: Sf.cardRadius, style: .continuous).strokeBorder(SfPalette.ink.opacity(0.16), lineWidth: 1) }
                .padding(.bottom, Sf.groupGap)
            }
            let q = query.trimmingCharacters(in: .whitespaces).lowercased()
            let shown = s.childApps.filter { q.isEmpty || $0.label.lowercased().contains(q) }
                .sorted { (p.watchedApps.contains($0.packageName) ? 0 : 1, $0.label.lowercased()) < (p.watchedApps.contains($1.packageName) ? 0 : 1, $1.label.lowercased()) }
            InsetGroup(footer: "A gyerek telefonjáról csak az appok neve jön át, az nem, mit csinál bennük.") {
                if s.childApps.isEmpty {
                    GroupRow("Még nincs applista", subtitle: "A gyerek telefonja a következő szinkronnál küldi el. Koppints a frissítésre.")
                } else if shown.isEmpty {
                    GroupRow("Nincs ilyen nevű app")
                }
                ForEach(Array(shown.enumerated()), id: \.element.id) { pair in
                    if pair.offset > 0 { RowDivider(inset: false) }
                    let app = pair.element
                    let on = p.watchedApps.contains(app.packageName)
                    GroupRow(app.label, action: {
                        change { if on { $0.watchedApps.remove(app.packageName) } else { $0.watchedApps.insert(app.packageName) } }
                    }, trailing: { Checkbox(checked: on) })
                }
                RowDivider(inset: false)
                GroupRow("Lista frissítése", glyph: .symbol("arrow.clockwise"), action: { model.requestAppList() })
            }
        }
    }
}

/// "Védelem állapota" with every number the heartbeat has, "nincs adat" for the rest.
private struct HealthCard: View {
    let state: ParentState

    var body: some View {
        let c = state.child
        let (label, color): (String, Color) = {
            if !state.protection.enabled { return ("Nem fut", SfPalette.muted) }
            switch state.childProtectionRunning {
            case true?: return ("Fut a gyerek telefonján", SfPalette.positive)
            case false?: return ("Nem fut", SfPalette.attention)
            case nil: return ("Még nincs válasz", SfPalette.muted)
            }
        }()
        VStack(alignment: .leading, spacing: 0) {
            SectionHeader("Védelem állapota")
            SurfaceCard(padding: .vertical(8)) {
                VStack(alignment: .leading, spacing: 0) {
                    HStack(spacing: 10) {
                        StatusDot(color: color)
                        Text(label).font(SfFont.serif(24)).foregroundStyle(SfPalette.ink)
                    }
                    if let b = c.batteryPct {
                        Text(c.charging == true ? "A gyerek telefonja töltőn volt, \(b)%-on." : "A gyerek telefonján \(b)% az akku.")
                            .font(SfFont.bodyMedium).foregroundStyle(SfPalette.ink2).padding(.top, 8)
                    }
                    Text("A gyerek telefonja ezeket a számokat még nem küldi át, ezért nem tippelünk. Amint az appja támogatja, itt megjelennek.")
                        .font(SfFont.bodySmall).foregroundStyle(SfPalette.muted).padding(.top, 6)
                }
                .padding(.horizontal, 16).padding(.vertical, 8)
                HealthLine(label: "Utolsó jelzés", value: c.lastSeenAt > 0 ? Fmt.relative(c.lastSeenAt) : "nincs adat")
                RowDivider(inset: false)
                HealthLine(label: "Akku", value: c.batteryPct.map { c.charging == true ? "\($0)% · töltőn" : "\($0)%" } ?? "nincs adat")
                RowDivider(inset: false)
                HealthLine(label: "Ma eltakart", value: c.coveredToday.map { "\($0) alkalom" } ?? "nincs adat")
                RowDivider(inset: false)
                HealthLine(label: "Gyerek app", value: c.versionName ?? "nincs adat")
            }
            Spacer().frame(height: Sf.groupGap)
        }
    }
}

struct HealthLine: View {
    let label: String
    let value: String
    var body: some View {
        HStack(spacing: 12) {
            Text(label).font(SfFont.mono(12, .medium)).foregroundStyle(SfPalette.ink2).frame(maxWidth: .infinity, alignment: .leading)
            Text(value).font(SfFont.bodyLarge).foregroundStyle(SfPalette.ink).multilineTextAlignment(.trailing)
                .frame(maxWidth: .infinity, alignment: .trailing)
        }
        .padding(.horizontal, Sf.rowPadding)
        .padding(.vertical, 10)
    }
}

/// Material radio button in the accent colour.
struct Radio: View {
    let selected: Bool
    var body: some View {
        Circle()
            .strokeBorder(selected ? SfPalette.primary : SfPalette.ink2, lineWidth: 2)
            .frame(width: 20, height: 20)
            .overlay { if selected { Circle().fill(SfPalette.primary).frame(width: 10, height: 10) } }
            .padding(.leading, 12)
            .accessibilityHidden(true)
    }
}

/// Material checkbox in the accent colour.
struct Checkbox: View {
    let checked: Bool
    var body: some View {
        RoundedRectangle(cornerRadius: 3)
            .strokeBorder(checked ? SfPalette.primary : SfPalette.ink2, lineWidth: 2)
            .background(checked ? SfPalette.primary : .clear, in: RoundedRectangle(cornerRadius: 3))
            .overlay { if checked { Image(systemName: "checkmark").font(.system(size: 12, weight: .bold)).foregroundStyle(SfPalette.onPrimary) } }
            .frame(width: 18, height: 18)
            .padding(.leading, 12)
            .accessibilityHidden(true)
    }
}

/// Korlátok → "Mindig engedélyezett appok" (1.3.0, formerly only in the child's parent mode): picked
/// from the child's own app list. Sent as `allowedApps` only to a child that announced it can take
/// it; an older child keeps its own list and this page says so instead of pretending.
private struct AllowedAppsScreen: View {
    @Environment(AppModel.self) private var model
    let onBack: () -> Void
    @State private var query = ""

    var body: some View {
        let s = model.state
        let l = s.limits
        Page(title: "Mindig engedélyezett",
             subtitle: "Ezek az appok a keret, a pihenőidő és a szünet alatt is megnyílnak a gyerek telefonján.",
             backLabel: "Korlátok", onBack: onBack) {
            ApplyStatusLine(area: .limits)
            if !s.childTakesAllowedApps {
                InsetGroup {
                    GroupRow("Frissítsd a gyerek appját",
                             subtitle: "A gyerek telefonján 2.17-nél régebbi app fut, ezért ez a lista még nem állítható innen. Addig a gyerek telefonján, a szülői módban állítható.",
                             glyph: .symbol("arrow.down.app"), iconTint: SfPalette.attention)
                }
            } else {
                if s.childApps.count > 8 {
                    HStack(spacing: 10) {
                        Image(systemName: "magnifyingglass").foregroundStyle(SfPalette.ink2)
                        TextField("", text: $query, prompt: Text("Keresés az appok között").foregroundStyle(SfPalette.ink2))
                            .foregroundStyle(SfPalette.ink)
                            .autocorrectionDisabled()
                    }
                    .padding(.horizontal, 16)
                    .frame(minHeight: 56)
                    .sfFrame(radius: Sf.cardRadius)
                    .padding(.bottom, Sf.groupGap)
                }
                let q = query.trimmingCharacters(in: .whitespaces).lowercased()
                let shown = s.childApps.filter { q.isEmpty || $0.label.lowercased().contains(q) }
                    .sorted { (l.alwaysAllowed.contains($0.packageName) ? 0 : 1, $0.label.lowercased()) < (l.alwaysAllowed.contains($1.packageName) ? 0 : 1, $1.label.lowercased()) }
                InsetGroup(footer: "A gyerek telefonjáról csak az appok neve jön át, az nem, mit csinál bennük.") {
                    if s.childApps.isEmpty {
                        GroupRow("Még nem érkezett applista a gyerek telefonjáról.")
                    } else if shown.isEmpty {
                        GroupRow("Nincs ilyen nevű app")
                    }
                    ForEach(Array(shown.enumerated()), id: \.element.id) { pair in
                        if pair.offset > 0 { RowDivider(inset: false) }
                        let app = pair.element
                        let on = l.alwaysAllowed.contains(app.packageName)
                        GroupRow(app.label, action: {
                            var n = model.state.limits
                            if on { n.alwaysAllowed.remove(app.packageName) } else { n.alwaysAllowed.insert(app.packageName) }
                            model.updateLimits(n)
                        }, trailing: { Checkbox(checked: on) })
                    }
                    RowDivider(inset: false)
                    GroupRow("Applista frissítése a gyerek telefonjáról", glyph: .symbol("arrow.clockwise"), action: { model.requestAppList() })
                }
            }
        }
    }
}
