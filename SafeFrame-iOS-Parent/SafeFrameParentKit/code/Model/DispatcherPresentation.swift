import Foundation

// What the parent app shows of the dispatcher demo (4.1.0, docs/PAIRING_PROTOCOL.md §11/§11a).
// DEMO ONLY: the dispatcher is simulated, never a real emergency service. Pure, so the matching
// rules (band on the SOS card vs. standalone card on "Ma") are unit-tested without any UI.

/// One incident's dispatcher view: status steps, ETA, witness reports and the chat thread.
public struct DispatcherBand: Equatable, Sendable, Identifiable {
    public let incidentId: String
    /// Latest status; nil when only chat / witness reports arrived so far.
    public let status: DispatcherStatusUpdate?
    public let witnesses: [WitnessReportAlert]
    /// Oldest first.
    public let chat: [DispatcherChatMessage]
    /// §11b: the child's quiet "show me on the map" request, not an SOS.
    public var isRequest: Bool = false
    public var id: String { incidentId }

    /// 0 = Beérkezett, 1 = Lezárva; nil without a status.
    public var stepIndex: Int? { status.map { DispatcherPresentation.stepIndex($0.status) } }
    public var isResolved: Bool { status?.status == .resolved }
    /// "kb. N perc" only while a unit is on the way.
    public var etaText: String? {
        guard let s = status, s.status == .unitsDispatched || s.status == .received,
              let m = s.estimatedArrivalMin else { return nil }
        return DispatcherPresentation.etaText(m)
    }
    public var witnessLine: String? { DispatcherPresentation.witnessLine(witnesses) }
    /// The family may reply while the dispatcher has not closed the incident.
    public var canReply: Bool { !isResolved }
    /// Witness positions, for the in-app map only (never notifications, widgets or Live Activities).
    public var witnessFixes: [(lat: Double, lon: Double)] {
        witnesses.compactMap { w in w.lat.flatMap { lat in w.lon.map { (lat, $0) } } }
    }

    public static func == (a: DispatcherBand, b: DispatcherBand) -> Bool {
        a.incidentId == b.incidentId && a.status == b.status && a.witnesses == b.witnesses && a.chat == b.chat
            && a.isRequest == b.isRequest
    }
}

public enum DispatcherPresentation {
    /// Every dispatcher surface carries this label.
    public static let demoLabel = "SIMULÁCIÓ – DEMÓ"
    /// Since 2026-12-21 the dashboard sends no units (owner's decision): two steps. Older
    /// `units_dispatched` / `on_scene` values still parse and show as "Beérkezett".
    public static let steps = ["Beérkezett", "Lezárva"]

    public static func stepIndex(_ s: DispatcherStatus) -> Int {
        switch s {
        case .received, .unitsDispatched, .onScene: return 0
        case .resolved: return 1
        }
    }

    public static func stepName(_ s: DispatcherStatus) -> String { steps[stepIndex(s)] }

    public static func etaText(_ minutes: Int) -> String { minutes <= 0 ? "kb. 1 percen belül" : "kb. \(minutes) perc" }

    /// "Szemtanú jelzett, fotóval" when any report has a photo; nil without reports.
    public static func witnessLine(_ w: [WitnessReportAlert]) -> String? {
        guard !w.isEmpty else { return nil }
        let photo = w.contains { $0.hasPhoto }
        let base = w.count > 1 ? "\(w.count) szemtanú jelzett" : "Szemtanú jelzett"
        return photo ? "\(base), fotóval" : base
    }

    /// The dispatcher view of one incident, or nil when the dispatcher sent nothing about it.
    public static func band(for incidentId: String, in s: ParentState) -> DispatcherBand? {
        let status = s.dispatcherStatuses[incidentId]
        let chat = s.dispatcherChat.filter { $0.incidentId == incidentId }
        let witnesses = s.witnessReports.filter { $0.incidentId == incidentId }
        let request = s.dispatcherRequests.contains { $0.id == incidentId }
        guard status != nil || !chat.isEmpty || !witnesses.isEmpty || request else { return nil }
        return DispatcherBand(incidentId: incidentId, status: status, witnesses: witnesses, chat: chat, isRequest: request)
    }

    /// Dispatcher incidents with no ACTIVE SOS 2.0 incident on this phone (none at all, or the
    /// child already closed it), not resolved by the dispatcher, newest first: they get their own
    /// "Diszpécser" card on "Ma" (an active incident shows the band in its SOS card instead);
    /// resolved ones leave "Ma".
    public static func standalone(in s: ParentState) -> [DispatcherBand] {
        let known = Set(s.sosIncidents.filter { $0.incident.isActive }.map(\.incident.id))
        let fromStatus = s.dispatcherStatuses.values
            .filter { !known.contains($0.incidentId) && $0.status != .resolved }
            .map { (id: $0.incidentId, at: $0.atMillis) }
        // §11b: an open child request shows at once, before the dispatcher answers; it leaves
        // when the child ends it or the dispatcher resolves it.
        let fromRequests = s.dispatcherRequests
            .filter { r in r.isActive && s.dispatcherStatuses[r.id]?.status != .resolved && !fromStatus.contains { $0.id == r.id } }
            .map { (id: $0.id, at: $0.createdAt) }
        let closedRequests = Set(s.dispatcherRequests.filter { !$0.isActive }.map(\.id))
        return (fromStatus + fromRequests)
            .filter { !closedRequests.contains($0.id) }
            .sorted { $0.at > $1.at }
            .compactMap { band(for: $0.id, in: s) }
    }

    /// §11b: the parent's notification when the child appears on the dispatcher's map.
    public static func requestNotification(childName: String) -> (title: String, body: String) {
        ("\(childName) megjelent a diszpécser térképén",
         "Nem SOS – a gyerek kérte. A diszpécserrel a Ma oldalon írhatsz. (\(demoLabel))")
    }

    /// A local notification for a status change (never for an ETA-only update): title and body,
    /// status and ETA only — no location, no chat text.
    public static func notification(previous: DispatcherStatusUpdate?, next: DispatcherStatusUpdate,
                                    childName: String, isRequest: Bool = false) -> (title: String, body: String)? {
        guard previous?.status != next.status else { return nil }
        let title = "Diszpécser (DEMÓ): \(stepName(next.status))"
        var body: String
        switch next.status {
        case .received: body = isRequest ? "A szimulált diszpécser látja \(childName) helyzetét a térképen."
                                         : "A szimulált diszpécser fogadta \(childName) SOS jelzését."
        case .unitsDispatched: body = "Szimulált egység úton \(childName) felé."
        case .onScene: body = "A szimulált egység a helyszínen van."
        case .resolved: body = "A szimulált diszpécser lezárta az esetet."
        }
        if next.status == .unitsDispatched, let m = next.estimatedArrivalMin { body += " Érkezés \(etaText(m))." }
        return (title, body + " (\(demoLabel))")
    }
}
