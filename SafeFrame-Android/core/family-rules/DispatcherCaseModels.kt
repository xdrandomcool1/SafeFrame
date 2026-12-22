package com.childsafety.engine.family

/**
 * Dispatcher cases (4.3.0, docs/PAIRING_PROTOCOL.md §12). DEMO ONLY: the dispatcher is simulated.
 *
 * When a parent switched the dispatcher on for a child, that child's SOS also opens a case there
 * with a key of its own. Both sides keep the case beside the SOS incident with the same id; the
 * chat lives in [FamilyState.dispatcherChat]. Mirrored by SafeFrameParentKit.
 */

/** What the dispatcher did with the case. Null = it has not answered yet. */
enum class DispatcherCaseStatus { RECEIVED, TAKEN, CLOSED }

/** Why the dispatcher closed the case; the wire names are the enum names. */
enum class DispatcherCloseReason { SAFE, FALSE_ALARM, HANDED_OVER, UNREACHABLE }

/** One decoded `case_status`. */
data class DispatcherCaseUpdate(
    val incidentId: String,
    val status: DispatcherCaseStatus,
    val organization: String?,
    val reason: DispatcherCloseReason?,
    val note: String?,
    val atMillis: Long
)

data class DispatcherCase(
    /** The SOS incident's id. */
    val incidentId: String,
    /** The key of this one case, base64url. It opens nothing else. */
    val key: String,
    /** The child device that sent the SOS. */
    val createdBy: String,
    val openedAt: Long,
    val status: DispatcherCaseStatus? = null,
    val organization: String? = null,
    val reason: DispatcherCloseReason? = null,
    val note: String? = null,
    val statusAt: Long = 0L,
    /** When the child ended its SOS. The dispatcher still closes the case itself. */
    val endedAt: Long? = null,
    /** The relay refused the case for good (its error code); the dispatcher does not have it (any more). */
    val failure: String? = null
) {
    val isOpen: Boolean get() = status != DispatcherCaseStatus.CLOSED && failure == null

    /** The key never reaches a log line. */
    override fun toString(): String = "DispatcherCase($incidentId, $status, ended=${endedAt != null}, failure=$failure)"
}

/** The dispatcher as the relay described it at the last sync. */
data class DispatcherInfo(val available: Boolean, val sharing: Boolean, val deviceId: String?)

/** What the parent's settings page says about the switch. */
enum class DispatcherSwitchState {
    /** No answer from the relay yet, or this relay has no dispatcher. */
    UNAVAILABLE,
    /** The relay talks to a dispatcher this app was not built for. */
    APP_TOO_OLD,
    OFF,
    ON,
    /** Switched on, but the child's phone cannot open cases yet. */
    ON_CHILD_TOO_OLD
}

object DispatcherCaseRules {
    const val MAX_CASES = 20
    const val MAX_NOTE_CHARS = 120
    /** A finished case is kept this long on the phones, like a resolved SOS. */
    const val FINISHED_RETENTION_MS = 24 * 3600_000L
    /** The relay deletes a case 30 days after its last change; an open one goes here too. */
    const val OPEN_RETENTION_MS = 30 * 24 * 3600_000L
    /** How long the parent's "Ma" still shows how a case ended. */
    const val CLOSED_VISIBLE_MS = 2 * 3600_000L

    /** Refusals that mean the dispatcher does not have the case; others concern one message only. */
    private val FINAL_REFUSALS = setOf("case_closed", "unknown_case")

    fun parseStatus(
        incidentId: String?, status: String?, organization: String?, reason: String?, note: String?, atMillis: Long, now: Long
    ): DispatcherCaseUpdate? {
        if (!SosIncident.isValidId(incidentId) || atMillis <= 0L) return null
        val s = when (status) {
            "received" -> DispatcherCaseStatus.RECEIVED
            "taken" -> DispatcherCaseStatus.TAKEN
            "closed" -> DispatcherCaseStatus.CLOSED
            else -> return null
        }
        return DispatcherCaseUpdate(
            incidentId!!, s, DispatcherRules.cleanSenderName(organization),
            DispatcherCloseReason.entries.firstOrNull { it.name == reason },
            DispatcherRules.cleanText(note, MAX_NOTE_CHARS), SosIncident.clampTimestamp(atMillis, now)
        )
    }

    /** Null = nothing changed: an older status, a repeat, or a case that is already closed. */
    fun applyStatus(case: DispatcherCase, u: DispatcherCaseUpdate): DispatcherCase? {
        if (case.incidentId != u.incidentId || case.status == DispatcherCaseStatus.CLOSED || u.atMillis < case.statusAt) return null
        val next = case.copy(
            status = u.status,
            // "received" after "taken": the organization handed the case back.
            organization = if (u.status == DispatcherCaseStatus.RECEIVED) null else u.organization ?: case.organization,
            reason = u.reason, note = u.note, statusAt = u.atMillis, failure = null
        )
        return next.takeIf { it != case }
    }

    /**
     * The relay refused something for this case. [opening] = the case itself was refused, so the
     * dispatcher never got it. A closed case keeps its status: that is the better news.
     */
    fun applyRefusal(case: DispatcherCase, code: String, opening: Boolean): DispatcherCase? {
        if (!case.isOpen || !(opening || code in FINAL_REFUSALS)) return null
        return case.copy(failure = code)
    }

    fun add(list: List<DispatcherCase>, case: DispatcherCase, now: Long): List<DispatcherCase>? =
        if (list.any { it.incidentId == case.incidentId }) null else prune(listOf(case) + list, now)

    fun prune(list: List<DispatcherCase>, now: Long): List<DispatcherCase> =
        list.filter {
            if (it.isOpen) now - maxOf(it.openedAt, it.statusAt) < OPEN_RETENTION_MS
            else now - maxOf(it.openedAt, it.statusAt, it.endedAt ?: 0L) < FINISHED_RETENTION_MS
        }.sortedByDescending { it.openedAt }.take(MAX_CASES)

    /** The cases this child's phone still sends its position to. */
    fun positionTargets(list: List<DispatcherCase>, me: String?): List<DispatcherCase> =
        list.filter { me != null && it.createdBy == me && it.isOpen && it.endedAt == null }

    /**
     * What the child's own phone may show or announce. After the child ended the SOS it shows
     * nothing more, although the dispatcher still has the case open: someone who forced the child
     * to end it may be holding the phone.
     */
    fun visibleToChild(case: DispatcherCase): Boolean = case.endedAt == null

    /** The parent's "Ma": every open case, and for a while how the last ones ended. */
    fun visibleToParent(list: List<DispatcherCase>, now: Long): List<DispatcherCase> =
        list.filter { it.isOpen || now - maxOf(it.statusAt, it.openedAt) < CLOSED_VISIBLE_MS }

    /**
     * [builtInId] is the dispatcher this app was built for. A child phone that has not reported its
     * abilities yet ([childCaps] empty) is not called too old.
     */
    fun switchState(info: DispatcherInfo?, builtInId: String, childCaps: Set<String>): DispatcherSwitchState = when {
        info == null || !info.available -> DispatcherSwitchState.UNAVAILABLE
        info.deviceId != builtInId -> DispatcherSwitchState.APP_TOO_OLD
        !info.sharing -> DispatcherSwitchState.OFF
        childCaps.isNotEmpty() && Caps.DISPATCHER_CASE !in childCaps -> DispatcherSwitchState.ON_CHILD_TOO_OLD
        else -> DispatcherSwitchState.ON
    }

    /** Child phone: does an SOS go to the dispatcher now? Never to one this app was not built for. */
    fun opensCase(info: DispatcherInfo?, builtInId: String): Boolean =
        info != null && info.available && info.sharing && builtInId.isNotEmpty() && info.deviceId == builtInId
}
