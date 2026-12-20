package com.childsafety.engine.wear

import android.content.Context
import android.text.format.DateFormat
import com.childsafety.engine.R
import com.childsafety.engine.capture.MediaProjectionService
import com.childsafety.engine.core.watch.WatchAction
import com.childsafety.engine.core.watch.WatchPaths
import com.childsafety.engine.core.watch.WatchProtection
import com.childsafety.engine.core.watch.WatchSnapshot
import com.childsafety.engine.family.BedtimeCountdown
import com.childsafety.engine.family.BedtimeView
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.EveningDigest
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.HouseholdScope
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.RequestStatus
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SosIncident
import com.childsafety.engine.family.SosPrimaryClaimStatus
import com.childsafety.engine.family.SosResponse
import com.childsafety.engine.family.UsageRepository
import com.childsafety.engine.sync.FamilyActions
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.sync.ParentUsage
import com.childsafety.engine.sync.SyncNotifications
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import java.util.Date

/**
 * Publishes what the SafeFrame watch app shows (Wear Data Layer). Only local state goes to the
 * watch; it has no network access of its own. Harmless without a watch or Play services.
 */
object WatchBridge {

    fun push(context: Context) {
        val app = context.applicationContext
        runCatching {
            val json = snapshot(app).toJson()
            val request = PutDataMapRequest.create(WatchPaths.STATE).apply {
                dataMap.putString("json", json)
            }.asPutDataRequest().setUrgent()
            Wearable.getDataClient(app).putDataItem(request)
        }
    }

    fun snapshot(app: Context): WatchSnapshot {
        FamilyStore.init(app)
        FamilySync.init(app)
        val s = FamilyStore.state.value
        val now = System.currentTimeMillis()
        val isParent = s.role == DeviceRole.PARENT
        val measured: Int? = if (isParent) {
            EveningDigest.usedIfFresh(ParentUsage.load(app), ParentUsage.savedAt(app), now)
        } else {
            UsageRepository(app).let { if (it.hasAccess()) it.today(now).totalMinutes else null }
        }
        val used = measured ?: 0
        val open = s.requests.filter { it.isOpen(now) }
        val pending = open.firstOrNull()
        val rest = BedtimeCountdown.of(s, now)
        val running = if (isParent) s.childProtectionRunning else MediaProjectionService.isRunningFlow.value
        val signal = s.signals.firstOrNull()?.takeIf { isParent && now - it.atMillis < 24 * 3_600_000L }
        val sos = sosSnapshotFields(s, isParent, app.getString(R.string.child_default_name))
        return WatchSnapshot(
            isParent = isParent,
            paired = FamilySync.isPaired,
            childName = s.childName.ifBlank { app.getString(R.string.child_default_name) },
            usedMinutes = used,
            limitMinutes = LimitPolicy.limitToday(s, now),
            leftMinutes = LimitPolicy.minutesLeft(s, used, now),
            pendingId = pending?.id,
            pendingMinutes = pending?.takeIf { !it.isProtectionPause }?.minutes,
            pendingReason = pending?.reason?.let { app.getString(SyncNotifications.reasonRes(it)) },
            pendingProtectionPause = pending?.isProtectionPause == true,
            paused = s.pauseUntil > now,
            // Same 16-hour bound as LimitPolicy.isDowntime: a pressed-early bedtime does not
            // stay "active" on the watch forever after the phone has dropped it.
            bedtime = s.bedtimeFrom in 1..now && now - s.bedtimeFrom < 16 * 3_600_000L,
            signalTitle = signal?.let { app.getString(SyncNotifications.signalRes(it.category)) + " · " + app.getString(SyncNotifications.severityRes(it.severity)) },
            signalTime = signal?.let { DateFormat.getTimeFormat(app).format(Date(it.atMillis)) },
            signalHigh = signal?.severity == Severity.HIGH,
            updatedAt = now,
            usedKnown = measured != null,
            protection = when {
                !s.protection.enabled -> WatchProtection.OFF
                running == null -> null
                running -> WatchProtection.RUNNING
                else -> WatchProtection.STOPPED
            },
            restMinute = rest.clockMinute,
            resting = rest.kind == BedtimeView.Kind.ACTIVE,
            openRequests = open.size,
            sosActiveCount = sos.activeCount,
            sosIncidentId = sos.incidentId,
            sosChildName = sos.childName,
            sosCreatedAt = sos.createdAt,
            sosResponseCount = sos.responseCount,
            sosLatestResponseAlias = sos.latestResponseAlias,
            sosLatestResponseName = sos.latestResponseName,
            sosClaimStateName = sos.claimStateName,
            sosPrimaryAlias = sos.primaryAlias,
            sosCompetingCount = sos.competingCount
        )
    }

    /**
     * 4.0 (SOS 2.0): maps [FamilyState.sosIncidents] into the optional WatchSnapshot SOS fields.
     * Pure mapping, **locale-neutral**: only counts, enum names and display aliases cross the
     * Data Layer — never pre-localised strings (the watch localises every user-facing word with
     * its own HU/EN resources), never location shares, never chat text, never raw device ids.
     *
     * Role rules (mirror Sos2WidgetStateMapper):
     * - Child phone: own family's incidents; [SosFields.childName] is null (the watch already
     *   knows whose it is — the contract reserves sosChildName for the parent's family scope).
     * - Parent phone: the selected child's family incidents; [SosFields.childName] carries the
     *   child name so a multi-child parent watch can label the incident.
     *
     * Only ACTIVE incidents count toward [SosFields.activeCount] and feed the display fields;
     * resolved ones are ignored (the watch shows "no SOS" for them). The newest active incident
     * feeds the response/claim fields; [SosFields.claimStateName] is null only when there is no
     * active incident at all (contract: null = no active incident, "NONE" = active, no claims).
     */
    internal data class SosFields(
        val activeCount: Int = 0,
        val incidentId: String? = null,
        val childName: String? = null,
        val createdAt: Long = 0L,
        val responseCount: Int = 0,
        val latestResponseAlias: String? = null,
        val latestResponseName: String? = null,
        val claimStateName: String? = null,
        val primaryAlias: String? = null,
        val competingCount: Int = 0
    )

    // Locale-neutral wire values of WatchSnapshot.sosClaimStateName (core/watch-contract).
    // They mirror the widget module's Sos2ClaimSummary enum names; kept as constants here so
    // the bridge stays decoupled from the widget module.
    private const val CLAIM_NONE = "NONE"
    private const val CLAIM_PENDING_ONE = "PENDING_ONE"
    private const val CLAIM_COMPETING = "COMPETING"
    private const val CLAIM_ACCEPTED = "ACCEPTED"

    internal fun sosSnapshotFields(s: FamilyState, isParent: Boolean, defaultChildName: String): SosFields {
        val active = s.sosIncidents.filter { it.incident.isActive }
        if (active.isEmpty()) return SosFields()
        // Newest active incident feeds the display fields; the count covers all active ones.
        val newest = active.maxByOrNull { it.incident.createdAt } ?: active.first()
        val incident = newest.incident
        // Latest response per parent, newest first — same source the widget mapper uses.
        val latest = newest.latestResponses()
        val firstResponse = latest.firstOrNull()
        val accepted = newest.primaryClaims.firstOrNull { it.status == SosPrimaryClaimStatus.ACCEPTED }
        val pending = newest.primaryClaims.count { it.status == SosPrimaryClaimStatus.PENDING }
        // Same claim-state decision as Sos2WidgetStateMapper.toItem: an ACCEPTED claim wins;
        // competing PENDING claims never silently overwrite each other.
        val claimStateName = when {
            accepted != null -> CLAIM_ACCEPTED
            pending >= 2 -> CLAIM_COMPETING
            pending == 1 -> CLAIM_PENDING_ONE
            else -> CLAIM_NONE
        }
        return SosFields(
            activeCount = active.size,
            incidentId = incident.id,
            childName = if (isParent) s.childName.ifBlank { defaultChildName } else null,
            createdAt = incident.createdAt,
            responseCount = latest.size,
            latestResponseAlias = firstResponse?.senderAlias?.takeIf { it.isNotBlank() },
            latestResponseName = firstResponse?.response?.name,
            claimStateName = claimStateName,
            primaryAlias = accepted?.claimantAlias?.takeIf { it.isNotBlank() },
            // An accepted responder means no conflict, whatever PENDING claims remain.
            competingCount = if (accepted != null) 0 else pending
        )
    }

    /** Applies a watch action with the same role rules as the phone UI. */
    fun handle(app: Context, action: WatchAction) {
        FamilyStore.init(app)
        FamilySync.init(app)
        val role = FamilyStore.state.value.role
        if (!FamilySync.isPaired) return
        when (action) {
            is WatchAction.Answer -> if (role == DeviceRole.PARENT) FamilyActions.answer(action.requestId, action.approve, action.minutes)
            is WatchAction.Quick -> if (role == DeviceRole.PARENT) {
                FamilyActions.Quick.entries.firstOrNull { it.wire == action.action }?.let { FamilyActions.quick(it) }
            }
            is WatchAction.Request -> if (role == DeviceRole.CHILD) FamilyActions.requestMoreTime(action.minutes, null)
            // 4.0 (SOS 2.0): a parent watch answers an active incident. Parent role + pairing
            // only — a child watch can never forge a parent response (SosRules.canRespond is
            // parent-only and the wire apply rules re-check the sender role from the relay).
            is WatchAction.SosRespond -> if (role == DeviceRole.PARENT) {
                handleSosRespond(action)
            }
        }
        push(app)
    }

    /**
     * 4.0 (SOS 2.0): resolves which family slot a watch SosRespond belongs to. Pure and
     * unit-tested: given the phone's (familyId, slot) pairs and the incident ids held in each
     * slot, returns the (familyId, slot) that **uniquely** holds [incidentId], or null when no
     * slot holds it (unknown id), more than one slot holds it (ambiguous id), or there are no
     * family slots at all (missing family scope). A null result is a strict no-op upstream —
     * a response is never sent into a possibly wrong family.
     */
    internal fun resolveSosRespondScope(
        incidentId: String,
        familySlots: List<Pair<String, String>>,
        incidentIdsInSlot: (slot: String) -> List<String>
    ): Pair<String, String>? {
        val matches = familySlots.filter { (_, slot) -> incidentId in incidentIdsInSlot(slot) }
        return matches.singleOrNull()
    }

    /**
     * 4.0 (SOS 2.0): routes a watch SosRespond to [FamilyActions.sosRespond] inside the correct
     * family's [HouseholdScope]. The incident id must resolve to exactly one family slot on
     * this phone ([resolveSosRespondScope]); an unknown or ambiguous id, or a missing family
     * scope, is a strict no-op — the response is dropped here, never sent into the currently
     * selected (possibly wrong) family. The wire apply rules would deduplicate an unknown
     * incident anyway, but the bridge fails closed before anything is queued.
     *
     * Immediate commit + flush: an SOS answer is time-critical, it must not wait for the next
     * sync round (same pattern as Sos2ActionWorker / Sos2RespondCallback).
     */
    private fun handleSosRespond(action: WatchAction.SosRespond) {
        val response = SosResponse.entries.firstOrNull { it.name == action.response } ?: return
        if (!SosIncident.isValidId(action.incidentId)) return
        val household = FamilySync.household()
        val familySlots = household.familyIds.map { fid -> fid to household.slotOf(fid) }
        val scope = resolveSosRespondScope(action.incidentId, familySlots) { slot ->
            FamilyStore.stateOf(slot).sosIncidents.map { it.incident.id }
        } ?: return // unknown or ambiguous incident id, or no family scope — never guess
        HouseholdScope.run(HouseholdScope.Scope(scope.first, scope.second)) {
            FamilyActions.sosRespond(action.incidentId, response)
            FamilyStore.commitNow()
            // Flush at once: an SOS answer is time-critical.
            runCatching { FamilySync.flushOnly() }
        }
    }
}

class WatchActionService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        if (event.path != WatchPaths.ACTION) return
        WatchAction.parse(String(event.data, Charsets.UTF_8))?.let { WatchBridge.handle(applicationContext, it) }
    }
}
