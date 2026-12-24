package com.childsafety.engine.family

/**
 * SOS 2.0 (branch 4.0): shared SOS incidents. The legacy child SOS `signal` (category SOS/HIGH,
 * optional location) is preserved unchanged; the new wire types are additive and unknown to older
 * clients, which ignore them safely.
 *
 * Wire types (all inside the existing E2E-encrypted §4 envelopes, relay sees nothing new):
 * - `sos_incident`  child → family: a new shared incident (UUID id, createdAt)
 * - `sos_response`  parent → family: SEEN / CAN_GO / CANNOT_GO / GOING
 * - `sos_primary`   parent → family: claim or explicit handoff/accept of the primary responder role
 * - `sos_location`  parent → child: one parent's position for an active incident, opt-in, expiring
 * - `sos_chat`      both directions, incident-scoped: fixed quick replies first; free text only
 *                   behind the `sos2_free_text` capability (announced by new builds), cleaned, max 280 chars
 * - `sos_resolve`   child → family: the incident is over; stops location/chat acceptance and erases the chat
 *
 * Mirrored by SafeFrameParentKit `SosIncidentModels.swift`; shared vectors in
 * docs/test-vectors/sos2.json; docs/PAIRING_PROTOCOL.md §10.
 */

/** What a parent answered to an SOS incident. */
enum class SosResponse { SEEN, CAN_GO, CANNOT_GO, GOING }

/** Lifecycle of one shared SOS incident. */
enum class SosIncidentStatus { ACTIVE, RESOLVED }

/** State of a primary-responder claim. Competing claims never silently overwrite each other. */
enum class SosPrimaryClaimStatus { PENDING, ACCEPTED, SUPERSEDED, WITHDRAWN }

/** Fixed quick replies for the incident chat. Free text is a separate, capability-gated kind. */
enum class SosChatKind { QUICK_REPLY, FREE_TEXT }

/** The fixed quick replies (wire names); no free text by default. */
enum class SosQuickReply(val wire: String) {
    ON_MY_WAY("ON_MY_WAY"),
    CALLING_YOU("CALLING_YOU"),
    STAY_CALM("STAY_CALM"),
    HELP_COMING("HELP_COMING"),
    OK_SEEN("OK_SEEN");

    companion object {
        fun fromWire(w: String?): SosQuickReply? = entries.firstOrNull { it.wire == w }
    }
}

/**
 * One shared SOS incident. [id] is a cryptographically random UUID (lowercase, 36 chars);
 * [createdBy] is the sender device id from the authenticated envelope, never a body field.
 */
data class SosIncident(
    val id: String,
    val createdBy: String,
    val createdAt: Long,
    val status: SosIncidentStatus = SosIncidentStatus.ACTIVE,
    val resolvedAt: Long? = null,
    val resolvedBy: String? = null
) {
    val isActive: Boolean get() = status == SosIncidentStatus.ACTIVE

    companion object {
        /** UUID shape: 8-4-4-4-12 lowercase hex. */
        private val UUID_REGEX = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

        fun isValidId(id: String?): Boolean = id != null && UUID_REGEX.matches(id)

        /** A timestamp further ahead than this (wrong clock) is clamped to the receive time. */
        const val FUTURE_TOLERANCE_MS = 5 * 60_000L

        fun clampTimestamp(at: Long, now: Long): Long =
            if (at <= 0L) now else if (at > now + FUTURE_TOLERANCE_MS) now else at
    }
}

/** One parent's response to an incident. Deduplicated by [id]; newest [atMillis] wins per sender. */
data class SosResponseEvent(
    val id: String,
    val incidentId: String,
    val senderId: String,
    /** Optional cleaned display alias; never relay plaintext, never required. */
    val senderAlias: String?,
    val response: SosResponse,
    val atMillis: Long
)

/**
 * A primary-responder claim or an explicit handoff/accept. A second PENDING claim from a
 * different parent coexists with the first (competing claims); only an explicit ACCEPT from the
 * child or a later HANDOFF event resolves the conflict — never a silent overwrite.
 */
data class SosPrimaryClaim(
    val id: String,
    val incidentId: String,
    val claimantId: String,
    val claimantAlias: String?,
    val claimedAt: Long,
    val status: SosPrimaryClaimStatus = SosPrimaryClaimStatus.PENDING,
    /** Set when this claim supersedes an earlier one (explicit handoff). */
    val supersedesId: String? = null
)

/**
 * One parent's position shared with the child for an active incident. Explicit opt-in per share,
 * [expiresAt] always set; stale or expired fixes are ignored. No history by default.
 */
data class SosLocationShare(
    val id: String,
    val incidentId: String,
    val senderId: String,
    val latitude: Double,
    val longitude: Double,
    val accuracy: Double,
    val atMillis: Long,
    val expiresAt: Long
) {
    fun isExpired(now: Long): Boolean = now >= expiresAt

    fun isValid(): Boolean =
        latitude in -90.0..90.0 && longitude in -180.0..180.0 && accuracy >= 0.0 && expiresAt > atMillis

    companion object {
        /** A share lives at most this long (1 hour); the sender may choose less, never more. */
        const val MAX_TTL_MS = 3_600_000L
        /** A fix older than this on arrival is stale and ignored. */
        const val MAX_AGE_MS = 10 * 60_000L
        const val FUTURE_TOLERANCE_MS = 5 * 60_000L
    }
}

/** One incident-scoped chat message. Quick replies first; free text only behind the capability. */
data class SosChatMessage(
    val id: String,
    val incidentId: String,
    val senderId: String,
    val senderAlias: String?,
    val kind: SosChatKind,
    /** The quick-reply wire name, or the cleaned free text (max [SosChat.MAX_FREE_TEXT_CHARS]). */
    val text: String,
    val atMillis: Long
)

/** Aggregated state of one incident as the screens show it. */
data class SosIncidentState(
    val incident: SosIncident,
    val responses: List<SosResponseEvent> = emptyList(),
    val primaryClaims: List<SosPrimaryClaim> = emptyList(),
    /** The latest non-expired location share per parent, for an active incident only. */
    val locationShares: List<SosLocationShare> = emptyList(),
    val chat: List<SosChatMessage> = emptyList()
) {
    /** The accepted primary responder, if any (exactly one at most). */
    val primaryResponderId: String?
        get() = primaryClaims.firstOrNull { it.status == SosPrimaryClaimStatus.ACCEPTED }?.claimantId

    /** Competing PENDING claims (more than one = a conflict a human must resolve explicitly). */
    val competingClaims: List<SosPrimaryClaim>
        get() = primaryClaims.filter { it.status == SosPrimaryClaimStatus.PENDING }

    fun isActive(now: Long): Boolean = incident.isActive

    /** Latest response per parent, newest first. */
    fun latestResponses(): List<SosResponseEvent> =
        responses.groupBy { it.senderId }.values.mapNotNull { it.maxByOrNull { e -> e.atMillis } }
            .sortedByDescending { it.atMillis }
}

/** Pure rules for SOS 2.0, shared by both roles (mirrored in SafeFrameParentKit `SosRules`). */
object SosRules {
    /** A cleaned display alias: trimmed, single spaces, no control chars, at most 30 chars; blank → null. */
    const val MAX_ALIAS_CHARS = 30

    /** Free-text chat message limit (capability-gated; older children without the cap stay blocked). */
    const val MAX_FREE_TEXT_CHARS = 280

    /** Incidents kept after resolution before they are forgotten (short, never indefinite). */
    const val RESOLVED_RETENTION_MS = 24 * 3_600_000L

    /** Chat messages kept per incident (retention limit). */
    const val MAX_CHAT_PER_INCIDENT = 100

    /** Location shares kept per incident (latest per parent, then capped). */
    const val MAX_LOCATIONS_PER_INCIDENT = 8

    /** Responses kept per incident. */
    const val MAX_RESPONSES_PER_INCIDENT = 50

    /** Active incidents kept at most this many (oldest resolved dropped first). */
    const val MAX_INCIDENTS = 20

    private val SPACES = Regex("\\s+")

    /** Cleaned alias or null. Same rule as [cleanChildName] but nullable and its own limit. */
    fun cleanAlias(raw: String?): String? {
        if (raw == null) return null
        val flat = buildString(raw.length) { raw.forEach { append(if (it.isISOControl()) ' ' else it) } }
        val collapsed = SPACES.replace(flat, " ").trim()
        if (collapsed.isEmpty()) return null
        return AnswerNote.cut(collapsed, MAX_ALIAS_CHARS).trimEnd().ifEmpty { null }
    }

    /** Cleaned free text or null: one line, single spaces, at most [MAX_FREE_TEXT_CHARS] graphemes. */
    fun cleanFreeText(raw: String?): String? {
        if (raw == null) return null
        val flat = buildString(raw.length) { raw.forEach { append(if (it.isISOControl()) ' ' else it) } }
        val collapsed = SPACES.replace(flat, " ").trim()
        if (collapsed.isEmpty()) return null
        return AnswerNote.cut(collapsed, MAX_FREE_TEXT_CHARS).trimEnd().ifEmpty { null }
    }

    // --- role checks ---

    /** Only the child's phone creates and resolves incidents. */
    fun canCreateIncident(role: DeviceRole): Boolean = role == DeviceRole.CHILD
    fun canResolveIncident(role: DeviceRole): Boolean = role == DeviceRole.CHILD

    /** Parents respond, claim primary, share location and chat; the child chat too (it is the child's incident). */
    fun canRespond(role: DeviceRole): Boolean = role == DeviceRole.PARENT
    fun canClaimPrimary(role: DeviceRole): Boolean = role == DeviceRole.PARENT
    fun canShareLocation(role: DeviceRole): Boolean = role == DeviceRole.PARENT
    fun canChat(role: DeviceRole): Boolean = true // both roles chat inside their family's incident

    // --- sender-role enforcement (4.0) ---
    //
    // The sender's role comes from the authenticated relay member row (Incoming.senderRole), not
    // from the message body. New SOS 2.0 types fail closed on a null/unknown role; legacy types
    // (signal, location, heartbeat) keep working when the role is unknown (older relay) but are
    // role-checked when it is known.

    /** Wire role strings as the relay returns them in member rows. */
    const val ROLE_PARENT = "PARENT"
    const val ROLE_CHILD = "CHILD"

    /**
     * May a sender with [senderRole] send this SOS 2.0 wire type? Null/unknown role → false
     * (fail closed). `sos_incident`/`sos_resolve` are child-only; `sos_response`/`sos_primary`/
     * `sos_location` are parent-only; `sos_chat` is both roles.
     */
    fun senderRoleAllowedForSosType(wireType: String, senderRole: String?): Boolean {
        if (senderRole == null) return false // fail closed for new SOS types
        return when (wireType) {
            "sos_incident", "sos_resolve", "sos_primary_accept" -> senderRole == ROLE_CHILD
            "sos_response", "sos_primary", "sos_location" -> senderRole == ROLE_PARENT
            "sos_chat" -> senderRole == ROLE_CHILD || senderRole == ROLE_PARENT
            else -> false
        }
    }

    /**
     * Legacy types: role-checked in BOTH directions when the role is known, allowed when unknown
     * (older relay compatibility). Child-direction types (`signal`, `location`, `heartbeat`,
     * `checkin`, `time_request`, `pause_request`, `app_list`) require CHILD; parent-direction
     * types (`time_answer`, `pause_answer`, `limits_update`, `agreement_update`, `quick_action`,
     * `protection_update`, `child_settings`, `app_list_request`) require PARENT. Bidirectional
     * types (`pin_update`, `parent_hello`) are allowed from either known role. A known CHILD
     * sender forging a parent-direction type is rejected.
     */
    fun senderRoleAllowedForLegacyType(wireType: String, senderRole: String?): Boolean {
        if (senderRole == null) return true // older relay: keep legacy behavior
        // A DISPATCHER (or any unknown non-family role) may never send legacy family types,
        // including bidirectional ones like pin_update or parent_hello (mirrors SafeFrameParentKit).
        if (senderRole != ROLE_PARENT && senderRole != ROLE_CHILD) return false
        return when (wireType) {
            // Child → parent/family: only a CHILD role may send these.
            "signal", "location", "heartbeat", "checkin", "time_request", "pause_request", "app_list" ->
                senderRole == ROLE_CHILD
            // Parent → child/family: only a PARENT role may send these.
            "time_answer", "pause_answer", "limits_update", "agreement_update", "quick_action",
            "protection_update", "child_settings", "app_list_request" ->
                senderRole == ROLE_PARENT
            // Bidirectional or either-role types: no extra role check.
            else -> true
        }
    }

    // --- validation ---

    /** A decoded incident body, or null when unusable. [senderId] comes from the envelope. */
    fun parseIncident(id: String?, createdAt: Long, senderId: String, now: Long): SosIncident? {
        if (!SosIncident.isValidId(id)) return null
        if (senderId.isBlank()) return null
        return SosIncident(id!!, senderId, SosIncident.clampTimestamp(createdAt, now))
    }

    fun parseResponse(
        id: String?, incidentId: String?, response: String?, senderId: String,
        alias: String?, atMillis: Long, now: Long
    ): SosResponseEvent? {
        if (id.isNullOrBlank() || !SosIncident.isValidId(incidentId)) return null
        val r = SosResponse.entries.firstOrNull { it.name == response } ?: return null
        if (senderId.isBlank()) return null
        return SosResponseEvent(id!!, incidentId!!, senderId, cleanAlias(alias), r, SosIncident.clampTimestamp(atMillis, now))
    }

    fun parsePrimaryClaim(
        id: String?, incidentId: String?, claimantId: String, alias: String?,
        claimedAt: Long, supersedesId: String?, now: Long
    ): SosPrimaryClaim? {
        if (id.isNullOrBlank() || !SosIncident.isValidId(incidentId)) return null
        if (claimantId.isBlank()) return null
        // 4.0 hardening: sos_primary is claim-only. Any supersedesId handoff/takeover from a
        // parent is rejected — only the child's sos_primary_accept resolves competing claims.
        if (supersedesId != null) return null
        return SosPrimaryClaim(
            id!!, incidentId!!, claimantId, cleanAlias(alias),
            SosIncident.clampTimestamp(claimedAt, now)
        )
    }

    /**
     * 4.0: parse a child's primary-claim acceptance. Body: {"incidentId", "claimId", "acceptedAt"}.
     * Returns the (incidentId, claimId, acceptedAt) triple, or null when unusable. The caller must
     * additionally verify incident.createdBy == authenticated sender and that the claim is PENDING.
     */
    fun parsePrimaryAccept(
        incidentId: String?, claimId: String?, acceptedAt: Long, now: Long
    ): Triple<String, String, Long>? {
        if (!SosIncident.isValidId(incidentId)) return null
        if (claimId.isNullOrBlank()) return null
        return Triple(incidentId!!, claimId!!, SosIncident.clampTimestamp(acceptedAt, now))
    }

    fun parseLocationShare(
        id: String?, incidentId: String?, senderId: String,
        lat: Double, lon: Double, accuracy: Double, atMillis: Long, expiresAt: Long, now: Long
    ): SosLocationShare? {
        if (id.isNullOrBlank() || !SosIncident.isValidId(incidentId)) return null
        if (senderId.isBlank()) return null
        val at = SosIncident.clampTimestamp(atMillis, now)
        // Stale fix (too old on arrival) or one from too far in the future: ignored.
        if (now - at > SosLocationShare.MAX_AGE_MS) return null
        val exp = expiresAt.coerceAtMost(at + SosLocationShare.MAX_TTL_MS)
        val share = SosLocationShare(id!!, incidentId!!, senderId, lat, lon, accuracy, at, exp)
        if (!share.isValid()) return null
        if (share.isExpired(now)) return null
        return share
    }

    fun parseChat(
        id: String?, incidentId: String?, senderId: String, alias: String?,
        kind: String?, text: String?, atMillis: Long, now: Long, freeTextAllowed: Boolean
    ): SosChatMessage? {
        if (id.isNullOrBlank() || !SosIncident.isValidId(incidentId)) return null
        if (senderId.isBlank()) return null
        val k = when (kind) {
            "QUICK_REPLY" -> SosChatKind.QUICK_REPLY
            "FREE_TEXT" -> if (freeTextAllowed) SosChatKind.FREE_TEXT else return null
            else -> return null
        }
        val clean = when (k) {
            SosChatKind.QUICK_REPLY -> {
                val q = SosQuickReply.fromWire(text) ?: return null
                q.wire
            }
            SosChatKind.FREE_TEXT -> cleanFreeText(text) ?: return null
        }
        return SosChatMessage(id!!, incidentId!!, senderId, cleanAlias(alias), k, clean, SosIncident.clampTimestamp(atMillis, now))
    }

    // --- dedup / idempotency ---

    /** True when an event with this id is already recorded (retried envelope). */
    fun isDuplicateResponse(existing: List<SosResponseEvent>, id: String): Boolean = existing.any { it.id == id }
    fun isDuplicateClaim(existing: List<SosPrimaryClaim>, id: String): Boolean = existing.any { it.id == id }
    fun isDuplicateLocation(existing: List<SosLocationShare>, id: String): Boolean = existing.any { it.id == id }
    fun isDuplicateChat(existing: List<SosChatMessage>, id: String): Boolean = existing.any { it.id == id }

    // --- event ordering ---

    /** Explicit ordering: by (atMillis, id). A later timestamp wins; ties break by id. */
    fun compareEvents(aAt: Long, aId: String, bAt: Long, bId: String): Int {
        if (aAt != bAt) return aAt.compareTo(bAt)
        return aId.compareTo(bId)
    }

    // --- state transitions ---

    /**
     * Applies a response event. Idempotent by id. Newest-wins per sender: a late-arriving older
     * event never replaces a newer one — the explicit (atMillis, id) order decides, so out-of-order
     * delivery is deterministic. Returns the new list, or null when ignored (duplicate, or not
     * newer than the sender's existing event).
     */
    fun applyResponse(existing: List<SosResponseEvent>, e: SosResponseEvent): List<SosResponseEvent>? {
        if (isDuplicateResponse(existing, e.id)) return null
        val mine = existing.firstOrNull { it.senderId == e.senderId }
        if (mine != null && compareEvents(e.atMillis, e.id, mine.atMillis, mine.id) <= 0) {
            return null // not newer than the sender's existing event: ignore (newest-wins)
        }
        val withoutOldMine = existing.filter { it.senderId != e.senderId }
        return (withoutOldMine + e).sortedWith { a, b -> compareEvents(b.atMillis, b.id, a.atMillis, a.id) }
            .take(MAX_RESPONSES_PER_INCIDENT)
    }

    /**
     * Applies a primary claim. 4.0 hardening: sos_primary is CLAIM-ONLY — a parent claim is always
     * PENDING and never becomes ACCEPTED here. Competing PENDING claims coexist; only the child's
     * explicit sos_primary_accept ([acceptClaim]) resolves the conflict. Any supersedesId is
     * rejected at parse time ([parsePrimaryClaim]). Returns the new list, or null when ignored.
     */
    fun applyPrimaryClaim(existing: List<SosPrimaryClaim>, c: SosPrimaryClaim): List<SosPrimaryClaim>? {
        if (isDuplicateClaim(existing, c.id)) return null
        // Claim-only: force PENDING regardless of what the incoming object carries.
        val pending = c.copy(status = SosPrimaryClaimStatus.PENDING, supersedesId = null)
        return (existing + pending).sortedByDescending { it.claimedAt }.take(MAX_RESPONSES_PER_INCIDENT)
    }

    /** The child accepts a pending claim explicitly (the conflict resolution). */
    fun acceptClaim(existing: List<SosPrimaryClaim>, claimId: String, now: Long): List<SosPrimaryClaim>? {
        val target = existing.firstOrNull { it.id == claimId && it.status == SosPrimaryClaimStatus.PENDING } ?: return null
        val updated = existing.map {
            when {
                it.id == claimId -> it.copy(status = SosPrimaryClaimStatus.ACCEPTED)
                it.status == SosPrimaryClaimStatus.ACCEPTED -> it.copy(status = SosPrimaryClaimStatus.SUPERSEDED)
                it.status == SosPrimaryClaimStatus.PENDING -> it.copy(status = SosPrimaryClaimStatus.WITHDRAWN)
                else -> it
            }
        }
        return updated
    }

    /**
     * Applies a location share for an active incident. Newest-wins per sender: a late-arriving
     * older fix never replaces a newer one — the explicit (atMillis, id) order decides. Expired or
     * stale shares are ignored; capped. Returns the new list, or null when ignored.
     */
    fun applyLocationShare(
        existing: List<SosLocationShare>, share: SosLocationShare, now: Long, incidentActive: Boolean
    ): List<SosLocationShare>? {
        if (!incidentActive) return null // resolve stops location acceptance
        if (isDuplicateLocation(existing, share.id)) return null
        if (share.isExpired(now)) return null
        val mine = existing.firstOrNull { it.senderId == share.senderId && !it.isExpired(now) }
        if (mine != null && compareEvents(share.atMillis, share.id, mine.atMillis, mine.id) <= 0) {
            return null // not newer than the sender's existing share: ignore (newest-wins)
        }
        val fresh = existing.filter { !it.isExpired(now) && it.senderId != share.senderId }
        return (fresh + share).sortedWith { a, b -> compareEvents(b.atMillis, b.id, a.atMillis, a.id) }
            .take(MAX_LOCATIONS_PER_INCIDENT)
    }

    /**
     * Applies a chat message for an active incident. Returns the new list, or null when ignored.
     */
    fun applyChat(
        existing: List<SosChatMessage>, msg: SosChatMessage, incidentActive: Boolean
    ): List<SosChatMessage>? {
        if (!incidentActive) return null // resolve stops chat acceptance
        if (isDuplicateChat(existing, msg.id)) return null
        return (existing + msg).sortedWith { a, b -> compareEvents(a.atMillis, a.id, b.atMillis, b.id) }
            .takeLast(MAX_CHAT_PER_INCIDENT)
    }

    /** Resolve: marks the incident resolved; location and chat stop being accepted. */
    fun resolve(incident: SosIncident, resolvedBy: String, now: Long): SosIncident {
        if (!incident.isActive) return incident // idempotent
        return incident.copy(
            status = SosIncidentStatus.RESOLVED,
            resolvedAt = now,
            resolvedBy = resolvedBy
        )
    }

    /**
     * 4.0.3: the one way to end an incident. Resolves it and erases its conversation, so closing an
     * SOS also removes the messages from this phone (owner's request); the responses and the
     * responder stay for the short resolved summary.
     */
    fun close(state: SosIncidentState, resolvedBy: String, now: Long): SosIncidentState =
        state.copy(incident = resolve(state.incident, resolvedBy, now), chat = emptyList())

    /** 4.0.3: a conversation stored by an older build for an already closed incident goes too. */
    fun withoutClosedChat(state: SosIncidentState): SosIncidentState =
        if (state.incident.isActive || state.chat.isEmpty()) state else state.copy(chat = emptyList())

    /** Prune: drop resolved incidents older than [RESOLVED_RETENTION_MS]; cap the list. */
    fun pruneIncidents(incidents: List<SosIncidentState>, now: Long): List<SosIncidentState> {
        val kept = incidents.filter {
            it.incident.isActive || (it.incident.resolvedAt?.let { r -> now - r < RESOLVED_RETENTION_MS } == true)
        }
        // Active first (newest first), then resolved (newest first), capped.
        val sorted = kept.sortedWith { a, b ->
            val aKey = if (a.incident.isActive) 0 else 1
            val bKey = if (b.incident.isActive) 0 else 1
            if (aKey != bKey) aKey.compareTo(bKey)
            else b.incident.createdAt.compareTo(a.incident.createdAt)
        }
        return sorted.take(MAX_INCIDENTS)
    }
}
