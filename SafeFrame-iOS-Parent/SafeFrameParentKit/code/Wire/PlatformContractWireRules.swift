import Foundation

/// 4.0 foundation: the shared platform wire contract — pure rules both app sides implement
/// identically (docs/PLATFORM_4_WIRE_CONTRACT.md, vectors in docs/test-vectors/migration4.json,
/// mirrored in Android core `crypto-and-sync/PlatformContractWireRules.kt`).
///
/// The rules, in one place:
///
/// - **Additive only.** A new message type is added to `knownTypes` on both sides with its
///   direction; senders never rename or repurpose an existing type, and receivers never reject a
///   well-formed unknown type — they tolerate it (`.unknownTolerated`) and ignore it.
/// - **Unknown-type tolerance.** Anything not in `knownTypes` is ignored, never applied, never an
///   error, so a newer sender never breaks an older receiver.
/// - **Role validation.** Every known type has one direction; a receiver applies a message only
///   when the direction matches its own role (`decide`), mirroring what
///   `FamilyMessageBuilders.kt` enforces today.
/// - **Numeric-only diagnostics.** Logs and diagnostic payloads carry the stable numeric codes of
///   `DiagnosticCodes` / `MigrationError.code` — never message types, bodies, family ids or free
///   text.
///
/// This file is guidance and shared vocabulary for later UI/sync integration; it does not wire
/// itself into the sync path and changes no existing behaviour. New 4.0 message types (for
/// example the concurrent `sos_*` work) register themselves here on both platforms plus the
/// shared vectors as part of the change that introduces them.
public enum PlatformWireContract {

    /// The travel direction of a message type. `decide` reads it **receiver-side**: a `.parent`
    /// receiver applies `.childToParent` and `.both` types, a `.child` receiver applies
    /// `.parentToChild` and `.both`. `.both` therefore means "applied by both receiver roles" —
    /// for `pin_update` and `sos_chat` the senders may also be either role, but for the SOS 2.0
    /// `sos_response`/`sos_primary` (parent → family) it describes receivers only: their senders
    /// are parent-only. Sender-side enforcement is separate and stays in
    /// `SosRules.senderRoleAllowedForSosType` (fail-closed on a nil/unknown role, vectors in
    /// docs/test-vectors/sos2.json) — this contract does not model it and must not weaken it.
    public enum Direction: String, CaseIterable, Sendable {
        case childToParent = "CHILD_TO_PARENT"
        case parentToChild = "PARENT_TO_CHILD"
        case both = "BOTH"
    }

    /// The receiver roles, mirroring Android `DeviceRole` without depending on the family package.
    public enum PlatformRole: String, Sendable {
        case parent = "PARENT"
        case child = "CHILD"
    }

    public struct TypeRule: Sendable {
        public let type: String
        public let direction: Direction
        public init(type: String, direction: Direction) { self.type = type; self.direction = direction }
    }

    /// Every type `WireMessage` defines today (17 legacy + 7 SOS 2.0 + 3 dispatcher demo), with
    /// the receiver-side direction `FamilyMessageBuilders.kt` /
    /// `IncomingMessageStateUpdater.swift` apply. Adding a type means adding it here on BOTH
    /// platforms and in the shared vectors — never editing an existing entry's meaning.
    public static let knownTypes: [String: TypeRule] = {
        var m: [String: TypeRule] = [:]
        func add(_ type: String, _ direction: Direction) { m[type] = TypeRule(type: type, direction: direction) }
        add(WireMessage.timeRequest, .childToParent)
        add(WireMessage.timeAnswer, .parentToChild)
        add(WireMessage.pauseRequest, .childToParent)
        add(WireMessage.pauseAnswer, .parentToChild)
        add(WireMessage.signal, .childToParent)
        add(WireMessage.limitsUpdate, .parentToChild)
        add(WireMessage.agreementUpdate, .parentToChild)
        add(WireMessage.quickAction, .parentToChild)
        add(WireMessage.heartbeat, .childToParent)
        add(WireMessage.location, .childToParent)
        add(WireMessage.pinUpdate, .both)
        add(WireMessage.protectionUpdate, .parentToChild)
        add(WireMessage.appList, .childToParent)
        add(WireMessage.appListRequest, .parentToChild)
        add(WireMessage.childSettings, .parentToChild)
        add(WireMessage.parentHello, .parentToChild)
        add(WireMessage.checkin, .childToParent)
        // --- SOS 2.0 (4.0, docs/PAIRING_PROTOCOL.md §10, vectors docs/test-vectors/sos2.json) ---
        // Senders are enforced fail-closed in SosRules.senderRoleAllowedForSosType (not modeled
        // here, not weakened); the directions below are the receiver-side rules `decide` applies,
        // matching the receiver guards in FamilyMessageBuilders.kt / IncomingMessageStateUpdater.
        // Child creates the incident; the family's parents receive it. A child receiver is
        // unreachable by construction (one child per family; the sender check allows only the
        // child), so .childToParent is the honest receiver rule.
        add(WireMessage.sosIncident, .childToParent)
        // Parent → family: every receiver role applies it (shared incident state across
        // parents), so .both receiver-side; senders are parent-only per the sender check.
        add(WireMessage.sosResponse, .both)
        // Parent → family, same receiver-side rule as sos_response. 4.0 hardening: claim-only —
        // the SOS parser rejects any `supersedesId` and a claim never becomes ACCEPTED here;
        // only the child's `sos_primary_accept` accepts a claim.
        add(WireMessage.sosPrimary, .both)
        // Child → family: the creating child applies its own accept locally; parents receive it
        // on the wire (receiver checks: incident active, createdBy == sender, claim PENDING). A
        // child receiver is unreachable (one child per family; senders child-only).
        add(WireMessage.sosPrimaryAccept, .childToParent)
        // Parent → child only: the Kotlin receiver guard is `role == CHILD`, and this parent-only
        // app has no sos_location case at all (it ignores them).
        add(WireMessage.sosLocation, .parentToChild)
        // Both roles send and both roles apply incident chat.
        add(WireMessage.sosChat, .both)
        // Child resolves; parents receive (same reachability argument as sos_incident).
        add(WireMessage.sosResolve, .childToParent)
        // --- Dispatcher demo (4.1.0, docs/PAIRING_PROTOCOL.md §11, vectors docs/test-vectors/dispatcher.json) ---
        // The dispatcher is a virtual family member (relay role DISPATCHER). Senders are enforced
        // fail-closed in DispatcherRules.senderRoleAllowed (not modeled here, not weakened);
        // the directions below are the receiver-side rules `decide` applies.
        // Both directions: the dispatcher chats with the family and the family replies.
        add(WireMessage.dispatcherChat, .both)
        // Dispatcher → family: every receiver role applies the status (shared incident state).
        add(WireMessage.dispatcherStatus, .both)
        // Dispatcher → family: every receiver role sees the witness report alert.
        add(WireMessage.witnessReportAlert, .both)
        // §11b child → family + dispatcher: the child's quiet request; parents apply it.
        add(WireMessage.dispatcherRequest, .childToParent)
        return m
    }()

    public enum TypeClass: String, Sendable {
        /// In `knownTypes`: validated and applied per its direction.
        case known = "KNOWN"
        /// Well-formed but not in `knownTypes`: tolerated and ignored (a newer sender).
        case unknownTolerated = "UNKNOWN_TOLERATED"
        /// Structurally unusable (nil, blank, too long, control characters): rejected.
        case invalid = "INVALID"
    }

    public static let maxTypeChars = 64

    public static func classifyType(_ type: String?) -> TypeClass {
        guard let type, !type.isEmpty, type.count <= maxTypeChars else { return .invalid }
        if type.unicodeScalars.contains(where: { CharacterSet.controlCharacters.contains($0) }) { return .invalid }
        return knownTypes[type] != nil ? .known : .unknownTolerated
    }

    public enum RoleDecision: String, Sendable {
        /// Direction matches the receiver's role: the message may be applied.
        case apply = "APPLY"
        /// Known type, wrong direction for this role: ignored, never applied.
        case ignoreWrongDirection = "IGNORE_WRONG_DIRECTION"
        /// Unknown but well-formed type: tolerated and ignored.
        case ignoreUnknownType = "IGNORE_UNKNOWN_TYPE"
        /// Structurally invalid type: rejected.
        case rejectInvalidType = "REJECT_INVALID_TYPE"
    }

    /// What a receiver with `receiverRole` does with a message of `type`. Unknown types are always
    /// tolerated; known types apply only in their own direction (`.both` applies to both roles).
    /// This mirrors the role checks in `FamilyMessageBuilders.kt`. Fail-closed: nil and invalid
    /// types are rejected, unknown types ignored — neither is ever `.apply`.
    public static func decide(_ type: String?, receiverRole: PlatformRole) -> RoleDecision {
        guard let type else { return .rejectInvalidType }
        switch classifyType(type) {
        case .invalid: return .rejectInvalidType
        case .unknownTolerated: return .ignoreUnknownType
        case .known:
            let direction = knownTypes[type]!.direction
            let allowed: Bool
            switch receiverRole {
            case .parent: allowed = direction == .childToParent || direction == .both
            case .child: allowed = direction == .parentToChild || direction == .both
            }
            return allowed ? .apply : .ignoreWrongDirection
        }
    }

    // MARK: Additive body schema guidance

    public enum FieldKind: String, Sendable {
        case string = "STRING"
        case number = "NUMBER"
        case boolean = "BOOLEAN"
        case object = "OBJECT"
        case array = "ARRAY"
    }

    public struct FieldRule: Sendable {
        public let name: String
        public let kind: FieldKind
        public init(name: String, kind: FieldKind) { self.name = name; self.kind = kind }
    }

    public enum ViolationKind: String, Sendable {
        case missingField = "MISSING_FIELD"
        case badFieldKind = "BAD_FIELD_KIND"
    }

    public struct ContractViolation: Equatable, Sendable {
        public let kind: ViolationKind
        public let field: String
        public init(kind: ViolationKind, field: String) { self.kind = kind; self.field = field }
    }

    /// Required-body fields for the types this foundation checks, as `FamilyMessageBuilders.kt`
    /// builds them today (optional keys such as `note`, `reason`, `place`, and the SOS 2.0 `alias`
    /// are deliberately not required; the SOS `supersedesId` handoff key is rejected by the SOS
    /// parser itself — claim-only hardening — so it is neither required nor meaningful here).
    /// Types without an entry are tolerated as-is. Adding a required field to an existing type is
    /// a breaking change and is not allowed; new fields are always optional.
    public static let bodyRules: [String: [FieldRule]] = [
        WireMessage.timeRequest: [
            FieldRule(name: "id", kind: .number),
            FieldRule(name: "minutes", kind: .number),
            FieldRule(name: "requestedAt", kind: .number)
        ],
        WireMessage.pauseRequest: [
            FieldRule(name: "id", kind: .number),
            FieldRule(name: "requestedAt", kind: .number)
        ],
        WireMessage.timeAnswer: [
            FieldRule(name: "requestId", kind: .number),
            FieldRule(name: "approved", kind: .boolean),
            FieldRule(name: "grantedMinutes", kind: .number)
        ],
        WireMessage.pauseAnswer: [
            FieldRule(name: "requestId", kind: .number),
            FieldRule(name: "approved", kind: .boolean)
        ],
        WireMessage.checkin: [
            FieldRule(name: "id", kind: .number),
            FieldRule(name: "kind", kind: .string),
            FieldRule(name: "atMillis", kind: .number)
        ],
        WireMessage.signal: [
            FieldRule(name: "category", kind: .string),
            FieldRule(name: "severity", kind: .string),
            FieldRule(name: "atMillis", kind: .number)
        ],
        // --- SOS 2.0 (4.0): required keys exactly as WireCodec.sosIncident/sosResponse/
        // sosPrimary/sosLocation/sosChat/sosResolve build them ---
        WireMessage.sosIncident: [
            FieldRule(name: "id", kind: .string),
            FieldRule(name: "createdAt", kind: .number)
        ],
        WireMessage.sosResponse: [
            FieldRule(name: "id", kind: .string),
            FieldRule(name: "incidentId", kind: .string),
            FieldRule(name: "response", kind: .string),
            FieldRule(name: "atMillis", kind: .number)
        ],
        WireMessage.sosPrimary: [
            FieldRule(name: "id", kind: .string),
            FieldRule(name: "incidentId", kind: .string),
            FieldRule(name: "claimedAt", kind: .number)
        ],
        WireMessage.sosPrimaryAccept: [
            FieldRule(name: "incidentId", kind: .string),
            FieldRule(name: "claimId", kind: .string),
            FieldRule(name: "acceptedAt", kind: .number)
        ],
        WireMessage.sosLocation: [
            FieldRule(name: "id", kind: .string),
            FieldRule(name: "incidentId", kind: .string),
            FieldRule(name: "lat", kind: .number),
            FieldRule(name: "lon", kind: .number),
            FieldRule(name: "accuracy", kind: .number),
            FieldRule(name: "at", kind: .number),
            FieldRule(name: "expiresAt", kind: .number)
        ],
        WireMessage.sosChat: [
            FieldRule(name: "id", kind: .string),
            FieldRule(name: "incidentId", kind: .string),
            FieldRule(name: "kind", kind: .string),
            FieldRule(name: "text", kind: .string),
            FieldRule(name: "atMillis", kind: .number)
        ],
        WireMessage.sosResolve: [
            FieldRule(name: "incidentId", kind: .string),
            FieldRule(name: "resolvedAt", kind: .number)
        ],
        // --- Dispatcher demo (4.1.0): required keys exactly as WireCodec.dispatcherChat/
        // dispatcherStatus/witnessReportAlert build them ---
        WireMessage.dispatcherChat: [
            FieldRule(name: "id", kind: .string),
            FieldRule(name: "incidentId", kind: .string),
            FieldRule(name: "message", kind: .string),
            FieldRule(name: "senderName", kind: .string),
            FieldRule(name: "senderRole", kind: .string),
            FieldRule(name: "atMillis", kind: .number)
        ],
        WireMessage.dispatcherStatus: [
            FieldRule(name: "incidentId", kind: .string),
            FieldRule(name: "status", kind: .string),
            FieldRule(name: "atMillis", kind: .number)
        ],
        WireMessage.witnessReportAlert: [
            FieldRule(name: "incidentId", kind: .string),
            FieldRule(name: "reportId", kind: .string),
            FieldRule(name: "hasPhoto", kind: .boolean),
            FieldRule(name: "atMillis", kind: .number)
        ],
        WireMessage.dispatcherRequest: [
            FieldRule(name: "id", kind: .string),
            FieldRule(name: "active", kind: .boolean),
            FieldRule(name: "at", kind: .number)
        ]
    ]

    /// Additive validation of a message body. Unknown or unlisted types return no violations
    /// (tolerated, never applied); known types check their required fields only — unknown extra
    /// keys are always tolerated so a newer sender never breaks an older receiver.
    public static func validateBody(_ type: String?, body: [String: Any]) -> [ContractViolation] {
        guard let type, classifyType(type) == .known, let rules = bodyRules[type] else { return [] }
        return rules.compactMap { rule in
            guard let value = body[rule.name], !(value is NSNull) else {
                return ContractViolation(kind: .missingField, field: rule.name)
            }
            return kindMatches(value, rule.kind) ? nil : ContractViolation(kind: .badFieldKind, field: rule.name)
        }
    }

    /// Number/boolean discrimination that works on both Apple (NSNumber) and Linux (native
    /// Swift types) JSONSerialization output — the same helpers `JSONBody` uses.
    private static func kindMatches(_ value: Any, _ kind: FieldKind) -> Bool {
        switch kind {
        case .string: return value is String
        case .number: return JSONBody.number(value) != nil
        case .boolean: return JSONBody.isBoolean(value)
        case .object: return value is [String: Any]
        case .array: return value is [Any]
        }
    }

    // MARK: Numeric-only diagnostics

    /// Stable numeric diagnostic codes. Logs and diagnostic payloads carry these numbers only —
    /// never the message type, body, family id, child id or any free text (a type name or a body
    /// key could leak family vocabulary into logs).
    public enum DiagnosticCodes {
        public static let invalidType = 2001
        public static let unknownTypeIgnored = 2002
        public static let wrongDirectionIgnored = 2003
        public static let missingField = 2004
        public static let badFieldKind = 2005
    }

    /// The diagnostic code for a role decision, or nil when the message is applied (nothing to report).
    public static func diagnosticCode(_ decision: RoleDecision) -> Int? {
        switch decision {
        case .apply: return nil
        case .rejectInvalidType: return DiagnosticCodes.invalidType
        case .ignoreUnknownType: return DiagnosticCodes.unknownTypeIgnored
        case .ignoreWrongDirection: return DiagnosticCodes.wrongDirectionIgnored
        }
    }

    /// The diagnostic code for a body violation.
    public static func diagnosticCode(_ violation: ContractViolation) -> Int {
        switch violation.kind {
        case .missingField: return DiagnosticCodes.missingField
        case .badFieldKind: return DiagnosticCodes.badFieldKind
        }
    }
}
