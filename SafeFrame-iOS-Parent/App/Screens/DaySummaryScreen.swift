import SafeFrameParentKit
import SwiftUI

// 1.6.0: "Mai összefoglaló" (Android 2.19.0 DaySummaryCard / DaySummaryScreen). The same numbers on
// the card and the page, from `DaySummary` in SafeFrameParentKit: covers from the heartbeat, today's
// signals and time requests, minutes left. A number the child's phone does not send says
// "nincs adat", never 0.

/// On "Ma": three figures and one line; the whole card opens the page.
struct DaySummaryCard: View {
    let state: ParentState
    let now: Int64

    var body: some View {
        let day = DaySummary.of(state, now: now)
        NavigationLink(value: Route.daySummary) {
            VStack(alignment: .leading, spacing: 14) {
                HStack {
                    SfHeader("Mai összefoglaló")
                    Spacer()
                    Image(systemName: "chevron.right").font(.footnote.weight(.semibold)).foregroundStyle(SfPalette.muted)
                }
                // 1.6.1: top-aligned, one numeral style for all three (minutes as a plain number).
                AdaptiveStack(spacing: 10, alignment: .top) {
                    DayFigure(value: day.covered, label: day.covered == nil ? "takarás: nincs adat" : "takarás",
                              accent: (day.covered ?? 0) > 0 ? SfPalette.terra : nil)
                    DayFigure(value: day.requests, label: "időkérés",
                              accent: day.waiting > 0 ? SfPalette.attention : nil)
                    DayFigure(value: day.minutesLeft, label: day.minutesLeft == nil ? "nincs napi keret" : "perc maradt mára",
                              fallback: "–")
                }
                VStack(alignment: .leading, spacing: 2) {
                    Text(line(day).title).font(.subheadline.weight(.semibold)).foregroundStyle(SfPalette.ink)
                    if let detail = line(day).detail {
                        Text(detail).font(.footnote).foregroundStyle(SfPalette.ink2).fixedSize(horizontal: false, vertical: true)
                    }
                }
            }
            .sfCard()
            .contentShape(.rect)
        }
        .buttonStyle(SfPressStyle())
        .accessibilityElement(children: .combine)
        .accessibilityHint("A mai nap részletei")
    }

    private func line(_ d: DaySummary) -> (title: String, detail: String?) {
        if d.quiet {
            return ("Nyugodt nap", d.covered == nil
                    ? "Nem jött jelzés és időkérés. Hogy a védelem takart-e, a gyerek telefonja még nem küldi."
                    : "Nem jött jelzés és időkérés, és a védelem sem takart el semmit.")
        }
        if d.signals > 0 {
            let latest = d.latestSignal.map { "Legutóbb: \(Labels.signal($0.category)), \(Fmt.signalTime($0.atMillis))." }
            return (severityLine(d), latest)
        }
        if d.waiting > 0 { return ("Egy időkérés válaszra vár.", nil) }
        return ("Ma nem történt semmi, amiről tudnod kellene.", nil)
    }
}

/// "Ma 3 jelzés: 1 magas kockázatú, 2 figyelmet érdemlő." Only the severities that occur.
func severityLine(_ d: DaySummary) -> String {
    var parts: [String] = []
    if d.high > 0 { parts.append("\(d.high) magas kockázatú") }
    if d.medium > 0 { parts.append("\(d.medium) figyelmet érdemlő") }
    if d.low > 0 { parts.append("\(d.low) tájékoztató") }
    return "Ma \(d.signals) jelzés: \(parts.joined(separator: ", "))."
}

/// One figure: an Anton numeral that counts up once over a small label, on the raised well. The
/// accent bar marks a number that wants a look, always next to its label (never colour alone).
private struct DayFigure: View {
    let value: Int?
    let label: String
    var accent: Color?
    var fallback = "–"

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Group {
                if let value {
                    CountUpText(value: value).sfNumeral(32, relativeTo: .title1).foregroundStyle(SfPalette.ink)
                } else {
                    Text(fallback).sfNumeral(32, relativeTo: .title1).foregroundStyle(SfPalette.ink2)
                }
            }
            // The bar keeps its place (clear when unused), so the labels line up across the row.
            Capsule().fill(accent ?? .clear).frame(width: 18, height: 3).accessibilityHidden(true)
            Text(label).font(.footnote).foregroundStyle(SfPalette.ink2).fixedSize(horizontal: false, vertical: true)
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background {
            let shape = RoundedRectangle(cornerRadius: 18, style: .continuous)
            shape.fill(LinearGradient(colors: [SfPalette.ink.opacity(0.09), SfPalette.ink.opacity(0.035)], startPoint: .top, endPoint: .bottom))
                .overlay { shape.strokeBorder(LinearGradient(colors: [SfPalette.ink.opacity(0.14), .clear], startPoint: .top, endPoint: .bottom), lineWidth: 1) }
                .overlay(alignment: .topTrailing) {
                    // The figure's accent glows faintly in its corner when it carries one.
                    if let accent { Circle().fill(accent.opacity(0.22)).frame(width: 60).blur(radius: 22).offset(x: 14, y: -14) }
                }
                .clipShape(shape)
        }
    }
}

/// The page: protection, today's signals, time requests by outcome, screen time. Read-only.
struct DaySummaryScreen: View {
    @Environment(AppModel.self) private var model
    @State private var seenBefore: Int64 = 0

    var body: some View {
        let s = model.state
        let now = model.now
        let day = DaySummary.of(s, now: now)
        let midnight = DaySummary.startOfDay(now)
        let today = s.signals.filter { $0.atMillis >= midnight && $0.atMillis <= now }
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

            Section {
                if day.requests == 0 {
                    ContentUnavailableView("Ma nem kért több időt", systemImage: "clock.badge.questionmark",
                                           description: Text("Ha a gyerek több időt kér, itt látod, mi lett vele."))
                        .foregroundStyle(SfPalette.ink2)
                } else {
                    if day.waiting > 0 {
                        Button { model.todayPath.removeAll() } label: {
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
