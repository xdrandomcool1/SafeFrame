import Foundation

/// Pure SOS alert dedupe for one notification batch.
///
/// The child sends the legacy signal and sos_incident with the exact same event timestamp. The
/// baseline is the state before the batch; posted* values are alerts actually emitted earlier in
/// this batch. Keeping those two sources separate prevents the post-batch state from making both
/// halves skip their alerts. Exact equality is intentional: a time window would silence a genuine
/// repeat SOS press, while network delay does not change the event timestamp.
struct SosAlertDedupe {
    private let previousLegacyAt: Int64?
    private let previousIncidentAt: Int64?
    private var postedLegacyAt: Int64?
    private var postedIncidentAt: Int64?

    init(previousLegacyAt: Int64?, previousIncidentAt: Int64?) {
        self.previousLegacyAt = previousLegacyAt
        self.previousIncidentAt = previousIncidentAt
    }

    static func matches(_ eventAt: Int64, _ alreadyAlertedAt: Int64?) -> Bool {
        guard let alreadyAlertedAt, eventAt > 0, alreadyAlertedAt > 0 else { return false }
        return eventAt == alreadyAlertedAt
    }

    func shouldSkipLegacy(_ eventAt: Int64) -> Bool {
        Self.matches(eventAt, previousIncidentAt) || Self.matches(eventAt, postedIncidentAt)
    }

    func shouldSkipIncident(_ eventAt: Int64) -> Bool {
        Self.matches(eventAt, previousLegacyAt) || Self.matches(eventAt, postedLegacyAt)
    }

    mutating func recordLegacyAlert(_ eventAt: Int64) {
        postedLegacyAt = eventAt
    }

    mutating func recordIncidentAlert(_ eventAt: Int64) {
        postedIncidentAt = eventAt
    }
}
