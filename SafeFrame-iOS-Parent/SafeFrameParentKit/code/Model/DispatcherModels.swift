import Foundation

// Dispatcher demo (4.1.0): a simulated dispatcher service chats with the family through the
// relay. DEMO ONLY — the "dispatcher" is NOT a real emergency service; the system simulates it
// (docs/PAIRING_PROTOCOL.md §11). Mirrors Android core `family/DispatcherModels.kt`.
//
// Wire types (inside the existing E2E-encrypted §4 envelopes):
// - `dispatcher_chat`       both directions: dispatcher ↔ family chat on an incident
// - `dispatcher_status`     dispatcher → family: status update (received / units_dispatched /
//                           on_scene / resolved), optional message + estimated arrival
// - `witness_report_alert`  dispatcher → family: a witness report arrived nearby
//
// The dispatcher is a virtual family member on the relay (role `DISPATCHER`): it posts
// E2E-encrypted envelopes through the ordinary message endpoint and the apps accept them because
// the sender is in the member list. Sender-role enforcement uses the authenticated relay member
// row (Incoming.senderRole), never the body.
//
// Shared vectors in docs/test-vectors/dispatcher.json; docs/PAIRING_PROTOCOL.md §11.

/// Who sent a dispatcher chat message.
public enum DispatcherSenderRole: String, Codable, Sendable {
    case dispatcher = "DISPATCHER", parent = "PARENT", child = "CHILD"
}

/// Dispatcher incident status values on the wire.
public enum DispatcherStatus: String, Codable, Sendable {
    case received = "received", unitsDispatched = "units_dispatched", onScene = "on_scene", resolved = "resolved"
}

/// One dispatcher ↔ family chat message on an incident.
public struct DispatcherChatMessage: Codable, Hashable, Sendable {
    public var id: String
    public var incidentId: String
    public var senderId: String
    public var senderName: String
    public var senderRole: DispatcherSenderRole
    /// Cleaned message text (max `DispatcherRules.maxChatChars`).
    public var message: String
    public var atMillis: Int64

    public init(id: String, incidentId: String, senderId: String, senderName: String,
                senderRole: DispatcherSenderRole, message: String, atMillis: Int64) {
        self.id = id; self.incidentId = incidentId; self.senderId = senderId
        self.senderName = senderName; self.senderRole = senderRole
        self.message = message; self.atMillis = atMillis
    }
}

/// One dispatcher status update on an incident. Newest per incident wins.
public struct DispatcherStatusUpdate: Codable, Hashable, Sendable {
    public var incidentId: String
    public var status: DispatcherStatus
    /// Optional cleaned status message (max `DispatcherRules.maxStatusMessageChars`).
    public var message: String?
    /// Optional estimated arrival in minutes.
    public var estimatedArrivalMin: Int?
    public var atMillis: Int64

    public init(incidentId: String, status: DispatcherStatus, message: String? = nil,
                estimatedArrivalMin: Int? = nil, atMillis: Int64) {
        self.incidentId = incidentId; self.status = status; self.message = message
        self.estimatedArrivalMin = estimatedArrivalMin; self.atMillis = atMillis
    }
}

/// §11b: the child's quiet "show me on the dispatcher's map" request. Not an SOS: no alarm. Its
/// `id` is the dispatcher incident id, so `dispatcher_status` / `dispatcher_chat` attach to it.
/// Only `createdBy` (the child device) can close it. Mirrors Android `DispatcherRequest`.
public struct DispatcherRequest: Codable, Hashable, Sendable {
    public var id: String
    public var createdBy: String
    public var createdAt: Int64
    public var closedAt: Int64?
    public var lat: Double?
    public var lon: Double?
    public var isActive: Bool { closedAt == nil }

    public init(id: String, createdBy: String, createdAt: Int64, closedAt: Int64? = nil, lat: Double? = nil, lon: Double? = nil) {
        self.id = id; self.createdBy = createdBy; self.createdAt = createdAt
        self.closedAt = closedAt; self.lat = lat; self.lon = lon
    }
}

/// One witness report alert: a witness submitted a report near the incident.
public struct WitnessReportAlert: Codable, Hashable, Sendable {
    public var incidentId: String
    public var reportId: String
    public var hasPhoto: Bool
    /// Optional cleaned description (max `DispatcherRules.maxReportDescriptionChars`).
    public var description: String?
    /// Optional witness position; nil when the report carried no usable fix.
    public var lat: Double?
    public var lon: Double?
    public var atMillis: Int64

    public init(incidentId: String, reportId: String, hasPhoto: Bool, description: String? = nil,
                lat: Double? = nil, lon: Double? = nil, atMillis: Int64) {
        self.incidentId = incidentId; self.reportId = reportId; self.hasPhoto = hasPhoto
        self.description = description; self.lat = lat; self.lon = lon; self.atMillis = atMillis
    }
}

/// Pure rules for the dispatcher demo, shared by both roles (mirrors Android `DispatcherRules`).
public enum DispatcherRules {

    /// Chat message limit (same 280 as SOS free text).
    public static let maxChatChars = 280
    /// Sender display name limit.
    public static let maxSenderNameChars = 40
    /// Status message limit.
    public static let maxStatusMessageChars = 120
    /// Witness report description limit.
    public static let maxReportDescriptionChars = 200
    /// Chat messages kept per incident (retention limit).
    public static let maxChatPerIncident = 100
    /// Witness report alerts kept (retention limit).
    public static let maxWitnessReports = 50

    /// Wire role string as the relay returns it in member rows.
    public static let roleDispatcher = "DISPATCHER"

    private static func flatten(_ raw: String, max: Int) -> String? {
        let noControl = String(String.UnicodeScalarView(raw.unicodeScalars.map {
            CharacterSet.controlCharacters.contains($0) ? " " : $0
        }))
        let one = noControl.split(whereSeparator: \.isWhitespace).joined(separator: " ")
        let cut = String(one.prefix(max)).trimmingCharacters(in: .whitespaces)
        return cut.isEmpty ? nil : cut
    }

    /// Cleaned single-line text or nil: no control chars, single spaces, at most `max` chars.
    public static func cleanText(_ raw: String?, max: Int) -> String? {
        guard let raw else { return nil }
        return flatten(raw, max: max)
    }

    /// Cleaned sender display name or nil.
    public static func cleanSenderName(_ raw: String?) -> String? {
        cleanText(raw, max: maxSenderNameChars)
    }

    // --- sender-role enforcement (4.1.0) ---
    //
    // The sender's role comes from the authenticated relay member row (Incoming.senderRole), not
    // from the message body. Dispatcher types fail closed on a nil/unknown role.

    /// May a sender with `senderRole` send this dispatcher wire type? Nil/unknown role → false
    /// (fail closed). `dispatcher_chat` accepts DISPATCHER, PARENT and CHILD (the family replies);
    /// `dispatcher_status` and `witness_report_alert` are dispatcher-only; `dispatcher_request`
    /// (§11b) is child-only.
    public static func senderRoleAllowed(_ wireType: String, senderRole: String?) -> Bool {
        guard let senderRole else { return false } // fail closed for dispatcher types
        switch wireType {
        case "dispatcher_chat":
            return senderRole == roleDispatcher || senderRole == SosRules.roleParent || senderRole == SosRules.roleChild
        case "dispatcher_status", "witness_report_alert":
            return senderRole == roleDispatcher
        case "dispatcher_request":
            return senderRole == SosRules.roleChild
        default:
            return false
        }
    }

    // --- validation ---

    /// A decoded dispatcher chat body, or nil when unusable. `senderId` comes from the envelope.
    public static func parseChat(id: String?, incidentId: String?, senderId: String,
                                 senderName: String?, senderRole: String?,
                                 message: String?, atMillis: Int64, now: Int64) -> DispatcherChatMessage? {
        guard let id, !id.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              let incidentId, SosIncident.isValidId(incidentId),
              !senderId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        else { return nil }
        let role: DispatcherSenderRole
        switch senderRole {
        case "DISPATCHER": role = .dispatcher
        case "PARENT": role = .parent
        case "CHILD": role = .child
        default: return nil
        }
        guard let cleanName = cleanSenderName(senderName),
              let cleanMsg = cleanText(message, max: maxChatChars)
        else { return nil }
        return DispatcherChatMessage(id: id, incidentId: incidentId, senderId: senderId,
                                     senderName: cleanName, senderRole: role, message: cleanMsg,
                                     atMillis: SosIncident.clampTimestamp(atMillis, now: now))
    }

    /// A decoded dispatcher status body, or nil when unusable.
    public static func parseStatus(incidentId: String?, status: String?,
                                   message: String?, estimatedArrivalMin: Int?,
                                   atMillis: Int64, now: Int64) -> DispatcherStatusUpdate? {
        guard let incidentId, SosIncident.isValidId(incidentId),
              let status, let s = DispatcherStatus(rawValue: status)
        else { return nil }
        let eta = estimatedArrivalMin.flatMap { ($0 >= 0 && $0 <= 180) ? $0 : nil }
        return DispatcherStatusUpdate(incidentId: incidentId, status: s,
                                      message: cleanText(message, max: maxStatusMessageChars),
                                      estimatedArrivalMin: eta,
                                      atMillis: SosIncident.clampTimestamp(atMillis, now: now))
    }

    // --- §11b dispatcher_request ---

    /// Requests kept; closed ones leave after `requestRetentionMs`.
    public static let maxRequests = 20
    public static let requestRetentionMs: Int64 = 24 * 3600_000

    /// `(id, open request)` — the request is nil for a close (`active: false`); nil when unusable.
    /// `senderId` is the authenticated envelope sender. An invalid position is dropped, not the request.
    public static func parseRequest(id: String?, active: Bool?, at: Int64, lat: Double?, lon: Double?,
                                    senderId: String, now: Int64) -> (id: String, open: DispatcherRequest?)? {
        guard let id, SosIncident.isValidId(id), let active, at > 0,
              !senderId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        guard active else { return (id, nil) }
        var pLat: Double?, pLon: Double?
        if let lat, let lon, lat.isFinite, lon.isFinite, (-90...90).contains(lat), (-180...180).contains(lon) {
            pLat = lat; pLon = lon
        }
        return (id, DispatcherRequest(id: id, createdBy: senderId, createdAt: SosIncident.clampTimestamp(at, now: now),
                                      lat: pLat, lon: pLon))
    }

    /// A new open request is added once; nil when nothing changed.
    public static func applyRequestOpen(_ existing: [DispatcherRequest], _ req: DispatcherRequest, now: Int64) -> [DispatcherRequest]? {
        guard !existing.contains(where: { $0.id == req.id }) else { return nil }
        return pruneRequests([req] + existing, now: now)
    }

    /// Closes `id` only for its creator while open; nil when nothing changed.
    public static func applyRequestClose(_ existing: [DispatcherRequest], id: String, senderId: String, at: Int64) -> [DispatcherRequest]? {
        guard let cur = existing.first(where: { $0.id == id }), cur.isActive, cur.createdBy == senderId else { return nil }
        return existing.map { r in var r = r; if r.id == id { r.closedAt = at }; return r }
    }

    public static func pruneRequests(_ list: [DispatcherRequest], now: Int64) -> [DispatcherRequest] {
        Array(list.filter { $0.isActive || now - ($0.closedAt ?? now) < requestRetentionMs }
            .sorted { $0.createdAt > $1.createdAt }
            .prefix(maxRequests))
    }

    /// Since 2026-12-21 the dashboard sends no units: the apps show received → resolved only.
    public static func isClosedStatus(_ s: DispatcherStatus?) -> Bool { s == .resolved }

    /// A decoded witness report alert body, or nil when unusable.
    public static func parseWitnessReport(incidentId: String?, reportId: String?, hasPhoto: Bool,
                                          description: String?, lat: Double?, lon: Double?,
                                          atMillis: Int64, now: Int64) -> WitnessReportAlert? {
        guard let incidentId, SosIncident.isValidId(incidentId),
              let reportId, !reportId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        else { return nil }
        // Coordinates are optional: nil/absent means the report carried no fix.
        let validLat = lat.flatMap { ($0.isFinite && -90...90 ~= $0) ? $0 : nil }
        let validLon = lon.flatMap { ($0.isFinite && -180...180 ~= $0) ? $0 : nil }
        let coords: (Double, Double)? = (validLat != nil && validLon != nil) ? (validLat!, validLon!) : nil
        return WitnessReportAlert(incidentId: incidentId, reportId: reportId, hasPhoto: hasPhoto,
                                  description: cleanText(description, max: maxReportDescriptionChars),
                                  lat: coords?.0, lon: coords?.1,
                                  atMillis: SosIncident.clampTimestamp(atMillis, now: now))
    }

    // --- dedup / idempotency ---

    public static func isDuplicateChat(_ existing: [DispatcherChatMessage], id: String) -> Bool {
        existing.contains { $0.id == id }
    }

    public static func isDuplicateWitnessReport(_ existing: [WitnessReportAlert], reportId: String) -> Bool {
        existing.contains { $0.reportId == reportId }
    }

    // --- state transitions ---

    /// Applies a dispatcher chat message. Returns the new list, or nil when ignored (duplicate).
    public static func applyChat(_ existing: [DispatcherChatMessage], _ msg: DispatcherChatMessage) -> [DispatcherChatMessage]? {
        if isDuplicateChat(existing, id: msg.id) { return nil }
        return Array((existing + [msg]).suffix(maxChatPerIncident))
    }

    /// Applies a dispatcher status update. Newest wins per incident: a late-arriving older status
    /// never replaces a newer one. Returns the update, or nil when ignored.
    public static func applyStatus(_ existing: DispatcherStatusUpdate?, _ update: DispatcherStatusUpdate) -> DispatcherStatusUpdate? {
        if let existing, update.atMillis <= existing.atMillis { return nil }
        return update
    }

    /// Applies a witness report alert. Deduplicated by reportId. Returns the new list, or nil.
    public static func applyWitnessReport(_ existing: [WitnessReportAlert], _ alert: WitnessReportAlert) -> [WitnessReportAlert]? {
        if isDuplicateWitnessReport(existing, reportId: alert.reportId) { return nil }
        return Array(([alert] + existing).prefix(maxWitnessReports))
    }
}
