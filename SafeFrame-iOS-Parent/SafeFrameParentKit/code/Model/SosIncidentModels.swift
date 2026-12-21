import Foundation

// SOS 2.0 (branch 4.0): shared SOS incidents. Mirrors Android core
// `family/SosIncidentModels.kt`; docs/PAIRING_PROTOCOL.md §10, shared vectors in
// docs/test-vectors/sos2.json. The legacy child SOS `signal` (category SOS/HIGH) is unchanged;
// the new wire types are additive and unknown to older clients, which ignore them safely.

/// The device's role in the family (mirrors Android `DeviceRole`). The iOS parent app is always
/// `.parent`; the enum exists so the role-check rules mirror the Kotlin side and are testable.
public enum DeviceRole: String, Codable, Sendable {
    case parent = "PARENT", child = "CHILD"
}
//
// Wire types (inside the existing E2E-encrypted §4 envelopes):
// - `sos_incident`  child → family: a new shared incident (UUID id, createdAt)
// - `sos_response`  parent → family: SEEN / CAN_GO / CANNOT_GO / GOING
// - `sos_primary`   parent → family: claim or explicit handoff/accept of the primary responder
// - `sos_location`  parent → child: one position for an active incident, opt-in, expiring
// - `sos_chat`      both directions: fixed quick replies first; free text capability-gated
// - `sos_resolve`   child → family: the incident is over; stops location/chat acceptance and erases the chat

/// What a parent answered to an SOS incident.
public enum SosResponse: String, Codable, CaseIterable, Sendable {
    case seen = "SEEN", canGo = "CAN_GO", cannotGo = "CANNOT_GO", going = "GOING"
}

/// Lifecycle of one shared SOS incident.
public enum SosIncidentStatus: String, Codable, Sendable {
    case active = "ACTIVE", resolved = "RESOLVED"
}

/// State of a primary-responder claim. Competing claims never silently overwrite each other.
public enum SosPrimaryClaimStatus: String, Codable, Sendable {
    case pending = "PENDING", accepted = "ACCEPTED", superseded = "SUPERSEDED", withdrawn = "WITHDRAWN"
}

/// Fixed quick replies first; free text is a separate, capability-gated kind.
public enum SosChatKind: String, Codable, Sendable {
    case quickReply = "QUICK_REPLY", freeText = "FREE_TEXT"
}

/// The fixed quick replies (wire names); no free text by default.
public enum SosQuickReply: String, CaseIterable, Sendable {
    case onMyWay = "ON_MY_WAY", callingYou = "CALLING_YOU", stayCalm = "STAY_CALM"
    case helpComing = "HELP_COMING", okSeen = "OK_SEEN"

    public static func fromWire(_ w: String?) -> SosQuickReply? {
        guard let w else { return nil }
        return allCases.first { $0.rawValue == w }
    }
}

/// One shared SOS incident. `id` is a cryptographically random UUID (lowercase, 36 chars);
/// `createdBy` is the sender device id from the authenticated envelope, never a body field.
public struct SosIncident: Codable, Hashable, Sendable {
    public var id: String
    public var createdBy: String
    public var createdAt: Int64
    public var status: SosIncidentStatus = .active
    public var resolvedAt: Int64?
    public var resolvedBy: String?

    public init(id: String, createdBy: String, createdAt: Int64, status: SosIncidentStatus = .active,
                resolvedAt: Int64? = nil, resolvedBy: String? = nil) {
        self.id = id; self.createdBy = createdBy; self.createdAt = createdAt
        self.status = status; self.resolvedAt = resolvedAt; self.resolvedBy = resolvedBy
    }

    public var isActive: Bool { status == .active }

    /// UUID shape: 8-4-4-4-12 lowercase hex.
    public static func isValidId(_ id: String?) -> Bool {
        guard let id, id.count == 36 else { return false }
        let pattern = "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$"
        return id.range(of: pattern, options: .regularExpression) != nil
    }

    /// A timestamp further ahead than this (wrong clock) is clamped to the receive time.
    public static let futureToleranceMs: Int64 = 5 * 60_000

    public static func clampTimestamp(_ at: Int64, now: Int64) -> Int64 {
        if at <= 0 { return now }
        if at > now + futureToleranceMs { return now }
        return at
    }
}

/// One parent's response to an incident. Deduplicated by `id`; newest `atMillis` wins per sender.
public struct SosResponseEvent: Codable, Hashable, Sendable {
    public var id: String
    public var incidentId: String
    public var senderId: String
    /// Optional cleaned display alias; never relay plaintext, never required.
    public var senderAlias: String?
    public var response: SosResponse
    public var atMillis: Int64

    public init(id: String, incidentId: String, senderId: String, senderAlias: String? = nil,
                response: SosResponse, atMillis: Int64) {
        self.id = id; self.incidentId = incidentId; self.senderId = senderId
        self.senderAlias = senderAlias; self.response = response; self.atMillis = atMillis
    }
}

/// A primary-responder claim or an explicit handoff/accept. A second PENDING claim from a
/// different parent coexists with the first (competing claims); only an explicit ACCEPT from the
/// child or a later HANDOFF event resolves the conflict — never a silent overwrite.
public struct SosPrimaryClaim: Codable, Hashable, Sendable {
    public var id: String
    public var incidentId: String
    public var claimantId: String
    public var claimantAlias: String?
    public var claimedAt: Int64
    public var status: SosPrimaryClaimStatus = .pending
    /// Set when this claim supersedes an earlier one (explicit handoff).
    public var supersedesId: String?

    public init(id: String, incidentId: String, claimantId: String, claimantAlias: String? = nil,
                claimedAt: Int64, status: SosPrimaryClaimStatus = .pending, supersedesId: String? = nil) {
        self.id = id; self.incidentId = incidentId; self.claimantId = claimantId
        self.claimantAlias = claimantAlias; self.claimedAt = claimedAt
        self.status = status; self.supersedesId = supersedesId
    }
}

/// One parent's position shared with the child for an active incident. Explicit opt-in per share,
/// `expiresAt` always set; stale or expired fixes are ignored. No history by default.
public struct SosLocationShare: Codable, Hashable, Sendable {
    public var id: String
    public var incidentId: String
    public var senderId: String
    public var latitude: Double
    public var longitude: Double
    public var accuracy: Double
    public var atMillis: Int64
    public var expiresAt: Int64

    public init(id: String, incidentId: String, senderId: String, latitude: Double, longitude: Double,
                accuracy: Double, atMillis: Int64, expiresAt: Int64) {
        self.id = id; self.incidentId = incidentId; self.senderId = senderId
        self.latitude = latitude; self.longitude = longitude; self.accuracy = accuracy
        self.atMillis = atMillis; self.expiresAt = expiresAt
    }

    public func isExpired(now: Int64) -> Bool { now >= expiresAt }

    public func isValid() -> Bool {
        (-90...90).contains(latitude) && (-180...180).contains(longitude) && accuracy >= 0 && expiresAt > atMillis
    }

    /// A share lives at most this long (1 hour); the sender may choose less, never more.
    public static let maxTtlMs: Int64 = 3_600_000
    /// A fix older than this on arrival is stale and ignored.
    public static let maxAgeMs: Int64 = 10 * 60_000
}

/// One incident-scoped chat message. Quick replies first; free text only behind the capability.
public struct SosChatMessage: Codable, Hashable, Sendable {
    public var id: String
    public var incidentId: String
    public var senderId: String
    public var senderAlias: String?
    public var kind: SosChatKind
    /// The quick-reply wire name, or the cleaned free text (max `SosRules.maxFreeTextChars`).
    public var text: String
    public var atMillis: Int64

    public init(id: String, incidentId: String, senderId: String, senderAlias: String? = nil,
                kind: SosChatKind, text: String, atMillis: Int64) {
        self.id = id; self.incidentId = incidentId; self.senderId = senderId
        self.senderAlias = senderAlias; self.kind = kind; self.text = text; self.atMillis = atMillis
    }
}

/// Aggregated state of one incident as the screens show it.
public struct SosIncidentState: Codable, Hashable, Sendable {
    public var incident: SosIncident
    public var responses: [SosResponseEvent] = []
    public var primaryClaims: [SosPrimaryClaim] = []
    /// The latest non-expired location share per parent, for an active incident only.
    public var locationShares: [SosLocationShare] = []
    public var chat: [SosChatMessage] = []

    public init(incident: SosIncident, responses: [SosResponseEvent] = [], primaryClaims: [SosPrimaryClaim] = [],
                locationShares: [SosLocationShare] = [], chat: [SosChatMessage] = []) {
        self.incident = incident; self.responses = responses; self.primaryClaims = primaryClaims
        self.locationShares = locationShares; self.chat = chat
    }

    /// The accepted primary responder, if any (exactly one at most).
    public var primaryResponderId: String? {
        primaryClaims.first { $0.status == .accepted }?.claimantId
    }

    /// Competing PENDING claims (more than one = a conflict a human must resolve explicitly).
    public var competingClaims: [SosPrimaryClaim] {
        primaryClaims.filter { $0.status == .pending }
    }

    /// Latest response per parent, newest first.
    public func latestResponses() -> [SosResponseEvent] {
        let grouped = Dictionary(grouping: responses, by: { $0.senderId })
        return grouped.values.compactMap { $0.max { $0.atMillis < $1.atMillis } }
            .sorted { $0.atMillis > $1.atMillis }
    }
}

/// Pure rules for SOS 2.0, shared by both roles (mirrors Android `SosRules`).
public enum SosRules {
    /// A cleaned display alias: trimmed, single spaces, no control chars, at most 30 chars; blank → nil.
    public static let maxAliasChars = 30
    /// Free-text chat message limit (capability-gated: new builds announce `sos2_free_text`;
    /// older children without it stay blocked).
    public static let maxFreeTextChars = 280
    /// Incidents kept after resolution before they are forgotten (short, never indefinite).
    public static let resolvedRetentionMs: Int64 = 24 * 3_600_000
    /// Chat messages kept per incident (retention limit).
    public static let maxChatPerIncident = 100
    /// Location shares kept per incident (latest per parent, then capped).
    public static let maxLocationsPerIncident = 8
    /// Responses kept per incident.
    public static let maxResponsesPerIncident = 50
    /// Active incidents kept at most this many (oldest resolved dropped first).
    public static let maxIncidents = 20

    private static func flatten(_ raw: String, max: Int) -> String? {
        let noControl = String(String.UnicodeScalarView(raw.unicodeScalars.map {
            CharacterSet.controlCharacters.contains($0) ? " " : $0
        }))
        let one = noControl.split(whereSeparator: \.isWhitespace).joined(separator: " ")
        let cut = String(one.prefix(max)).trimmingCharacters(in: .whitespaces)
        return cut.isEmpty ? nil : cut
    }

    /// Cleaned alias or nil.
    public static func cleanAlias(_ raw: String?) -> String? {
        guard let raw else { return nil }
        return flatten(raw, max: maxAliasChars)
    }

    /// Cleaned free text or nil: one line, single spaces, at most `maxFreeTextChars`.
    public static func cleanFreeText(_ raw: String?) -> String? {
        guard let raw else { return nil }
        return flatten(raw, max: maxFreeTextChars)
    }

    // --- role checks ---

    public static func canCreateIncident(role: DeviceRole) -> Bool { role == .child }
    public static func canResolveIncident(role: DeviceRole) -> Bool { role == .child }
    public static func canRespond(role: DeviceRole) -> Bool { role == .parent }
    public static func canClaimPrimary(role: DeviceRole) -> Bool { role == .parent }
    public static func canShareLocation(role: DeviceRole) -> Bool { role == .parent }
    public static func canChat(role: DeviceRole) -> Bool { true }

    // --- sender-role enforcement (4.0) ---
    //
    // The sender's role comes from the authenticated relay member row (Incoming.senderRole), not
    // from the message body. New SOS 2.0 types fail closed on a nil/unknown role; legacy types
    // (signal, location, heartbeat) keep working when the role is unknown (older relay) but are
    // role-checked when it is known.

    /// Wire role strings as the relay returns them in member rows.
    public static let roleParent = "PARENT"
    public static let roleChild = "CHILD"

    /// May a sender with `senderRole` send this SOS 2.0 wire type? Nil/unknown role → false
    /// (fail closed). `sos_incident`/`sos_resolve` are child-only; `sos_response`/`sos_primary`/
    /// `sos_location` are parent-only; `sos_chat` is both roles.
    public static func senderRoleAllowedForSosType(_ wireType: String, senderRole: String?) -> Bool {
        guard let senderRole else { return false } // fail closed for new SOS types
        switch wireType {
        case "sos_incident", "sos_resolve", "sos_primary_accept": return senderRole == roleChild
        case "sos_response", "sos_primary", "sos_location": return senderRole == roleParent
        case "sos_chat": return senderRole == roleChild || senderRole == roleParent
        default: return false
        }
    }

    /// Legacy types: role-checked in BOTH directions when the role is known, allowed when unknown
    /// (older relay compatibility). Child-direction types (`signal`, `location`, `heartbeat`,
    /// `checkin`, `time_request`, `pause_request`, `app_list`) require CHILD; parent-direction
    /// types (`time_answer`, `pause_answer`, `limits_update`, `agreement_update`, `quick_action`,
    /// `protection_update`, `child_settings`, `app_list_request`) require PARENT. Bidirectional
    /// types (`pin_update`, `parent_hello`) are allowed from either known role. A known CHILD
    /// sender forging a parent-direction type is rejected.
    public static func senderRoleAllowedForLegacyType(_ wireType: String, senderRole: String?) -> Bool {
        guard let senderRole else { return true } // older relay: keep legacy behavior
        // 4.1.0: a known role that is neither PARENT nor CHILD (the simulated `DISPATCHER`
        // member, or anything newer) may send no legacy type at all — not even the bidirectional
        // `pin_update` / `parent_hello`. Its own types go through `DispatcherRules`.
        guard senderRole == roleParent || senderRole == roleChild else { return false }
        switch wireType {
        // Child → parent/family: only a CHILD role may send these.
        case "signal", "location", "heartbeat", "checkin", "time_request", "pause_request", "app_list":
            return senderRole == roleChild
        // Parent → child/family: only a PARENT role may send these.
        case "time_answer", "pause_answer", "limits_update", "agreement_update", "quick_action",
             "protection_update", "child_settings", "app_list_request":
            return senderRole == roleParent
        // Bidirectional or either-role types: no extra role check.
        default:
            return true
        }
    }

    // --- validation ---

    /// Kotlin's isNullOrBlank/isBlank equivalent: whitespace-only ids are invalid on both platforms.
    private static func isNonBlank(_ value: String?) -> Bool {
        guard let value else { return false }
        return !value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    /// A decoded incident body, or nil when unusable. `senderId` comes from the envelope.
    public static func parseIncident(id: String?, createdAt: Int64, senderId: String, now: Int64) -> SosIncident? {
        guard SosIncident.isValidId(id), isNonBlank(senderId) else { return nil }
        return SosIncident(id: id!, createdBy: senderId, createdAt: SosIncident.clampTimestamp(createdAt, now: now))
    }

    public static func parseResponse(id: String?, incidentId: String?, response: String?, senderId: String,
                                     alias: String?, atMillis: Int64, now: Int64) -> SosResponseEvent? {
        guard let id, isNonBlank(id), SosIncident.isValidId(incidentId),
              let r = SosResponse(rawValue: response ?? ""), isNonBlank(senderId) else { return nil }
        return SosResponseEvent(id: id, incidentId: incidentId!, senderId: senderId,
                                senderAlias: cleanAlias(alias), response: r,
                                atMillis: SosIncident.clampTimestamp(atMillis, now: now))
    }

    public static func parsePrimaryClaim(id: String?, incidentId: String?, claimantId: String, alias: String?,
                                         claimedAt: Int64, supersedesId: String?, now: Int64) -> SosPrimaryClaim? {
        guard let id, isNonBlank(id), SosIncident.isValidId(incidentId), isNonBlank(claimantId) else { return nil }
        // 4.0 hardening: sos_primary is claim-only. Any supersedesId handoff/takeover from a
        // parent is rejected — only the child's sos_primary_accept resolves competing claims.
        if supersedesId != nil { return nil }
        return SosPrimaryClaim(id: id, incidentId: incidentId!, claimantId: claimantId,
                               claimantAlias: cleanAlias(alias),
                               claimedAt: SosIncident.clampTimestamp(claimedAt, now: now))
    }

    /// 4.0: parse a child's primary-claim acceptance. Body: {"incidentId", "claimId", "acceptedAt"}.
    /// Returns the (incidentId, claimId, acceptedAt) triple, or nil when unusable. The caller must
    /// additionally verify incident.createdBy == authenticated sender and that the claim is PENDING.
    public static func parsePrimaryAccept(incidentId: String?, claimId: String?,
                                          acceptedAt: Int64, now: Int64) -> (String, String, Int64)? {
        guard SosIncident.isValidId(incidentId), isNonBlank(claimId) else { return nil }
        return (incidentId!, claimId!, SosIncident.clampTimestamp(acceptedAt, now: now))
    }

    public static func parseLocationShare(id: String?, incidentId: String?, senderId: String,
                                          lat: Double, lon: Double, accuracy: Double,
                                          atMillis: Int64, expiresAt: Int64, now: Int64) -> SosLocationShare? {
        guard let id, isNonBlank(id), SosIncident.isValidId(incidentId), isNonBlank(senderId) else { return nil }
        let at = SosIncident.clampTimestamp(atMillis, now: now)
        if now - at > SosLocationShare.maxAgeMs { return nil }
        let exp = min(expiresAt, at + SosLocationShare.maxTtlMs)
        let share = SosLocationShare(id: id, incidentId: incidentId!, senderId: senderId,
                                     latitude: lat, longitude: lon, accuracy: accuracy,
                                     atMillis: at, expiresAt: exp)
        guard share.isValid(), !share.isExpired(now: now) else { return nil }
        return share
    }

    public static func parseChat(id: String?, incidentId: String?, senderId: String, alias: String?,
                                 kind: String?, text: String?, atMillis: Int64, now: Int64,
                                 freeTextAllowed: Bool) -> SosChatMessage? {
        guard let id, isNonBlank(id), SosIncident.isValidId(incidentId), isNonBlank(senderId) else { return nil }
        let k: SosChatKind
        switch kind {
        case "QUICK_REPLY": k = .quickReply
        case "FREE_TEXT": guard freeTextAllowed else { return nil }; k = .freeText
        default: return nil
        }
        let clean: String
        switch k {
        case .quickReply:
            guard let q = SosQuickReply.fromWire(text) else { return nil }
            clean = q.rawValue
        case .freeText:
            guard let t = cleanFreeText(text) else { return nil }
            clean = t
        }
        return SosChatMessage(id: id, incidentId: incidentId!, senderId: senderId,
                              senderAlias: cleanAlias(alias), kind: k, text: clean,
                              atMillis: SosIncident.clampTimestamp(atMillis, now: now))
    }

    // --- dedup / idempotency ---

    public static func isDuplicateResponse(_ existing: [SosResponseEvent], id: String) -> Bool {
        existing.contains { $0.id == id }
    }
    public static func isDuplicateClaim(_ existing: [SosPrimaryClaim], id: String) -> Bool {
        existing.contains { $0.id == id }
    }
    public static func isDuplicateLocation(_ existing: [SosLocationShare], id: String) -> Bool {
        existing.contains { $0.id == id }
    }
    public static func isDuplicateChat(_ existing: [SosChatMessage], id: String) -> Bool {
        existing.contains { $0.id == id }
    }

    // --- event ordering ---

    /// Explicit ordering: by (atMillis, id). A later timestamp wins; ties break by id.
    public static func compareEvents(aAt: Int64, aId: String, bAt: Int64, bId: String) -> Int {
        if aAt != bAt { return aAt < bAt ? -1 : 1 }
        return aId < bId ? -1 : (aId > bId ? 1 : 0)
    }

    // --- state transitions ---

    /// Applies a response event. Idempotent by id. Newest-wins per sender: a late-arriving older
    /// event never replaces a newer one — the explicit (atMillis, id) order decides, so out-of-order
    /// delivery is deterministic. Returns the new list, or nil when ignored (duplicate, or not
    /// newer than the sender's existing event).
    public static func applyResponse(_ existing: [SosResponseEvent], _ e: SosResponseEvent) -> [SosResponseEvent]? {
        if isDuplicateResponse(existing, id: e.id) { return nil }
        if let mine = existing.first(where: { $0.senderId == e.senderId }),
           compareEvents(aAt: e.atMillis, aId: e.id, bAt: mine.atMillis, bId: mine.id) <= 0 {
            return nil // not newer than the sender's existing event: ignore (newest-wins)
        }
        let withoutOldMine = existing.filter { $0.senderId != e.senderId }
        return (withoutOldMine + [e])
            .sorted { compareEvents(aAt: $0.atMillis, aId: $0.id, bAt: $1.atMillis, bId: $1.id) > 0 }
            .prefix(maxResponsesPerIncident).map { $0 }
    }

    /// Applies a primary claim. 4.0 hardening: sos_primary is CLAIM-ONLY — a parent claim is always
    /// PENDING and never becomes ACCEPTED here. Competing PENDING claims coexist; only the child's
    /// explicit sos_primary_accept (`acceptClaim`) resolves the conflict. Any supersedesId is
    /// rejected at parse time (`parsePrimaryClaim`). Returns the new list, or nil when ignored.
    public static func applyPrimaryClaim(_ existing: [SosPrimaryClaim], _ c: SosPrimaryClaim) -> [SosPrimaryClaim]? {
        if isDuplicateClaim(existing, id: c.id) { return nil }
        // Claim-only: force PENDING regardless of what the incoming object carries.
        var pending = c
        pending.status = .pending
        pending.supersedesId = nil
        return (existing + [pending]).sorted { $0.claimedAt > $1.claimedAt }.prefix(maxResponsesPerIncident).map { $0 }
    }

    /// The child accepts a pending claim explicitly (the conflict resolution).
    public static func acceptClaim(_ existing: [SosPrimaryClaim], claimId: String, now: Int64) -> [SosPrimaryClaim]? {
        guard existing.contains(where: { $0.id == claimId && $0.status == .pending }) else { return nil }
        return existing.map {
            if $0.id == claimId {
                return SosPrimaryClaim(id: $0.id, incidentId: $0.incidentId, claimantId: $0.claimantId,
                    claimantAlias: $0.claimantAlias, claimedAt: $0.claimedAt,
                    status: .accepted, supersedesId: $0.supersedesId)
            }
            if $0.status == .accepted {
                return SosPrimaryClaim(id: $0.id, incidentId: $0.incidentId, claimantId: $0.claimantId,
                    claimantAlias: $0.claimantAlias, claimedAt: $0.claimedAt,
                    status: .superseded, supersedesId: $0.supersedesId)
            }
            if $0.status == .pending {
                return SosPrimaryClaim(id: $0.id, incidentId: $0.incidentId, claimantId: $0.claimantId,
                    claimantAlias: $0.claimantAlias, claimedAt: $0.claimedAt,
                    status: .withdrawn, supersedesId: $0.supersedesId)
            }
            return $0
        }
    }

    /// Applies a location share for an active incident. Newest-wins per sender: a late-arriving
    /// older fix never replaces a newer one — the explicit (atMillis, id) order decides. Expired or
    /// stale shares are ignored; capped. Returns the new list, or nil when ignored.
    public static func applyLocationShare(_ existing: [SosLocationShare], _ share: SosLocationShare,
                                          now: Int64, incidentActive: Bool) -> [SosLocationShare]? {
        if !incidentActive { return nil }
        if isDuplicateLocation(existing, id: share.id) { return nil }
        if share.isExpired(now: now) { return nil }
        if let mine = existing.first(where: { $0.senderId == share.senderId && !$0.isExpired(now: now) }),
           compareEvents(aAt: share.atMillis, aId: share.id, bAt: mine.atMillis, bId: mine.id) <= 0 {
            return nil // not newer than the sender's existing share: ignore (newest-wins)
        }
        let fresh = existing.filter { !$0.isExpired(now: now) && $0.senderId != share.senderId }
        return (fresh + [share])
            .sorted { compareEvents(aAt: $0.atMillis, aId: $0.id, bAt: $1.atMillis, bId: $1.id) > 0 }
            .prefix(maxLocationsPerIncident).map { $0 }
    }

    /// Applies a chat message for an active incident. Returns the new list, or nil when ignored.
    public static func applyChat(_ existing: [SosChatMessage], _ msg: SosChatMessage,
                                 incidentActive: Bool) -> [SosChatMessage]? {
        if !incidentActive { return nil }
        if isDuplicateChat(existing, id: msg.id) { return nil }
        return (existing + [msg])
            .sorted { compareEvents(aAt: $0.atMillis, aId: $0.id, bAt: $1.atMillis, bId: $1.id) < 0 }
            .suffix(maxChatPerIncident).map { $0 }
    }

    /// Resolve: marks the incident resolved; location and chat stop being accepted.
    public static func resolve(_ incident: SosIncident, resolvedBy: String, now: Int64) -> SosIncident {
        if !incident.isActive { return incident }
        var r = incident
        r.status = .resolved
        r.resolvedAt = now
        r.resolvedBy = resolvedBy
        return r
    }

    /// 4.0.3: the one way to end an incident. Resolves it and erases its conversation, so closing
    /// an SOS also removes the messages from this phone; the responses and the responder stay for
    /// the short resolved summary.
    public static func close(_ state: SosIncidentState, resolvedBy: String, now: Int64) -> SosIncidentState {
        var next = state
        next.incident = resolve(state.incident, resolvedBy: resolvedBy, now: now)
        next.chat = []
        return next
    }

    /// 4.0.3: a conversation stored by an older build for an already closed incident goes too.
    public static func withoutClosedChat(_ state: SosIncidentState) -> SosIncidentState {
        guard !state.incident.isActive, !state.chat.isEmpty else { return state }
        var next = state
        next.chat = []
        return next
    }

    /// The child sends every SOS twice: the legacy `signal` and `sos_incident`, at the same time.
    public static let dualSendWindowMs: Int64 = 5 * 60_000

    /// 4.0.3: the legacy SOS signal belongs to an incident that is already closed, so "Ma" no
    /// longer shows it (Android `TodayHomeModel.legacySosBannerNeeded`). An active incident still
    /// shows its own card, and a signal no incident covers (an older child) stays as before.
    public static func signalClosed(atMillis: Int64, incidents: [SosIncidentState],
                                    windowMs: Int64 = dualSendWindowMs) -> Bool {
        let covering = incidents.filter { abs($0.incident.createdAt - atMillis) <= windowMs }
        return !covering.isEmpty && covering.allSatisfy { !$0.incident.isActive }
    }

    /// Prune: drop resolved incidents older than `resolvedRetentionMs`; cap the list.
    public static func pruneIncidents(_ incidents: [SosIncidentState], now: Int64) -> [SosIncidentState] {
        let kept = incidents.filter {
            $0.incident.isActive || ($0.incident.resolvedAt.map { now - $0 < resolvedRetentionMs } ?? false)
        }
        let sorted = kept.sorted { a, b in
            let aKey = a.incident.isActive ? 0 : 1
            let bKey = b.incident.isActive ? 0 : 1
            if aKey != bKey { return aKey < bKey }
            return a.incident.createdAt > b.incident.createdAt
        }
        return Array(sorted.prefix(maxIncidents))
    }
}
