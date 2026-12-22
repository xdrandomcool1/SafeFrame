package com.childsafety.engine.core.sync

import org.json.JSONArray
import org.json.JSONObject

/**
 * 4.0 foundation: the shared platform wire contract — pure rules both app sides implement
 * identically (docs/PLATFORM_4_WIRE_CONTRACT.md, vectors in docs/test-vectors/migration4.json,
 * mirrored in SafeFrameParentKit `Wire/PlatformContractWireRules.swift`).
 *
 * The rules, in one place:
 *
 * - **Additive only.** A new message type is added to [KNOWN_TYPES] on both sides with its
 *   direction; senders never rename or repurpose an existing type, and receivers never reject a
 *   well-formed unknown type — they tolerate it ([TypeClass.UNKNOWN_TOLERATED]) and ignore it.
 * - **Unknown-type tolerance.** Anything not in [KNOWN_TYPES] is ignored, never applied, never an
 *   error, so a newer sender never breaks an older receiver.
 * - **Role validation.** Every known type has one direction; a receiver applies a message only
 *   when the direction matches its own role ([decide]), mirroring what
 *   `FamilyMessageBuilders.kt` enforces today.
 * - **Numeric-only diagnostics.** Logs and diagnostic payloads carry the stable numeric codes of
 *   [DiagnosticCodes] / [MigrationError.code] — never message types, bodies, family ids or free
 *   text.
 *
 * This file is guidance and shared vocabulary for later UI/sync integration; it does not wire
 * itself into the sync path and changes no existing behaviour.
 */
object PlatformWireContract {

    /**
     * The travel direction of a message type. [decide] reads it **receiver-side**: a PARENT
     * receiver applies [CHILD_TO_PARENT] and [BOTH] types, a CHILD receiver applies
     * [PARENT_TO_CHILD] and [BOTH]. [BOTH] therefore means "applied by both receiver roles" —
     * for `pin_update` and `sos_chat` the senders may also be either role, but for the SOS 2.0
     * `sos_response`/`sos_primary` (parent → family) it describes receivers only: their senders
     * are parent-only. Sender-side enforcement is separate and stays in
     * `SosRules.senderRoleAllowedForSosType` (fail-closed on a null/unknown role, vectors in
     * docs/test-vectors/sos2.json) — this contract does not model it and must not weaken it.
     */
    enum class Direction { CHILD_TO_PARENT, PARENT_TO_CHILD, BOTH }

    /** The receiver roles, mirroring `DeviceRole` without depending on the family-rules package. */
    enum class PlatformRole { PARENT, CHILD }

    data class TypeRule(val type: String, val direction: Direction)

    /**
     * Every type [WireMessage] defines today (17 legacy + 7 SOS 2.0 + 3 dispatcher demo), with
     * the receiver-side direction `FamilyMessageBuilders.kt` /
     * `IncomingMessageStateUpdater.swift` apply. Adding a type means adding it here on BOTH
     * platforms and in the shared vectors — never editing an existing entry's meaning.
     */
    val KNOWN_TYPES: Map<String, TypeRule> = linkedMapOf(
        WireMessage.TIME_REQUEST to TypeRule(WireMessage.TIME_REQUEST, Direction.CHILD_TO_PARENT),
        WireMessage.TIME_ANSWER to TypeRule(WireMessage.TIME_ANSWER, Direction.PARENT_TO_CHILD),
        WireMessage.PAUSE_REQUEST to TypeRule(WireMessage.PAUSE_REQUEST, Direction.CHILD_TO_PARENT),
        WireMessage.PAUSE_ANSWER to TypeRule(WireMessage.PAUSE_ANSWER, Direction.PARENT_TO_CHILD),
        WireMessage.SIGNAL to TypeRule(WireMessage.SIGNAL, Direction.CHILD_TO_PARENT),
        WireMessage.LIMITS_UPDATE to TypeRule(WireMessage.LIMITS_UPDATE, Direction.PARENT_TO_CHILD),
        WireMessage.AGREEMENT_UPDATE to TypeRule(WireMessage.AGREEMENT_UPDATE, Direction.PARENT_TO_CHILD),
        WireMessage.QUICK_ACTION to TypeRule(WireMessage.QUICK_ACTION, Direction.PARENT_TO_CHILD),
        WireMessage.HEARTBEAT to TypeRule(WireMessage.HEARTBEAT, Direction.CHILD_TO_PARENT),
        WireMessage.LOCATION to TypeRule(WireMessage.LOCATION, Direction.CHILD_TO_PARENT),
        WireMessage.PIN_UPDATE to TypeRule(WireMessage.PIN_UPDATE, Direction.BOTH),
        WireMessage.PROTECTION_UPDATE to TypeRule(WireMessage.PROTECTION_UPDATE, Direction.PARENT_TO_CHILD),
        WireMessage.APP_LIST to TypeRule(WireMessage.APP_LIST, Direction.CHILD_TO_PARENT),
        WireMessage.APP_LIST_REQUEST to TypeRule(WireMessage.APP_LIST_REQUEST, Direction.PARENT_TO_CHILD),
        WireMessage.CHILD_SETTINGS to TypeRule(WireMessage.CHILD_SETTINGS, Direction.PARENT_TO_CHILD),
        WireMessage.PARENT_HELLO to TypeRule(WireMessage.PARENT_HELLO, Direction.PARENT_TO_CHILD),
        WireMessage.CHECKIN to TypeRule(WireMessage.CHECKIN, Direction.CHILD_TO_PARENT),
        // --- SOS 2.0 (4.0, docs/PAIRING_PROTOCOL.md §10, vectors docs/test-vectors/sos2.json) ---
        // Senders are enforced fail-closed in SosRules.senderRoleAllowedForSosType (not modeled
        // here, not weakened); the directions below are the receiver-side rules [decide] applies,
        // matching the receiver guards in FamilyMessageBuilders.kt / IncomingMessageStateUpdater.
        /** Child creates the incident; the family's parents receive it. A child receiver is
         *  unreachable by construction (one child per family; the sender check allows only the
         *  child), so CHILD_TO_PARENT is the honest receiver rule. */
        WireMessage.SOS_INCIDENT to TypeRule(WireMessage.SOS_INCIDENT, Direction.CHILD_TO_PARENT),
        /** Parent → family: every receiver role applies it (shared incident state across
         *  parents), so BOTH receiver-side; senders are parent-only per the sender check. */
        WireMessage.SOS_RESPONSE to TypeRule(WireMessage.SOS_RESPONSE, Direction.BOTH),
        /** Parent → family, same receiver-side rule as sos_response. 4.0 hardening: claim-only —
         *  the SOS parser rejects any `supersedesId` and a claim never becomes ACCEPTED here;
         *  only the child's `sos_primary_accept` accepts a claim. */
        WireMessage.SOS_PRIMARY to TypeRule(WireMessage.SOS_PRIMARY, Direction.BOTH),
        /** Child → family: the creating child applies its own accept locally; parents receive it
         *  on the wire (receiver checks: incident active, createdBy == sender, claim PENDING). A
         *  child receiver is unreachable (one child per family; senders child-only). */
        WireMessage.SOS_PRIMARY_ACCEPT to TypeRule(WireMessage.SOS_PRIMARY_ACCEPT, Direction.CHILD_TO_PARENT),
        /** Parent → child only: the Kotlin receiver guard is `role == CHILD`, and the parent-only
         *  iOS app has no sos_location case at all (it ignores them). */
        WireMessage.SOS_LOCATION to TypeRule(WireMessage.SOS_LOCATION, Direction.PARENT_TO_CHILD),
        /** Both roles send and both roles apply incident chat. */
        WireMessage.SOS_CHAT to TypeRule(WireMessage.SOS_CHAT, Direction.BOTH),
        /** Child resolves; parents receive (same reachability argument as sos_incident). */
        WireMessage.SOS_RESOLVE to TypeRule(WireMessage.SOS_RESOLVE, Direction.CHILD_TO_PARENT),
        // --- Dispatcher demo (4.1.0, docs/PAIRING_PROTOCOL.md §11, vectors docs/test-vectors/dispatcher.json) ---
        // The dispatcher is a virtual family member (relay role DISPATCHER). Senders are enforced
        // fail-closed in DispatcherRules.senderRoleAllowed (not modeled here, not weakened);
        // the directions below are the receiver-side rules [decide] applies.
        /** Both directions: the dispatcher chats with the family and the family replies. */
        WireMessage.DISPATCHER_CHAT to TypeRule(WireMessage.DISPATCHER_CHAT, Direction.BOTH),
        /** Dispatcher → family: every receiver role applies the status (shared incident state). */
        WireMessage.DISPATCHER_STATUS to TypeRule(WireMessage.DISPATCHER_STATUS, Direction.BOTH),
        /** Dispatcher → family: every receiver role sees the witness report alert. */
        WireMessage.WITNESS_REPORT_ALERT to TypeRule(WireMessage.WITNESS_REPORT_ALERT, Direction.BOTH),
        /** §11b child → family + dispatcher: the child's quiet request; parents apply it. */
        WireMessage.DISPATCHER_REQUEST to TypeRule(WireMessage.DISPATCHER_REQUEST, Direction.CHILD_TO_PARENT)
    )

    enum class TypeClass {
        /** In [KNOWN_TYPES]: validated and applied per its direction. */
        KNOWN,
        /** Well-formed but not in [KNOWN_TYPES]: tolerated and ignored (a newer sender). */
        UNKNOWN_TOLERATED,
        /** Structurally unusable (null, blank, too long, control characters): rejected. */
        INVALID
    }

    const val MAX_TYPE_CHARS = 64

    fun classifyType(type: String?): TypeClass {
        if (type == null || type.isEmpty() || type.length > MAX_TYPE_CHARS) return TypeClass.INVALID
        if (type.any { it.isISOControl() }) return TypeClass.INVALID
        return if (type in KNOWN_TYPES) TypeClass.KNOWN else TypeClass.UNKNOWN_TOLERATED
    }

    enum class RoleDecision {
        /** Direction matches the receiver's role: the message may be applied. */
        APPLY,
        /** Known type, wrong direction for this role: ignored, never applied. */
        IGNORE_WRONG_DIRECTION,
        /** Unknown but well-formed type: tolerated and ignored. */
        IGNORE_UNKNOWN_TYPE,
        /** Structurally invalid type: rejected. */
        REJECT_INVALID_TYPE
    }

    /**
     * What a receiver with [receiverRole] does with a message of [type]. Unknown types are always
     * tolerated; known types apply only in their own direction ([Direction.BOTH] applies to both
     * roles). This mirrors the role checks in `FamilyMessageBuilders.kt`.
     */
    fun decide(type: String?, receiverRole: PlatformRole): RoleDecision {
        // Null first so the rest of the function smart-casts: classifyType(null) is INVALID,
        // which maps to REJECT_INVALID_TYPE exactly like this early return.
        if (type == null) return RoleDecision.REJECT_INVALID_TYPE
        return when (classifyType(type)) {
            TypeClass.INVALID -> RoleDecision.REJECT_INVALID_TYPE
            TypeClass.UNKNOWN_TOLERATED -> RoleDecision.IGNORE_UNKNOWN_TYPE
            TypeClass.KNOWN -> {
                val direction = KNOWN_TYPES.getValue(type).direction
                val allowed = when (receiverRole) {
                    PlatformRole.PARENT -> direction == Direction.CHILD_TO_PARENT || direction == Direction.BOTH
                    PlatformRole.CHILD -> direction == Direction.PARENT_TO_CHILD || direction == Direction.BOTH
                }
                if (allowed) RoleDecision.APPLY else RoleDecision.IGNORE_WRONG_DIRECTION
            }
        }
    }

    // --- Additive body schema guidance -------------------------------------------------------

    enum class FieldKind { STRING, NUMBER, BOOLEAN, OBJECT, ARRAY }

    data class FieldRule(val name: String, val kind: FieldKind)

    enum class ViolationKind { MISSING_FIELD, BAD_FIELD_KIND }

    data class ContractViolation(val kind: ViolationKind, val field: String)

    /**
     * Required-body fields for the types this foundation checks, as `FamilyMessageBuilders.kt`
     * builds them today (optional keys such as `note`, `reason`, `place`, and the SOS 2.0 `alias`
     * are deliberately not required; the SOS `supersedesId` handoff key is rejected by the SOS
     * parser itself — claim-only hardening — so it is neither required nor tolerated as meaningful
     * here). Types without an entry are tolerated as-is. Adding a required field to an existing
     * type is a breaking change and is not allowed; new fields are always optional.
     */
    val BODY_RULES: Map<String, List<FieldRule>> = mapOf(
        WireMessage.TIME_REQUEST to listOf(
            FieldRule("id", FieldKind.NUMBER),
            FieldRule("minutes", FieldKind.NUMBER),
            FieldRule("requestedAt", FieldKind.NUMBER)
        ),
        WireMessage.PAUSE_REQUEST to listOf(
            FieldRule("id", FieldKind.NUMBER),
            FieldRule("requestedAt", FieldKind.NUMBER)
        ),
        WireMessage.TIME_ANSWER to listOf(
            FieldRule("requestId", FieldKind.NUMBER),
            FieldRule("approved", FieldKind.BOOLEAN),
            FieldRule("grantedMinutes", FieldKind.NUMBER)
        ),
        WireMessage.PAUSE_ANSWER to listOf(
            FieldRule("requestId", FieldKind.NUMBER),
            FieldRule("approved", FieldKind.BOOLEAN)
        ),
        WireMessage.CHECKIN to listOf(
            FieldRule("id", FieldKind.NUMBER),
            FieldRule("kind", FieldKind.STRING),
            FieldRule("atMillis", FieldKind.NUMBER)
        ),
        WireMessage.SIGNAL to listOf(
            FieldRule("category", FieldKind.STRING),
            FieldRule("severity", FieldKind.STRING),
            FieldRule("atMillis", FieldKind.NUMBER)
        ),
        // --- SOS 2.0 (4.0): required keys exactly as sosIncidentJson / sosResponseJson /
        // sosPrimaryJson / sosLocationJson / sosChatJson / sosResolveJson build them ---
        WireMessage.SOS_INCIDENT to listOf(
            FieldRule("id", FieldKind.STRING),
            FieldRule("createdAt", FieldKind.NUMBER)
        ),
        WireMessage.SOS_RESPONSE to listOf(
            FieldRule("id", FieldKind.STRING),
            FieldRule("incidentId", FieldKind.STRING),
            FieldRule("response", FieldKind.STRING),
            FieldRule("atMillis", FieldKind.NUMBER)
        ),
        WireMessage.SOS_PRIMARY to listOf(
            FieldRule("id", FieldKind.STRING),
            FieldRule("incidentId", FieldKind.STRING),
            FieldRule("claimedAt", FieldKind.NUMBER)
        ),
        WireMessage.SOS_PRIMARY_ACCEPT to listOf(
            FieldRule("incidentId", FieldKind.STRING),
            FieldRule("claimId", FieldKind.STRING),
            FieldRule("acceptedAt", FieldKind.NUMBER)
        ),
        WireMessage.SOS_LOCATION to listOf(
            FieldRule("id", FieldKind.STRING),
            FieldRule("incidentId", FieldKind.STRING),
            FieldRule("lat", FieldKind.NUMBER),
            FieldRule("lon", FieldKind.NUMBER),
            FieldRule("accuracy", FieldKind.NUMBER),
            FieldRule("at", FieldKind.NUMBER),
            FieldRule("expiresAt", FieldKind.NUMBER)
        ),
        WireMessage.SOS_CHAT to listOf(
            FieldRule("id", FieldKind.STRING),
            FieldRule("incidentId", FieldKind.STRING),
            FieldRule("kind", FieldKind.STRING),
            FieldRule("text", FieldKind.STRING),
            FieldRule("atMillis", FieldKind.NUMBER)
        ),
        WireMessage.SOS_RESOLVE to listOf(
            FieldRule("incidentId", FieldKind.STRING),
            FieldRule("resolvedAt", FieldKind.NUMBER)
        ),
        // --- Dispatcher demo (4.1.0): required keys exactly as dispatcherChatJson /
        // dispatcherStatusJson / witnessReportAlertJson build them ---
        WireMessage.DISPATCHER_CHAT to listOf(
            FieldRule("id", FieldKind.STRING),
            FieldRule("incidentId", FieldKind.STRING),
            FieldRule("message", FieldKind.STRING),
            FieldRule("senderName", FieldKind.STRING),
            FieldRule("senderRole", FieldKind.STRING),
            FieldRule("atMillis", FieldKind.NUMBER)
        ),
        WireMessage.DISPATCHER_STATUS to listOf(
            FieldRule("incidentId", FieldKind.STRING),
            FieldRule("status", FieldKind.STRING),
            FieldRule("atMillis", FieldKind.NUMBER)
        ),
        WireMessage.WITNESS_REPORT_ALERT to listOf(
            FieldRule("incidentId", FieldKind.STRING),
            FieldRule("reportId", FieldKind.STRING),
            FieldRule("hasPhoto", FieldKind.BOOLEAN),
            FieldRule("atMillis", FieldKind.NUMBER)
        ),
        WireMessage.DISPATCHER_REQUEST to listOf(
            FieldRule("id", FieldKind.STRING),
            FieldRule("active", FieldKind.BOOLEAN),
            FieldRule("at", FieldKind.NUMBER)
        )
    )

    /**
     * Additive validation of a message body. Unknown or unlisted types return no violations
     * (tolerated, never applied); known types check their required fields only — unknown extra
     * keys are always tolerated so a newer sender never breaks an older receiver.
     */
    fun validateBody(type: String?, body: JSONObject): List<ContractViolation> {
        // Null first so the registry lookups below take a non-null key; classifyType(null) is
        // INVALID, which returns no violations exactly like this early return.
        if (type == null) return emptyList()
        if (classifyType(type) != TypeClass.KNOWN) return emptyList()
        val rules = BODY_RULES[type] ?: return emptyList()
        return rules.mapNotNull { rule ->
            val value = body.opt(rule.name)
            when {
                value == null || value == JSONObject.NULL -> ContractViolation(ViolationKind.MISSING_FIELD, rule.name)
                !kindMatches(value, rule.kind) -> ContractViolation(ViolationKind.BAD_FIELD_KIND, rule.name)
                else -> null
            }
        }
    }

    private fun kindMatches(value: Any, kind: FieldKind): Boolean = when (kind) {
        FieldKind.STRING -> value is String
        FieldKind.NUMBER -> value is Number
        FieldKind.BOOLEAN -> value is Boolean
        FieldKind.OBJECT -> value is JSONObject
        FieldKind.ARRAY -> value is JSONArray
    }

    // --- Numeric-only diagnostics --------------------------------------------------------------

    /**
     * Stable numeric diagnostic codes. Logs and diagnostic payloads carry these numbers only —
     * never the message type, body, family id, child id or any free text (a type name or a body
     * key could leak family vocabulary into logs).
     */
    object DiagnosticCodes {
        const val INVALID_TYPE = 2001
        const val UNKNOWN_TYPE_IGNORED = 2002
        const val WRONG_DIRECTION_IGNORED = 2003
        const val MISSING_FIELD = 2004
        const val BAD_FIELD_KIND = 2005
    }

    /** The diagnostic code for a role decision, or null when the message is applied (nothing to report). */
    fun diagnosticCode(decision: RoleDecision): Int? = when (decision) {
        RoleDecision.APPLY -> null
        RoleDecision.REJECT_INVALID_TYPE -> DiagnosticCodes.INVALID_TYPE
        RoleDecision.IGNORE_UNKNOWN_TYPE -> DiagnosticCodes.UNKNOWN_TYPE_IGNORED
        RoleDecision.IGNORE_WRONG_DIRECTION -> DiagnosticCodes.WRONG_DIRECTION_IGNORED
    }

    /** The diagnostic code for a body violation. */
    fun diagnosticCode(violation: ContractViolation): Int = when (violation.kind) {
        ViolationKind.MISSING_FIELD -> DiagnosticCodes.MISSING_FIELD
        ViolationKind.BAD_FIELD_KIND -> DiagnosticCodes.BAD_FIELD_KIND
    }
}
