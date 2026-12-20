import SafeFrameParentKit
import SwiftUI

// 1.6.0: "Mai összefoglaló" (Android 2.19.0 DaySummaryCard / DaySummaryScreen). The same numbers on
// the card and the page, from `DaySummary` in SafeFrameParentKit: covers from the heartbeat, today's
// signals and time requests, minutes left. A number the child's phone does not send says
// "nincs adat", never 0.
//
// 4.0.0: the big summary card moved off "Ma" (one compact link opens this page instead), and the
// week chart and the check-ins moved here from the "Ma" scroll.

/// "Ma 3 jelzés: 1 magas kockázatú, 2 figyelmet érdemlő." Only the severities that occur.
func severityLine(_ d: DaySummary) -> String {
    var parts: [String] = []
    if d.high > 0 { parts.append("\(d.high) magas kockázatú") }
    if d.medium > 0 { parts.append("\(d.medium) figyelmet érdemlő") }
    if d.low > 0 { parts.append("\(d.low) tájékoztató") }
    return "Ma \(d.signals) jelzés: \(parts.joined(separator: ", "))."
}

/// The page: protection, today's signals, check-ins, time requests, screen time, the week.
/// Read-only. 4.0.0: the week chart and the check-ins moved here from the "Ma" scroll.
struct DaySummaryScreen: View {
    @Environment(AppModel.self) private var model
    @State private var seenBefore: Int64 = 0

    var body: some View {
        let s = model.state
        let now = model.now
        let day = DaySummary.of(s, now: now)
        let midnight = DaySummary.startOfDay(now)
        let today = s.signals.filter { $0.atMillis >= midnight && $0.atMillis <= now }
        let checkIns = CheckIns.recent(s.checkIns, now: now, windowMs: CheckInsCard.windowMs)
        List {
            Section {
                // 1.6.1: whether the protection runs, from the parent's setting and the heartbeat.
                FactRow(title: "Védelem a gyerek telefonján", value: protectionText(s), symbol: "checkmark.shield",
                        tint: s.protection.enabled && s.childProtectionRunning == false ? SfPalette.attention : SfPalette.sageLight,
                        valueColor: s.protection.enabled && s.childProtectionRunning == true ? SfPalette.positive : SfPalette.ink2)
                HStack(spacing: 14) {
                    PlateMark()
                    Text("Eltakart tartalom").foregroundStyle(SfPalette.ink)
                    Spacer()
                    Text(day.covered.map(String.init) ?? "Nincs adat")
                        .foregroundStyle(day.covered == nil ? SfPalette.muted : SfPalette.ink2)
                        .monospacedDigit()
                }
                .accessibilityElement(children: .combine)
            } header: {
                SfHeader("Védelem")
            } footer: {
                SfFooter(day.covered == nil
                         ? "A gyerek telefonján régebbi SafeFrame fut, ezért nem küldi, hányszor takart. Frissítés után itt látszik."
                         : "Csak a darabszám jön át. Hogy mi volt a képernyőn, azt senki nem látja, te sem.")
            }
            .sfRows()

            Section {
                if today.isEmpty {
                    ContentUnavailableView("Ma nem jött jelzés", systemImage: "bell.slash",
                                           description: Text("Ha a SafeFrame valami fontosat észlel, itt látod: témát, időpontot, súlyosságot."))
                        .foregroundStyle(SfPalette.ink2)
                } else {
                    Text(severityLine(day)).font(.subheadline.weight(.semibold)).foregroundStyle(SfPalette.ink2)
                    ForEach(today) { SignalLine(signal: $0, isNew: $0.atMillis > seenBefore) }
                }
            } header: {
                SfHeader("Mai jelzések")
            }
            .sfRows()

            // 4.0.0: the check-ins moved here from the "Ma" scroll (the card keeps its own title).
            if !checkIns.isEmpty {
                Section {
                    CheckInsCard(checkIns: checkIns)
                        .listRowInsets(EdgeInsets())
                        .listRowBackground(Color.clear)
                }
            }

            Section {
                if day.requests == 0 {
                    ContentUnavailableView("Ma nem kért több időt", systemImage: "clock.badge.questionmark",
                                           description: Text("Ha a gyerek több időt kér, itt látod, mi lett vele."))
                        .foregroundStyle(SfPalette.ink2)
                } else {
                    if day.waiting > 0 {
                        Button {
                            model.tab = .today
                            model.todayPath.removeAll()
                        } label: {
                            FactRow(title: "Válaszra vár", value: "\(day.waiting)", symbol: "clock", tint: SfPalette.attention)
                        }
                        .buttonStyle(.plain)
                        .accessibilityHint("Vissza a Ma oldalra, ott válaszolhatsz")
                    }
                    if day.approved > 0 { FactRow(title: "Jóváhagyva", value: "\(day.approved)", symbol: "checkmark", tint: SfPalette.positive) }
                    if day.denied > 0 { FactRow(title: "Elutasítva", value: "\(day.denied)", symbol: "xmark", tint: SfPalette.ink2) }
                    if day.expired > 0 { FactRow(title: "Lejárt, válasz nélkül", value: "\(day.expired)", symbol: "timer", tint: SfPalette.muted) }
                    if day.grantedMinutes > 0 { FactRow(title: "Ma adott plusz idő", value: "+\(Fmt.minutes(day.grantedMinutes))", symbol: "plus.circle") }
                }
            } header: {
                SfHeader("Időkérések")
            }
            .sfRows()

            Section {
                FactRow(title: "Ma eddig", value: Fmt.minutes(day.usedMinutes), symbol: "hourglass")
                if day.limitMinutes > 0 {
                    FactRow(title: "Mai keret, plusz idővel", value: Fmt.minutes(day.limitMinutes), symbol: "gauge.with.dots.needle.33percent")
                    FactRow(title: "Maradt", value: Fmt.minutes(day.minutesLeft ?? 0), symbol: "timer",
                            valueColor: day.minutesLeft == 0 ? SfPalette.negative : SfPalette.ink2)
                    ProgressView(value: min(Double(day.usedMinutes) / Double(day.limitMinutes), 1))
                        .tint(day.minutesLeft == 0 ? SfPalette.negative : SfPalette.terra)
                        .accessibilityHidden(true)
                }
            } header: {
                SfHeader("Képernyőidő")
            } footer: {
                if day.limitMinutes == 0 { SfFooter("Ma nincs napi keret beállítva.") }
            }
            .sfRows()

            // 4.0.0: the week moved here from the "Ma" scroll (the card keeps its own header).
            if !s.child.week.isEmpty {
                Section {
                    WeekCard(state: s, now: now)
                        .listRowInsets(EdgeInsets())
                        .listRowBackground(Color.clear)
                }
            }
        }
        .sfPageBackground(branch: false)
        .navigationTitle("Mai összefoglaló")
        .navigationSubtitle(Fmt.todayLabel(now))
        .navigationBarTitleDisplayMode(.large)
        .refreshable { await model.syncOnce() }
        .onAppear { seenBefore = s.signalsSeenAt }
    }

    /// "Not reported yet" is never shown as "off" (the Android rule, GEMINI.md §24).
    private func protectionText(_ s: ParentState) -> String {
        guard s.protection.enabled else { return "Ki van kapcsolva" }
        switch s.childProtectionRunning {
        case true?: return "Fut"
        case false?: return "Leállt"
        case nil: return "Még nem jelentett"
        }
    }
}

/// The week: total and average, seven bars, the busiest day, share as text.
/// 4.0.0: moved here from the "Ma" scroll.
private struct WeekCard: View {
    let state: ParentState
    let now: Int64

    var body: some View {
        let week = state.child.week
        let dates = (0..<week.count).map { now - Int64(week.count - 1 - $0) * 86_400_000 }
        let limits = dates.map { LimitPolicy.dailyLimitFor(state.limits, now: $0) }
        let total = week.reduce(0, +)
        let average = week.isEmpty ? 0 : total / week.count
        let busiest = week.indices.max(by: { week[$0] < week[$1] }) ?? 0
        let labels = Fmt.weekLabels(count: week.count, now: now)
        VStack(alignment: .leading, spacing: 14) {
            HStack(alignment: .firstTextBaseline) {
                SfHeader("Az elmúlt 7 nap")
                Spacer()
                ShareLink(item: shareText(week: week, labels: labels, total: total, average: average)) {
                    Image(systemName: "square.and.arrow.up").font(.subheadline.weight(.medium))
                }
                .buttonStyle(.bordered)
                .buttonBorderShape(.circle)
                .tint(SfPalette.ink2)
                .accessibilityLabel("Heti összesítő megosztása")
            }
            AdaptiveStack(spacing: 18, alignment: .firstTextBaseline) {
                VStack(alignment: .leading, spacing: 0) {
                    Text(Fmt.minutes(total)).sfDisplay(24, relativeTo: .title2).foregroundStyle(SfPalette.ink)
                    Text("összesen").font(.footnote).foregroundStyle(SfPalette.ink2)
                }
                VStack(alignment: .leading, spacing: 0) {
                    Text(Fmt.minutes(average)).sfDisplay(24, relativeTo: .title2).foregroundStyle(SfPalette.ink)
                    Text("átlag naponta").font(.footnote).foregroundStyle(SfPalette.ink2)
                }
            }
            .accessibilityElement(children: .combine)
            WeekChart(week: week, limits: limits, labels: labels)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("Napi képernyőidő: " + week.indices.map { "\(labels[$0]) \(Fmt.minutes(week[$0]))" }.joined(separator: ", "))
            if week.indices.contains(busiest), week[busiest] > 0 {
                Text("Legtöbb: \(Fmt.weekdayName(dates[busiest])), \(Fmt.minutes(week[busiest])). A vonás a napi keret.")
                    .font(.footnote).foregroundStyle(SfPalette.muted)
            }
        }
        .sfCard()
    }

    private func shareText(week: [Int], labels: [String], total: Int, average: Int) -> String {
        let days = week.indices.map { "\(labels[$0]) \(Fmt.minutes(week[$0]))" }.joined(separator: " · ")
        let head = state.childName.isEmpty ? "SafeFrame – heti összesítő" : "SafeFrame – heti összesítő: \(state.childName)"
        return [head, days, "Összesen \(Fmt.minutes(total)), átlag \(Fmt.minutes(average)) naponta."].joined(separator: "\n")
    }
}

/// 1.7.2: "Megérkeztem" / "Elindultam" of the last 12 hours, at most three. Nothing without one.
/// 4.0.0: moved here from the "Ma" scroll.
private struct CheckInsCard: View {
    static let windowMs: Int64 = 12 * 3_600_000
    let checkIns: [CheckIn]

    var body: some View {
        if !checkIns.isEmpty {
            VStack(alignment: .leading, spacing: 12) {
                Text("Jelentkezések").font(.headline).foregroundStyle(SfPalette.ink)
                ForEach(checkIns.prefix(3)) { c in
                    HStack(spacing: 10) {
                        Image(systemName: c.kind == .arrived ? "checkmark.circle.fill" : "figure.walk")
                            .foregroundStyle(SfPalette.sand).frame(width: 24)
                        Text([Labels.checkIn(c.kind), c.place].compactMap { $0 }.joined(separator: " · "))
                            .font(.subheadline).foregroundStyle(SfPalette.ink)
                        Spacer(minLength: 4)
                        Text(Fmt.signalTime(c.atMillis)).font(.footnote).foregroundStyle(SfPalette.ink2)
                    }
                    .accessibilityElement(children: .combine)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .sfCard()
        }
    }
}
