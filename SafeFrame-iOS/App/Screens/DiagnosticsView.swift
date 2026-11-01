import SafeFrameKit
import SafeFrameSync
import SwiftUI

/// Settings → "Ellenőrzés": what works on this phone right now, and a button that sends
/// everything at once (PIN, position, today's minutes, signals). Makes "nothing works" findable.
struct DiagnosticsSection: View {
    @EnvironmentObject private var model: AppModel
    @ObservedObject private var location = LocationReporter.shared
    @State private var busy = false
    @State private var tick = Date()

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(L("Ellenőrzés")).font(SFFont.footnoteMedium).foregroundStyle(SF.text60).padding(.leading, 6)
            ListGroup {
                row(L("Közös tároló"), ok: AppGroup.isShared,
                    detail: AppGroup.isShared ? L("Az app és a billentyűzet látja egymást") : L("Nem működik: a billentyűzet jelzései nem érnek át"))
                RowSeparator()
                row(L("Kapcsolat a szerverrel"), ok: lastSync.map { tick.timeIntervalSince($0) < 120 } ?? false,
                    detail: lastSync.map { LF("Utoljára: %@", $0.formatted(.relative(presentation: .named))) } ?? L("Még nem volt sikeres"))
                RowSeparator()
                row(L("Közös PIN-kód"), ok: PinVault.record != nil,
                    detail: PinVault.record.map { LF("Beállítva: %@", Date(millis: $0.setAt).formatted(date: .abbreviated, time: .shortened)) } ?? L("Nincs PIN ezen a telefonon"))
                if !AppFlavor.isParentApp {
                    RowSeparator()
                    row(L("SafeFrame billentyűzet"), ok: keyboardAdded,
                        detail: keyboardAdded ? L("Hozzáadva. A Teljes hozzáférés is kell.") : L("Beállítások → Általános → Billentyűzet → Billentyűzetek"))
                    RowSeparator()
                    row(L("Helyzet megosztása"), ok: location.access == .always || location.access == .whileUsing,
                        detail: location.lastError
                            ?? model.state.location.map { LF("Utoljára elküldve: %@", Date(millis: $0.atMillis).formatted(.relative(presentation: .named))) }
                            ?? L("Még nem ment el helyzet"))
                    RowSeparator()
                    row(L("Utolsó jelzés"), ok: model.state.signals.first != nil,
                        detail: model.state.signals.first.map { "\($0.category.title) · \(Date(millis: $0.atMillis).formatted(.relative(presentation: .named)))" }
                            ?? L("Még nem volt"))
                }
            }
            CapsuleButton(title: busy ? L("Küldés…") : L("Minden küldése most"), height: 48) {
                guard !busy else { return }
                busy = true
                Task {
                    await FamilyActions.sendPin()
                    if !AppFlavor.isParentApp { LocationReporter.shared.sendNow() }
                    await model.refresh()
                    tick = Date()
                    busy = false
                }
            }
            .disabled(busy)
        }
        .sensoryFeedback(.success, trigger: tick)
    }

    private var lastSync: Date? {
        let ms = AppGroup.defaults.object(forKey: "last_sync_ok") as? Int64 ?? 0
        return ms > 0 ? Date(millis: ms) : nil
    }

    private var keyboardAdded: Bool {
        (UserDefaults.standard.array(forKey: "AppleKeyboards") as? [String] ?? []).contains { $0.hasPrefix("com.childsafety.engine.Keyboard") }
    }

    private func row(_ title: String, ok: Bool, detail: String) -> some View {
        ListRow(title: title, subtitle: detail, icon: ok ? "check" : "x", iconColor: ok ? SF.mint : SF.sunset)
    }
}
