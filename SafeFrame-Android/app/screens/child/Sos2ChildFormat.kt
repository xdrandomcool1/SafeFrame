package com.childsafety.engine.ui.child

import com.childsafety.engine.family.Caps
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.SosChatKind
import com.childsafety.engine.family.SosIncidentState
import com.childsafety.engine.family.SosLocationShare
import com.childsafety.engine.family.SosPrimaryClaimStatus
import com.childsafety.engine.family.SosQuickReply
import com.childsafety.engine.family.SosResponse
import com.childsafety.engine.family.SosResponseEvent
import com.childsafety.engine.family.SosRules

/**
 * 4.0 SOS 2.0, child phone: the pure, UI-independent half of the incident status surface.
 *
 * Everything here is plain Kotlin with no Android imports, so the unit tests
 * ([Sos2ChildFormatTest] under app/tests/unit/ui) run on the JVM and pin the mapping the Compose
 * layer ([Sos2ChildIncidentCard.kt]) only renders. The rules themselves (dedup, expiry, retention,
 * capability gate) stay in the shared protocol model ([SosRules], [SosIncidentState]); this file
 * only decides *what the child's screen shows* and never invents data:
 *
 * - the focused incident is the newest active one; with no SOS in progress nothing is shown
 *   (4.0.4: a closed SOS leaves the child's "Ma" at once);
 * - responses are the latest per parent (the shared model's own rule), newest first;
 * - competing PENDING primary claims are all listed — a conflict is shown, never hidden; the
 *   child may explicitly accept one only on its own active incident ([Sos2IncidentView.canAcceptClaims]);
 * - location shares are the latest unexpired fix per parent for an active incident only, no
 *   history; a resolved incident shows none (resolve stops location);
 * - a parent with no cleaned alias is honestly "unknown" (null here; the UI shows its own
 *   "no name" string) — a name is never fabricated from a device id;
 * - free text follows the child capability, mirroring [FamilyActions.sosChat]'s own check;
 *   new builds announce it, while an older child without it stays blocked.
 */

/** One parent's latest response, as the child's screen lists it. */
data class Sos2ResponseRow(
    val senderId: String,
    /** The cleaned alias, or null when the parent sent none (the UI shows its honest fallback). */
    val displayName: String?,
    val response: SosResponse,
    val atMillis: Long
)

/** One primary-responder claim, as the child's screen lists it. */
data class Sos2ClaimRow(
    val claimId: String,
    val claimantId: String,
    val displayName: String?,
    val status: SosPrimaryClaimStatus,
    val claimedAt: Long
)

/** One parent's latest unexpired location share. No history: one row per parent at most. */
data class Sos2LocationRow(
    val senderId: String,
    /** Alias learned from that parent's responses/claims/chat on this incident, else null. */
    val displayName: String?,
    val atMillis: Long,
    val expiresAt: Long,
    /** "±12 m", or null when the fix carries no sane accuracy figure. */
    val accuracyText: String?
)

/** One incident chat message, as the child's screen lists it. */
data class Sos2ChatRow(
    val messageId: String,
    val senderId: String,
    val displayName: String?,
    val kind: SosChatKind,
    /** The quick-reply wire name, or the cleaned free text. The UI localises quick replies. */
    val text: String,
    val atMillis: Long
)

/** Everything the child's incident status surface renders, mapped from the shared state. */
data class Sos2IncidentView(
    val incidentId: String,
    val active: Boolean,
    val createdAt: Long,
    val resolvedAt: Long?,
    val responses: List<Sos2ResponseRow>,
    /** The single accepted primary responder, if any. */
    val acceptedClaim: Sos2ClaimRow?,
    /** All competing PENDING claims — shown together, never silently overwritten. */
    val competingClaims: List<Sos2ClaimRow>,
    /** Latest unexpired share per parent (active incidents only). */
    val locationShares: List<Sos2LocationRow>,
    /** True when shares exist(ed) but none is unexpired now: the UI says so honestly. */
    val hadLocationShares: Boolean,
    val chat: List<Sos2ChatRow>,
    /** Chat input is offered only while the incident is active (resolve stops chat). */
    val canChat: Boolean,
    /** Resolve is offered only while the incident is active, through the protocol API only. */
    val canResolve: Boolean,
    /**
     * True when this phone created the active incident ([SosIncident.createdBy] == [ownDeviceId]):
     * only then may the child accept a pending primary claim via `FamilyActions.sosAcceptPrimary`
     * (the API re-checks role, own incident, active state and PENDING status and fail-closes).
     */
    val canAcceptClaims: Boolean,
    /** Free-text composer only when the child capability allows it. */
    val freeTextAllowed: Boolean
)

object Sos2ChildFormat {

    /**
     * The quick replies the child's own composer offers. The wire names are fixed by the protocol
     * ([SosQuickReply]) and both roles may chat; these two read naturally from the child's mouth
     * ("OK, seen", "Calling you"). The full set is still *displayed* when a parent sends one.
     */
    val CHILD_QUICK_REPLIES: List<SosQuickReply> = listOf(SosQuickReply.OK_SEEN, SosQuickReply.CALLING_YOU)

    /**
     * A child uses its own [Caps.ALL] and must own the incident: [authenticatedLocalId] has to equal
     * the non-blank [childDeviceId] creator. A parent uses only that creator's authenticated id in
     * [sosFreeTextChildIds]. [parentCaps], family-wide [childCaps] and another child's cap never
     * enable free text. The first two sets remain for existing pure-view call sites, not authority.
     */
    @Suppress("UNUSED_PARAMETER")
    fun freeTextAllowed(
        parentCaps: Set<String>,
        childCaps: Set<String>,
        role: DeviceRole = DeviceRole.PARENT,
        childDeviceId: String? = null,
        sosFreeTextChildIds: Set<String> = emptySet(),
        authenticatedLocalId: String? = null,
        sosFreeTextHeartbeatAt: Map<String, Long> = emptyMap(),
        receivedAt: Long = System.currentTimeMillis()
    ): Boolean {
        val creator = childDeviceId?.takeIf { it.isNotBlank() } ?: return false
        val proofAt = sosFreeTextHeartbeatAt[creator] ?: 0L
        return if (role == DeviceRole.CHILD) {
            Caps.SOS2_FREE_TEXT in Caps.ALL && creator == authenticatedLocalId
        } else {
            creator in sosFreeTextChildIds && proofAt > 0L && proofAt <= receivedAt
        }
    }

    /**
     * The incident the child's screen follows: the newest active one (the store keeps active
     * incidents first, newest first), else null — the surface stays hidden. 4.0.4 (owner's
     * request): a closed SOS is no longer shown for [SosRules.RESOLVED_RETENTION_MS]; the store
     * still keeps it that long for dedup and the parents' summary.
     */
    @Suppress("UNUSED_PARAMETER")
    fun focusIncident(incidents: List<SosIncidentState>, now: Long): SosIncidentState? =
        incidents.firstOrNull { it.incident.isActive }

    /** The cleaned alias, or null when absent/blank — the caller shows its own honest fallback. */
    fun displayName(alias: String?): String? = alias?.takeIf { it.isNotBlank() }

    /**
     * "±12 m": the fix accuracy rounded to whole metres (halves up), at least 1 m. Null when the
     * figure is not a finite, non-negative number — the UI then omits the accuracy rather than
     * guessing one.
     */
    fun formatAccuracy(accuracy: Double): String? {
        if (!accuracy.isFinite() || accuracy < 0.0) return null
        val m = kotlin.math.floor(accuracy + 0.5).toLong().coerceAtLeast(1L)
        return "±$m m"
    }

    /** Latest response per parent, newest first — the shared model's own dedup rule. */
    fun latestResponses(state: SosIncidentState): List<SosResponseEvent> = state.latestResponses()

    /**
     * The latest unexpired location share per parent, newest first, for an active incident only.
     * No history: a parent's older fixes never appear. A resolved incident returns none — resolve
     * stops location, and the surface must not keep showing positions after it.
     */
    fun activeLocationShares(state: SosIncidentState, now: Long): List<SosLocationShare> {
        if (!state.incident.isActive) return emptyList()
        return state.locationShares
            .filter { !it.isExpired(now) }
            .groupBy { it.senderId }
            .values
            .mapNotNull { shares -> shares.maxByOrNull { it.atMillis } }
            .sortedByDescending { it.atMillis }
    }

    /**
     * Maps one incident's shared state to what the child's screen renders. [role] selects the
     * same free-text gate as the send API: own [Caps.ALL] plus incident ownership on the child,
     * or the creator's per-child cap on a parent; global caps never authorize it. [ownDeviceId] is this phone's authenticated device id (null when unknown): it
     * decides [Sos2IncidentView.canAcceptClaims] — the child may accept a pending primary claim
     * only on an active incident this phone created, exactly the check
     * `FamilyActions.sosAcceptPrimary` fail-closes on. Location shares carry no alias of their own
     * (protocol), so a share's display name is honestly derived from that parent's alias on this
     * incident's responses/claims/chat, and stays null (unknown) when the parent never gave one.
     */
    fun view(
        state: SosIncidentState,
        now: Long,
        parentCaps: Set<String>,
        childCaps: Set<String>,
        ownDeviceId: String? = null,
        role: DeviceRole = DeviceRole.PARENT,
        sosFreeTextChildIds: Set<String> = emptySet(),
        sosFreeTextHeartbeatAt: Map<String, Long> = emptyMap()
    ): Sos2IncidentView {
        val active = state.incident.isActive
        // senderId -> cleaned alias, learned only from real events on this incident.
        val aliasBySender = HashMap<String, String>()
        state.responses.forEach { displayName(it.senderAlias)?.let { a -> aliasBySender[it.senderId] = a } }
        state.primaryClaims.forEach { displayName(it.claimantAlias)?.let { a -> aliasBySender[it.claimantId] = a } }
        state.chat.forEach { displayName(it.senderAlias)?.let { a -> aliasBySender[it.senderId] = a } }

        val shares = activeLocationShares(state, now)
        return Sos2IncidentView(
            incidentId = state.incident.id,
            active = active,
            createdAt = state.incident.createdAt,
            resolvedAt = state.incident.resolvedAt,
            responses = latestResponses(state).map {
                Sos2ResponseRow(it.senderId, displayName(it.senderAlias), it.response, it.atMillis)
            },
            acceptedClaim = state.primaryClaims
                .firstOrNull { it.status == SosPrimaryClaimStatus.ACCEPTED }
                ?.let {
                    Sos2ClaimRow(it.id, it.claimantId, displayName(it.claimantAlias), it.status, it.claimedAt)
                },
            competingClaims = state.primaryClaims
                .filter { it.status == SosPrimaryClaimStatus.PENDING }
                .map { Sos2ClaimRow(it.id, it.claimantId, displayName(it.claimantAlias), it.status, it.claimedAt) },
            locationShares = shares.map {
                Sos2LocationRow(
                    it.senderId,
                    aliasBySender[it.senderId],
                    it.atMillis,
                    it.expiresAt,
                    formatAccuracy(it.accuracy)
                )
            },
            // Only an active incident can hold live shares; a resolved one shows no location at all.
            hadLocationShares = active && state.locationShares.isNotEmpty(),
            chat = state.chat.map {
                Sos2ChatRow(it.id, it.senderId, displayName(it.senderAlias), it.kind, it.text, it.atMillis)
            },
            canChat = active,
            canResolve = active,
            canAcceptClaims = active && ownDeviceId != null && state.incident.createdBy == ownDeviceId,
            freeTextAllowed = freeTextAllowed(
                parentCaps, childCaps, role, state.incident.createdBy, sosFreeTextChildIds, ownDeviceId,
                sosFreeTextHeartbeatAt, now
            )
        )
    }
}
