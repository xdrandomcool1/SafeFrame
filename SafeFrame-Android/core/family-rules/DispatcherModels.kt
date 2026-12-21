package com.childsafety.engine.family

/**
 * Dispatcher demo (4.1.0): a simulated dispatcher service chats with the family through the
 * relay. DEMO ONLY — the "dispatcher" is NOT a real emergency service; the system simulates it
 * (docs/PAIRING_PROTOCOL.md §11).
 *
 * Wire types (all inside the existing E2E-encrypted §4 envelopes, relay sees nothing new):
 * - `dispatcher_chat`       both directions: dispatcher ↔ family chat on an incident
 * - `dispatcher_status`     dispatcher → family: status update (received / units_dispatched /
 *                           on_scene / resolved), optional message + estimated arrival
 * - `witness_report_alert`  dispatcher → family: a witness report arrived nearby
 *
 * The dispatcher is a virtual family member on the relay (role `DISPATCHER`, see
 * docs/PAIRING_PROTOCOL.md §11): it posts E2E-encrypted envelopes through the ordinary message
 * endpoint and the apps accept them because the sender is in the member list. Sender-role
 * enforcement uses the authenticated relay member row (Incoming.senderRole), never the body.
 *
 * Mirrored by SafeFrameParentKit `DispatcherModels.swift`; shared vectors in
 * docs/test-vectors/dispatcher.json; docs/PAIRING_PROTOCOL.md §11.
 */

/** Who sent a dispatcher chat message. */
enum class DispatcherSenderRole { DISPATCHER, PARENT, CHILD }

/** Dispatcher incident status values on the wire. */
enum class DispatcherStatus { RECEIVED, UNITS_DISPATCHED, ON_SCENE, RESOLVED }

/** One dispatcher ↔ family chat message on an incident. */
data class DispatcherChatMessage(
    val id: String,
    val incidentId: String,
    val senderId: String,
    val senderName: String,
    val senderRole: DispatcherSenderRole,
    /** Cleaned message text (max [DispatcherRules.MAX_CHAT_CHARS]). */
    val message: String,
    val atMillis: Long
)

/** One dispatcher status update on an incident. Newest per incident wins. */
data class DispatcherStatusUpdate(
    val incidentId: String,
    val status: DispatcherStatus,
    /** Optional cleaned status message (max [DispatcherRules.MAX_STATUS_MESSAGE_CHARS]). */
    val message: String?,
    /** Optional estimated arrival in minutes. */
    val estimatedArrivalMin: Int?,
    val atMillis: Long
)

/**
 * §11b: the child's quiet "show me on the dispatcher's map" request. Not an SOS: no alarm on the
 * parents' phones. Its [id] is the dispatcher incident id (uuid), so `dispatcher_status` and
 * `dispatcher_chat` for it attach here. Only [createdBy] (the child device) can close it.
 */
data class DispatcherRequest(
    val id: String,
    val createdBy: String,
    val createdAt: Long,
    val closedAt: Long? = null,
    /** The position sent with the request, when there was one. */
    val lat: Double? = null,
    val lon: Double? = null
) {
    val isActive: Boolean get() = closedAt == null
}

/** One witness report alert: a witness submitted a report near the incident. */
data class WitnessReportAlert(
    val incidentId: String,
    val reportId: String,
    val hasPhoto: Boolean,
    /** Optional cleaned description (max [DispatcherRules.MAX_REPORT_DESCRIPTION_CHARS]). */
    val description: String?,
    /** Optional witness position; null when the report carried no usable fix. */
    val lat: Double?,
    val lon: Double?,
    val atMillis: Long
)

/** Pure rules for the dispatcher demo, shared by both roles (mirrored in SafeFrameParentKit). */
object DispatcherRules {

    /** Chat message limit (same 280 as SOS free text). */
    const val MAX_CHAT_CHARS = 280

    /** Sender display name limit. */
    const val MAX_SENDER_NAME_CHARS = 40

    /** Status message limit. */
    const val MAX_STATUS_MESSAGE_CHARS = 120

    /** Witness report description limit. */
    const val MAX_REPORT_DESCRIPTION_CHARS = 200

    /** Chat messages kept per incident (retention limit). */
    const val MAX_CHAT_PER_INCIDENT = 100

    /** Witness report alerts kept (retention limit). */
    const val MAX_WITNESS_REPORTS = 50

    /** §11b: requests kept; closed ones are dropped after [REQUEST_RETENTION_MS]. */
    const val MAX_REQUESTS = 20
    const val REQUEST_RETENTION_MS = 24 * 3600_000L

    /** Wire role string as the relay returns it in member rows. */
    const val ROLE_DISPATCHER = "DISPATCHER"

    private val SPACES = Regex("\\s+")

    /** Cleaned single-line text or null: no control chars, single spaces, at most [max] chars. */
    fun cleanText(raw: String?, max: Int): String? {
        if (raw == null) return null
        val flat = buildString(raw.length) { raw.forEach { append(if (it.isISOControl()) ' ' else it) } }
        val collapsed = SPACES.replace(flat, " ").trim()
        if (collapsed.isEmpty()) return null
        return AnswerNote.cut(collapsed, max).trimEnd().ifEmpty { null }
    }

    /** Cleaned sender display name or null (same rule as [cleanText] with [MAX_SENDER_NAME_CHARS]). */
    fun cleanSenderName(raw: String?): String? = cleanText(raw, MAX_SENDER_NAME_CHARS)

    // --- sender-role enforcement (4.1.0) ---
    //
    // The sender's role comes from the authenticated relay member row (Incoming.senderRole), not
    // from the message body. Dispatcher types fail closed on a null/unknown role.

    /**
     * May a sender with [senderRole] send this dispatcher wire type? Null/unknown role → false
     * (fail closed). `dispatcher_chat` accepts DISPATCHER, PARENT and CHILD (the family replies);
     * `dispatcher_status` and `witness_report_alert` are dispatcher-only; `dispatcher_request`
     * (§11b) is child-only.
     */
    fun senderRoleAllowed(wireType: String, senderRole: String?): Boolean {
        if (senderRole == null) return false // fail closed for dispatcher types
        return when (wireType) {
            "dispatcher_chat" -> senderRole == ROLE_DISPATCHER || senderRole == SosRules.ROLE_PARENT || senderRole == SosRules.ROLE_CHILD
            "dispatcher_status", "witness_report_alert" -> senderRole == ROLE_DISPATCHER
            "dispatcher_request" -> senderRole == SosRules.ROLE_CHILD
            else -> false
        }
    }

    // --- validation ---

    /** A decoded dispatcher chat body, or null when unusable. [senderId] comes from the envelope. */
    fun parseChat(
        id: String?, incidentId: String?, senderId: String,
        senderName: String?, senderRole: String?,
        message: String?, atMillis: Long, now: Long
    ): DispatcherChatMessage? {
        if (id.isNullOrBlank() || !SosIncident.isValidId(incidentId)) return null
        if (senderId.isBlank()) return null
        val role = when (senderRole) {
            "DISPATCHER" -> DispatcherSenderRole.DISPATCHER
            "PARENT" -> DispatcherSenderRole.PARENT
            "CHILD" -> DispatcherSenderRole.CHILD
            else -> return null
        }
        val cleanName = cleanSenderName(senderName) ?: return null
        val cleanMsg = cleanText(message, MAX_CHAT_CHARS) ?: return null
        return DispatcherChatMessage(
            id!!, incidentId!!, senderId, cleanName, role, cleanMsg,
            SosIncident.clampTimestamp(atMillis, now)
        )
    }

    /** A decoded dispatcher status body, or null when unusable. */
    fun parseStatus(
        incidentId: String?, status: String?,
        message: String?, estimatedArrivalMin: Int?,
        atMillis: Long, now: Long
    ): DispatcherStatusUpdate? {
        if (!SosIncident.isValidId(incidentId)) return null
        val s = when (status) {
            "received" -> DispatcherStatus.RECEIVED
            "units_dispatched" -> DispatcherStatus.UNITS_DISPATCHED
            "on_scene" -> DispatcherStatus.ON_SCENE
            "resolved" -> DispatcherStatus.RESOLVED
            else -> return null
        }
        val eta = estimatedArrivalMin?.takeIf { it in 0..180 }
        return DispatcherStatusUpdate(
            incidentId!!, s, cleanText(message, MAX_STATUS_MESSAGE_CHARS), eta,
            SosIncident.clampTimestamp(atMillis, now)
        )
    }

    /** A decoded witness report alert body, or null when unusable. */
    fun parseWitnessReport(
        incidentId: String?, reportId: String?, hasPhoto: Boolean,
        description: String?, lat: Double, lon: Double,
        atMillis: Long, now: Long
    ): WitnessReportAlert? {
        if (!SosIncident.isValidId(incidentId)) return null
        if (reportId.isNullOrBlank()) return null
        // Coordinates are optional: NaN (absent) means the report carried no fix.
        val validLat = if (lat.isFinite() && lat in -90.0..90.0) lat else null
        val validLon = if (lon.isFinite() && lon in -180.0..180.0) lon else null
        val coords = if (validLat != null && validLon != null) validLat to validLon else null
        return WitnessReportAlert(
            incidentId!!, reportId!!, hasPhoto,
            cleanText(description, MAX_REPORT_DESCRIPTION_CHARS),
            coords?.first, coords?.second,
            SosIncident.clampTimestamp(atMillis, now)
        )
    }

    /**
     * §11b `dispatcher_request` body → (open request, or null for a close), or null when unusable.
     * [senderId] is the authenticated envelope sender. Coordinates are optional.
     */
    fun parseRequest(
        id: String?, active: Boolean?, at: Long, lat: Double, lon: Double, senderId: String, now: Long
    ): Pair<String, DispatcherRequest?>? {
        if (!SosIncident.isValidId(id) || active == null || at <= 0L || senderId.isBlank()) return null
        if (!active) return id!! to null
        val okLat = lat.isFinite() && lat in -90.0..90.0
        val okLon = lon.isFinite() && lon in -180.0..180.0
        val pos = okLat && okLon
        return id!! to DispatcherRequest(
            id, senderId, SosIncident.clampTimestamp(at, now),
            lat = if (pos) lat else null, lon = if (pos) lon else null
        )
    }

    /** A new open request is added once (same id = no change). Null when nothing changed. */
    fun applyRequestOpen(existing: List<DispatcherRequest>, req: DispatcherRequest, now: Long): List<DispatcherRequest>? {
        if (existing.any { it.id == req.id }) return null
        return pruneRequests(listOf(req) + existing, now)
    }

    /**
     * Closes the request [id], only when [senderId] created it and it is still open. Null when
     * nothing changed (unknown id, already closed, someone else's request).
     */
    fun applyRequestClose(existing: List<DispatcherRequest>, id: String, senderId: String, at: Long): List<DispatcherRequest>? {
        val cur = existing.firstOrNull { it.id == id } ?: return null
        if (!cur.isActive || cur.createdBy != senderId) return null
        return existing.map { if (it.id == id) it.copy(closedAt = at) else it }
    }

    /** At most [MAX_REQUESTS], newest first; closed ones older than [REQUEST_RETENTION_MS] dropped. */
    fun pruneRequests(list: List<DispatcherRequest>, now: Long): List<DispatcherRequest> =
        list.filter { it.isActive || now - (it.closedAt ?: now) < REQUEST_RETENTION_MS }
            .sortedByDescending { it.createdAt }
            .take(MAX_REQUESTS)

    /** The newest open request created by [deviceId] (the child's own), or null. */
    fun activeRequestOf(list: List<DispatcherRequest>, deviceId: String?): DispatcherRequest? =
        if (deviceId == null) null else list.firstOrNull { it.isActive && it.createdBy == deviceId }

    /**
     * Status steps the apps show since the dashboard sends no units (owner's decision
     * 2026-12-21): received → resolved. Older `units_dispatched` / `on_scene` values still parse
     * and count as "received" (the dispatcher handles it).
     */
    fun isClosedStatus(s: DispatcherStatus?): Boolean = s == DispatcherStatus.RESOLVED

    // --- dedup / idempotency ---

    fun isDuplicateChat(existing: List<DispatcherChatMessage>, id: String): Boolean = existing.any { it.id == id }
    fun isDuplicateWitnessReport(existing: List<WitnessReportAlert>, reportId: String): Boolean = existing.any { it.reportId == reportId }

    // --- state transitions ---

    /**
     * Applies a dispatcher chat message. Returns the new list, or null when ignored (duplicate).
     * Messages are kept in arrival order, capped at [MAX_CHAT_PER_INCIDENT].
     */
    fun applyChat(existing: List<DispatcherChatMessage>, msg: DispatcherChatMessage): List<DispatcherChatMessage>? {
        if (isDuplicateChat(existing, msg.id)) return null
        return (existing + msg).takeLast(MAX_CHAT_PER_INCIDENT)
    }

    /**
     * Applies a dispatcher status update. Newest wins per incident: a late-arriving older status
     * never replaces a newer one — the explicit (atMillis) order decides. Returns the update, or
     * null when ignored (not newer than the existing one).
     */
    fun applyStatus(existing: DispatcherStatusUpdate?, update: DispatcherStatusUpdate): DispatcherStatusUpdate? {
        if (existing != null && update.atMillis <= existing.atMillis) return null
        return update
    }

    /**
     * Applies a witness report alert. Deduplicated by reportId. Returns the new list, or null
     * when ignored (duplicate).
     */
    fun applyWitnessReport(existing: List<WitnessReportAlert>, alert: WitnessReportAlert): List<WitnessReportAlert>? {
        if (isDuplicateWitnessReport(existing, alert.reportId)) return null
        return (listOf(alert) + existing).take(MAX_WITNESS_REPORTS)
    }
}
