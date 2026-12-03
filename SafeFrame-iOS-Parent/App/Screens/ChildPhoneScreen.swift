import SafeFrameParentKit
import SwiftUI

// 1.3.0 (Android 2.17.0): what used to be switched in the child's parent mode, set from this
// iPhone, and an honest status line for every remote setting. Wire: `child_settings`, the
// heartbeat report (SafeFrameParentKit `RemoteControl.swift`, docs/PAIRING_PROTOCOL.md §8).

/// "Alkalmazva / Elküldve, vár / régebbi app" under a remote setting. Nothing before the first edit,
/// unless the child's app cannot take this at all.
struct ApplyStatusLine: View {
    @Environment(AppModel.self) private var model
    let area: RemoteArea

    var body: some View {
        let s = model.state
        let state = s.applyState(area)
        if s.sentRevision(area) > 0 || state == .unsupported {
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                StatusDot(color: color(state))
                Text(text(state, s))
                    .font(SfFont.bodySmall).lineSpacing(2)
                    .foregroundStyle(SfPalette.ink2)
                    .fixedSize(horizontal: false, vertical: true)
                    .contentTransition(.opacity)
            }
            .padding(.horizontal, 8)
            .padding(.bottom, 14)
            .sfAnimation(.easeOut(duration: 0.25), value: state)
            .accessibilityElement(children: .combine)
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

/// Settings → "A gyerek telefonja": the child phone's switches, and what only the child's phone can
/// switch on (Android permission dialogs), as its last heartbeat reported it.
struct ChildPhoneScreen: View {
    @Environment(AppModel.self) private var model
    let onBack: () -> Void

    var body: some View {
        let s = model.state
        let c = s.childSettings
        let older = s.childIsOlder
        Page(title: "A gyerek telefonja",
             subtitle: "Ezek a gyerek telefonján érvényesek. A gyerek telefonja a következő szinkronnál alkalmazza és visszaigazolja őket.",
             backLabel: "Beállítások", onBack: onBack) {
            ApplyStatusLine(area: .settings)

            InsetGroup(header: "Beállítások a gyerek telefonján",
                       footer: "Végponttól végpontig titkosítva megy át. A szerver nem látja, mit kapcsoltál.") {
                ToggleRow(title: "Szólás küldés előtt", subtitle: "Kockázatos üzenetnél egy rövid kérdés jelenik meg",
                          glyph: .symbol("keyboard"), isOn: c.keyboardNudges, enabled: !older) { v in
                    var n = c; n.keyboardNudges = v; model.updateChildSettings(n)
                }
                RowDivider()
                ToggleRow(title: "Rezgés a gyerek telefonján", subtitle: "Rövid, halk rezgés gombnyomásra és válaszra",
                          glyph: .symbol("iphone.radiowaves.left.and.right"), isOn: c.haptics, enabled: !older) { v in
                    var n = c; n.haptics = v; model.updateChildSettings(n)
                }
            }

            InsetGroup(header: "Hibakeresés",
                       footer: "Csak a beállítások finomhangolásához. Az észlelési napló kizárólag számokat küld (kategória, pontszám), képet és szöveget soha.") {
                ToggleRow(title: "Debug: biztonság a takarásokon",
                          subtitle: "A gyerek telefonján a fekete takarásokon látszik, mit talált a modell és hány százalékban biztos benne.",
                          glyph: .symbol("ladybug"), isOn: c.plateDebug, enabled: !older) { v in
                    var n = c; n.plateDebug = v; model.updateChildSettings(n)
                }
                RowDivider()
                ToggleRow(title: "Debug: detekciók küldése a szerverre", subtitle: detectionLogLine(s),
                          glyph: .symbol("chart.xyaxis.line"), isOn: c.detectionLog, enabled: !older) { v in
                    var n = c; n.detectionLog = v; model.updateChildSettings(n)
                }
            }

            DeviceChecklist(state: s)

            InsetGroup {
                GroupRow("App a gyerek telefonján", glyph: .sf(.phone), value: s.child.versionName ?? "Nincs adat")
            }
        }
    }

    private func detectionLogLine(_ s: ParentState) -> String {
        let d = s.childDevice
        if !s.childSettings.detectionLog {
            return "Félpercenként elküldi a saját szerverünkre, mit talált a modell és hány százalékban volt biztos benne. Csak számok, kép soha."
        }
        if d.detectionLogFailing == true { return "Bekapcsolva, de a küldés nem sikerül" }
        if let at = d.detectionLogSentAt {
            return "Bekapcsolva · utoljára elküldve: \(Date(millis: at).formatted(date: .omitted, time: .shortened))"
        }
        return "Bekapcsolva. Az első csomag fél percen belül megy."
    }
}

/// What the child's phone reported about its own setup; "not reported" is never shown as off.
private struct DeviceChecklist: View {
    let state: ParentState

    var body: some View {
        let d = state.childDevice
        let p = state.protection
        let todo = d.needsAttention(protectionWanted: p.enabled, dnsWanted: !p.familyDns.isEmpty)
        VStack(alignment: .leading, spacing: 0) {
            InsetGroup(header: "Csak a gyerek telefonján állítható",
                       footer: "Ezekhez az Android saját engedélyablaka kell, ezért csak a gyerek telefonján, a szülői PIN mögött kapcsolhatók be. Az állapotot a gyerek telefonja küldi.") {
                row("Használati adatok", "chart.bar", state.childUsageAccess)
                RowDivider()
                row("Megjelenítés más appok felett", "square.on.square", d.overlay)
                RowDivider()
                row("Értesítések", "bell", d.notifications)
                RowDivider()
                row("SafeFrame billentyűzet", "keyboard", d.keyboardEnabled)
                RowDivider()
                GroupRow("Helyzet megosztása", glyph: .sf(.pin), iconTint: d.location == "off" ? SfPalette.attention : nil,
                         value: d.location == "always" ? "Mindig" : d.location == "foreground" ? "Csak ha nyitva van" : d.location == "off" ? "Ki" : "Nincs adat")
                RowDivider()
                row("Törlés elleni védelem", "lock.shield", d.uninstallProtection)
                RowDivider()
                row("Futás a háttérben", "battery.75percent", d.batteryUnrestricted)
                RowDivider()
                GroupRow("Képernyővédelem engedélye", glyph: .symbol("shield"),
                         iconTint: p.enabled && state.childProtectionRunning == false ? SfPalette.attention : nil,
                         value: state.childProtectionRunning == true ? "Fut" : state.childProtectionRunning == false ? (p.enabled ? "Indításra vár" : "Ki") : "Nincs adat")
                if !p.familyDns.isEmpty {
                    RowDivider()
                    GroupRow("Családi DNS", glyph: .symbol("network.badge.shield.half.filled"),
                             iconTint: d.dns == "consent" || d.dns == "off" ? SfPalette.attention : nil,
                             value: d.dns == "running" ? "Be" : d.dns == "consent" ? "Engedélyre vár" : d.dns == "off" ? "Nem fut" : "Nincs adat")
                }
            }
            if !todo.isEmpty {
                Text("Van, amit a gyerek telefonján kell bekapcsolni: nyisd meg rajta a szülői módot a PIN-kóddal.")
                    .font(SfFont.bodyMedium).foregroundStyle(SfPalette.attention)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.horizontal, 8).padding(.bottom, Sf.groupGap)
            }
        }
    }

    private func row(_ title: String, _ symbol: String, _ v: Bool?) -> some View {
        GroupRow(title, glyph: .symbol(symbol), iconTint: v == false ? SfPalette.attention : nil,
                 value: v == true ? "Rendben" : v == false ? "Hiányzik" : "Nincs adat")
    }
}

extension ParentState {
    /// How many things the parent should ask to be fixed on the child's phone (Settings row badge).
    var childNeedsAttentionCount: Int {
        var n = childDevice.needsAttention(protectionWanted: protection.enabled, dnsWanted: !protection.familyDns.isEmpty).count
        if childUsageAccess == false { n += 1 }
        return n
    }
}
