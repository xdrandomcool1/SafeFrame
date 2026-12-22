import AppIntents
import SafeFrameParentKit
import SwiftUI
import UIKit
import WidgetKit

// Home Screen (small / medium / large) and Lock Screen (circular / rectangular / inline) widgets.
// Static drawings of the App Group snapshot: nothing animates, nothing loops; the only moving text
// is the system's own timer (`Text(_:style: .timer)`) on an active SOS.

struct ChildStatusWidget: Widget {
    static let kind = "SafeFrameChildStatus"

    var body: some WidgetConfiguration {
        AppIntentConfiguration(kind: Self.kind, intent: SelectChildIntent.self, provider: ChildStatusProvider()) { entry in
            ChildStatusView(entry: entry)
        }
        .configurationDisplayName("SafeFrame Szülő")
        .description("Mennyi idő maradt mára, fut-e a védelem, és a kérések egy koppintással.")
        .supportedFamilies([.systemSmall, .systemMedium, .systemLarge])
    }
}

struct ChildGlanceWidget: Widget {
    static let kind = "SafeFrameChildGlance"

    var body: some WidgetConfiguration {
        AppIntentConfiguration(kind: Self.kind, intent: SelectChildIntent.self, provider: ChildStatusProvider()) { entry in
            ChildGlanceView(entry: entry)
        }
        .configurationDisplayName("SafeFrame Szülő – zárolási képernyő")
        .description("A hátralévő idő, hol van a gyerek és mennyi az akkuja.")
        .supportedFamilies([.accessoryCircular, .accessoryRectangular, .accessoryInline])
    }
}

// MARK: Fonts

enum WidgetFont {
    /// Anton (bundled in the extension, OFL) for the big figure, SF condensed black without it.
    static func numeral(_ size: CGFloat) -> Font {
        UIFont(name: "Anton-Regular", size: size) != nil ? .custom("Anton-Regular", size: size) : .system(size: size, weight: .black).width(.condensed)
    }
}

// MARK: Home Screen

struct ChildStatusView: View {
    let entry: ChildEntry
    @Environment(\.widgetFamily) private var family

    var body: some View {
        Group {
            if let snap = entry.snapshot, snap.paired, let child = entry.child {
                switch family {
                case .systemSmall: SmallChildView(child: child, entry: entry)
                case .systemMedium: MediumChildView(child: child, entry: entry)
                default: LargeChildView(child: child, entry: entry)
                }
            } else {
                OpenAppPlaceholder(paired: entry.snapshot?.paired == true || entry.snapshot == nil)
            }
        }
        .foregroundStyle(SfWidgetPalette.ink)
        .containerBackground(for: .widget) { SfWidgetPalette.background }
    }
}

/// No snapshot (App Group refused or nothing written yet), or not paired.
struct OpenAppPlaceholder: View {
    /// False: the app runs but no child is paired yet.
    let paired: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Image(systemName: "leaf.fill").font(.title3).foregroundStyle(SfWidgetPalette.sageLight)
            Spacer(minLength: 0)
            Text("Nyisd meg az appot").font(.headline)
            Text(paired ? "A SafeFrame Szülő itt mutatja a gyereked napját." : "Párosítsd a gyereked telefonját az appban.")
                .font(.caption).foregroundStyle(SfWidgetPalette.ink2)
                .lineLimit(3)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
        .widgetURL(WidgetDeepLink.today(child: nil, request: nil).url)
    }
}

/// The time-left dial, as on the app's day card: ticks around, the time left as an ember arc. Static.
struct TimeRing: View {
    let child: WidgetChild
    let now: Int64
    var size: CGFloat = 68
    var line: CGFloat = 7

    var body: some View {
        let left = child.minutesLeft(now: now)
        let fraction = child.fractionLeft(now: now)
        ZStack {
            // 60 ticks: at a widget's size the app's 120 would run together.
            let step = (size - line) * .pi / 60
            Circle().stroke(SfWidgetPalette.ink.opacity(0.28), style: StrokeStyle(lineWidth: line, dash: [step * 0.35, step * 0.65]))
                .padding(line / 2)
            if let fraction {
                Circle()
                    .trim(from: 0, to: max(fraction, 0.001))
                    .stroke(AngularGradient(colors: [Color(.sRGB, red: 1, green: 0.886, blue: 0.722), SfWidgetPalette.ember, SfWidgetPalette.emberDeep],
                                            center: .center, startAngle: .degrees(0), endAngle: .degrees(max(360 * fraction, 1))),
                            style: StrokeStyle(lineWidth: line, lineCap: .butt))
                    .rotationEffect(.degrees(-90))
                    .padding(line / 2)
                    .widgetAccentable()
            }
            VStack(spacing: -2) {
                if let left {
                    Text("\(left)").font(WidgetFont.numeral(size * 0.36)).foregroundStyle(SfWidgetPalette.figure).minimumScaleFactor(0.6)
                    Text("perc").font(.system(size: size * 0.13, weight: .medium)).foregroundStyle(SfWidgetPalette.ink2)
                } else if child.isSameDay(now: now), child.limitMinutes == nil {
                    Image(systemName: "infinity").font(.system(size: size * 0.26, weight: .semibold))
                    Text("nincs keret").font(.system(size: size * 0.12, weight: .medium)).foregroundStyle(SfWidgetPalette.ink2)
                } else {
                    Text("–").font(WidgetFont.numeral(size * 0.34))
                    Text("nincs adat").font(.system(size: size * 0.12, weight: .medium)).foregroundStyle(SfWidgetPalette.ink2)
                }
            }
        }
        .frame(width: size, height: size)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(left.map { "Még \(WidgetText.minutes($0)) van mára" } ?? "A hátralévő idő nem ismert")
    }
}

struct ProtectionChip: View {
    let child: WidgetChild
    var iconOnly = false

    var body: some View {
        let p = WidgetText.protection(child.protection)
        let tint: Color = switch child.protection {
        case .running: SfWidgetPalette.positive
        case .stopped: SfWidgetPalette.negative
        case .unknown, .off: SfWidgetPalette.muted
        }
        if iconOnly {
            Image(systemName: p.symbol).foregroundStyle(tint).accessibilityLabel(p.text)
        } else {
            Label(p.text, systemImage: p.symbol).font(.caption2.weight(.medium)).foregroundStyle(tint).lineLimit(1)
        }
    }
}

/// "Szünet 18:30-ig", "Alvásidő", or the newest alert.
struct StatusLine: View {
    let child: WidgetChild
    let now: Int64

    var body: some View {
        if let until = child.pausedUntil, until > now {
            Label("Szünet \(WidgetText.time(until))-ig", systemImage: "pause.circle.fill").foregroundStyle(SfWidgetPalette.attention)
        } else if child.downtime {
            Label("Alvásidő", systemImage: "moon.fill").foregroundStyle(SfWidgetPalette.ink2)
        } else if let a = child.lastAlert {
            Label("\(WidgetText.signal(a.category)) · \(WidgetText.time(a.at))", systemImage: WidgetText.signalSymbol(a.category))
                .foregroundStyle(a.severity == .high ? SfWidgetPalette.negative : a.severity == .medium ? SfWidgetPalette.attention : SfWidgetPalette.ink2)
        } else {
            Label("Nincs jelzés", systemImage: "checkmark.circle").foregroundStyle(SfWidgetPalette.ink2)
        }
    }
}

/// An active SOS takes the whole widget: name, time since, and a tap opens the map.
struct SosBlock: View {
    let child: WidgetChild
    let sos: WidgetSos
    var compact = false

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Image(systemName: "sos.circle.fill").font(compact ? .title2 : .title).foregroundStyle(SfWidgetPalette.negative)
                Spacer(minLength: 0)
                Text(Date(millis: sos.at), style: .timer).font(.caption.monospacedDigit()).foregroundStyle(SfWidgetPalette.ink2)
                    .multilineTextAlignment(.trailing)
            }
            Spacer(minLength: 0)
            Text("\(child.name) segítséget kér").font(.headline).lineLimit(2)
            Text("SOS · \(WidgetText.time(sos.at)) · \(WidgetText.place(child.location))").font(.caption).foregroundStyle(SfWidgetPalette.ink2).lineLimit(1)
        }
    }
}

struct SmallChildView: View {
    let child: WidgetChild
    let entry: ChildEntry

    var body: some View {
        let now = entry.now
        if let sos = child.activeSos(now: now) {
            SosBlock(child: child, sos: sos, compact: true)
                .widgetURL(WidgetDeepLink.location(child: child.id).url)
        } else {
            let open = child.openRequests(now: now)
            VStack(alignment: .leading, spacing: 6) {
                HStack(alignment: .firstTextBaseline) {
                    Text(child.name).font(.headline).lineLimit(1)
                    Spacer(minLength: 4)
                    ProtectionChip(child: child, iconOnly: true).font(.subheadline)
                }
                HStack(spacing: 10) {
                    TimeRing(child: child, now: now, size: 62, line: 6)
                    if !open.isEmpty {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("\(open.count)").font(WidgetFont.numeral(24)).foregroundStyle(SfWidgetPalette.terra)
                            Text(open.count == 1 ? "kérés" : "kérés vár").font(.caption2).foregroundStyle(SfWidgetPalette.ink2)
                        }
                    }
                }
                Spacer(minLength: 0)
                StatusLine(child: child, now: now).font(.caption2).lineLimit(1)
            }
            .widgetURL(WidgetDeepLink.today(child: child.id, request: open.first?.id).url)
        }
    }
}

struct MediumChildView: View {
    let child: WidgetChild
    let entry: ChildEntry

    var body: some View {
        let now = entry.now
        if let sos = child.activeSos(now: now) {
            HStack(spacing: 12) {
                SosBlock(child: child, sos: sos)
                SosLinks(childId: child.id, hasLocation: sos.hasLocation)
            }
            .widgetURL(WidgetDeepLink.location(child: child.id).url)
        } else {
            HStack(alignment: .top, spacing: 14) {
                VStack(alignment: .leading, spacing: 6) {
                    Text(child.name).font(.headline).lineLimit(1)
                    TimeRing(child: child, now: now, size: 70, line: 7)
                    ProtectionChip(child: child)
                }
                .frame(width: 104, alignment: .leading)
                VStack(alignment: .leading, spacing: 8) {
                    let requests = entry.openRequests
                    if let first = requests.first {
                        RequestRow(child: first.child, request: first.request, now: now, showName: true)
                        if requests.count > 1 {
                            Text("+\(requests.count - 1) további kérés").font(.caption2).foregroundStyle(SfWidgetPalette.ink2)
                        }
                    } else {
                        FactsColumn(child: child, now: now)
                    }
                    Spacer(minLength: 0)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .widgetURL(WidgetDeepLink.today(child: child.id, request: nil).url)
        }
    }
}

struct LargeChildView: View {
    let child: WidgetChild
    let entry: ChildEntry

    var body: some View {
        let now = entry.now
        let kids = entry.showsEveryone ? Array(entry.snapshot?.children.prefix(4) ?? []) : [child]
        VStack(alignment: .leading, spacing: 10) {
            ForEach(kids) { c in
                if let sos = c.activeSos(now: now) {
                    HStack {
                        SosBlock(child: c, sos: sos, compact: true)
                        SosLinks(childId: c.id, hasLocation: sos.hasLocation)
                    }
                    .frame(maxHeight: 96)
                } else if kids.count == 1 {
                    HStack(alignment: .top, spacing: 14) {
                        TimeRing(child: c, now: now, size: 84, line: 8)
                        VStack(alignment: .leading, spacing: 5) {
                            Text(c.name).font(.title3.weight(.semibold)).lineLimit(1)
                            ProtectionChip(child: c)
                            FactsColumn(child: c, now: now)
                        }
                    }
                } else {
                    Link(destination: WidgetDeepLink.today(child: c.id, request: nil).url) {
                        HStack(spacing: 10) {
                            TimeRing(child: c, now: now, size: 40, line: 4)
                            VStack(alignment: .leading, spacing: 1) {
                                Text(c.name).font(.subheadline.weight(.semibold)).lineLimit(1)
                                Text(WidgetText.place(c.location)).font(.caption2).foregroundStyle(SfWidgetPalette.ink2).lineLimit(1)
                            }
                            Spacer(minLength: 0)
                            ProtectionChip(child: c, iconOnly: true)
                        }
                    }
                }
            }
            Rectangle().fill(SfWidgetPalette.hairline).frame(height: 1)
            let requests = entry.openRequests
            if requests.isEmpty {
                Label("Nincs nyitott kérés", systemImage: "checkmark.circle").font(.caption).foregroundStyle(SfWidgetPalette.ink2)
                if kids.count == 1 { StatusLine(child: child, now: now).font(.caption).lineLimit(1) }
            } else {
                ForEach(Array(requests.prefix(kids.count > 1 ? 2 : 3))) { item in
                    RequestRow(child: item.child, request: item.request, now: now, showName: true)
                }
                if requests.count > (kids.count > 1 ? 2 : 3) {
                    Text("További kérések az appban").font(.caption2).foregroundStyle(SfWidgetPalette.ink2)
                }
            }
            Spacer(minLength: 0)
        }
        .widgetURL(WidgetDeepLink.today(child: entry.showsEveryone ? nil : child.id, request: nil).url)
    }
}

/// Place, battery, last report and the status line.
struct FactsColumn: View {
    let child: WidgetChild
    let now: Int64

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Label(WidgetText.place(child.location), systemImage: "mappin.and.ellipse").lineLimit(1)
            if let battery = WidgetText.battery(child.batteryPct, charging: child.charging) {
                Label(battery, systemImage: WidgetText.batterySymbol(child.batteryPct, charging: child.charging))
                    .foregroundStyle((child.batteryPct ?? 100) <= 15 && child.charging != true ? SfWidgetPalette.attention : SfWidgetPalette.ink2)
            }
            StatusLine(child: child, now: now).lineLimit(1)
        }
        .font(.caption)
        .foregroundStyle(SfWidgetPalette.ink2)
    }
}

/// One request with Jóváhagyom / Elutasítom. The buttons run `AnswerRequestIntent` in the app.
struct RequestRow: View {
    let child: WidgetChild
    let request: WidgetRequest
    let now: Int64
    var showName = false

    var body: some View {
        VStack(alignment: .leading, spacing: 5) {
            Text(title).font(.subheadline.weight(.semibold)).lineLimit(1)
            Text(meta).font(.caption2).foregroundStyle(request.isProtectionPause ? SfWidgetPalette.attention : SfWidgetPalette.ink2).lineLimit(2)
            HStack(spacing: 6) {
                Button(intent: AnswerRequestIntent(childId: child.id, requestId: request.id, approve: true)) {
                    Text("Jóváhagyom").font(.caption.weight(.semibold)).foregroundStyle(SfWidgetPalette.onTerra)
                        .padding(.horizontal, 10).padding(.vertical, 6)
                        .background(SfWidgetPalette.terraButton, in: Capsule())
                }
                .buttonStyle(.plain)
                Button(intent: AnswerRequestIntent(childId: child.id, requestId: request.id, approve: false)) {
                    Text("Elutasítom").font(.caption.weight(.semibold)).foregroundStyle(SfWidgetPalette.ink)
                        .padding(.horizontal, 10).padding(.vertical, 6)
                        .background(SfWidgetPalette.ink.opacity(0.12), in: Capsule())
                }
                .buttonStyle(.plain)
            }
        }
    }

    private var title: String {
        let who = showName ? "\(child.name) " : ""
        return request.isProtectionPause ? "\(who)szünetet kér" : "\(who)+\(request.minutes) percet kér"
    }

    private var meta: String {
        if request.isProtectionPause { return RequestActivityAttributes.pauseWarning }
        let when = now - request.requestedAt < 2 * 60_000 ? "épp most" : WidgetText.time(request.requestedAt)
        return [request.reason.map(WidgetText.reason), when].compactMap { $0 }.joined(separator: " · ")
    }
}

/// "Térkép" (the app's "Térkép" tab) and "Útvonal" (Apple Maps, through the app, which holds the
/// coordinates: the snapshot never does).
struct SosLinks: View {
    let childId: String
    let hasLocation: Bool

    var body: some View {
        VStack(spacing: 6) {
            Link(destination: WidgetDeepLink.location(child: childId).url) {
                Label("Térkép", systemImage: "map.fill").font(.caption.weight(.semibold)).frame(maxWidth: .infinity)
                    .padding(.vertical, 7).background(SfWidgetPalette.terraButton, in: Capsule()).foregroundStyle(SfWidgetPalette.onTerra)
            }
            if hasLocation {
                Link(destination: WidgetDeepLink.directions(child: childId).url) {
                    Label("Útvonal", systemImage: "arrow.triangle.turn.up.right.diamond.fill").font(.caption.weight(.semibold)).frame(maxWidth: .infinity)
                        .padding(.vertical, 7).background(SfWidgetPalette.ink.opacity(0.12), in: Capsule())
                }
            }
        }
        .frame(width: 110)
    }
}

// MARK: Lock Screen

struct ChildGlanceView: View {
    let entry: ChildEntry
    @Environment(\.widgetFamily) private var family

    var body: some View {
        Group {
            if let snap = entry.snapshot, snap.paired, let child = entry.child {
                switch family {
                case .accessoryCircular: CircularGlance(child: child, now: entry.now)
                case .accessoryRectangular: RectangularGlance(child: child, now: entry.now)
                default: InlineGlance(child: child, now: entry.now).widgetURL(WidgetDeepLink.today(child: child.id, request: nil).url)
                }
            } else {
                placeholder.widgetURL(WidgetDeepLink.today(child: nil, request: nil).url)
            }
        }
        .containerBackground(for: .widget) { Color.clear }
    }

    @ViewBuilder private var placeholder: some View {
        switch family {
        case .accessoryCircular:
            ZStack { AccessoryWidgetBackground(); Image(systemName: "leaf.fill") }
        case .accessoryRectangular:
            VStack(alignment: .leading) {
                Text("SafeFrame Szülő").font(.headline)
                Text("Nyisd meg az appot").font(.caption)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        default:
            Text("SafeFrame: nyisd meg az appot")
        }
    }
}

struct CircularGlance: View {
    let child: WidgetChild
    let now: Int64

    var body: some View {
        if child.activeSos(now: now) != nil {
            ZStack {
                AccessoryWidgetBackground()
                VStack(spacing: 0) {
                    Text("SOS").font(.system(size: 15, weight: .heavy))
                    Text(child.name).font(.system(size: 9)).lineLimit(1)
                }
            }
            .widgetURL(WidgetDeepLink.location(child: child.id).url)
        } else if let fraction = child.fractionLeft(now: now), let left = child.minutesLeft(now: now) {
            Gauge(value: fraction) {
                Image(systemName: "hourglass")
            } currentValueLabel: {
                Text("\(left)")
            }
            .gaugeStyle(.accessoryCircularCapacity)
            .widgetAccentable()
            .widgetURL(WidgetDeepLink.today(child: child.id, request: nil).url)
            .accessibilityLabel("\(child.name): még \(WidgetText.minutes(left))")
        } else {
            ZStack {
                AccessoryWidgetBackground()
                VStack(spacing: 0) {
                    Image(systemName: child.limitMinutes == nil ? "infinity" : "hourglass")
                    Text(child.limitMinutes == nil ? "nincs" : "–").font(.system(size: 11, weight: .semibold))
                }
            }
            .accessibilityLabel(child.limitMinutes == nil ? "\(child.name): nincs időkeret" : "\(child.name): a hátralévő idő nem ismert")
            .widgetURL(WidgetDeepLink.today(child: child.id, request: nil).url)
        }
    }
}

struct RectangularGlance: View {
    let child: WidgetChild
    let now: Int64

    var body: some View {
        VStack(alignment: .leading, spacing: 1) {
            if let sos = child.activeSos(now: now) {
                Label("SOS · \(child.name)", systemImage: "sos.circle.fill").font(.headline).widgetAccentable()
                Text(Date(millis: sos.at), style: .timer).font(.caption.monospacedDigit())
                Text(WidgetText.place(child.location)).font(.caption).lineLimit(1)
            } else {
                Text(child.name).font(.headline).widgetAccentable().lineLimit(1)
                Label(WidgetText.place(child.location), systemImage: "mappin").font(.caption).lineLimit(1)
                HStack(spacing: 6) {
                    if let battery = WidgetText.battery(child.batteryPct, charging: child.charging) {
                        Label(battery, systemImage: WidgetText.batterySymbol(child.batteryPct, charging: child.charging))
                    }
                    if let left = child.minutesLeft(now: now) { Text("· még \(left) p") }
                }
                .font(.caption)
                .lineLimit(1)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .widgetURL(WidgetDeepLink.location(child: child.id).url)
    }
}

struct InlineGlance: View {
    let child: WidgetChild
    let now: Int64

    var body: some View {
        if child.activeSos(now: now) != nil {
            Label("SOS: \(child.name)", systemImage: "sos")
        } else {
            let parts = [child.name, child.location?.placeName, WidgetText.battery(child.batteryPct, charging: child.charging)].compactMap { $0 }
            Label(parts.joined(separator: " · "), systemImage: "leaf.fill")
        }
    }
}
