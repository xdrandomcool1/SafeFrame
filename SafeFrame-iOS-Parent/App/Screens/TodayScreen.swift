import SafeFrameParentKit
import SwiftUI

/// Parent "Ma" (Android TodayScreen): protection first, the day's one number, the request, what
/// happened today, quick actions, the week and the signals.
struct TodayScreen: View {
    @Environment(AppModel.self) private var model
    @State private var answering: TimeRequest?
    @State private var choosingPause = false
    @State private var allSignals = false
    @State private var seenBefore: Int64 = 0

    var body: some View {
        if allSignals {
            SignalsScreen(seenBefore: seenBefore) { allSignals = false }
        } else {
            page
        }
    }

    private var page: some View {
        let s = model.state
        let now = model.now
        let name = model.childName
        return Page(title: "Ma", subtitle: summary(s, now), eyebrow: Fmt.todayLabel(now)) {
            if !s.childName.isEmpty { Avatar(initial: String(s.childName.prefix(1)).uppercased()) }
        } content: {
            if model.isDemo { DemoBar() }
            if let sos = s.signals.first(where: { $0.category == .sos && now - $0.atMillis < 3_600_000 }) {
                SosCard(signal: sos, name: name)
            }

            ProtectionTop(state: s).sfEntrance(0)
            ChildPhoneStatus(state: s, name: name, now: now).sfEntrance(1)

            HeroCard(state: s, name: name, now: now)
            Spacer().frame(height: 14)

            if let r = s.openRequest(now: now) {
                RequestCard(request: r, name: name) { answering = r }
                Spacer().frame(height: 14)
            }

            DailyDigestCard(state: s, now: now).sfEntrance(3)

            QuickActions(state: s, now: now) { choosingPause = true }.sfEntrance(4)
            Spacer().frame(height: 14)

            if s.child.week.count > 0 { WeeklyReportCard(state: s, now: now).sfEntrance(5) }

            SectionHeader(text: "Jelzések", large: true) {
                if !s.signals.isEmpty {
                    Button("Összes (\(s.signals.count))") { seenBefore = s.signalsSeenAt; allSignals = true }
                        .font(SfFont.label).foregroundStyle(SfPalette.primary).buttonStyle(.plain)
                }
            }
            SurfaceCard(paper: true, padding: .vertical(4)) {
                if s.signals.isEmpty {
                    EmptyState(glyph: .symbol("bell"), title: "Nincs jelzés",
                               text: "Ha a SafeFrame valami fontosat észlel, itt látod: témát, időpontot, súlyosságot.")
                } else {
                    ForEach(Array(s.signals.prefix(5))) { sig in SignalRow(signal: sig, isNew: sig.atMillis > seenBefore) }
                }
            }
            Spacer().frame(height: Sf.groupGap)
        }
        .onAppear {
            seenBefore = s.signalsSeenAt
            model.markSignalsSeen()
        }
        .onChange(of: s.signals.first?.atMillis) { _, _ in model.markSignalsSeen() }
        .onChange(of: model.openRequestId) { _, id in
            if let id, let r = model.state.requests.first(where: { $0.id == id && $0.status == .pending }) { answering = r }
            model.openRequestId = nil
        }
        .sheet(item: $answering) { r in ApproveRequestSheet(request: r) }
        .sheet(isPresented: $choosingPause) { PauseChooser().presentationDetents([.medium]) }
    }

    private func summary(_ s: ParentState, _ now: Int64) -> String {
        let midnight = Calendar.current.startOfDay(for: Date(millis: now)).millis
        let n = s.signals.filter { $0.atMillis >= midnight }.count
        switch n {
        case 0: return "Ma nem történt semmi, amiről tudnod kellene."
        case 1: return "Ma egy jelzés érkezett."
        default: return "Ma \(n) jelzés érkezett."
        }
    }
}

/// Demo mode only: the simulated child's two buttons for a presentation.
private struct DemoBar: View {
    @Environment(AppModel.self) private var model
    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            SectionHeader(text: "Bemutató mód", large: true) {}
            HStack(spacing: 8) {
                CapsuleButton(title: "Időkérés", glyph: .sf(.clock), fullWidth: true) { model.demoAskForTime() }
                CapsuleButton(title: "SOS", glyph: .sf(.phone), fullWidth: true) { model.demoSOS() }
            }
            Spacer().frame(height: Sf.groupGap)
        }
    }
}

private struct SosCard: View {
    let signal: SafetySignal
    let name: String
    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            SurfaceCard(paper: true, padding: .all(20)) {
                HStack(spacing: 10) {
                    StatusDot(color: SfColors.paper.serious)
                    Text("\(name) segítséget kért").font(SfFont.serif(24)).foregroundStyle(SfPalette.paperInk)
                }
                Spacer().frame(height: 8)
                Text("SOS · \(Fmt.signalTime(signal.atMillis))").font(SfFont.bodySmall).foregroundStyle(SfPalette.paperSec)
                if let l = signal.location, let url = mapsURL(l, name) {
                    Spacer().frame(height: 16)
                    CapsuleButton(title: "Megnyitás térképen", filled: true, glyph: .sf(.pin), fullWidth: true) { UIApplication.shared.open(url) }
                }
            }
            Spacer().frame(height: 14)
        }
    }
}

func mapsURL(_ l: ChildLocation, _ name: String) -> URL? {
    URL(string: "https://maps.apple.com/?ll=\(l.latitude),\(l.longitude)&q=\(name.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? "")")
}

private enum ProtectionStatus { case running, stopped, unknown, off }

private func protectionStatus(_ s: ParentState) -> ProtectionStatus {
    if !s.protection.enabled { return .off }
    switch s.childProtectionRunning {
    case true?: return .running
    case false?: return .stopped
    case nil: return .unknown
    }
}

/// The protection at the top of "Ma": off or stopped is the most prominent card; running is a
/// health row; no answer yet is a quiet row.
private struct ProtectionTop: View {
    @Environment(AppModel.self) private var model
    let state: ParentState

    var body: some View {
        switch protectionStatus(state) {
        case .off:
            first(title: "A védelem ki van kapcsolva", body: "Amíg nincs bekapcsolva, a gyerek telefonján semmi nem takaródik el.",
                  action: "Védelem bekapcsolása") { var p = state.protection; p.enabled = true; model.updateProtection(p) }
        case .stopped:
            first(title: "A védelem leállt a gyerek telefonján",
                  body: "A beállítás be van kapcsolva, de a gyerek telefonján most nem fut. Ha újraindul, itt látszik.",
                  action: "Beállítások újraküldése") { model.updateProtection(state.protection) }
        case .unknown:
            InsetGroup {
                GroupRow("Védelem állapota", subtitle: "A védelem be van kapcsolva. Amint a gyerek telefonja jelentkezik, itt látszik, hogy fut-e.",
                         leading: { PlateMark() })
            }
        case .running:
            InsetGroup {
                GroupRow(title: "Védelem állapota", subtitle: healthLine, leading: { PlateMark() },
                         trailing: { StatusDot(color: SfPalette.positive).padding(.leading, 8) })
            }
        }
    }

    private var healthLine: String {
        var parts = ["Fut a gyerek telefonján"]
        if let b = state.child.batteryPct { parts.append("Akku \(b)%") }
        if let c = state.child.coveredToday { parts.append(c > 0 ? "Ma \(c) alkalommal takart" : "Ma még nem takart el semmit") }
        return parts.joined(separator: " · ")
    }

    private func first(title: String, body: String, action: String, run: @escaping () -> Void) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            SectionHeader("Védelem állapota")
            SurfaceCard {
                HStack(spacing: 10) {
                    StatusDot(color: SfPalette.attention)
                    Text(title).font(SfFont.serif(24)).foregroundStyle(SfPalette.ink)
                }
                Spacer().frame(height: 8)
                Text(body).font(SfFont.bodyMedium).foregroundStyle(SfPalette.ink2)
                Spacer().frame(height: 16)
                PrimaryButton(title: action, action: run)
            }
            Spacer().frame(height: 14)
        }
    }
}

/// The child's phone as its heartbeat reports it; quiet when everything is fine.
private struct ChildPhoneStatus: View {
    let state: ParentState
    let name: String
    let now: Int64

    var body: some View {
        let stale = state.child.isStale(now: now)
        let noUsage = state.childUsageAccess == false
        let outdated = (state.child.versionCode ?? Int.max) < 60
        if stale || noUsage || outdated {
            InsetGroup {
                if stale {
                    GroupRow("\(name) telefonja régóta nem jelentkezett",
                             subtitle: "Utoljára \(Fmt.relative(state.child.lastSeenAt, now: now)). Lehet, hogy ki van kapcsolva vagy nincs neten.",
                             glyph: .symbol("info.circle"), iconTint: SfPalette.attention)
                }
                if noUsage {
                    if stale { RowDivider() }
                    GroupRow("\(name) telefonján nincs használati hozzáférés",
                             subtitle: "Így nem működnek a korlátok, és a védelem minden appot néz.",
                             glyph: .symbol("chart.bar"), iconTint: SfPalette.attention)
                }
                if outdated {
                    if stale || noUsage { RowDivider() }
                    GroupRow("\(name) telefonján régebbi SafeFrame fut",
                             subtitle: "Verzió: \(state.child.versionName ?? "?"). Megnyitáskor magától frissül.", glyph: .symbol("info.circle"))
                }
            }
        }
    }
}

/// The one number that matters, on the site's hero: the sandstone arch with the day ring standing
/// in it on a sand disc, the minutes counting up once, then the name, what is left and two chips.
private struct HeroCard: View {
    let state: ParentState
    let name: String
    let now: Int64

    var body: some View {
        let used = state.usedToday(now: now)
        let limit = LimitPolicy.limitToday(state, now: now)
        let left = LimitPolicy.minutesLeft(state, now: now)
        let detail = left == nil ? "Ma nincs időkeret" : left == 0 ? "A mai időkeret elfogyott" : "Még \(left ?? 0) perc van mára"
        VStack(spacing: 0) {
            ArchStage(height: 290) {
                ZStack {
                    Circle().fill(LinearGradient(colors: [SfPalette.cream, SfPalette.creamBottom], startPoint: .top, endPoint: .bottom))
                        .frame(width: 196, height: 196)
                        .shadow(color: Color(hex: 0x3A2A12).opacity(0.45), radius: 24, y: 14)
                    TimeRing(progress: limit > 0 ? Double(used) / Double(limit) : 0, size: 176) {
                        VStack(spacing: 2) {
                            CountUpText(value: used, format: { String(format: "%d:%02d", $0 / 60, $0 % 60) },
                                        font: SfFont.numeral(44), color: SfPalette.paperInk)
                            Text("MA").font(SfFont.labelSmall).tracking(2).foregroundStyle(SfPalette.paperMuted)
                        }
                    }
                    .environment(\.sf, .paper)
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("\(Fmt.minutes(used)) használva, keret: \(limit > 0 ? Fmt.minutes(limit) : "Nincs")")
            }
            VStack(spacing: 8) {
                Text(name).font(SfFont.display(30)).tracking(-1.2).foregroundStyle(SfPalette.ink)
                    .lineLimit(1).minimumScaleFactor(0.7)
                Text(detail).font(SfFont.bodyLarge).foregroundStyle(SfPalette.ink2)
                HStack(spacing: 8) {
                    InfoChip(text: "Keret: \(limit > 0 ? Fmt.minutes(limit) : "Nincs")", glyph: .sf(.hourglass16))
                    if let b = state.child.batteryPct {
                        InfoChip(text: state.child.charging == true ? "Tölt · \(b)%" : "Akku \(b)%",
                                 glyph: .symbol(state.child.charging == true ? "battery.100percent.bolt" : state.child.batteryLow ? "battery.25percent" : "battery.75percent"))
                    }
                }
                .padding(.top, 4)
            }
            .multilineTextAlignment(.center)
            .frame(maxWidth: .infinity)
            .sfEntrance(2)
        }
        .padding(.bottom, 8)
    }
}

/// A waiting request on paper: "Bence +25 percet kér", Most nem / Mehet.
private struct RequestCard: View {
    @Environment(AppModel.self) private var model
    let request: TimeRequest
    let name: String
    let onOpen: () -> Void

    var body: some View {
        SurfaceCard(paper: true, padding: .all(16)) {
            Button(action: onOpen) {
                HStack(spacing: 12) {
                    IconTile(glyph: .sf(.clock), tint: SfColors.paper.accent)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("\(name) +\(request.minutes) percet kér").font(SfFont.titleMedium).foregroundStyle(SfPalette.paperInk)
                        Text(meta).font(SfFont.bodyMedium).foregroundStyle(SfPalette.paperSec)
                    }
                    Spacer(minLength: 0)
                }
                .contentShape(.rect)
            }
            .buttonStyle(.plain)
            Spacer().frame(height: 16)
            HStack(spacing: 8) {
                CapsuleButton(title: "Most nem", fullWidth: true) { model.answer(request.id, approve: false) }
                CapsuleButton(title: "Mehet", filled: true, glyph: .sf(.check), fullWidth: true) { model.answer(request.id, approve: true) }
            }
        }
    }

    private var meta: String {
        let t = model.now - request.requestedAt < 2 * 60_000 ? "most" : Fmt.signalTime(request.requestedAt)
        return [request.reason.map(Labels.reason), t].compactMap { $0 }.joined(separator: " · ")
    }
}

/// "Ma történt": signals by severity, the latest one, the covers today. Nothing on a quiet day.
private struct DailyDigestCard: View {
    let state: ParentState
    let now: Int64

    var body: some View {
        let midnight = Calendar.current.startOfDay(for: Date(millis: now)).millis
        let today = state.signals.filter { $0.atMillis >= midnight }
        let covers = state.child.coveredToday
        if !today.isEmpty || (covers ?? 0) > 0 {
            VStack(alignment: .leading, spacing: 0) {
                SectionHeader("Ma történt")
                SurfaceCard {
                    VStack(alignment: .leading, spacing: 6) {
                        if !today.isEmpty {
                            Text(counts(today)).font(SfFont.titleMedium).foregroundStyle(SfPalette.ink)
                            if let latest = today.max(by: { $0.atMillis < $1.atMillis }) {
                                Text("Legutóbb: \(Labels.signal(latest.category)), \(Fmt.signalTime(latest.atMillis)).")
                                    .font(SfFont.bodyMedium).foregroundStyle(SfPalette.ink2)
                            }
                        }
                        if let c = covers {
                            Text(c > 0 ? "A védelem ma \(c) alkalommal takart el valamit." : "Ma még nem takart el semmit")
                                .font(SfFont.bodySmall).foregroundStyle(SfPalette.muted)
                        }
                    }
                }
                Spacer().frame(height: Sf.groupGap)
            }
        }
    }

    private func counts(_ today: [SafetySignal]) -> String {
        var parts: [String] = []
        let high = today.filter { $0.severity == .high }.count
        let medium = today.filter { $0.severity == .medium }.count
        let low = today.filter { $0.severity == .low }.count
        if high > 0 { parts.append("\(high) magas kockázatú") }
        if medium > 0 { parts.append("\(medium) figyelmet érdemlő") }
        if low > 0 { parts.append("\(low) tájékoztató") }
        return "Ma \(today.count) jelzés érkezett: \(parts.joined(separator: ", "))."
    }
}

private struct QuickActions: View {
    @Environment(AppModel.self) private var model
    let state: ParentState
    let now: Int64
    let onPause: () -> Void

    var body: some View {
        let paused = state.pauseUntil > now
        let bedtime = state.bedtimeFrom > 0 && LimitPolicy.isDowntime(state, now: now)
        HStack(spacing: 8) {
            QuickTile(glyph: .sf(.plus), label: "+15 perc") { model.quick(.plus15) }
            QuickTile(glyph: paused ? .symbol("play") : .sf(.pause), label: paused ? "Szünet vége" : "Szünet", active: paused) {
                if paused { model.quick(.pauseEnd) } else { onPause() }
            }
            QuickTile(glyph: bedtime ? .sf(.sun) : .sf(.moon), label: bedtime ? "Alvásidő vége" : "Alvásidő", active: bedtime) {
                model.quick(bedtime ? .bedtimeEnd : .bedtimeNow)
            }
        }
    }
}

/// "Heti jelentés": total, average, seven bars, the busiest day, share as text.
private struct WeeklyReportCard: View {
    let state: ParentState
    let now: Int64

    var body: some View {
        let week = state.child.week
        let dates = (0..<week.count).map { now - Int64(week.count - 1 - $0) * 86_400_000 }
        let limits = dates.map { LimitPolicy.dailyLimitFor(state.limits, now: $0) }
        let total = week.reduce(0, +)
        let average = week.isEmpty ? 0 : total / week.count
        let busiest = week.indices.max(by: { week[$0] < week[$1] }) ?? 0
        VStack(alignment: .leading, spacing: 0) {
            SectionHeader("Heti jelentés")
            SurfaceCard {
                HStack(alignment: .lastTextBaseline, spacing: 8) {
                    Text(Fmt.minutes(total)).font(SfFont.headlineSmall).foregroundStyle(SfPalette.ink)
                    Text("Összesen").font(SfFont.bodyMedium).foregroundStyle(SfPalette.ink2)
                }
                HStack(alignment: .lastTextBaseline, spacing: 8) {
                    Text(Fmt.minutes(average)).font(SfFont.titleMedium).foregroundStyle(SfPalette.ink)
                    Text("Átlag / nap").font(SfFont.bodyMedium).foregroundStyle(SfPalette.ink2)
                }
                .padding(.top, 2)
                Spacer().frame(height: 16)
                WeekBars(week: week, limits: limits, dayLabels: Fmt.weekLabels(count: week.count, now: now))
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel("Heti jelentés. Összesen \(Fmt.minutes(total)), átlag \(Fmt.minutes(average)) naponta.")
                if week.indices.contains(busiest), week[busiest] > 0 {
                    Text("Legtöbb: \(Fmt.weekdayName(dates[busiest])), \(Fmt.minutes(week[busiest]))")
                        .font(SfFont.bodySmall).foregroundStyle(SfPalette.muted).padding(.top, 12)
                }
                Spacer().frame(height: 16)
                ShareLink(item: shareText(week: week, dates: dates, total: total, average: average)) {
                    HStack(spacing: 6) {
                        Image(systemName: SfIcon.send.symbol).font(.system(size: 15, weight: .medium))
                        Text("Megosztás").font(SfFont.labelLarge)
                    }
                    .foregroundStyle(SfPalette.ink)
                    .frame(maxWidth: .infinity, minHeight: 44)
                    .background(SfPalette.raised, in: Capsule())
                    .overlay { Capsule().strokeBorder(SfPalette.line2, lineWidth: 1) }
                }
                .buttonStyle(.plain)
            }
            Spacer().frame(height: Sf.groupGap)
        }
    }

    private func shareText(week: [Int], dates: [Int64], total: Int, average: Int) -> String {
        let labels = Fmt.weekLabels(count: week.count, now: now)
        let days = week.indices.map { "\(labels[$0]) \(Fmt.minutes(week[$0]))" }.joined(separator: " · ")
        let head = state.childName.isEmpty ? "SafeFrame – heti jelentés" : "SafeFrame – heti jelentés: \(state.childName)"
        return [head, days, "Összesen \(Fmt.minutes(total)), átlag \(Fmt.minutes(average)) naponta."].joined(separator: "\n")
    }
}

struct SignalRow: View {
    let signal: SafetySignal
    var isNew = false
    @Environment(\.sf) private var sf

    var body: some View {
        if signal.category == .explicitImage {
            GroupRow(title: Labels.signal(signal.category), subtitle: subtitle, leading: { PlateMark() }, trailing: { trailing })
        } else {
            GroupRow(Labels.signal(signal.category), subtitle: subtitle, glyph: Labels.signalGlyph(signal.category), trailing: { trailing })
        }
    }

    private var subtitle: String { "\(Labels.severity(signal.severity)) · \(Fmt.signalTime(signal.atMillis))" }

    @ViewBuilder private var trailing: some View {
        if isNew { NewPill().padding(.leading, 8) }
        StatusDot(color: severityColor(signal.severity, sf)).padding(.leading, 8)
    }
}

/// "Jelzések": every signal, filtered by topic; the history can be cleared on this phone.
struct SignalsScreen: View {
    @Environment(AppModel.self) private var model
    let seenBefore: Int64
    let onBack: () -> Void
    @State private var filter: SignalCategory?
    @State private var confirmClear = false

    var body: some View {
        let signals = model.state.signals
        let present = SignalCategory.allCases.filter { c in signals.contains { $0.category == c } }
        let shown = signals.filter { filter == nil || $0.category == filter }
        Page(title: "Jelzések", subtitle: "Az elmúlt 30 nap. Csak téma, időpont és súlyosság; a régebbieket a telefon magától elfelejti.",
             backLabel: "Ma", onBack: onBack) {
            if present.count > 1 {
                FlowLayout {
                    GlassChip(title: "Mind", selected: filter == nil) { filter = nil }
                    ForEach(present, id: \.self) { c in
                        GlassChip(title: Labels.signal(c), selected: filter == c) { filter = filter == c ? nil : c }
                    }
                }
                Spacer().frame(height: Sf.groupGap)
            }
            SurfaceCard(paper: true, padding: .vertical(4)) {
                if shown.isEmpty {
                    EmptyState(glyph: .symbol("bell"), title: "Nincs jelzés",
                               text: "Ha a SafeFrame valami fontosat észlel, itt látod: témát, időpontot, súlyosságot.")
                } else {
                    ForEach(Array(shown.enumerated()), id: \.element.id) { pair in
                        if pair.offset > 0 { RowDivider() }
                        SignalRow(signal: pair.element, isNew: pair.element.atMillis > seenBefore)
                    }
                }
            }
            Spacer().frame(height: Sf.groupGap)
            if !signals.isEmpty {
                InsetGroup(footer: "Csak ezen a telefonon törlődnek. Az új jelzések ugyanúgy megérkeznek.") {
                    GroupRow("Előzmények törlése", glyph: .symbol("trash"), iconTint: SfPalette.negative, titleColor: SfPalette.negative, action: {
                        confirmClear = true
                    })
                }
            }
        }
        .alert("Törlöd a jelzéseket?", isPresented: $confirmClear) {
            Button("Törlés", role: .destructive) { model.clearSignals() }
            Button("Mégse", role: .cancel) {}
        } message: {
            Text("Az összes eddigi jelzés eltűnik erről a telefonról. Ez nem vonható vissza.")
        }
    }
}

/// Android ApproveRequestSheet: avatar, "Bence kérése", +minutes stepper, chips, context, approve / deny.
struct ApproveRequestSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let request: TimeRequest
    @State private var granted: Int

    init(request: TimeRequest) {
        self.request = request
        _granted = State(initialValue: request.minutes)
    }

    var body: some View {
        let s = model.state
        let now = model.now
        let smaller = max(request.minutes / 2 / TimeRequest.stepMinutes * TimeRequest.stepMinutes, TimeRequest.minMinutes)
        let options = [request.minutes - 10, request.minutes, request.minutes + 5]
            .filter { (TimeRequest.minMinutes...TimeRequest.maxMinutes).contains($0) && $0 != smaller }
        let chips = Array(Set(options + [granted])).filter { $0 != smaller }.sorted() + [smaller]
        let limit = LimitPolicy.limitToday(s, now: now)
        let limitText = s.limits.dailyLimitMinutes == 0 ? "Nincs" : Fmt.minutes(limit)
        let used = Fmt.minutes(s.usedToday(now: now))
        SfSheet {
            HStack(spacing: 14) {
                Avatar(initial: String(model.childName.prefix(1)).uppercased())
                VStack(alignment: .leading, spacing: 0) {
                    Text("\(model.childName) kérése").font(SfFont.serif(24)).foregroundStyle(SfPalette.ink)
                    Text([Fmt.signalTime(request.requestedAt), request.reason.map(Labels.reason)].compactMap { $0 }.joined(separator: " · "))
                        .font(SfFont.sans(16)).foregroundStyle(SfPalette.ink2)
                }
            }
            Spacer().frame(height: 24)
            MinuteStepper(minutes: $granted, prefix: "+", unit: "perc ma")
            Spacer().frame(height: 20)
            FlowLayout {
                ForEach(chips, id: \.self) { m in
                    GlassChip(title: m == smaller ? "Csak \(m)" : "\(m)", selected: granted == m) { granted = m }
                }
            }
            Spacer().frame(height: 16)
            HStack(spacing: 10) {
                Image(systemName: SfIcon.hourglass.symbol).font(.system(size: 15)).foregroundStyle(SfPalette.ink2)
                Text(s.limits.downtime.enabled
                     ? "Ma eddig \(used) · keret \(limitText) · pihenőidő \(Fmt.clock(s.limits.downtime.startMinute))"
                     : "Ma eddig \(used) · keret \(limitText)")
                    .font(SfFont.sans(14)).foregroundStyle(SfPalette.ink2)
            }
            .padding(.horizontal, 16).padding(.vertical, 10)
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            .overlay { Capsule().strokeBorder(SfPalette.ink.opacity(0.16), lineWidth: 1) }
            Spacer().frame(height: 16)
            PrimaryButton(title: "Jóváhagyom · +\(granted) perc", glyph: .sf(.check)) {
                model.answer(request.id, approve: true, minutes: granted)
                dismiss()
            }
            Spacer().frame(height: 12)
            CapsuleButton(title: "Most nem", height: 56, fullWidth: true) {
                model.answer(request.id, approve: false)
                dismiss()
            }
        }
        .presentationDetents([.large])
    }
}

/// "Meddig tartson a szünet?": 30 min, 1 h, 2 h, until the morning, until switched off.
private struct PauseChooser: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        let s = model.state
        let morning = s.limits.downtime.enabled ? s.limits.downtime.endMinute : 7 * 60
        let m = LimitPolicy.minuteOfDay(model.now)
        let untilMorning = min(max(m < morning ? morning - m : 24 * 60 - m + morning, 5), ParentReducer.maxPauseMinutes)
        let options: [(String, Int?)] = [("30 percig", 30), ("1 óráig", 60), ("2 óráig", 120),
                                         ("Reggel \(Fmt.clock(morning))-ig", untilMorning), ("Amíg ki nem kapcsolom", nil)]
        SfSheet {
            Text("Meddig tartson a szünet?").font(SfFont.serif(24)).foregroundStyle(SfPalette.ink)
            Spacer().frame(height: 16)
            InsetGroup {
                ForEach(Array(options.enumerated()), id: \.offset) { pair in
                    if pair.offset > 0 { RowDivider(inset: false) }
                    GroupRow(pair.element.0, action: {
                        model.quick(.pauseNow, minutes: pair.element.1)
                        dismiss()
                    })
                }
            }
            SecondaryButton(title: "Mégse", color: SfPalette.ink2) { dismiss() }
        }
    }
}
