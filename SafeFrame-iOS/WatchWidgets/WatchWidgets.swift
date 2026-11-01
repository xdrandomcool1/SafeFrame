import SwiftUI
import WidgetKit

/// Figma 9:92: circular "36p" ring, corner/circular "36", rectangular Smart Stack "Még 36 perc";
/// on the parent's watch "1 kérés vár".
@main
struct SafeFrameWatchWidgets: WidgetBundle {
    var body: some Widget { SafeFrameComplication() }
}

struct WatchEntry: TimelineEntry {
    let date: Date
    let snapshot: WatchSnapshotLite
}

/// Reads the snapshot the watch app stores in the shared container.
struct WatchSnapshotLite: Codable {
    var role = "CHILD"
    var childName = ""
    var used = 0
    var limit = 0
    var left: Int?
    var requestMinutes: Int?

    static func load() -> WatchSnapshotLite {
        let url = (FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: (Bundle.main.object(forInfoDictionaryKey: "SFAppGroup") as? String) ?? "group.com.childsafety.parent")
            ?? FileManager.default.temporaryDirectory).appendingPathComponent("watch_snapshot.json")
        return (try? Data(contentsOf: url)).flatMap { try? JSONDecoder().decode(WatchSnapshotLite.self, from: $0) } ?? .init()
    }

    var progress: Double { limit > 0 ? min(1, Double(used) / Double(limit)) : 0 }
}

struct WatchProvider: TimelineProvider {
    func placeholder(in _: Context) -> WatchEntry {
        WatchEntry(date: Date(), snapshot: WatchSnapshotLite(childName: "Bence", used: 84, limit: 120, left: 36))
    }

    func getSnapshot(in context: Context, completion: @escaping (WatchEntry) -> Void) {
        completion(context.isPreview ? placeholder(in: context) : WatchEntry(date: Date(), snapshot: .load()))
    }

    func getTimeline(in _: Context, completion: @escaping (Timeline<WatchEntry>) -> Void) {
        completion(Timeline(entries: [WatchEntry(date: Date(), snapshot: .load())], policy: .after(Date().addingTimeInterval(15 * 60))))
    }
}

struct SafeFrameComplication: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "safeframe.watch", provider: WatchProvider()) { entry in
            ComplicationView(entry: entry).containerBackground(.clear, for: .widget)
        }
        .configurationDisplayName("SafeFrame")
        .description(NSLocalizedString("Mennyi idő maradt mára", comment: ""))
        .supportedFamilies([.accessoryCircular, .accessoryCorner, .accessoryRectangular, .accessoryInline])
    }
}

struct ComplicationView: View {
    let entry: WatchEntry
    @Environment(\.widgetFamily) private var family

    var body: some View {
        let s = entry.snapshot
        let parentWaiting = s.role == "PARENT" && s.requestMinutes != nil
        switch family {
        case .accessoryCircular:
            Gauge(value: 1 - s.progress) { EmptyView() } currentValueLabel: {
                Text(parentWaiting ? "+\(s.requestMinutes ?? 0)" : "\(s.left ?? 0)p").font(.system(size: 15, weight: .bold))
            }
            .gaugeStyle(.accessoryCircularCapacity)
            .tint(Gradient(colors: [Color(red: 46 / 255, green: 230 / 255, blue: 184 / 255), Color(red: 74 / 255, green: 125 / 255, blue: 1)]))
        case .accessoryCorner:
            Text("\(s.left ?? 0)").font(.system(size: 20, weight: .bold))
                .widgetLabel { Gauge(value: 1 - s.progress) { EmptyView() } }
        case .accessoryRectangular:
            VStack(alignment: .leading, spacing: 2) {
                Text(LF("SafeFrame · %@", s.childName)).font(.system(size: 12, weight: .semibold)).foregroundStyle(.secondary)
                Text(parentWaiting ? NSLocalizedString("1 kérés vár", comment: "") : LF("Még %d perc", s.left ?? 0))
                    .font(.system(size: 18, weight: .bold))
                ProgressView(value: 1 - s.progress).tint(Color(red: 46 / 255, green: 230 / 255, blue: 184 / 255))
            }
        default:
            Text(parentWaiting ? NSLocalizedString("1 kérés vár", comment: "") : LF("%d perc maradt", s.left ?? 0))
        }
    }
}

private func LF(_ key: String, _ args: CVarArg...) -> String {
    String(format: NSLocalizedString(key, comment: ""), arguments: args)
}
