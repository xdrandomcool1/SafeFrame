import Charts
import SafeFrameParentKit
import SwiftUI

/// "Ma": the child's day at a glance, the pending request, quick actions, the AI protection and
/// the latest signals. Content layer only; the bars and sheets are the system's glass.
struct TodayView: View {
    @Environment(AppModel.self) private var model
    @State private var requestSheet: TimeRequest?
    @State private var showSignals = false
    @State private var showAgreement = false

    var body: some View {
        let s = model.state
        let now = model.now
        NavigationStack {
            ScrollView {
                VStack(spacing: 16) {
                    if model.isDemo { DemoBanner() }
                    if model.offline { OfflineBanner(queued: model.queued) }
                    if let r = s.openRequest(now: now) {
                        RequestCard(request: r, childName: model.childName) { requestSheet = r }
                    }
                    if let sos = s.signals.first(where: { $0.category == .sos && now - $0.atMillis < 3_600_000 }) {
                        SosCard(signal: sos, childName: model.childName)
                    }
                    StatusCard(state: s, now: now, childName: model.childName)
                    QuickActions(state: s, now: now)
                    ProtectionSummary(state: s)
                    if s.child.week.count == 7 { WeekCard(state: s, now: now) }
                    SignalsPreview(signals: s.signals, seenAt: s.signalsSeenAt) { showSignals = true }
                    Button { showAgreement = true } label: {
                        Card {
                            HStack {
                                Label("Megállapodás", systemImage: "hand.raised")
                                    .font(.headline)
                                Spacer()
                                if s.agreement.isConfirmedByBoth {
                                    StatusPill(text: "Mindketten elfogadtátok", systemImage: "checkmark", color: Brand.ok)
                                } else {
                                    StatusPill(text: "\(s.agreement.rules.count) szabály", systemImage: "list.bullet")
                                }
                                Image(systemName: "chevron.right").foregroundStyle(.tertiary)
                            }
                        }
                    }
                    .buttonStyle(.plain)
                }
                .padding(.horizontal)
                .padding(.bottom, 24)
            }
            .background(Color(.systemGroupedBackground))
            .navigationTitle(model.state.childName.isEmpty ? "Ma" : model.state.childName)
            .refreshable { await model.syncOnce() }
            .toolbar {
                if model.isDemo {
                    ToolbarItem(placement: .topBarTrailing) {
                        Menu {
                            Button("Időkérés a gyerektől", systemImage: "hand.raised") { model.demoAskForTime() }
                            Button("SOS a gyerektől", systemImage: "sos") { model.demoSOS() }
                            Divider()
                            Button("Bemutató újraindítása", systemImage: "arrow.counterclockwise") { model.restartDemo() }
                        } label: {
                            Label("Bemutató", systemImage: "theatermask.and.paintbrush")
                        }
                    }
                }
            }
            .sheet(item: $requestSheet) { r in RequestSheet(request: r) }
            .sheet(isPresented: $showSignals) { SignalsView() }
            .sheet(isPresented: $showAgreement) { AgreementView() }
            .onChange(of: model.openRequestId) { _, id in
                if let id, let r = model.state.requests.first(where: { $0.id == id && $0.status == .pending }) { requestSheet = r }
                model.openRequestId = nil
            }
        }
    }
}

private struct DemoBanner: View {
    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: "theatermask.and.paintbrush.fill").foregroundStyle(Brand.accent)
            Text("Bemutató mód – \(DemoChild.childName) telefonját az app szimulálja, a valódi üzenetformátummal.")
                .font(.footnote)
            Spacer(minLength: 0)
        }
        .padding(12)
        .background(Brand.accent.opacity(0.12), in: .rect(cornerRadius: 16, style: .continuous))
    }
}

private struct OfflineBanner: View {
    let queued: Int
    var body: some View {
        Label(queued > 0 ? "Nincs kapcsolat a szerverrel – \(queued) üzenet vár küldésre" : "Nincs kapcsolat a szerverrel",
              systemImage: "wifi.exclamationmark")
            .font(.footnote.weight(.medium))
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(12)
            .background(Brand.warn.opacity(0.14), in: .rect(cornerRadius: 16, style: .continuous))
    }
}

private struct RequestCard: View {
    @Environment(AppModel.self) private var model
    let request: TimeRequest
    let childName: String
    let onMore: () -> Void

    var body: some View {
        Card {
            HStack(alignment: .firstTextBaseline) {
                Label("\(childName) \(request.minutes) percet kér", systemImage: "hand.raised.fill")
                    .font(.headline)
                    .foregroundStyle(Brand.accent)
                Spacer()
                Text(Fmt.relative(request.requestedAt)).font(.caption).foregroundStyle(.secondary)
            }
            if let reason = request.reason {
                Text(Labels.reason(reason)).font(.subheadline).foregroundStyle(.secondary)
            }
            HStack(spacing: 10) {
                Button("Mehet") { model.answer(request.id, approve: true) }
                    .buttonStyle(.borderedProminent)
                Button("+15") { model.answer(request.id, approve: true, minutes: 15) }
                    .buttonStyle(.bordered)
                Button("Most nem") { model.answer(request.id, approve: false) }
                    .buttonStyle(.bordered)
                    .tint(.secondary)
                Spacer()
                Button("Más", systemImage: "slider.horizontal.3", action: onMore)
                    .labelStyle(.iconOnly)
                    .buttonStyle(.bordered)
            }
            .controlSize(.large)
        }
        .overlay { RoundedRectangle(cornerRadius: 24, style: .continuous).stroke(Brand.accent.opacity(0.5), lineWidth: 1.5) }
    }
}

private struct SosCard: View {
    let signal: SafetySignal
    let childName: String

    var body: some View {
        Card(background: Brand.danger) {
            Label("SOS – \(childName) segítséget kért", systemImage: "sos")
                .font(.headline)
                .foregroundStyle(.white)
            Text(Fmt.relative(signal.atMillis)).foregroundStyle(.white.opacity(0.9))
            if let l = signal.location, let url = URL(string: "https://maps.apple.com/?ll=\(l.latitude),\(l.longitude)&q=\(childName.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? "SOS")") {
                Link(destination: url) {
                    Label("Megnyitás a Térképben", systemImage: "map")
                        .frame(maxWidth: .infinity)
                }
                .buttonStyle(.borderedProminent)
                .tint(.white)
                .foregroundStyle(Brand.danger)
            }
        }
    }
}

private struct StatusCard: View {
    let state: ParentState
    let now: Int64
    let childName: String

    var body: some View {
        let limit = LimitPolicy.limitToday(state, now: now)
        let used = state.usedToday(now: now)
        Card {
            HStack(alignment: .center, spacing: 20) {
                UsageRing(used: used, limit: limit)
                    .frame(width: 128, height: 128)
                VStack(alignment: .leading, spacing: 8) {
                    Text("Ma \(Fmt.minutes(used))").font(.title3.weight(.semibold))
                    if limit > 0 {
                        Text(budgetText(limit: limit))
                            .font(.subheadline).foregroundStyle(.secondary)
                    } else {
                        Text("Nincs napi korlát").font(.subheadline).foregroundStyle(.secondary)
                    }
                    pills
                }
                Spacer(minLength: 0)
            }
            Divider()
            HStack(spacing: 16) {
                deviceInfo
                Spacer()
            }
            .font(.footnote)
            .foregroundStyle(.secondary)
        }
    }

    private func budgetText(limit: Int) -> String {
        let bonus = LimitPolicy.bonusToday(state, now: now)
        let base = "Keret: " + Fmt.minutes(limit)
        return bonus > 0 ? base + " (+\(bonus) ráadás)" : base
    }

    @ViewBuilder private var pills: some View {
        VStack(alignment: .leading, spacing: 6) {
            if LimitPolicy.isPaused(state, now: now) {
                StatusPill(text: "Szünet \(Fmt.time(state.pauseUntil))-ig", systemImage: "pause.circle.fill", color: Brand.warn)
            }
            if LimitPolicy.isDowntime(state, now: now) {
                StatusPill(text: "Alvásidő", systemImage: "moon.fill", color: .indigo)
            } else if LimitPolicy.isSchoolTime(state.limits, now: now) {
                StatusPill(text: "Iskolaidő", systemImage: "graduationcap.fill", color: .blue)
            }
        }
    }

    @ViewBuilder private var deviceInfo: some View {
        let c = state.child
        if c.lastSeenAt == 0 {
            Label("Még nem jelentkezett \(childName) telefonja", systemImage: "antenna.radiowaves.left.and.right.slash")
        } else {
            let stale = c.isStale(now: now)
            let seen = Fmt.relative(c.lastSeenAt, now: now)
            Label(stale ? "Utoljára " + seen : "Elérhető · " + seen,
                  systemImage: stale ? "antenna.radiowaves.left.and.right.slash" : "antenna.radiowaves.left.and.right")
                .foregroundStyle(stale ? Brand.warn : Color.secondary)
            if let pct = c.batteryPct {
                Label("\(pct) %", systemImage: c.charging == true ? "battery.100percent.bolt" : pct <= 15 ? "battery.25percent" : "battery.75percent")
                    .foregroundStyle(c.batteryLow ? Brand.danger : .secondary)
            }
        }
    }
}

private struct QuickActions: View {
    @Environment(AppModel.self) private var model
    let state: ParentState
    let now: Int64

    var body: some View {
        let paused = LimitPolicy.isPaused(state, now: now)
        let bedtime = state.bedtimeFrom > 0 && LimitPolicy.isDowntime(state, now: now)
        Card {
            SectionTitle(text: "Gyors műveletek", systemImage: "bolt")
            LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible()), GridItem(.flexible())], spacing: 10) {
                action("+15 perc", "plus.circle.fill", .green) { model.quick(.plus15) }
                if paused {
                    action("Szünet vége", "play.circle.fill", Brand.warn) { model.quick(.pauseEnd) }
                } else {
                    Menu {
                        Button("15 perc") { model.quick(.pauseNow, minutes: 15) }
                        Button("30 perc") { model.quick(.pauseNow, minutes: 30) }
                        Button("1 óra") { model.quick(.pauseNow, minutes: 60) }
                        Button("Holnap reggel 7-ig") { model.quick(.pauseNow, minutes: minutesUntilSevenAM()) }
                        Button("Amíg ki nem kapcsolom") { model.quick(.pauseNow) }
                    } label: {
                        tile("Szünet", "pause.circle.fill", Brand.warn)
                    }
                    .buttonStyle(.plain)
                }
                if bedtime {
                    action("Alvásidő vége", "sun.max.fill", .indigo) { model.quick(.bedtimeEnd) }
                } else {
                    action("Alvásidő most", "moon.fill", .indigo) { model.quick(.bedtimeNow) }
                }
            }
        }
    }

    private func minutesUntilSevenAM() -> Int {
        let cal = Calendar.current
        let nowDate = Date()
        var target = cal.date(bySettingHour: 7, minute: 0, second: 0, of: nowDate) ?? nowDate
        if target <= nowDate { target = cal.date(byAdding: .day, value: 1, to: target) ?? target }
        return max(5, Int(target.timeIntervalSince(nowDate) / 60))
    }

    private func action(_ title: String, _ icon: String, _ color: Color, _ run: @escaping () -> Void) -> some View {
        Button(action: run) { tile(title, icon, color) }
            .buttonStyle(.plain)
    }

    private func tile(_ title: String, _ icon: String, _ color: Color) -> some View {
        VStack(spacing: 8) {
            Image(systemName: icon).font(.title).foregroundStyle(color)
            Text(title).font(.footnote.weight(.semibold)).multilineTextAlignment(.center).lineLimit(2)
        }
        .frame(maxWidth: .infinity, minHeight: 86)
        .background(color.opacity(0.1), in: .rect(cornerRadius: 18, style: .continuous))
        .contentShape(.rect)
    }
}

private struct ProtectionSummary: View {
    let state: ParentState

    private var watchText: String {
        let freq = Labels.frequency(state.protection.frequency).0
        return state.protection.allApps ? "Minden appot figyel · " + freq : "\(state.protection.watchedApps.count) appot figyel · " + freq
    }

    var body: some View {
        Card {
            HStack {
                SectionTitle(text: "AI képernyővédelem", systemImage: "eye.slash")
                Spacer()
                if !state.protection.enabled {
                    StatusPill(text: "Kikapcsolva", systemImage: "pause", color: .secondary)
                } else if state.childProtectionRunning == true {
                    StatusPill(text: "Fut", systemImage: "checkmark.shield.fill", color: Brand.ok)
                } else if state.childProtectionRunning == false {
                    StatusPill(text: "Nem fut", systemImage: "exclamationmark.shield.fill", color: Brand.danger)
                } else {
                    StatusPill(text: "Nincs adat", systemImage: "questionmark", color: .secondary)
                }
            }
            HStack(alignment: .firstTextBaseline, spacing: 6) {
                Text("\(state.child.coveredToday ?? 0)")
                    .font(.system(size: 40, weight: .bold, design: .rounded))
                    .contentTransition(.numericText())
                Text("takarás ma").foregroundStyle(.secondary)
            }
            Text(watchText)
                .font(.footnote).foregroundStyle(.secondary)
            if state.childUsageAccess == false {
                Label("A gyerek telefonján nincs használati hozzáférés: minden appot figyel.", systemImage: "info.circle")
                    .font(.footnote).foregroundStyle(Brand.warn)
            }
            Text("Kép soha nem jön át: csak a takarások száma.")
                .font(.caption).foregroundStyle(.tertiary)
        }
    }
}

private struct WeekCard: View {
    let state: ParentState
    let now: Int64

    var body: some View {
        let labels = Fmt.weekLabels(count: state.child.week.count, now: now)
        let limit = LimitPolicy.dailyLimitFor(state.limits, now: now)
        let summary = WeeklySummary.of(week: state.child.week, signals: state.signals, now: now)
        Card {
            HStack {
                SectionTitle(text: "Az elmúlt 7 nap", systemImage: "chart.bar")
                Spacer()
                Text("átlag \(Fmt.minutes(summary.averageMinutes))").font(.footnote).foregroundStyle(.secondary)
            }
            Chart {
                ForEach(Array(state.child.week.enumerated()), id: \.offset) { i, minutes in
                    BarMark(x: .value("Nap", labels[i]), y: .value("Perc", minutes))
                        .foregroundStyle(i == labels.count - 1 ? Brand.accent : Brand.accent.opacity(0.45))
                        .cornerRadius(6)
                }
                if limit > 0 {
                    RuleMark(y: .value("Korlát", limit))
                        .lineStyle(StrokeStyle(lineWidth: 1, dash: [4, 4]))
                        .foregroundStyle(.secondary)
                        .annotation(position: .top, alignment: .leading) {
                            Text("korlát").font(.caption2).foregroundStyle(.secondary)
                        }
                }
            }
            .chartYAxis { AxisMarks(position: .leading) }
            .frame(height: 160)
            .accessibilityLabel("Heti képernyőidő")
        }
    }
}

private struct SignalsPreview: View {
    let signals: [SafetySignal]
    let seenAt: Int64
    let onAll: () -> Void

    var body: some View {
        Card {
            HStack {
                SectionTitle(text: "Jelzések", systemImage: "bell")
                Spacer()
                Button("Mind", action: onAll).font(.subheadline.weight(.semibold))
            }
            if signals.isEmpty {
                Text("Nincs jelzés. Ha a gyerek telefonja bántó üzenetet, gyanús közeledést vagy felnőtt tartalmat észlel, itt látod – tartalom nélkül.")
                    .font(.footnote).foregroundStyle(.secondary)
            } else {
                ForEach(signals.prefix(3)) { s in SignalRow(signal: s, isNew: s.atMillis > seenAt) }
            }
        }
    }
}

struct SignalRow: View {
    let signal: SafetySignal
    let isNew: Bool

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: Labels.signalIcon(signal.category))
                .font(.title3)
                .foregroundStyle(Labels.severityColor(signal.severity))
                .frame(width: 32)
            VStack(alignment: .leading, spacing: 2) {
                Text(Labels.signal(signal.category)).font(.subheadline.weight(.semibold))
                Text("\(Fmt.relative(signal.atMillis)) · \(Labels.severity(signal.severity))").font(.caption).foregroundStyle(.secondary)
            }
            Spacer()
            if isNew { StatusPill(text: "ÚJ", systemImage: "circle.fill", color: Brand.accent) }
        }
        .accessibilityElement(children: .combine)
    }
}
