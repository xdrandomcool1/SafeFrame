import SafeFrameParentKit
import SwiftUI

// What used to be switched in the child's parent mode, set from this iPhone (Android 2.17.0), and an
// honest status line for every remote setting. Wire: `child_settings` and the heartbeat report
// (SafeFrameParentKit `RemoteControl.swift`, docs/PAIRING_PROTOCOL.md §8).

/// "Alkalmazva / Elküldve, vár / régebbi app" for one remote area, as a slim section of its own.
/// Nothing before the first edit, unless the child's app cannot take this area at all. When a
/// pending change is confirmed, the symbol swaps and bounces once.
struct ApplyStatusSection: View {
    @Environment(AppModel.self) private var model
    let area: RemoteArea

    var body: some View {
        let s = model.state
        let state = s.applyState(area)
        if s.sentRevision(area) > 0 || state == .unsupported {
            Section {
                HStack(alignment: .firstTextBaseline, spacing: 10) {
                    Image(systemName: symbol(state))
                        .foregroundStyle(color(state))
                        .contentTransition(.symbolEffect(.replace))
                        .symbolEffect(.bounce, options: .nonRepeating, value: state == .applied)
                    Text(text(state, s))
                        .font(.footnote)
                        .foregroundStyle(SfPalette.ink2)
                        .fixedSize(horizontal: false, vertical: true)
                        .contentTransition(.opacity)
                }
                .animation(.smooth, value: state)
                .listRowBackground(Color.clear)
                .listRowInsets(EdgeInsets(top: 0, leading: 8, bottom: 0, trailing: 8))
                .accessibilityElement(children: .combine)
            }
            .listSectionSpacing(.compact)
        }
    }

    private func symbol(_ a: ApplyState) -> String {
        switch a {
        case .applied: "checkmark.circle.fill"
        case .pending: "clock.arrow.circlepath"
        case .unconfirmed: "info.circle"
        case .unsupported: "exclamationmark.triangle.fill"
        }
    }

    private func color(_ a: ApplyState) -> Color {
        switch a {
        case .applied: SfPalette.positive
        case .pending: SfPalette.attention
        case .unconfirmed: SfPalette.muted
        case .unsupported: SfPalette.negative
        }
    }

    private func text(_ a: ApplyState, _ s: ParentState) -> String {
        switch a {
        case .applied: return "Alkalmazva a gyerek telefonján"
        case .pending:
            return s.child.lastSeenAt > 0
                ? "Elküldve, vár a gyerek telefonjára (utoljára jelentkezett: \(Fmt.relative(s.child.lastSeenAt, now: model.now)))"
                : "Elküldve, a gyerek telefonja még nem erősítette meg"
        case .unconfirmed: return "Elküldve. A gyerek appja 2.17-nél régebbi, ezért nem tudja visszaigazolni."
        case .unsupported: return "A gyerek appja ehhez túl régi. Frissítsd a gyerek telefonján."
        }
    }
}

/// Beállítások → "A gyerek telefonja": the child phone's switches, and what only the child's phone
/// can switch on (Android permission dialogs), as its last heartbeat reported it.
struct ChildPhoneScreen: View {
    @Environment(AppModel.self) private var model

    private func set(_ f: (inout ChildSettings) -> Void) {
        var n = model.state.childSettings
        f(&n)
        model.updateChildSettings(n)
    }

    var body: some View {
        let s = model.state
        let c = s.childSettings
        let older = s.childIsOlder
        List {
            ApplyStatusSection(area: .settings)

            Section {
                Toggle(isOn: Binding(get: { c.keyboardNudges }, set: { v in set { $0.keyboardNudges = v } })) {
                    RowLabel(title: "Szólás küldés előtt", subtitle: "Kockázatos üzenetnél a billentyűzet rákérdez, mielőtt elmegy.", symbol: "keyboard")
                }
                Toggle(isOn: Binding(get: { c.haptics }, set: { v in set { $0.haptics = v } })) {
                    RowLabel(title: "Rezgés", subtitle: "Rövid, halk rezgés gombnyomásra és válaszra.", symbol: "iphone.radiowaves.left.and.right")
                }
            } header: {
                SfHeader("A gyerek telefonján")
            } footer: {
                SfFooter(older ? "A gyerek telefonján 2.17-nél régebbi SafeFrame fut: ezek ott, a szülői módban állíthatók, amíg nem frissül."
                         : "Végponttól végpontig titkosítva megy át. A szerver nem látja, mit kapcsoltál.")
            }
            .disabled(older)
            .sfRows()

            Section {
                Toggle(isOn: Binding(get: { c.plateDebug }, set: { v in set { $0.plateDebug = v } })) {
                    RowLabel(title: "Biztonság a takarásokon",
                             subtitle: "A fekete takaráson látszik, mit talált a modell és hány százalékban biztos benne.", symbol: "ladybug")
                }
                Toggle(isOn: Binding(get: { c.detectionLog }, set: { v in set { $0.detectionLog = v } })) {
                    RowLabel(title: "Észlelések küldése a szerverre", subtitle: detectionLogLine(s), symbol: "chart.xyaxis.line",
                             tint: s.childSettings.detectionLog && s.childDevice.detectionLogFailing == true ? SfPalette.attention : SfPalette.sageLight)
                }
            } header: {
                SfHeader("Hibakeresés")
            } footer: {
                SfFooter("Csak a finomhangoláshoz. Az észlelési napló kizárólag számokat küld (kategória, pontszám), képet és szöveget soha.")
            }
            .disabled(older)
            .sfRows()

            DeviceChecklist(state: s)

            Section {
                FactRow(title: "SafeFrame a gyerek telefonján", value: s.child.versionName ?? "Nincs adat", symbol: "iphone.gen3")
                FactRow(title: "Utolsó jelentés", value: s.child.lastSeenAt > 0 ? Fmt.relative(s.child.lastSeenAt, now: model.now) : "Nincs adat",
                        symbol: "dot.radiowaves.left.and.right")
            }
            .sfRows()
        }
        .sfPageBackground(branch: false)
        .navigationTitle("A gyerek telefonja")
        .navigationBarTitleDisplayMode(.large)
        .refreshable { await model.syncOnce() }
    }

    private func detectionLogLine(_ s: ParentState) -> String {
        let d = s.childDevice
        if !s.childSettings.detectionLog {
            return "Félpercenként elküldi, mit talált a modell és mennyire volt biztos benne. Csak számok."
        }
        if d.detectionLogFailing == true { return "Bekapcsolva, de a küldés nem sikerül." }
        if let at = d.detectionLogSentAt {
            return "Bekapcsolva · utoljára elküldve \(Date(millis: at).formatted(date: .omitted, time: .shortened))"
        }
        return "Bekapcsolva. Az első csomag fél percen belül megy."
    }
}

/// What the child's phone reported about its own setup. "Not reported" is never shown as off.
private struct DeviceChecklist: View {
    let state: ParentState

    var body: some View {
        let d = state.childDevice
        let p = state.protection
        let todo = d.needsAttention(protectionWanted: p.enabled, dnsWanted: !p.familyDns.isEmpty).count + (state.childUsageAccess == false ? 1 : 0)
        Section {
            row("Használati adatok", "chart.bar", state.childUsageAccess)
            row("Megjelenítés más appok felett", "square.on.square", d.overlay)
            row("Értesítések", "bell", d.notifications)
            row("SafeFrame billentyűzet", "keyboard", d.keyboardEnabled)
            status("Helyzet megosztása", "location",
                   d.location == "always" ? ("Mindig", .ok) : d.location == "foreground" ? ("Csak nyitva", .ok)
                   : d.location == "off" ? ("Ki", .bad) : ("Nincs adat", .unknown))
            row("Törlés elleni védelem", "lock.shield", d.uninstallProtection)
            row("Futás a háttérben", "battery.75percent", d.batteryUnrestricted)
            status("Képernyővédelem engedélye", "checkmark.shield",
                   state.childProtectionRunning == true ? ("Fut", .ok)
                   : state.childProtectionRunning == false ? (p.enabled ? ("Indításra vár", .bad) : ("Ki", .unknown)) : ("Nincs adat", .unknown))
            if !p.familyDns.isEmpty {
                status("Családi DNS", "network.badge.shield.half.filled",
                       d.dns == "running" ? ("Fut", .ok) : d.dns == "consent" ? ("Engedélyre vár", .bad) : d.dns == "off" ? ("Nem fut", .bad) : ("Nincs adat", .unknown))
            }
        } header: {
            HStack {
                SfHeader("Csak a gyerek telefonján kapcsolható")
                Spacer()
                if todo > 0 {
                    Text("\(todo) teendő").font(.caption.weight(.bold)).foregroundStyle(SfPalette.page)
                        .padding(.horizontal, 8).padding(.vertical, 3)
                        .background(SfPalette.attention, in: Capsule())
                }
            }
        } footer: {
            SfFooter(todo > 0
                     ? "Ezekhez az Android saját engedélyablaka kell: a gyerek telefonján, a szülői módban, a PIN-kóddal kapcsold be őket."
                     : "Ezekhez az Android saját engedélyablaka kell, ezért csak a gyerek telefonján kapcsolhatók be. Az állapotot a gyerek telefonja küldi.")
        }
        .sfRows()
    }

    private enum Health { case ok, bad, unknown }

    private func row(_ title: String, _ symbol: String, _ v: Bool?) -> some View {
        status(title, symbol, v == true ? ("Rendben", .ok) : v == false ? ("Hiányzik", .bad) : ("Nincs adat", .unknown))
    }

    private func status(_ title: String, _ symbol: String, _ v: (String, Health)) -> some View {
        // 1.6.1: a plain row instead of LabeledContent, which moved a value that did not fit onto its
        // own line under the icon. The title wraps; the status word keeps its line on the right.
        HStack(spacing: 10) {
            RowLabel(title: title, symbol: symbol, tint: v.1 == .bad ? SfPalette.attention : SfPalette.sageLight)
                .layoutPriority(0)
            Spacer(minLength: 4)
            HStack(spacing: 6) {
                Text(v.0)
                Image(systemName: v.1 == .ok ? "checkmark.circle.fill" : v.1 == .bad ? "exclamationmark.circle.fill" : "questionmark.circle")
            }
            .font(.subheadline)
            .foregroundStyle(v.1 == .ok ? SfPalette.positive : v.1 == .bad ? SfPalette.attention : SfPalette.muted)
            .lineLimit(1)
            .fixedSize()
            .layoutPriority(1)
        }
        .accessibilityElement(children: .combine)
    }
}

extension ParentState {
    /// How many things the parent should ask to be fixed on the child's phone (tab badge, alerts).
    var childNeedsAttentionCount: Int {
        var n = childDevice.needsAttention(protectionWanted: protection.enabled, dnsWanted: !protection.familyDns.isEmpty).count
        if childUsageAccess == false { n += 1 }
        return n
    }
}
