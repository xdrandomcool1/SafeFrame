package com.childsafety.engine.widget

import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.SosIncidentState
import com.childsafety.engine.family.SosIncidentStatus
import com.childsafety.engine.family.SosPrimaryClaimStatus
import com.childsafety.engine.family.SosResponse

/**
 * SOS 2.0 (4.0): pure, unit-tested state mapping from [FamilyState.sosIncidents] to what the
 * home-screen widgets and the Wear OS surfaces show. No Android imports — same pattern as
 * [SosWidgetStateMachine].
 *
 * Privacy rules (owner's req):
 * - No precise parent location on widgets/lockscreen — location shares are never mapped here.
 * - No chat text on widgets/lockscreen — quick-reply/free-text bodies are never mapped here.
 * - Unknown or stale data is labelled, never fabricated: a missing response list means "no
 *   response yet", not "everyone saw it"; a resolved incident shows as resolved, not active.
 *
 * Localization rule: this file contains ZERO user-facing strings. Every label is looked up
 * from HU/EN string resources at the UI layer (composables / tile) via [Sos2WidgetStrings].
 *
 * Role rules (mirror [SosRules]):
 * - Child phone: sees own family's incidents, their status, the latest response per parent and
 *   the primary-claim state. Quick actions: none that create a duplicate SOS — the existing
 *   arm/confirm/cooldown send path is untouched; the only child action surfaced is "resolve".
 * - Parent phone: sees every child's active incidents with child name + family scope, latest
 *   responses per parent, competing/accepted primary claims, and inline SEEN / CAN_GO /
 *   CANNOT_GO / GOING responses through [FamilyActions.sosRespond].
 */

/** How an incident's response summary reads on a widget. */
enum class Sos2ResponseSummary {
    /** No parent has responded yet. */
    NO_RESPONSE,
    /** At least one parent responded; [Sos2WidgetIncidentItem.responseCount] says how many. */
    HAS_RESPONSES
}

/** How the primary-responder claim reads on a widget. */
enum class Sos2ClaimSummary {
    /** Nobody claimed primary responder. */
    NONE,
    /** Exactly one PENDING claim, not yet accepted by the child. */
    PENDING_ONE,
    /** Two or more competing PENDING claims — a human must resolve the conflict explicitly. */
    COMPETING,
    /** One claim is ACCEPTED; [Sos2WidgetIncidentItem.primaryAlias] names the responder. */
    ACCEPTED
}

/**
 * One SOS incident as a widget shows it. Everything here is display-ready: no location, no chat
 * text, no raw device ids (aliases only, and only when the sender chose to share one).
 */
data class Sos2WidgetIncidentItem(
    val incidentId: String,
    /** Family scope for multi-child parent widgets; null on the child's own phone. */
    val familyId: String?,
    val childName: String,
    val createdAt: Long,
    val isActive: Boolean,
    val resolvedAt: Long?,
    /** Latest response per parent, newest first; empty = nobody responded yet. */
    val latestResponses: List<Sos2WidgetResponse>,
    val responseSummary: Sos2ResponseSummary,
    val claimSummary: Sos2ClaimSummary,
    /** Display alias of the accepted primary responder, when one exists and shared an alias. */
    val primaryAlias: String?,
    /** Number of competing PENDING claims (0 = no conflict). */
    val competingCount: Int
) {
    val responseCount: Int get() = latestResponses.size
}

/** One parent's latest response, display-ready (alias only, never a device id). */
data class Sos2WidgetResponse(
    val senderAlias: String?,
    val response: SosResponse,
    val atMillis: Long
)

/**
 * The child phone's widget view: its own family's incidents. The child never sees parent
 * location or chat text here — only status, responses and the primary-claim state.
 */
data class Sos2ChildIncidentView(
    val activeIncidents: List<Sos2WidgetIncidentItem>,
    val hasActiveIncident: Boolean
) {
    /** The newest active incident, for the compact widget header. */
    val newestActive: Sos2WidgetIncidentItem? get() = activeIncidents.firstOrNull()
}

/**
 * The parent phone's widget view: every child's active incidents, newest first. Each item
 * carries its [Sos2WidgetIncidentItem.familyId] so inline actions act in the right family scope.
 */
data class Sos2ParentIncidentView(
    val activeIncidents: List<Sos2WidgetIncidentItem>,
    val totalActive: Int,
    val multiChild: Boolean
) {
    val isEmpty: Boolean get() = activeIncidents.isEmpty()
}

/** Pure mapper from [FamilyState.sosIncidents] to widget display state. */
object Sos2WidgetStateMapper {

    /** Max incidents listed on a widget (the feed stays scrollable but bounded). */
    const val MAX_INCIDENTS_SHOWN = 5

    /**
     * Child phone: map own family's incidents. Only ACTIVE incidents are surfaced as active;
     * recently resolved ones stay visible (labelled) until pruned by [SosRules].
     */
    fun childView(state: FamilyState, now: Long, defaultChildName: String): Sos2ChildIncidentView {
        if (state.role != DeviceRole.CHILD) return Sos2ChildIncidentView(emptyList(), false)
        val name = state.childName.ifBlank { defaultChildName }
        val items = state.sosIncidents
            .map { toItem(it, familyId = null, childName = name) }
            .sortedWith(compareByDescending<Sos2WidgetIncidentItem> { it.isActive }.thenByDescending { it.createdAt })
            .take(MAX_INCIDENTS_SHOWN)
        return Sos2ChildIncidentView(
            activeIncidents = items,
            hasActiveIncident = items.any { it.isActive }
        )
    }

    /**
     * Parent phone: map one child's incidents into a display item list. Called per child by the
     * feed builder so every item keeps its [familyId] scope for inline actions.
     */
    fun parentItemsForChild(
        state: FamilyState,
        familyId: String?,
        childName: String,
        defaultChildName: String
    ): List<Sos2WidgetIncidentItem> {
        if (state.role != DeviceRole.PARENT) return emptyList()
        val name = childName.ifBlank { defaultChildName }
        return state.sosIncidents
            .map { toItem(it, familyId = familyId, childName = name) }
            .sortedWith(compareByDescending<Sos2WidgetIncidentItem> { it.isActive }.thenByDescending { it.createdAt })
    }

    /**
     * Parent phone: aggregate every child's incidents into one view, active first then newest.
     * [children] is the same snapshot list [ParentWidgetFeedBuilder] uses.
     */
    fun parentView(
        children: List<ParentWidgetChildSnapshot>,
        defaultChildName: String
    ): Sos2ParentIncidentView {
        val all = ArrayList<Sos2WidgetIncidentItem>()
        for (child in children) {
            all += parentItemsForChild(child.state, child.familyId, child.name, defaultChildName)
        }
        val sorted = all
            .sortedWith(compareByDescending<Sos2WidgetIncidentItem> { it.isActive }.thenByDescending { it.createdAt })
            .take(MAX_INCIDENTS_SHOWN)
        return Sos2ParentIncidentView(
            activeIncidents = sorted,
            totalActive = all.count { it.isActive },
            multiChild = children.size > 1
        )
    }

    // --- internal mapping ---

    private fun toItem(state: SosIncidentState, familyId: String?, childName: String): Sos2WidgetIncidentItem {
        val incident = state.incident
        val latest = state.latestResponses()
        val responses = latest.map { e ->
            Sos2WidgetResponse(
                senderAlias = e.senderAlias,
                response = e.response,
                atMillis = e.atMillis
            )
        }
        val accepted = state.primaryClaims.firstOrNull { it.status == SosPrimaryClaimStatus.ACCEPTED }
        val competing = state.primaryClaims.count { it.status == SosPrimaryClaimStatus.PENDING }
        val claimSummary = when {
            accepted != null -> Sos2ClaimSummary.ACCEPTED
            competing >= 2 -> Sos2ClaimSummary.COMPETING
            competing == 1 -> Sos2ClaimSummary.PENDING_ONE
            else -> Sos2ClaimSummary.NONE
        }
        return Sos2WidgetIncidentItem(
            incidentId = incident.id,
            familyId = familyId,
            childName = childName,
            createdAt = incident.createdAt,
            isActive = incident.status == SosIncidentStatus.ACTIVE,
            resolvedAt = incident.resolvedAt,
            latestResponses = responses,
            responseSummary = if (responses.isEmpty()) Sos2ResponseSummary.NO_RESPONSE else Sos2ResponseSummary.HAS_RESPONSES,
            claimSummary = claimSummary,
            primaryAlias = accepted?.claimantAlias,
            competingCount = if (accepted != null) 0 else competing
        )
    }
}

/**
 * Maps [SosResponse] enum values to their string-resource IDs. Contains no user-facing strings
 * — only resource references — so the pure mapping tests stay Android-free and every label is
 * localised through the existing HU/EN resources (strings_sos2_child.xml / strings_sos2_parent.xml).
 *
 * [forSummary] is the third-person form used in response summary lines ("Anyuka: Úton van");
 * [forButton] is the first-person form used on inline action buttons ("Úton vagyok").
 */
object Sos2WidgetStrings {

    /** Third-person response label resource (for summary lines). */
    fun forSummary(r: SosResponse): Int = when (r) {
        SosResponse.SEEN -> com.childsafety.engine.R.string.sos2_child_response_seen
        SosResponse.CAN_GO -> com.childsafety.engine.R.string.sos2_child_response_can_go
        SosResponse.CANNOT_GO -> com.childsafety.engine.R.string.sos2_child_response_cannot_go
        SosResponse.GOING -> com.childsafety.engine.R.string.sos2_child_response_going
    }

    /** First-person response label resource (for inline action buttons). */
    fun forButton(r: SosResponse): Int = when (r) {
        SosResponse.SEEN -> com.childsafety.engine.R.string.sos2_action_seen
        SosResponse.CAN_GO -> com.childsafety.engine.R.string.sos2_action_can_go
        SosResponse.CANNOT_GO -> com.childsafety.engine.R.string.sos2_action_cannot_go
        SosResponse.GOING -> com.childsafety.engine.R.string.sos2_action_going
    }
}
