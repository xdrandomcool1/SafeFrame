import SafeFrameParentKit
import WidgetKit

/// One moment of a child widget. `snapshot` nil: the App Group is not available (free provisioning
/// refused it) or the app has not written yet – the widget asks to open the app.
struct ChildEntry: TimelineEntry {
    let date: Date
    let snapshot: WidgetSnapshot?
    /// The child picked in the widget's settings; nil = the first child / everyone.
    let childId: String?

    var now: Int64 { date.millis }

    /// The picked child, or the first one when none was picked or the picked one is gone.
    var child: WidgetChild? { snapshot?.child(childId) ?? snapshot?.children.first }

    /// No child picked and several on this iPhone: the larger widgets show everyone.
    var showsEveryone: Bool { childId == nil && (snapshot?.children.count ?? 0) > 1 }

    /// The open requests the widget lists, oldest first: the picked child's, or everyone's.
    var openRequests: [OpenRequestItem] {
        guard let snapshot else { return [] }
        let kids = childId == nil ? snapshot.children : child.map { [$0] } ?? []
        return kids.flatMap { c in c.openRequests(now: now).map { OpenRequestItem(child: c, request: $0) } }
            .sorted { $0.request.requestedAt < $1.request.requestedAt }
    }

    static func sample(now: Date = Date()) -> ChildEntry {
        let t = now.millis
        let child = WidgetChild(
            id: "preview", name: "Bence", dayStart: DaySummary.startOfDay(t), usedMinutes: 85, limitMinutes: 120, minutesLeft: 35,
            protection: .running, pausedUntil: nil, downtime: false,
            requests: [WidgetRequest(id: 1, minutes: 30, kind: .moreTime, reason: .homework, requestedAt: t - 120_000, status: .pending)],
            lastAlert: WidgetAlert(category: .limitReached, severity: .low, at: t - 3_600_000), unreadAlerts: 1,
            location: WidgetLocation(placeName: "Otthon", updatedAt: t - 300_000), batteryPct: 64, charging: false,
            lastSeenAt: t - 60_000, sos: nil)
        return ChildEntry(date: now, snapshot: WidgetSnapshot(generatedAt: t, paired: true, demo: true, children: [child]), childId: nil)
    }
}

/// A request with its child (request ids are only unique within one child's family).
struct OpenRequestItem: Identifiable {
    let child: WidgetChild
    let request: WidgetRequest
    var id: String { "\(child.id)-\(request.id)" }
}

struct ChildStatusProvider: AppIntentTimelineProvider {
    func placeholder(in context: Context) -> ChildEntry { .sample() }

    func snapshot(for configuration: SelectChildIntent, in context: Context) async -> ChildEntry {
        let snap = WidgetSharedStore.read()
        // The widget gallery shows the sample until the app has written something real.
        if context.isPreview, snap?.children.isEmpty != false { return .sample() }
        return ChildEntry(date: Date(), snapshot: snap, childId: configuration.child?.id)
    }

    /// The snapshot changes only when the app writes it (and reloads the timelines); the entries
    /// below only re-filter it when time alone changes something: a request expiring, an SOS
    /// turning an hour old, midnight (today's minutes no longer belong to the day).
    func timeline(for configuration: SelectChildIntent, in context: Context) async -> Timeline<ChildEntry> {
        let now = Date()
        let snap = WidgetSharedStore.read()
        let id = configuration.child?.id
        var dates: Set<Date> = [now]
        if let snap {
            let t = now.millis
            for c in snap.children {
                for r in c.openRequests(now: t) { dates.insert(Date(millis: r.requestedAt + TimeRequest.expiryMs + 1000)) }
                if let s = c.activeSos(now: t) { dates.insert(Date(millis: s.at + WidgetSnapshot.sosActiveMs + 1000)) }
            }
            if let midnight = Calendar.current.nextDate(after: now, matching: DateComponents(hour: 0, minute: 0, second: 5), matchingPolicy: .nextTime) {
                dates.insert(midnight)
            }
        }
        let horizon = now.addingTimeInterval(24 * 3600)
        let entries = dates.filter { $0 >= now && $0 <= horizon }.sorted().prefix(16).map { ChildEntry(date: $0, snapshot: snap, childId: id) }
        // Re-read hourly as a safety net (a reload request from the app can be dropped by iOS).
        return Timeline(entries: Array(entries), policy: .after(now.addingTimeInterval(3600)))
    }
}
