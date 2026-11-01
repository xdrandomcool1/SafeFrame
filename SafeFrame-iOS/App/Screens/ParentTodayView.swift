import SafeFrameKit
import SwiftUI

/// Figma 6:2 "iOS · Szülő · Ma".
struct ParentTodayView: View {
    @EnvironmentObject private var model: AppModel
    @State private var answering: TimeRequest?
    @State private var showAllSignals = false

    var body: some View {
        Page(aurora: .parent, spacing: 14) {
            LargeTitle(title: L("Ma"), eyebrow: Fmt.today()) {
                Avatar(initial: String(model.childName.prefix(1)).uppercased())
            }

            if model.state.role == .parent && !model.paired {
                NotPairedCard()
            } else {
                HeroCard()
                if let request = model.pendingRequest {
                    RequestCard(request: request, name: model.childName) { answering = request }
                }
                GlassGroup(spacing: 10) {
                    HStack(spacing: 10) {
                        QuickTile(title: L("+15 perc"), icon: "plus", color: SF.mint) { model.plus15() }
                        QuickTile(title: model.isPaused ? L("Szünet vége") : L("Szünet most"),
                                  icon: model.isPaused ? "play" : "pause", color: SF.sunset, active: model.isPaused) { model.togglePause() }
                        QuickTile(title: model.isBedtime ? L("Alvásidő vége") : L("Alvásidő"),
                                  icon: model.isBedtime ? "sun" : "moon", color: SF.lilac, active: model.isBedtime) { model.toggleBedtime() }
                    }
                }
                HStack {
                    Text(L("Jelzések")).font(SFFont.title3).tracking(-0.1).foregroundStyle(.white)
                        .accessibilityAddTraits(.isHeader)
                    Spacer()
                    if model.state.signals.count > 3 {
                        Button(L("Összes")) { showAllSignals = true }
                            .font(.system(size: 15, weight: .semibold)).foregroundStyle(SF.periwinkle)
                    }
                }
                .padding(.horizontal, 4)
                SignalsList(signals: Array(model.state.signals.prefix(3)))
            }
        }
        .sheet(item: $answering) { ApproveRequestSheet(request: $0) }
        .sheet(isPresented: $showAllSignals) { AllSignalsView() }
        .refreshable { await model.refresh() }
    }
}

/// Ring 118 + name, time left and the two chips (p20 gap18 r36 w13).
struct HeroCard: View {
    @EnvironmentObject private var model: AppModel

    var body: some View {
        let used = model.usage.usedMinutes
        let limit = model.limitToday
        HStack(spacing: 18) {
            TimeRing(progress: limit > 0 ? Double(used) / Double(limit) : 0, size: 118) {
                VStack(spacing: 0) {
                    Text(Fmt.hm(used)).font(SFFont.numeral(26)).tracking(-0.13).foregroundStyle(.white)
                    Text(L("ma")).font(SFFont.footnoteMedium).foregroundStyle(SF.text65)
                }
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(LF("%@ használva, keret: %@", Fmt.minutes(used), limit > 0 ? Fmt.minutes(limit) : L("nincs")))

            VStack(alignment: .leading, spacing: 6) {
                Text(model.childName).font(SFFont.title2).tracking(-0.11).foregroundStyle(.white)
                Text(detail).font(SFFont.body).foregroundStyle(SF.text75).fixedSize(horizontal: false, vertical: true)
                if model.state.limits.dailyLimitMinutes > 0 {
                    InfoChip(title: LF("Keret: %@", Fmt.minutes(model.state.limits.dailyLimitMinutes)), icon: "hourglass", color: SF.mint)
                }
                if model.state.limits.downtime.enabled {
                    InfoChip(title: LF("Pihenő %@", Fmt.clock(model.state.limits.downtime.startMinute)), icon: "moon", color: SF.lilac)
                }
            }
            Spacer(minLength: 0)
        }
        .padding(20)
        .sfCard(RoundedRectangle(cornerRadius: 36, style: .continuous), fill: 0.13)
    }

    private var detail: String {
        if model.isPaused { return L("Most szünet van.") }
        if model.isBedtime { return L("Alvásidő van.") }
        guard let left = model.minutesLeft else { return L("Ma nincs időkeret.") }
        return left == 0 ? L("A mai keret elfogyott.") : LF("Még %d perc van mára", left)
    }
}

/// "Bence +25 percet kér" (p16 gap12 r30, Violet→Sunset).
struct RequestCard: View {
    @EnvironmentObject private var model: AppModel
    let request: TimeRequest
    let name: String
    let open: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            Button(action: open) {
                HStack(spacing: 12) {
                    IconTile(icon: "clock", color: .white, size: 40, iconSize: 20, circle: true)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(LF("%@ +%d percet kér", name, request.minutes)).font(SFFont.headlineBold).tracking(-0.085).foregroundStyle(.white)
                        Text(subtitle).font(SFFont.footnoteMedium).foregroundStyle(SF.text75)
                    }
                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)

            HStack(spacing: 10) {
                CapsuleButton(title: L("Most nem")) { model.answer(request, approve: false) }
                CapsuleButton(title: L("Mehet"), icon: "check", filled: true) { model.answer(request, approve: true) }
            }
        }
        .padding(16)
        .sfCard(RoundedRectangle(cornerRadius: 30, style: .continuous), tint: SF.request)
    }

    private var subtitle: String {
        let when = Date().millis - request.requestedAt < 120_000 ? L("most") : Fmt.time(request.requestedAt)
        return [request.reason.map { "„\($0.title)”" }, when].compactMap { $0 }.joined(separator: " · ")
    }
}

struct SignalsList: View {
    let signals: [SafetySignal]

    var body: some View {
        ListGroup {
            if signals.isEmpty {
                VStack(spacing: 6) {
                    Text(L("Nincs jelzés")).font(SFFont.rowTitle).foregroundStyle(.white)
                    Text(L("Ha a SafeFrame valami fontosat észlel, itt látod: témát, időpontot, súlyosságot."))
                        .font(SFFont.footnote).foregroundStyle(SF.text62).multilineTextAlignment(.center)
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 18)
            } else {
                ForEach(Array(signals.enumerated()), id: \.offset) { i, s in
                    if i > 0 { RowSeparator() }
                    ListRow(title: s.category.title, subtitle: "\(s.severity.title) · \(Fmt.time(s.atMillis))",
                            icon: s.category.icon, iconColor: SF.severity(s.severity.level), trailing: {
                        Circle().fill(SF.severity(s.severity.level)).frame(width: 10, height: 10)
                    })
                }
            }
        }
    }
}

struct AllSignalsView: View {
    @EnvironmentObject private var model: AppModel
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Page(aurora: .parent) {
                SignalsList(signals: model.state.signals)
                Text(L("Csak a témát és az időpontot látod. A tartalom a gyerek telefonján marad, és ott sem mentődik."))
                    .font(SFFont.footnote).foregroundStyle(SF.text60).padding(.horizontal, 4)
            }
            .navigationTitle(L("Jelzések"))
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button(L("Kész")) { dismiss() } } }
        }
    }
}

/// Parent phone before pairing: one clear next step.
struct NotPairedCard: View {
    @State private var pairing = false

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            IconTile(icon: "scan", color: SF.periwinkle, size: 44, iconSize: 22, circle: true)
            Text(L("Kösd össze a gyerek telefonjával")).font(SFFont.title2).foregroundStyle(.white)
            Text(L("Olvasd be a QR-kódot a gyerek telefonján (Beállítások → Párosítás). Ezután a kérések és jelzések ide is megérkeznek, titkosítva."))
                .font(SFFont.body).foregroundStyle(SF.text75)
            PrimaryButton(title: L("QR-kód beolvasása"), icon: "scan", height: 58) { pairing = true }
        }
        .padding(20)
        .sfCard(RoundedRectangle(cornerRadius: 36, style: .continuous), fill: 0.13)
        .sheet(isPresented: $pairing) { ParentPairingView() }
    }
}
