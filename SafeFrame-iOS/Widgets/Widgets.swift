import AppIntents
import SafeFrameKit
import SwiftUI
import WidgetKit

// Figma 12:3 / 12:68: parent small (request), medium (ring + quick buttons), large (week +
// signals); child small (ring, clear/tinted), medium (request status); lock-screen accessories.

@main
struct SafeFrameWidgets: WidgetBundle {
    var body: some Widget {
        ParentWidget()
        ChildWidget()
        LockScreenWidget()
        TimeLeftLiveActivity()
        PendingRequestLiveActivity()
        controls
    }

    @WidgetBundleBuilder
    private var controls: some Widget {
        if #available(iOS 18.0, *) {
            PauseControl()
            BedtimeControl()
            PlusFifteenControl()
        }
    }
}

// MARK: - Timeline

struct FamilyEntry: TimelineEntry {
    let date: Date
    let state: FamilyState
    let usage: UsageSnapshot

    var now: Int64 { date.millis }
    var name: String { state.childName.isEmpty ? L("A gyerek") : state.childName }
    var limit: Int { state.limits.dailyLimitMinutes + LimitPolicy.bonusToday(state, now: now) }
    var left: Int? { LimitPolicy.minutesLeft(state, usedMinutes: usage.usedMinutes, now: now) }
    var pending: TimeRequest? { state.requests.first { $0.status == .pending } }
    var progress: Double { limit > 0 ? Double(usage.usedMinutes) / Double(limit) : 0 }

    static var sample: FamilyEntry {
        var s = FamilyState()
        s.childName = "Bence"
        s.requests = [TimeRequest(id: 1, minutes: 25, requestedAt: Date().millis, reason: .finishGame)]
        s.signals = [SafetySignal(category: .bullying, severity: .high, atMillis: Date().millis)]
        var u = UsageSnapshot()
        u.usedMinutes = 84
        u.week = [70, 95, 60, 110, 84, 120, 45]
        return FamilyEntry(date: Date(), state: s, usage: u)
    }
}

struct FamilyProvider: TimelineProvider {
    func placeholder(in _: Context) -> FamilyEntry { .sample }

    func getSnapshot(in context: Context, completion: @escaping (FamilyEntry) -> Void) {
        completion(context.isPreview ? .sample : current())
    }

    /// Refresh every 15 minutes (within WidgetKit's budget); the app and intents reload on change.
    func getTimeline(in _: Context, completion: @escaping (Timeline<FamilyEntry>) -> Void) {
        completion(Timeline(entries: [current()], policy: .after(Date().addingTimeInterval(15 * 60))))
    }

    private func current() -> FamilyEntry { FamilyEntry(date: Date(), state: SharedStore.loadState(), usage: SharedStore.loadUsage()) }
}

/// Dark aurora glass behind every widget; system tinting/clear modes take over when active.
struct WidgetBackground: View {
    var body: some View {
        ZStack {
            SF.midnight
            LinearGradient(colors: [SF.violet.opacity(0.55), SF.auroraBlue.opacity(0.25), .clear],
                           startPoint: .topLeading, endPoint: .bottomTrailing)
        }
    }
}

struct WidgetHeader: View {
    let text: String
    var body: some View {
        HStack(spacing: 6) {
            SFIcon(name: "shield", size: 13).foregroundStyle(SF.periwinkle).widgetAccentable()
            Text(text).font(.system(size: 12, weight: .semibold)).foregroundStyle(SF.text75).lineLimit(1)
        }
    }
}

struct SmallButton: View {
    let title: String
    var icon: String?
    var color: Color = .white
    var filled = false
    let intent: any AppIntent

    var body: some View {
        Button(intent: intent) {
            HStack(spacing: 4) {
                if let icon { SFIcon(name: icon, size: 13).foregroundStyle(filled ? SF.onWhite : color) }
                Text(title).font(.system(size: 12, weight: .semibold)).foregroundStyle(filled ? SF.onWhite : .white)
            }
            .padding(.horizontal, 10)
            .frame(height: 30)
            .background(filled ? Color.white : Color.white.opacity(0.16), in: Capsule())
        }
        .buttonStyle(.plain)
    }
}

// MARK: - Parent

struct ParentWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "safeframe.parent", provider: FamilyProvider()) { entry in
            ParentWidgetView(entry: entry).containerBackground(for: .widget) { WidgetBackground() }
        }
        .configurationDisplayName(L("SafeFrame · Szülő"))
        .description(L("Kérések, a mai idő és gyors gombok."))
        .supportedFamilies([.systemSmall, .systemMedium, .systemLarge])
    }
}

struct ParentWidgetView: View {
    let entry: FamilyEntry
    @Environment(\.widgetFamily) private var family

    var body: some View {
        switch family {
        case .systemSmall: small
        case .systemLarge: large
        default: medium
        }
    }

    @ViewBuilder
    private var small: some View {
        if let r = entry.pending {
            VStack(alignment: .leading, spacing: 6) {
                WidgetHeader(text: entry.name)
                Text(LF("+%d perc", r.minutes)).font(.system(size: 26, weight: .bold)).foregroundStyle(.white)
                Text(r.reason?.title ?? L("Több időt kér")).font(.system(size: 12)).foregroundStyle(SF.text75).lineLimit(1)
                Spacer(minLength: 0)
                HStack(spacing: 6) {
                    SmallButton(title: L("Mehet"), icon: "check", filled: true, intent: ApproveRequestIntent(requestId: r.id, minutes: r.minutes))
                    SmallButton(title: "15", icon: "plus", color: SF.mint, intent: ApproveRequestIntent(requestId: r.id, minutes: 15))
                }
            }
        } else {
            VStack(spacing: 6) {
                WidgetHeader(text: L("Ma"))
                TimeRing(progress: entry.progress, size: 92) {
                    VStack(spacing: 0) {
                        Text(Fmt.hm(entry.usage.usedMinutes)).font(.system(size: 22, weight: .bold)).foregroundStyle(.white)
                        Text(entry.name).font(.system(size: 10, weight: .medium)).foregroundStyle(SF.text65).lineLimit(1)
                    }
                }
            }
        }
    }

    private var medium: some View {
        HStack(spacing: 14) {
            TimeRing(progress: entry.progress, size: 116) {
                VStack(spacing: 0) {
                    Text(Fmt.hm(entry.usage.usedMinutes)).font(.system(size: 26, weight: .bold)).foregroundStyle(.white)
                    Text(entry.name).font(.system(size: 11, weight: .medium)).foregroundStyle(SF.text65)
                }
            }
            VStack(alignment: .leading, spacing: 6) {
                WidgetHeader(text: LF("Ma · %@", entry.name))
                if let s = entry.state.signals.first {
                    HStack(spacing: 6) {
                        Circle().fill(SF.severity(s.severity.level)).frame(width: 8, height: 8)
                        Text(s.category.title).font(.system(size: 14, weight: .semibold)).foregroundStyle(.white).lineLimit(1)
                        Text(Fmt.time(s.atMillis)).font(.system(size: 12)).foregroundStyle(SF.text60)
                    }
                }
                if let left = entry.left {
                    HStack(spacing: 6) {
                        Circle().fill(SF.mint).frame(width: 8, height: 8)
                        Text(LF("%d perc maradt", left)).font(.system(size: 14, weight: .semibold)).foregroundStyle(.white)
                    }
                }
                Spacer(minLength: 0)
                HStack(spacing: 6) {
                    SmallButton(title: "15", icon: "plus", color: SF.mint, intent: PlusFifteenIntent())
                    SmallButton(title: L("Szünet"), icon: "pause", color: SF.sunset, intent: PauseIntentButton())
                    SmallButton(title: L("Alvás"), icon: "moon", color: SF.lilac, intent: BedtimeIntentButton())
                }
            }
            Spacer(minLength: 0)
        }
    }

    private var large: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    WidgetHeader(text: LF("%@ · ezen a héten", entry.name))
                    let avg = entry.usage.week.isEmpty ? 0 : entry.usage.week.reduce(0, +) / entry.usage.week.count
                    Text(LF("Átlag %@ / nap", Fmt.minutes(avg))).font(.system(size: 20, weight: .bold)).foregroundStyle(.white)
                }
                Spacer()
                TimeRing(progress: entry.progress, size: 54) {
                    Text(Fmt.hm(entry.usage.usedMinutes)).font(.system(size: 12, weight: .bold)).foregroundStyle(.white)
                }
            }
            WeekBarsMini(minutes: Array((entry.usage.week + [entry.usage.usedMinutes]).suffix(7)))
            Text(L("Jelzések")).font(.system(size: 13, weight: .semibold)).foregroundStyle(SF.text75)
            ForEach(Array(entry.state.signals.prefix(3).enumerated()), id: \.offset) { _, s in
                HStack(spacing: 8) {
                    Circle().fill(SF.severity(s.severity.level)).frame(width: 8, height: 8)
                    Text("\(s.category.title) · \(s.severity.short)").font(.system(size: 13, weight: .semibold)).foregroundStyle(.white).lineLimit(1)
                    Spacer()
                    Text(Fmt.time(s.atMillis)).font(.system(size: 12)).foregroundStyle(SF.text60)
                }
            }
            Spacer(minLength: 0)
            HStack(spacing: 8) {
                SmallButton(title: L("+15 perc"), icon: "plus", color: SF.mint, intent: PlusFifteenIntent())
                SmallButton(title: L("Szünet"), icon: "pause", color: SF.sunset, intent: PauseIntentButton())
                SmallButton(title: L("Alvásidő"), icon: "moon", color: SF.lilac, intent: BedtimeIntentButton())
            }
        }
    }
}

struct WeekBarsMini: View {
    let minutes: [Int]
    var body: some View {
        let maxValue = max(minutes.max() ?? 1, 1)
        HStack(alignment: .bottom, spacing: 12) {
            ForEach(Array(minutes.enumerated()), id: \.offset) { i, m in
                RoundedRectangle(cornerRadius: 8, style: .continuous)
                    .fill(i == minutes.count - 1 ? AnyShapeStyle(SF.time) : AnyShapeStyle(Color.white.opacity(0.2)))
                    .frame(maxWidth: .infinity)
                    .frame(height: max(10, 78 * CGFloat(m) / CGFloat(maxValue)))
            }
        }
        .frame(height: 78, alignment: .bottom)
    }
}

/// Plain AppIntent wrappers so widget buttons can toggle pause/bedtime.
struct PauseIntentButton: AppIntent {
    static let title: LocalizedStringResource = "Szünet most"
    static let isDiscoverable = false
    func perform() async throws -> some IntentResult {
        let paused = SharedStore.loadState().pauseUntil > Date().millis
        await FamilyActions.quick(paused ? .pauseEnd : .pauseNow)
        return .result()
    }
}

struct BedtimeIntentButton: AppIntent {
    static let title: LocalizedStringResource = "Alvásidő"
    static let isDiscoverable = false
    func perform() async throws -> some IntentResult {
        let on = SharedStore.loadState().bedtimeFrom > 0
        await FamilyActions.quick(on ? .bedtimeEnd : .bedtimeNow)
        return .result()
    }
}

// MARK: - Child

struct ChildWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "safeframe.child", provider: FamilyProvider()) { entry in
            ChildWidgetView(entry: entry).containerBackground(for: .widget) { WidgetBackground() }
        }
        .configurationDisplayName(L("SafeFrame · Gyerek"))
        .description(L("Mennyi idő maradt mára, és mi lett a kéréseddel."))
        .supportedFamilies([.systemSmall, .systemMedium])
    }
}

struct ChildWidgetView: View {
    let entry: FamilyEntry
    @Environment(\.widgetFamily) private var family
    @Environment(\.widgetRenderingMode) private var renderingMode

    var body: some View {
        if family == .systemSmall {
            VStack(spacing: 6) {
                WidgetHeader(text: L("Ma"))
                ZStack {
                    Circle().stroke(Color.white.opacity(0.2), lineWidth: 12)
                    Circle().trim(from: 0, to: 1 - min(entry.progress, 1))
                        .stroke(renderingMode == .fullColor ? AnyShapeStyle(SF.time) : AnyShapeStyle(Color.white),
                                style: StrokeStyle(lineWidth: 12, lineCap: .round))
                        .rotationEffect(.degrees(-90))
                        .widgetAccentable()
                    VStack(spacing: 0) {
                        Text("\(entry.left ?? 0)").font(.system(size: 26, weight: .bold)).foregroundStyle(.white)
                        Text(L("perc")).font(.system(size: 11, weight: .medium)).foregroundStyle(SF.text65)
                    }
                }
                .padding(6)
            }
        } else {
            HStack(spacing: 16) {
                let empty = (entry.left ?? 1) == 0
                ZStack {
                    Circle().stroke(empty ? SF.rose : Color.white.opacity(0.2), lineWidth: 10)
                    if !empty {
                        Circle().trim(from: 0, to: 1 - min(entry.progress, 1)).stroke(SF.time, style: StrokeStyle(lineWidth: 10, lineCap: .round))
                            .rotationEffect(.degrees(-90))
                    }
                    VStack(spacing: 0) {
                        Text("\(entry.left ?? 0)").font(.system(size: 28, weight: .bold)).foregroundStyle(.white)
                        Text(L("perc")).font(.system(size: 11)).foregroundStyle(SF.text65)
                    }
                }
                .frame(width: 100, height: 100)
                VStack(alignment: .leading, spacing: 6) {
                    WidgetHeader(text: "SafeFrame")
                    Text(empty ? L("Mára ennyi volt") : LF("Még %d perc", entry.left ?? 0))
                        .font(.system(size: 20, weight: .bold)).foregroundStyle(.white)
                    if let r = entry.pending {
                        Text(LF("+%d perc kérve", r.minutes)).font(.system(size: 12)).foregroundStyle(SF.text75)
                        HStack(spacing: 4) {
                            SFIcon(name: "clock", size: 13).foregroundStyle(SF.sunset)
                            Text(L("Várakozás…")).font(.system(size: 12, weight: .semibold)).foregroundStyle(.white)
                        }
                        .padding(.horizontal, 10).frame(height: 28).background(Color.white.opacity(0.16), in: Capsule())
                    } else {
                        Button(intent: OpenRequestSheetIntent()) {
                            Text(L("Több időt kérek")).font(.system(size: 12, weight: .semibold)).foregroundStyle(.white)
                                .padding(.horizontal, 12).frame(height: 30).background(SF.primary, in: Capsule())
                        }
                        .buttonStyle(.plain)
                    }
                }
                Spacer(minLength: 0)
            }
        }
    }
}

// MARK: - Lock screen accessories

struct LockScreenWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "safeframe.lockscreen", provider: FamilyProvider()) { entry in
            LockScreenView(entry: entry).containerBackground(for: .widget) { Color.clear }
        }
        .configurationDisplayName(L("SafeFrame · Zárolt képernyő"))
        .description(L("Csak idő, téma és perc – soha tartalom."))
        .supportedFamilies([.accessoryCircular, .accessoryRectangular, .accessoryInline])
    }
}

struct LockScreenView: View {
    let entry: FamilyEntry
    @Environment(\.widgetFamily) private var family

    var body: some View {
        switch family {
        case .accessoryCircular:
            if let r = entry.pending, entry.state.role == .parent {
                VStack(spacing: 0) {
                    SFIcon(name: "clock", size: 16)
                    Text("+\(r.minutes)").font(.system(size: 14, weight: .bold))
                }
            } else {
                Gauge(value: max(0, 1 - entry.progress)) {
                    EmptyView()
                } currentValueLabel: {
                    Text("\(entry.left ?? 0)").font(.system(size: 18, weight: .bold))
                }
                .gaugeStyle(.accessoryCircularCapacity)
                .widgetAccentable()
            }
        case .accessoryRectangular:
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 4) {
                    SFIcon(name: "shield", size: 13)
                    Text(LF("SafeFrame · %@", entry.name)).font(.system(size: 12, weight: .semibold)).lineLimit(1)
                }
                if let r = entry.pending, entry.state.role == .parent {
                    Text(LF("+%d percet kér", r.minutes)).font(.system(size: 16, weight: .bold))
                    Text(L("Koppints a jóváhagyáshoz")).font(.system(size: 12))
                } else {
                    Text(LF("Még %d perc", entry.left ?? 0)).font(.system(size: 16, weight: .bold))
                    ProgressView(value: min(entry.progress, 1)).progressViewStyle(.linear)
                }
            }
        default:
            Text(inline)
        }
    }

    private var inline: String {
        var parts = [LF("%d perc maradt", entry.left ?? 0)]
        if entry.state.limits.downtime.enabled { parts.append(LF("Pihenő %@", Fmt.clock(entry.state.limits.downtime.startMinute))) }
        return parts.joined(separator: " · ")
    }
}
