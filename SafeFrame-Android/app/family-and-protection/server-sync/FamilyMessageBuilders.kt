package com.childsafety.engine.sync

import com.childsafety.engine.core.crypto.WireCrypto
import com.childsafety.engine.core.sync.DispatcherCaseWire
import com.childsafety.engine.core.sync.Incoming
import com.childsafety.engine.core.sync.WireMessage
import com.childsafety.engine.family.Agreement
import com.childsafety.engine.family.AnswerNote
import com.childsafety.engine.family.AppliedRevisions
import com.childsafety.engine.family.Caps
import com.childsafety.engine.family.ChildDeviceStatus
import com.childsafety.engine.family.ChildSettings
import com.childsafety.engine.family.CheckIn
import com.childsafety.engine.family.CheckInKind
import com.childsafety.engine.family.CheckIns
import com.childsafety.engine.family.AppCategory
import com.childsafety.engine.family.ChildApp
import com.childsafety.engine.family.ChildLocation
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.DispatcherCase
import com.childsafety.engine.family.DispatcherCaseRules
import com.childsafety.engine.family.DispatcherChatMessage
import com.childsafety.engine.family.DispatcherRequest
import com.childsafety.engine.family.DispatcherRules
import com.childsafety.engine.family.DispatcherSenderRole
import com.childsafety.engine.family.DispatcherStatus
import com.childsafety.engine.family.DispatcherStatusUpdate
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.Geofence
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.Limits
import com.childsafety.engine.family.Place
import com.childsafety.engine.family.RequestKind
import com.childsafety.engine.family.RequestReason
import com.childsafety.engine.family.RequestStatus
import com.childsafety.engine.family.ScanFrequency
import com.childsafety.engine.family.ScreenProtection
import com.childsafety.engine.family.SafetySignal
import com.childsafety.engine.family.Schedule
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.family.SosChatKind
import com.childsafety.engine.family.SosChatMessage
import com.childsafety.engine.family.SosIncident
import com.childsafety.engine.family.SosIncidentState
import com.childsafety.engine.family.SosIncidentStatus
import com.childsafety.engine.family.SosLocationShare
import com.childsafety.engine.family.SosPrimaryClaim
import com.childsafety.engine.family.SosPrimaryClaimStatus
import com.childsafety.engine.family.SosQuickReply
import com.childsafety.engine.family.SosResponse
import com.childsafety.engine.family.SosResponseEvent
import com.childsafety.engine.family.SosRules
import com.childsafety.engine.family.TimeRequest
import com.childsafety.engine.family.WitnessReportAlert
import com.childsafety.engine.family.cleanChildName
import org.json.JSONArray
import org.json.JSONObject

/**
 * Every family change goes through here: local state first (works offline), then an encrypted
 * message. Message bodies and the idempotent apply rules match the iOS parent app
 * (SafeFrame-iOS-Parent/SafeFrameParentKit: WireCodec, ParentReducer; docs/ARCHITECTURE.md
 * "Message bodies"). 2.18.0: on a parent phone with several children this runs once per child's
 * family, inside its HouseholdScope; the bodies did not change.
 */
object FamilyActions {

    enum class Quick(val wire: String) { PLUS_15("PLUS_15"), PAUSE_NOW("PAUSE_NOW"), PAUSE_END("PAUSE_END"), BEDTIME_NOW("BEDTIME_NOW"), BEDTIME_END("BEDTIME_END") }

    /**
     * 2.10.1 (from the family line): the app context, so [heartbeat] can read the battery with
     * [BatteryState.read] without every caller having to pass one. Set by the child's limit guard
     * ([com.childsafety.engine.limits.UsageGuardService.onCreate]); null until then, and a heartbeat
     * without it simply leaves the battery out rather than guessing.
     */
    @Volatile
    private var appContext: android.content.Context? = null

    fun init(context: android.content.Context) {
        appContext = context.applicationContext
    }

    // --- child ---

    fun requestMoreTime(minutes: Int, reason: RequestReason?, now: Long = System.currentTimeMillis()) {
        val beforeId = FamilyStore.state.value.requests.firstOrNull { !it.isProtectionPause }?.id
        FamilyStore.requestMoreTime(minutes, reason, now)
        val created = FamilyStore.state.value.requests.firstOrNull { !it.isProtectionPause }
            ?.takeIf { it.id != beforeId && it.status == RequestStatus.PENDING } ?: return
        FamilySync.send(
            WireMessage.TIME_REQUEST,
            JSONObject().put("id", created.id).put("minutes", created.minutes).put("requestedAt", created.requestedAt)
                .apply { created.reason?.let { put("reason", it.name) } }
        )
        appContext?.let { com.childsafety.engine.widget.SafeFrameWidget.requestUpdate(it) }
    }

    /**
     * 3.7.0, child phone: "Szünetet kérek" — asks the parent to turn AI screen protection off.
     * Distinct from [requestMoreTime] (uses its own `pause_request` wire message, zero minutes).
     */
    fun requestProtectionPause(now: Long = System.currentTimeMillis()) {
        val beforeId = FamilyStore.state.value.requests.firstOrNull { it.isProtectionPause }?.id
        FamilyStore.requestProtectionPause(now)
        val created = FamilyStore.state.value.requests.firstOrNull { it.isProtectionPause }
            ?.takeIf { it.id != beforeId && it.status == RequestStatus.PENDING } ?: return
        FamilySync.send(
            WireMessage.PAUSE_REQUEST,
            JSONObject().put("id", created.id).put("requestedAt", created.requestedAt)
        )
        appContext?.let { com.childsafety.engine.widget.SafeFrameWidget.requestUpdate(it) }
    }

    /**
     * 3.7.6, child phone: "Megérkeztem" / "Elindultam" from the check-in widget. At most one per
     * [CheckIns.MIN_INTERVAL_MS]; returns the check-in sent, or null (not a child, or too soon).
     * Kind and time only: the child's phone does not know the parent's places, so no `place`.
     */
    fun checkIn(kind: CheckInKind, now: Long = System.currentTimeMillis()): CheckIn? {
        val c = recordCheckIn(kind, now) ?: return null
        FamilySync.send(WireMessage.CHECKIN, checkInJson(c))
        appContext?.let { com.childsafety.engine.widget.SafeFrameWidget.requestUpdate(it) }
        return c
    }

    /** The local half of [checkIn]: role, the 60-second limit and the store; nothing is sent. */
    internal fun recordCheckIn(kind: CheckInKind, now: Long): CheckIn? {
        val s = FamilyStore.state.value
        if (s.role != DeviceRole.CHILD) return null
        if (!CheckIns.canSend(s.checkIns.firstOrNull()?.atMillis, now)) return null
        val c = CheckIn(CheckIns.newId(s.checkIns, now), kind, now)
        FamilyStore.update { st -> st.copy(checkIns = CheckIns.record(st.checkIns, c) ?: st.checkIns) }
        return c
    }

    /** `checkin` body: `{"id", "kind", "atMillis", "place"?}`; `place` only when known. */
    fun checkInJson(c: CheckIn): JSONObject = JSONObject().put("id", c.id).put("kind", c.kind.name).put("atMillis", c.atMillis)
        .apply { c.place?.let { put("place", it) } }

    /** Signals recorded by the keyboard / guard since the last sync: category, severity, time. */
    fun sendNewSignals(lastSentAt: Long): Long {
        // SOS signals are sent immediately by sos() with their attached location; re-sending them
        // here would queue a duplicate location-less envelope that can race ahead of the real one.
        val fresh = FamilyStore.state.value.signals
            .filter { it.atMillis > lastSentAt && it.category != SignalCategory.SOS }
            .sortedBy { it.atMillis }
        fresh.forEach {
            FamilySync.send(WireMessage.SIGNAL, JSONObject().put("category", it.category.name).put("severity", it.severity.name).put("atMillis", it.atMillis), deliverNow = false)
        }
        return fresh.lastOrNull()?.atMillis ?: lastSentAt
    }

    /**
     * Today's minutes for the parent's "Ma". Sent only when something changed, or at most every
     * 15 minutes as a keep-alive; returns the fingerprint to remember.
     *
     * 2.10.1 (from the family line): the battery is read here with [BatteryState.read], from the
     * context [init] stored or the one [context] passes. A refused read comes back as -1/false and
     * then nothing is sent: the parent keeps the last real value instead of a made-up 0 %.
     */
    fun heartbeat(
        usedMinutes: Int, week: List<Int>, lastFingerprint: String?, lastSentAt: Long,
        now: Long = System.currentTimeMillis(), protectionRunning: Boolean = false,
        usageAccess: Boolean = true, batteryPct: Int? = null, charging: Boolean? = null,
        context: android.content.Context? = null,
        /** 2.17.0: [childReport] — applied revisions and the running values; null leaves them out. */
        report: JSONObject? = null
    ): Pair<String, Long>? {
        val s = FamilyStore.state.value
        if (s.role != DeviceRole.CHILD) return null
        // BatteryState.read, never a second copy of that code; -1 and null both mean "unknown".
        val read = (context ?: appContext)?.let { BatteryState.read(it) }
        val pct = read?.first?.takeIf { it >= 0 } ?: batteryPct
        val chargingNow = read?.second ?: charging
        val body = JSONObject().put("usedMinutes", usedMinutes).put("dayKey", LimitPolicy.dayKey(now)).put("week", JSONArray(week))
            .put("limitMinutes", s.limits.dailyLimitMinutes).put("bonusMinutes", s.bonusMinutes).put("bonusDay", s.bonusDay)
            .put("pauseUntil", s.pauseUntil).put("bedtimeFrom", s.bedtimeFrom).put("childName", s.childName)
            .put("screenProtection", protectionRunning).put("usageAccess", usageAccess)
            // 2.7.0: numbers only. The battery in 5 % steps, so it does not send a heartbeat per percent.
            .put("versionCode", com.childsafety.engine.BuildConfig.VERSION_CODE)
            .put("versionName", com.childsafety.engine.BuildConfig.VERSION_NAME)
            .put("coveredToday", FamilyStore.coveredToday(s, now))
            .apply {
                // Only a real percentage is sent: -1 (the platform refused) and null are left out.
                val real = pct?.takeIf { it in 0..100 }
                real?.let { put("battery", (it / 5) * 5) }
                if (real != null) chargingNow?.let { put("charging", it) }
                // 2.17.0: what this phone applied and runs, so the parent's screen is never a guess.
                report?.let { r -> r.keys().forEach { k -> put(k, r.get(k)) } }
            }
        val fingerprint = body.toString()
        if (fingerprint == lastFingerprint && now - lastSentAt < HEARTBEAT_KEEPALIVE_MS) return null
        FamilySync.send(WireMessage.HEARTBEAT, body, deliverNow = false)
        return fingerprint to now
    }

    private const val HEARTBEAT_KEEPALIVE_MS = 15 * 60_000L

    /** Child phone: the latest position for the parent's "Hol van?". Nothing is kept locally. */
    fun shareLocation(l: ChildLocation) {
        if (FamilyStore.state.value.role != DeviceRole.CHILD || !l.isValid) return
        FamilySync.send(
            WireMessage.LOCATION,
            JSONObject().put("lat", l.latitude).put("lon", l.longitude).put("accuracy", l.accuracy).put("speed", l.speed).put("at", l.atMillis)
        )
        // 4.3.0 (§12): and, only while this child's SOS is open there, for the dispatcher.
        val cases = FamilyStore.state.value.dispatcherCases
        if (cases.any { it.isOpen && it.endedAt == null }) {
            DispatcherCaseRules.positionTargets(cases, localDeviceId()).forEach {
                FamilySync.sendToDispatcher(it, DispatcherCaseWire.LOCATION, DispatcherCaseWire.locationBody(it.incidentId, l))
            }
        }
    }

    /**
     * Child phone: SOS (2.10.1). Recorded here as a HIGH signal and sent at once, with the
     * freshest position the phone already has (a recent fix is better than a late one). A parent
     * phone ignores it, so nobody can raise an SOS as the child from there.
     *
     * The signal is the ordinary `signal` envelope every other signal on this line sends, so an
     * older parent app still shows and announces it. The position goes out first, as the
     * `location` envelope this line's map already reads: the outbox is flushed in order and the
     * parent applies messages in that order, so by the time the SOS is handled the pin is there
     * and the notification can say where the child is instead of guessing.
     */
    fun sos(location: ChildLocation?, now: Long = System.currentTimeMillis()) {
        if (FamilyStore.state.value.role != DeviceRole.CHILD) return
        // Recorded first: whatever happens on the wire, the child's own list has it at once.
        FamilyStore.recordSignal(SignalCategory.SOS, Severity.HIGH, now)
        val fresh = location?.takeIf { it.isValid }
        if (fresh != null) shareLocation(fresh)
        FamilySync.send(
            WireMessage.SIGNAL,
            JSONObject()
                .put("category", SignalCategory.SOS.name)
                .put("severity", Severity.HIGH.name)
                .put("atMillis", now)
                .apply {
                    // Repeated on the signal as well, for a parent build that reads it from here.
                    if (fresh != null) {
                        put("lat", fresh.latitude).put("lon", fresh.longitude).put("accuracy", fresh.accuracy)
                            .put("speed", fresh.speed).put("locAt", fresh.atMillis)
                    }
                }
        )
    }

    // --- SOS 2.0 (4.0): shared incidents ---
    //
    // Additive wire types unknown to older clients (they ignore them). The legacy `sos()` above
    // is unchanged: it still sends the ordinary `signal` envelope every parent understands.
    // Bodies and rules mirror SafeFrameParentKit (SosIncidentModels.swift, WireCodec, ParentReducer);
    // shared vectors in docs/test-vectors/sos2.json; docs/PAIRING_PROTOCOL.md §10.
    //
    // The relay excludes the sender from messagesSince, so every outgoing SOS event is applied
    // locally first (same generated id, same authenticated local device id) and then sent — the
    // sender's own FamilyState shows the event immediately and the wire copy is deduped by id.

    /** The authenticated local device id, or null when the Keystore/identity is not ready yet. */
    private fun localDeviceId(): String? = runCatching { FamilySync.identity.deviceId }.getOrNull()

    /**
     * Child phone: opens a shared SOS incident with dual-send — the legacy `signal` (SOS/HIGH,
     * optional location) goes out first so older parent apps still see and announce the SOS
     * exactly as before, then the new `sos_incident` for SOS 2.0-aware parents. Returns the
     * incident, or null (not a child). This is the single entry point the child UI integrator
     * calls; the legacy [sos] remains available unchanged for callers that only want the old
     * behavior.
     */
    fun sosCreateIncident(location: ChildLocation? = null, now: Long = System.currentTimeMillis()): SosIncident? {
        val s = FamilyStore.state.value
        if (!SosRules.canCreateIncident(s.role)) return null
        // Legacy FIRST, before requiring the local identity: a cold-start Keystore problem must
        // never suppress the legacy emergency alarm that older parents rely on.
        sos(location, now)
        // The new shared incident needs the authenticated device id for createdBy; without it we
        // skip only the SOS 2.0 incident, never the legacy signal above.
        val me = localDeviceId() ?: return null
        val id = java.util.UUID.randomUUID().toString()
        val incident = SosIncident(id, createdBy = me, createdAt = now)
        FamilyStore.update { st ->
            if (st.sosIncidents.any { it.incident.id == id }) st
            else st.copy(sosIncidents = SosRules.pruneIncidents(
                listOf(SosIncidentState(incident)) + st.sosIncidents, now))
        }
        // 4.3.0 (§12): with the parent's switch on, the dispatcher gets this one SOS too, under a key
        // of its own. The parents learn the key here, so they can read and write in the case.
        val caseKey = if (DispatcherCaseRules.opensCase(s.dispatcherInfo, FamilySync.dispatcherTarget.deviceId)) DispatcherCaseWire.newKey() else null
        FamilySync.send(WireMessage.SOS_INCIDENT, sosIncidentJson(id, now, caseKey))
        if (caseKey != null) {
            val case = DispatcherCase(id, WireCrypto.b64u(caseKey), createdBy = me, openedAt = now)
            FamilyStore.update { st -> DispatcherCaseRules.add(st.dispatcherCases, case, now)?.let { st.copy(dispatcherCases = it) } ?: st }
            val fix = location?.takeIf { it.isValid }
            // Whatever happens here, the SOS to the parents is already queued and must go out.
            runCatching {
                FamilySync.openDispatcherCase(id, caseKey, DispatcherCaseWire.openBody(id, now, DispatcherRules.cleanSenderName(s.childName), fix), now)
            }
        }
        appContext?.let { com.childsafety.engine.widget.SafeFrameWidget.requestUpdate(it) }
        return incident
    }

    /** Child phone: resolves an active incident. Returns true when sent. */
    fun sosResolve(incidentId: String, now: Long = System.currentTimeMillis()): Boolean {
        val s = FamilyStore.state.value
        if (!SosRules.canResolveIncident(s.role)) return false
        val me = localDeviceId() ?: return false
        val existing = s.sosIncidents.firstOrNull { it.incident.id == incidentId } ?: return false
        if (!existing.incident.isActive) return false
        FamilyStore.update { st ->
            st.copy(sosIncidents = st.sosIncidents.map {
                if (it.incident.id != incidentId) it
                else SosRules.close(it, resolvedBy = me, now = now)
            })
        }
        FamilySync.send(
            WireMessage.SOS_RESOLVE,
            JSONObject().put("incidentId", incidentId).put("resolvedAt", now)
        )
        // 4.3.0 (§12): the dispatcher learns it too, but keeps the case open until it closes it itself.
        // This phone forgets the conversation: whoever made the child end the SOS may be holding it.
        s.dispatcherCases.firstOrNull { it.incidentId == incidentId && it.endedAt == null }?.let { case ->
            if (case.isOpen) FamilySync.sendToDispatcher(case, DispatcherCaseWire.END, DispatcherCaseWire.endBody(incidentId, now))
            FamilyStore.update { st ->
                st.copy(
                    dispatcherCases = st.dispatcherCases.map { if (it.incidentId == incidentId) it.copy(endedAt = now) else it },
                    dispatcherChat = st.dispatcherChat.filterNot { it.incidentId == incidentId }
                )
            }
        }
        appContext?.let { com.childsafety.engine.widget.SafeFrameWidget.requestUpdate(it) }
        return true
    }

    /** Parent phone: responds to an incident (SEEN / CAN_GO / CANNOT_GO / GOING). */
    fun sosRespond(
        incidentId: String, response: SosResponse, alias: String? = null,
        now: Long = System.currentTimeMillis()
    ): Boolean {
        val s = FamilyStore.state.value
        if (!SosRules.canRespond(s.role)) return false
        // Fail closed: unknown or inactive incident → send nothing.
        val cur = s.sosIncidents.firstOrNull { it.incident.id == incidentId }
        if (cur == null || !cur.incident.isActive) return false
        val me = localDeviceId() ?: return false
        val eventId = java.util.UUID.randomUUID().toString()
        val cleanAlias = SosRules.cleanAlias(alias)
            ?: if (s.role == DeviceRole.PARENT) ParentProfile.state.value.name.ifBlank { null } else null
        // Local echo first: same event id and sender id as the wire copy.
        val event = SosResponseEvent(eventId, incidentId, me, cleanAlias, response, now)
        val next = SosRules.applyResponse(cur.responses, event)
        if (next != null) {
            FamilyStore.update { st ->
                st.copy(sosIncidents = st.sosIncidents.map {
                    if (it.incident.id != incidentId) it else it.copy(responses = next)
                })
            }
        }
        FamilySync.send(
            WireMessage.SOS_RESPONSE,
            JSONObject().put("id", eventId).put("incidentId", incidentId)
                .put("response", response.name).put("atMillis", now)
                .apply { cleanAlias?.let { put("alias", it) } }
        )
        appContext?.let { com.childsafety.engine.widget.SafeFrameWidget.requestUpdate(it) }
        return true
    }

    /**
     * Parent phone: claims the primary responder role. 4.0 hardening: claim-only — [supersedesId]
     * is kept in the signature for UI source compatibility but any non-null value fails closed
     * (returns false, sends nothing). Only the child's [sosAcceptPrimary] resolves competing claims.
     */
    fun sosClaimPrimary(
        incidentId: String, alias: String? = null, supersedesId: String? = null,
        now: Long = System.currentTimeMillis()
    ): Boolean {
        val s = FamilyStore.state.value
        if (!SosRules.canClaimPrimary(s.role)) return false
        // 4.0: parent handoff/takeover is no longer allowed — fail closed.
        if (supersedesId != null) return false
        // Fail closed: unknown or inactive incident → send nothing.
        val cur = s.sosIncidents.firstOrNull { it.incident.id == incidentId }
        if (cur == null || !cur.incident.isActive) return false
        val me = localDeviceId() ?: return false
        val claimId = java.util.UUID.randomUUID().toString()
        val cleanAlias = SosRules.cleanAlias(alias)
            ?: if (s.role == DeviceRole.PARENT) ParentProfile.state.value.name.ifBlank { null } else null
        // Local echo first: same claim id and claimant id as the wire copy. Always PENDING.
        val claim = SosPrimaryClaim(claimId, incidentId, me, cleanAlias, now)
        val next = SosRules.applyPrimaryClaim(cur.primaryClaims, claim)
        if (next != null) {
            FamilyStore.update { st ->
                st.copy(sosIncidents = st.sosIncidents.map {
                    if (it.incident.id != incidentId) it else it.copy(primaryClaims = next)
                })
            }
        }
        FamilySync.send(
            WireMessage.SOS_PRIMARY,
            JSONObject().put("id", claimId).put("incidentId", incidentId)
                .put("claimedAt", now)
                .apply { cleanAlias?.let { put("alias", it) } }
        )
        appContext?.let { com.childsafety.engine.widget.SafeFrameWidget.requestUpdate(it) }
        return true
    }

    /**
     * Child phone: accepts a pending primary claim — the only way to resolve competing claims.
     * Checks CHILD role, own authenticated incident (createdBy == local device id), active state
     * and PENDING claim; applies the same local transition, then sends (relay excludes sender).
     */
    fun sosAcceptPrimary(incidentId: String, claimId: String, now: Long = System.currentTimeMillis()): Boolean {
        val s = FamilyStore.state.value
        if (!SosRules.canResolveIncident(s.role)) return false // child-only, same role gate
        val me = localDeviceId() ?: return false
        val cur = s.sosIncidents.firstOrNull { it.incident.id == incidentId } ?: return false
        if (!cur.incident.isActive) return false
        if (cur.incident.createdBy != me) return false // only the creating child may accept
        val claim = cur.primaryClaims.firstOrNull { it.id == claimId } ?: return false
        if (claim.status != SosPrimaryClaimStatus.PENDING) return false
        val next = SosRules.acceptClaim(cur.primaryClaims, claimId, now) ?: return false
        FamilyStore.update { st ->
            st.copy(sosIncidents = st.sosIncidents.map {
                if (it.incident.id != incidentId) it else it.copy(primaryClaims = next)
            })
        }
        FamilySync.send(
            WireMessage.SOS_PRIMARY_ACCEPT,
            JSONObject().put("incidentId", incidentId).put("claimId", claimId).put("acceptedAt", now)
        )
        appContext?.let { com.childsafety.engine.widget.SafeFrameWidget.requestUpdate(it) }
        return true
    }

    /** Parent phone: shares this phone's position for an active incident (opt-in, expiring). */
    fun sosShareLocation(
        incidentId: String, latitude: Double, longitude: Double, accuracy: Double,
        atMillis: Long, ttlMs: Long = SosLocationShare.MAX_TTL_MS,
        now: Long = System.currentTimeMillis()
    ): Boolean {
        val s = FamilyStore.state.value
        if (!SosRules.canShareLocation(s.role)) return false
        // Fail closed: unknown or inactive incident → send nothing.
        val cur = s.sosIncidents.firstOrNull { it.incident.id == incidentId }
        if (cur == null || !cur.incident.isActive) return false
        val me = localDeviceId() ?: return false
        val shareId = java.util.UUID.randomUUID().toString()
        val expiresAt = (atMillis + ttlMs.coerceAtMost(SosLocationShare.MAX_TTL_MS)).coerceAtMost(now + SosLocationShare.MAX_TTL_MS)
        // Fail closed: invalid or already-expired share → send nothing.
        val share = SosLocationShare(shareId, incidentId, me, latitude, longitude, accuracy, atMillis, expiresAt)
        if (!share.isValid() || share.isExpired(now)) return false
        // Local echo: the parent sees their own shared position on the incident.
        val next = SosRules.applyLocationShare(cur.locationShares, share, now, true)
        if (next != null) {
            FamilyStore.update { st ->
                st.copy(sosIncidents = st.sosIncidents.map {
                    if (it.incident.id != incidentId) it else it.copy(locationShares = next)
                })
            }
        }
        FamilySync.send(
            WireMessage.SOS_LOCATION,
            JSONObject().put("id", shareId).put("incidentId", incidentId)
                .put("lat", latitude).put("lon", longitude).put("accuracy", accuracy)
                .put("at", atMillis).put("expiresAt", expiresAt)
        )
        appContext?.let { com.childsafety.engine.widget.SafeFrameWidget.requestUpdate(it) }
        return true
    }

    /** Either role: sends an incident chat message (quick reply, or free text when allowed). */
    fun sosChat(
        incidentId: String, kind: SosChatKind, text: String, alias: String? = null,
        now: Long = System.currentTimeMillis()
    ): Boolean {
        val s = FamilyStore.state.value
        if (!SosRules.canChat(s.role)) return false
        // Fail closed: unknown or inactive incident → send nothing.
        val cur = s.sosIncidents.firstOrNull { it.incident.id == incidentId }
        if (cur == null || !cur.incident.isActive) return false
        // Free text is gated on the authenticated capability of THIS incident's creator — a
        // parent's announcement or another child's cap never enables it. A child must also own the
        // incident. Parent rejection happens before identity/local echo/outbox work; child free text
        // needs the local authenticated id for the creator comparison. Quick replies are unchanged.
        val localId = if (s.role == DeviceRole.CHILD && kind == SosChatKind.FREE_TEXT) localDeviceId() else null
        val freeTextAllowed = sosFreeTextAllowed(s, cur.incident.createdBy, localId, now)
        if (kind == SosChatKind.FREE_TEXT && !freeTextAllowed) return false
        val me = localId ?: localDeviceId() ?: return false
        val msgId = java.util.UUID.randomUUID().toString()
        val clean = when (kind) {
            SosChatKind.QUICK_REPLY -> SosQuickReply.fromWire(text)?.wire ?: return false
            SosChatKind.FREE_TEXT -> SosRules.cleanFreeText(text) ?: return false
        }
        val cleanAlias = SosRules.cleanAlias(alias)
            ?: if (s.role == DeviceRole.PARENT) ParentProfile.state.value.name.ifBlank { null } else null
        // Local echo first: same message id and sender id as the wire copy.
        val msg = SosChatMessage(msgId, incidentId, me, cleanAlias, kind, clean, now)
        val next = SosRules.applyChat(cur.chat, msg, true)
        if (next != null) {
            FamilyStore.update { st ->
                st.copy(sosIncidents = st.sosIncidents.map {
                    if (it.incident.id != incidentId) it else it.copy(chat = next)
                })
            }
        }
        FamilySync.send(
            WireMessage.SOS_CHAT,
            JSONObject().put("id", msgId).put("incidentId", incidentId)
                .put("kind", kind.name).put("text", clean).put("atMillis", now)
                .apply { cleanAlias?.let { put("alias", it) } }
        )
        appContext?.let { com.childsafety.engine.widget.SafeFrameWidget.requestUpdate(it) }
        return true
    }

    // --- SOS 2.0 wire bodies (shared with SafeFrameParentKit WireCodec) ---

    /** [caseKey] (4.3.0, §12): the key of the dispatcher's case for this SOS; older parents ignore it. */
    fun sosIncidentJson(id: String, createdAt: Long, caseKey: ByteArray? = null): JSONObject =
        JSONObject().put("id", id).put("createdAt", createdAt).apply { caseKey?.let { put("caseKey", WireCrypto.b64u(it)) } }

    fun sosResponseJson(id: String, incidentId: String, response: SosResponse, atMillis: Long, alias: String? = null): JSONObject =
        JSONObject().put("id", id).put("incidentId", incidentId).put("response", response.name)
            .put("atMillis", atMillis)
            .apply { SosRules.cleanAlias(alias)?.let { put("alias", it) } }

    /** 4.0: claim-only — supersedesId is no longer emitted; kept in signature for source compat. */
    fun sosPrimaryJson(id: String, incidentId: String, claimedAt: Long, alias: String? = null, supersedesId: String? = null): JSONObject =
        JSONObject().put("id", id).put("incidentId", incidentId).put("claimedAt", claimedAt)
            .apply { SosRules.cleanAlias(alias)?.let { put("alias", it) } }

    /** 4.0: child-gated primary acceptance body. */
    fun sosPrimaryAcceptJson(incidentId: String, claimId: String, acceptedAt: Long): JSONObject =
        JSONObject().put("incidentId", incidentId).put("claimId", claimId).put("acceptedAt", acceptedAt)

    fun sosLocationJson(id: String, incidentId: String, lat: Double, lon: Double, accuracy: Double, at: Long, expiresAt: Long): JSONObject =
        JSONObject().put("id", id).put("incidentId", incidentId).put("lat", lat).put("lon", lon)
            .put("accuracy", accuracy).put("at", at).put("expiresAt", expiresAt)

    fun sosChatJson(id: String, incidentId: String, kind: SosChatKind, text: String, atMillis: Long, alias: String? = null): JSONObject =
        JSONObject().put("id", id).put("incidentId", incidentId).put("kind", kind.name)
            .put("text", text).put("atMillis", atMillis)
            .apply { SosRules.cleanAlias(alias)?.let { put("alias", it) } }

    fun sosResolveJson(incidentId: String, resolvedAt: Long): JSONObject =
        JSONObject().put("incidentId", incidentId).put("resolvedAt", resolvedAt)

    // --- Dispatcher demo (4.1.0) wire bodies (shared with SafeFrameParentKit WireCodec) ---
    //
    // Additive wire types unknown to older clients (they ignore them). The dispatcher is a
    // virtual family member on the relay (role DISPATCHER); its messages arrive through the
    // ordinary sync pull. Bodies and rules mirror SafeFrameParentKit (DispatcherModels.swift,
    // WireCodec, ParentReducer); shared vectors in docs/test-vectors/dispatcher.json;
    // docs/PAIRING_PROTOCOL.md §11. DEMO ONLY: the dispatcher is simulated, not a real
    // emergency service.

    /** `dispatcher_chat` body. */
    fun dispatcherChatJson(
        id: String, incidentId: String, senderName: String, senderRole: DispatcherSenderRole,
        message: String, atMillis: Long
    ): JSONObject =
        JSONObject().put("id", id).put("incidentId", incidentId)
            .put("senderName", senderName).put("senderRole", senderRole.name)
            .put("message", message).put("atMillis", atMillis)

    /** `dispatcher_status` body; `message` and `estimatedArrivalMin` only when present. */
    fun dispatcherStatusJson(
        incidentId: String, status: DispatcherStatus, message: String? = null,
        estimatedArrivalMin: Int? = null, atMillis: Long
    ): JSONObject =
        JSONObject().put("incidentId", incidentId).put("status", status.name.lowercase())
            .put("atMillis", atMillis)
            .apply {
                message?.let { put("message", it) }
                estimatedArrivalMin?.let { put("estimatedArrivalMin", it) }
            }

    /** `witness_report_alert` body; `description`, `lat`, `lon` only when present. */
    fun witnessReportAlertJson(
        incidentId: String, reportId: String, hasPhoto: Boolean,
        description: String? = null, lat: Double? = null, lon: Double? = null, atMillis: Long
    ): JSONObject =
        JSONObject().put("incidentId", incidentId).put("reportId", reportId)
            .put("hasPhoto", hasPhoto).put("atMillis", atMillis)
            .apply {
                description?.let { put("description", it) }
                if (lat != null && lon != null) { put("lat", lat); put("lon", lon) }
            }

    /**
     * Family phone (parent or child): replies to the dispatcher about an incident. Goes to the
     * case (§12), and the relay passes it on to the other family members; false when the case is
     * closed. DEMO ONLY.
     */
    fun dispatcherChatReply(
        incidentId: String, message: String, senderName: String,
        now: Long = System.currentTimeMillis()
    ): Boolean {
        val s = FamilyStore.state.value
        val clean = DispatcherRules.cleanText(message, DispatcherRules.MAX_CHAT_CHARS) ?: return false
        val cleanName = DispatcherRules.cleanSenderName(senderName) ?: return false
        if (s.dispatcherCases.any { it.incidentId == incidentId && !it.isOpen }) return false
        val me = localDeviceId() ?: return false
        val role = if (s.role == DeviceRole.PARENT) DispatcherSenderRole.PARENT else DispatcherSenderRole.CHILD
        val msgId = java.util.UUID.randomUUID().toString()
        // Local echo first: same message id and sender id as the wire copy.
        val msg = DispatcherChatMessage(msgId, incidentId, me, cleanName, role, clean, now)
        val next = DispatcherRules.applyChat(s.dispatcherChat, msg)
        if (next != null) {
            FamilyStore.update { st -> st.copy(dispatcherChat = next) }
        }
        val case = s.dispatcherCases.firstOrNull { it.incidentId == incidentId }
        when {
            case == null -> FamilySync.send( // invited by an app before 4.3.0 (§11a)
                WireMessage.DISPATCHER_CHAT, dispatcherChatJson(msgId, incidentId, cleanName, role, clean, now)
            )
            else -> FamilySync.sendToDispatcher(case, DispatcherCaseWire.CHAT, DispatcherCaseWire.chatBody(msgId, incidentId, cleanName, clean, now))
        }
        appContext?.let { com.childsafety.engine.widget.SafeFrameWidget.requestUpdate(it) }
        return true
    }

    /**
     * Child phone: the launcher apps for the parent's protection picker (package + name only).
     * Sent when the list changed or the parent asked for it; returns the new fingerprint, or null
     * when nothing was sent.
     */
    fun sendAppList(apps: List<ChildApp>, lastFingerprint: String?): String? {
        if (FamilyStore.state.value.role != DeviceRole.CHILD) return null
        val sorted = apps.distinctBy { it.packageName }.sortedBy { it.packageName }.take(MAX_APPS)
        // 4.0.7: "v2|" makes every phone send once more: before 4.0.7 a list over the relay's 16 KiB
        // envelope cap was refused (413) and dropped, while its fingerprint was already stored.
        val fingerprint = APP_LIST_FP_VERSION + sorted.joinToString("|") { it.packageName + "=" + it.label }
        if (fingerprint == lastFingerprint) return null
        FamilySync.send(WireMessage.APP_LIST, JSONObject().put("apps", appListJson(sorted)).put("at", System.currentTimeMillis()), deliverNow = false)
        return fingerprint
    }

    /**
     * 4.0.7: the app list as sent, kept under [MAX_APP_LIST_BYTES] of JSON so the encrypted
     * envelope always fits the relay (60 KiB since relay 1.19.1). Names are shortened first
     * (60 → 32 → 16 characters); only if that is not enough are apps left out from the end.
     * [sorted] is already distinct, sorted and capped at [MAX_APPS].
     */
    internal fun appListJson(sorted: List<ChildApp>, maxBytes: Int = MAX_APP_LIST_BYTES): JSONArray {
        fun build(labelMax: Int, count: Int) = JSONArray().also { a ->
            for (app in sorted.take(count)) a.put(JSONObject().put("p", app.packageName).put("l", app.label.take(labelMax)))
        }
        fun size(a: JSONArray) = a.toString().toByteArray(Charsets.UTF_8).size
        for (labelMax in intArrayOf(60, 32, 16)) {
            val a = build(labelMax, sorted.size)
            if (size(a) <= maxBytes) return a
        }
        var count = sorted.size
        var a = build(16, count)
        while (count > 0 && size(a) > maxBytes) {
            count = (count * 9 / 10).coerceAtMost(count - 1)
            a = build(16, count)
        }
        return a
    }

    private const val MAX_APPS = 400
    /** 4.0.7: JSON budget of the app list; base64 and the envelope header keep it under 60 KiB. */
    internal const val MAX_APP_LIST_BYTES = 40 * 1024
    private const val APP_LIST_FP_VERSION = "v2|"

    // --- parent (or the local parent mode on the child's phone) ---

    /** Parent phone: AI screen protection on/off, which apps and how often, to the child's phone. */
    fun updateProtection(protection: ScreenProtection, now: Long = System.currentTimeMillis()) {
        val curRev = maxOf(FamilyStore.state.value.protection.revision, FamilyStore.state.value.sent.protection)
        val rev = if (curRev >= now) curRev + 1 else now
        val p = protection.copy(revision = rev)
        FamilyStore.update { it.copy(protection = p, sent = it.sent.copy(protection = rev)) }
        FamilySync.send(WireMessage.PROTECTION_UPDATE, JSONObject().put("protection", protectionJson(p)))
    }

    /**
     * 2.17.0 remote child settings. Outgoing values always keep diagnostic telemetry on,
     * including from an iOS parent mirror; newest revision wins on the child.
     */
    internal fun outgoingChildSettings(settings: ChildSettings, now: Long): ChildSettings =
        settings.copy(detectionLog = true, revision = now)

    /** Applies and sends one parent edit of nudges, vibration and plate debug. */
    fun updateChildSettings(settings: ChildSettings, now: Long = System.currentTimeMillis()) {
        val curRev = maxOf(FamilyStore.state.value.childSettings.revision, FamilyStore.state.value.sent.settings)
        val rev = if (curRev >= now) curRev + 1 else now
        val s = outgoingChildSettings(settings, rev)
        FamilyStore.update { it.copy(childSettings = s, sent = it.sent.copy(settings = rev)) }
        FamilySync.send(WireMessage.CHILD_SETTINGS, JSONObject().put("settings", settingsJson(s)))
    }

    internal data class ResumeTargets(
        val protection: ScreenProtection,
        val settings: ChildSettings,
        val limits: Limits
    )

    /** Values for "switch everything back on"; pure so the restore rules are unit-testable. */
    internal fun resumeTargets(s: FamilyState): ResumeTargets {
        // Only the explicit edit paths below replace this snapshot. A heartbeat or an incidental
        // re-send of the pause's zeroed limits can never launder those zeros into a "new" edit.
        val backup = s.protectionPauseBackup
        return ResumeTargets(
            // Pausing only changed `enabled`; current apps/frequency/DNS include any newer edits.
            protection = s.protection.copy(enabled = true),
            // The owner explicitly asked for one action that turns keyboard warnings back on.
            settings = s.childSettings.copy(keyboardNudges = true, detectionLog = true),
            limits = backup?.limits ?: s.limits
        )
    }

    /**
     * One action restores AI screen protection, forces keyboard warnings on and restores the
     * pre-"Leállítás" limits unless a newer edit superseded them. Existing wire messages are reused;
     * the backup itself never leaves the phone.
     */
    fun resumeAllProtection(now: Long = System.currentTimeMillis()) {
        val before = FamilyStore.state.value
        if (before.protection.enabled && before.childSettings.keyboardNudges && before.protectionPauseBackup == null) return
        if (before.role == DeviceRole.PARENT) {
            val targets = resumeTargets(before)
            updateProtection(targets.protection, now)
            updateChildSettings(targets.settings, now)
            updateLimits(targets.limits, now)
            FamilyStore.update { it.copy(protectionPauseBackup = null) }
        } else {
            FamilyStore.update { current ->
                val targets = resumeTargets(current)
                current.copy(
                    // Local restore sends no wire message: keep every real applied/sent revision.
                    protection = targets.protection,
                    keyboardNudges = true,
                    childSettings = targets.settings,
                    limits = targets.limits,
                    protectionPauseBackup = null
                )
            }
            // The Activity still presents Android's capture consent; this only restores the wanted
            // state and the reminder if the user does not complete that system dialog.
            appContext?.let { com.childsafety.engine.capture.ProtectionController.ensureOrPrompt(it) }
        }
        appContext?.let { com.childsafety.engine.widget.SafeFrameWidget.requestUpdate(it) }
    }

    /**
     * Child-side completion of a remote resume. Protection and keyboard warnings must both be on,
     * so a manual single-switch edit does not accidentally consume the pause snapshot. The limits
     * revision is one actually received on the wire; no local timestamp is invented here.
     */
    private fun completeRemoteResumeIfReady() {
        FamilyStore.update { s ->
            val backup = s.protectionPauseBackup
            if (s.role == DeviceRole.CHILD && backup != null && s.protection.enabled &&
                s.keyboardNudges && s.childSettings.keyboardNudges
            ) {
                s.copy(
                    limits = backup.limits,
                    appliedLimitsRev = maxOf(s.appliedLimitsRev, backup.limitsRevision ?: s.appliedLimitsRev),
                    protectionPauseBackup = null
                )
            } else {
                s
            }
        }
    }

    /** 2.17.0, parent phone: the child's name now (it travels inside `limits_update`, as on iOS). */
    fun renameChild(name: String, now: Long = System.currentTimeMillis()) {
        val clean = cleanChildName(name)
        if (clean.isBlank() || clean == FamilyStore.state.value.childName) return
        FamilyStore.update { it.copy(childName = clean) }
        if (FamilyStore.state.value.role == DeviceRole.PARENT) updateLimits(FamilyStore.state.value.limits, now)
    }

    /**
     * 2.17.0, parent phone: tells the family which remote features this app understands. A child
     * phone that has heard it hides the moved settings from its PIN area. Sent after pairing and
     * once a day while the app is used ([SyncRunner]).
     */
    fun parentHello(now: Long = System.currentTimeMillis()) {
        if (FamilyStore.state.value.role != DeviceRole.PARENT) return
        FamilySync.send(
            WireMessage.PARENT_HELLO,
            JSONObject().put("platform", "android").put("versionCode", com.childsafety.engine.BuildConfig.VERSION_CODE)
                .put("versionName", com.childsafety.engine.BuildConfig.VERSION_NAME)
                .put("caps", JSONArray(Caps.ALL.sorted())).put("at", now),
            deliverNow = false
        )
    }

    /**
     * 2.17.0, child phone: the heartbeat's report. [settings] are the values this phone runs (the
     * debug switches live in their own prefs, so the caller reads them); [device] its permissions.
     * Package names and switches only.
     */
    fun childReport(s: FamilyState, settings: ChildSettings, device: ChildDeviceStatus): JSONObject = JSONObject()
        .put("caps", JSONArray(Caps.CHILD.sorted()))
        .put(
            "applied", JSONObject().put("limits", s.appliedLimitsRev).put("protection", s.protection.revision)
                .put("settings", s.childSettings.revision)
        )
        .put("limitsNow", limitsJson(s.limits, withName = false, withAllowed = true))
        .put("protectionNow", protectionJson(s.protection))
        .put("settingsNow", settingsJson(settings.copy(revision = s.childSettings.revision)))
        .put("device", deviceJson(device))

    fun settingsJson(c: ChildSettings): JSONObject = JSONObject()
        .put("keyboardNudges", c.keyboardNudges).put("haptics", c.haptics)
        .put("plateDebug", c.plateDebug).put("detectionLog", c.detectionLog).put("revision", c.revision)

    /** Missing keys keep [base]'s values: an older or newer sender never switches something it did not mention. */
    fun parseSettings(o: JSONObject, base: ChildSettings = ChildSettings()): ChildSettings = ChildSettings(
        keyboardNudges = if (o.has("keyboardNudges")) o.optBoolean("keyboardNudges") else base.keyboardNudges,
        haptics = if (o.has("haptics")) o.optBoolean("haptics") else base.haptics,
        plateDebug = if (o.has("plateDebug")) o.optBoolean("plateDebug") else base.plateDebug,
        detectionLog = if (o.has("detectionLog")) o.optBoolean("detectionLog") else base.detectionLog,
        revision = o.optLong("revision")
    )

    fun deviceJson(d: ChildDeviceStatus): JSONObject = JSONObject().apply {
        d.overlay?.let { put("overlay", it) }
        d.notifications?.let { put("notifications", it) }
        d.keyboardEnabled?.let { put("keyboard", it) }
        d.location?.let { put("location", it) }
        d.uninstallProtection?.let { put("uninstallProtection", it) }
        d.batteryUnrestricted?.let { put("battery", it) }
        d.dns?.let { put("dns", it) }
        d.detectionLogFailing?.let { put("detLogFailing", it) }
        d.detectionLogSentAt?.let { put("detLogAt", it) }
    }

    fun parseDevice(o: JSONObject): ChildDeviceStatus {
        fun b(k: String) = if (o.has(k)) o.optBoolean(k) else null
        fun str(k: String, allowed: Set<String>) = o.optString(k).takeIf { it in allowed }
        return ChildDeviceStatus(
            overlay = b("overlay"), notifications = b("notifications"), keyboardEnabled = b("keyboard"),
            location = str("location", setOf("always", "foreground", "off")),
            uninstallProtection = b("uninstallProtection"), batteryUnrestricted = b("battery"),
            dns = str("dns", setOf("running", "consent", "off")),
            detectionLogFailing = b("detLogFailing"),
            detectionLogSentAt = if (o.has("detLogAt")) o.optLong("detLogAt").takeIf { it > 0 } else null
        )
    }

    /** Parent phone: ask the child's phone for its app list again (refresh in the picker). */
    fun requestAppList() {
        FamilySync.send(WireMessage.APP_LIST_REQUEST, JSONObject().put("at", System.currentTimeMillis()))
    }

    /**
     * [note] (3.7.6): the parent's optional short note ([AnswerNote.clean]: trimmed, at most 80
     * characters, blank = none). Sent as `note` only when there is one; an older child ignores it.
     * Widget and notification answers simply leave it out.
     */
    fun answer(requestId: Long, approve: Boolean, granted: Int? = null, now: Long = System.currentTimeMillis(), note: String? = null) {
        val request = FamilyStore.state.value.requests.firstOrNull { it.id == requestId } ?: return
        // Every surface (sheet, card, notification, widget, watch) comes through here. An already
        // answered request returns before any wire message or protection update can be emitted.
        if (!request.canBeAnswered) return
        val cleanNote = AnswerNote.clean(note)
        if (request.isProtectionPause) {
            if (FamilyStore.state.value.role == DeviceRole.CHILD) {
                FamilyStore.answerRequest(requestId, approve, null, now, cleanNote)
                if (approve) {
                    appContext?.let { com.childsafety.engine.capture.ProtectionController.onParentChanged(it) }
                }
            } else {
                if (!FamilyStore.answerParentRequest(requestId, approve, note = cleanNote)) return
                FamilySync.send(WireMessage.PAUSE_ANSWER, pauseAnswerJson(requestId, approve, cleanNote))
                if (approve) {
                    updateProtection(FamilyStore.state.value.protection.copy(enabled = false), now)
                }
            }
            appContext?.let { com.childsafety.engine.widget.SafeFrameWidget.requestUpdate(it) }
            return
        }
        val minutes = (granted ?: request.minutes).coerceIn(TimeRequest.MIN_MINUTES, TimeRequest.MAX_MINUTES)
        if (FamilyStore.state.value.role == DeviceRole.CHILD) {
            FamilyStore.answerRequest(requestId, approve, minutes, now, cleanNote)
        } else {
            if (!FamilyStore.answerParentRequest(requestId, approve, minutes, cleanNote)) return
        }
        FamilySync.send(WireMessage.TIME_ANSWER, timeAnswerJson(requestId, approve, minutes, cleanNote))
        appContext?.let { com.childsafety.engine.widget.SafeFrameWidget.requestUpdate(it) }
    }

    /** `time_answer` body; `note` (3.7.6) only when there is one. */
    fun timeAnswerJson(requestId: Long, approve: Boolean, grantedMinutes: Int, note: String? = null): JSONObject =
        JSONObject().put("requestId", requestId).put("approved", approve).put("grantedMinutes", grantedMinutes)
            .apply { AnswerNote.clean(note)?.let { put("note", it) } }

    /** `pause_answer` body; `note` (3.7.6) only when there is one. */
    fun pauseAnswerJson(requestId: Long, approve: Boolean, note: String? = null): JSONObject =
        JSONObject().put("requestId", requestId).put("approved", approve)
            .apply { AnswerNote.clean(note)?.let { put("note", it) } }

    /** The `note` of an answer body, cleaned; a missing, blank or non-string value is no note. */
    fun parseNote(b: JSONObject): String? = AnswerNote.clean(b.opt("note") as? String)

    /**
     * [minutes] (2.7.0): how long "Szünet" lasts; null = until switched off (12 hours). An older
     * child app ignores the field and pauses for 12 hours.
     */
    fun quick(action: Quick, now: Long = System.currentTimeMillis(), minutes: Int? = null) {
        FamilyStore.update { apply(action, it, now, minutes) }
        FamilySync.send(
            WireMessage.QUICK_ACTION,
            JSONObject().put("action", action.wire).put("at", now).apply { minutes?.let { put("minutes", it) } }
        )
    }

    fun updateLimits(limits: Limits, now: Long = System.currentTimeMillis()) {
        FamilyStore.update { s -> applyLocalLimitsEdit(s, limits, now) }
        FamilySync.send(WireMessage.LIMITS_UPDATE, JSONObject().put("limits", limitsJson(limits)).put("revision", now))
    }

    private fun sentLimits(s: FamilyState, now: Long) = if (s.role == DeviceRole.PARENT) s.sent.copy(limits = now) else s.sent

    /** Records a deliberate local edit, including its desired value in an active pause snapshot. */
    internal fun applyLocalLimitsEdit(s: FamilyState, limits: Limits, now: Long): FamilyState {
        val backup = s.protectionPauseBackup
        val incidentalPauseResend = backup != null && limits.hasProtectionPauseShape()
        val keepActiveLimitsPaused = s.role == DeviceRole.CHILD && backup != null
        return s.copy(
            limits = if (keepActiveLimitsPaused) s.limits else limits,
            sent = sentLimits(s, now),
            // Outside a pause a local child edit applies this revision locally; a pause or local
            // resume creates no newly applied revision.
            appliedLimitsRev = if (s.role == DeviceRole.CHILD && !keepActiveLimitsPaused) {
                maxOf(s.appliedLimitsRev, now)
            } else {
                s.appliedLimitsRev
            },
            protectionPauseBackup = backup?.let {
                if (incidentalPauseResend) it else it.copy(limits = limits, limitsRevision = now)
            }
        )
    }

    fun updateAgreement(agreement: Agreement, now: Long = System.currentTimeMillis()) {
        val clean = agreement.sanitized()
        FamilyStore.update { it.copy(agreement = clean) }
        FamilySync.send(WireMessage.AGREEMENT_UPDATE, JSONObject().put("agreement", agreementJson(clean)).put("revision", now))
    }

    /** Pure first half of [edit], testable without Android or a relay; pauses edit desired limits. */
    internal fun transformFamilyEdit(s: FamilyState, transform: (FamilyState) -> FamilyState): FamilyState {
        val pausedChildBackup = if (s.role == DeviceRole.CHILD) s.protectionPauseBackup else null
        val base = if (pausedChildBackup != null) s.copy(limits = pausedChildBackup.limits) else s
        val transformed = transform(base).let { it.copy(agreement = it.agreement.sanitized()) }
        if (pausedChildBackup == null) return transformed
        val desired = if (transformed.limits.hasProtectionPauseShape()) pausedChildBackup
        else pausedChildBackup.copy(limits = transformed.limits)
        return transformed.copy(limits = s.limits, protectionPauseBackup = desired)
    }

    /** Local edit from the Limits / Agreement screens; limit and agreement changes are synced. */
    fun edit(transform: (FamilyState) -> FamilyState) {
        val before = FamilyStore.state.value
        FamilyStore.update { s -> transformFamilyEdit(s, transform) }
        val after = FamilyStore.state.value
        val now = System.currentTimeMillis()
        val limitsChanged = after.limits != before.limits ||
            after.protectionPauseBackup?.limits != before.protectionPauseBackup?.limits
        if (limitsChanged) {
            val desired = if (after.role == DeviceRole.CHILD) {
                after.protectionPauseBackup?.limits ?: after.limits
            } else {
                after.limits
            }
            FamilyStore.update { s -> applyLocalLimitsEdit(s, desired, now) }
            FamilySync.send(WireMessage.LIMITS_UPDATE, JSONObject().put("limits", limitsJson(desired)).put("revision", now))
        }
        if (after.agreement != before.agreement) {
            FamilySync.send(WireMessage.AGREEMENT_UPDATE, JSONObject().put("agreement", agreementJson(after.agreement)).put("revision", now))
        }
    }

    // --- saved places (2.10.1) ---
    //
    // A place is the parent's own note about a spot on the map (home, school). It lives in
    // FamilyStore, which is this phone's private SharedPreferences: it is never put into a
    // WireMessage, never sent to the child's phone and never reaches the relay. The arrive/leave
    // decision is worked out here, on the parent's phone, from the position the child already
    // shares; the child's phone does not know that places exist.

    /** The most places one parent phone keeps; the oldest one is dropped past this. */
    const val MAX_PLACES = 8

    /** A place name is short, hand-typed text; longer input is cut, not rejected. */
    const val MAX_PLACE_NAME_CHARS = 40

    private const val MIN_RADIUS_M = 50.0
    private const val MAX_RADIUS_M = 1_000.0

    /** Trimmed, single spaces, no control characters, at most [MAX_PLACE_NAME_CHARS]. */
    fun cleanPlaceName(raw: String): String =
        raw.filter { !it.isISOControl() }.trim().replace(Regex("\\s+"), " ").take(MAX_PLACE_NAME_CHARS)

    /**
     * Parent phone: saves a place at an already-known position (no new fix is requested). Returns
     * the new place, or null when the name is empty or the coordinates are not usable.
     */
    fun addPlace(name: String, latitude: Double, longitude: Double, radiusM: Double = Geofence.DEFAULT_RADIUS_M): Place? {
        val clean = cleanPlaceName(name)
        if (clean.isEmpty() || latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
        val now = System.currentTimeMillis()
        val place = Place(
            newPlaceId(FamilyStore.state.value.places.map { it.id }.toSet(), now),
            clean, latitude, longitude, radiusM.coerceIn(MIN_RADIUS_M, MAX_RADIUS_M)
        )
        FamilyStore.update { s ->
            val places = (s.places + place).takeLast(MAX_PLACES)
            val ids = places.map { it.id }.toSet()
            // The child may already be standing inside the new place: seed it as "inside", so
            // saving a place where the child is right now does not ring an "arrived" notice.
            val alreadyInside = s.location?.let { l -> Geofence.update(listOf(place), emptySet(), l).inside } ?: emptySet()
            s.copy(places = places, insidePlaces = s.insidePlaces.filter { it in ids }.toSet() + alreadyInside)
        }
        return place
    }

    /** Parent phone: forgets a place; no more notices about it. */
    fun removePlace(id: String) {
        FamilyStore.update { s ->
            s.copy(places = s.places.filter { it.id != id }, insidePlaces = s.insidePlaces - id)
        }
    }

    private fun newPlaceId(taken: Set<String>, now: Long): String {
        var id = "p$now"
        var n = 1
        while (id in taken) id = "p${now}_${n++}"
        return id
    }

    /**
     * Parent phone: stores a newer position and works out the arrive / leave notices from it.
     * Called only for a position that passed the freshness checks in [handle].
     *
     * [Geofence.update] is the whole decision: an invalid fix, or one less accurate than
     * [Geofence.MAX_ACCURACY_M], comes back with the previous set and no notices, so a bad fix
     * never rings; leaving needs the extra margin, so a fix wobbling on a place's edge does not
     * notify in and out repeatedly.
     */
    private fun applyLocation(l: ChildLocation): Effect {
        val before = FamilyStore.state.value
        val g = Geofence.update(before.places, before.insidePlaces, l)
        FamilyStore.update { it.copy(location = l, insidePlaces = g.inside) }
        return if (g.entered.isNotEmpty() || g.left.isNotEmpty()) Effect.PlacesChanged(g.entered, g.left) else Effect.LocationUpdated
    }

    // --- rules shared with incoming messages ---

    /** Longest timed pause (2.7.0 "until tomorrow morning" is computed by the parent's phone). */
    const val MAX_PAUSE_MINUTES = 24 * 60

    fun apply(action: Quick, s: FamilyState, now: Long, minutes: Int? = null): FamilyState = when (action) {
        Quick.PLUS_15 -> {
            val today = LimitPolicy.dayKey(now)
            s.copy(bonusMinutes = (if (s.bonusDay == today) s.bonusMinutes else 0) + 15, bonusDay = today)
        }
        Quick.PAUSE_NOW -> s.copy(
            pauseUntil = now + (minutes?.coerceIn(5, MAX_PAUSE_MINUTES)?.let { it * 60_000L } ?: (12 * 3_600_000L))
        )
        Quick.PAUSE_END -> s.copy(pauseUntil = 0)
        Quick.BEDTIME_NOW -> s.copy(bedtimeFrom = now)
        Quick.BEDTIME_END -> s.copy(bedtimeFrom = 0)
    }

    /** Result of applying a message, for notifications. */
    sealed interface Effect {
        data class NewRequest(val request: TimeRequest) : Effect
        data class NewSignal(val signal: SafetySignal) : Effect
        /** [note] (3.7.6): the parent's short note, shown in the child's answer notification. */
        data class Answered(val approved: Boolean, val minutes: Int, val kind: RequestKind = RequestKind.MORE_TIME, val note: String? = null) : Effect
        data object LimitsChanged : Effect
        data object LocationUpdated : Effect
        /** Child phone: the parent changed the AI screen protection. */
        data class ProtectionChanged(val protection: ScreenProtection) : Effect
        /** Child phone: the parent wants the app list again. */
        data object AppListRequested : Effect
        /** 2.17.0, child phone: new settings from the parent; SyncRunner applies the debug switches (Context). */
        data class ChildSettingsChanged(val settings: ChildSettings) : Effect
        /** Applied by SyncRunner, which has a Context for the PIN vault. */
        data class PinUpdate(val salt: ByteArray, val hash: ByteArray, val iterations: Int, val setAt: Long) : Effect
        /** Parent phone (2.7.0): the child's battery dropped to [pct] % and it is not charging. */
        data class ChildBatteryLow(val pct: Int) : Effect
        /** Parent phone (2.10.1): from one new position, the child arrived at / left saved places. */
        data class PlacesChanged(val entered: List<Place>, val left: List<Place>) : Effect
        /** Parent phone (3.7.6): the child checked in ("Megérkeztem" / "Elindultam"); place already resolved. */
        data class NewCheckIn(val checkIn: CheckIn) : Effect
        /** 4.0: a new shared SOS incident arrived (parent phone) or was created (child phone). */
        data class SosIncidentOpened(val incident: SosIncident) : Effect
        /** 4.0: a parent responded to an incident. */
        data class SosResponseReceived(val event: SosResponseEvent) : Effect
        /** 4.0: a primary-responder claim or handoff arrived. */
        data class SosPrimaryClaimReceived(val claim: SosPrimaryClaim) : Effect
        /** 4.0: a parent shared its position for an active incident (child phone). */
        data class SosLocationReceived(val share: SosLocationShare) : Effect
        /** 4.0: an incident chat message arrived. */
        data class SosChatReceived(val message: SosChatMessage) : Effect
        /** 4.0: the child resolved an incident. */
        data class SosIncidentResolved(val incidentId: String) : Effect
        /** 4.1.0 dispatcher demo: a dispatcher chat message arrived. */
        data class DispatcherChatReceived(val message: DispatcherChatMessage) : Effect
        /** 4.1.0 dispatcher demo: a dispatcher status update arrived. */
        data class DispatcherStatusReceived(val update: DispatcherStatusUpdate) : Effect
        /** §11b: the child asked to be shown on the dispatcher's map (parent phone). */
        data class DispatcherRequestOpened(val request: DispatcherRequest) : Effect
        /** 4.3.0 (§12): the dispatcher took, handed back or closed the case (parent phone only). */
        data class DispatcherCaseChanged(val case: DispatcherCase) : Effect
        /** 4.1.0 dispatcher demo: a witness report alert arrived. */
        data class WitnessReportReceived(val alert: WitnessReportAlert) : Effect
        data object None : Effect
    }

    /**
     * The SOS chat free-text gate, in one place for send and receive. [childDeviceId] is the
     * incident creator and must be non-blank. A child additionally needs its own [Caps.ALL] cap and
     * [authenticatedLocalId] must equal that creator, so a legacy shared-family receiver cannot
     * accept/echo another child's incident. A parent requires the creator in the per-child
     * [FamilyState.sosFreeTextChildIds] set. Unknown ids and all global/other-child caps fail closed.
     */
    internal fun sosFreeTextAllowed(
        s: FamilyState,
        childDeviceId: String? = null,
        authenticatedLocalId: String? = null,
        receivedAt: Long = System.currentTimeMillis()
    ): Boolean {
        val creator = childDeviceId?.takeIf { it.isNotBlank() } ?: return false
        val proofAt = s.sosFreeTextHeartbeatAt[creator] ?: 0L
        return if (s.role == DeviceRole.CHILD) {
            Caps.SOS2_FREE_TEXT in Caps.ALL && creator == authenticatedLocalId
        } else {
            creator in s.sosFreeTextChildIds && proofAt > 0L && proofAt <= receivedAt
        }
    }

    /**
     * 4.0.2: the fix an SOS `signal` body carries (the child has repeated `lat`/`lon`/`accuracy`/
     * `speed`/`locAt` on the SOS signal since 2.10.1, "for a parent build that reads it from
     * here"). Validated: finite coordinates in range, accuracy >= 0, speed may be negative
     * (unknown); `locAt` is clamped like every SOS 2.0 timestamp and falls back to the signal's
     * own `atMillis` when absent. Returns null when the body carries no usable fix — the caller
     * then treats the signal as an old one (current location is only a UI fallback).
     *
     * Pure and internal so the wire tests can exercise it directly. Never writes
     * [FamilyState.location]: the fix lives on the signal, so an old SOS fix can never overwrite
     * a newer current location.
     */
    internal fun parseSignalLocation(b: JSONObject, signalAtMillis: Long, now: Long): ChildLocation? {
        if (!b.has("lat") || !b.has("lon")) return null
        val lat = b.optDouble("lat", Double.NaN)
        val lon = b.optDouble("lon", Double.NaN)
        val accuracy = b.optDouble("accuracy", -1.0)
        if (!lat.isFinite() || !lon.isFinite() || !accuracy.isFinite()) return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0 || accuracy < 0.0) return null
        val speed = b.optDouble("speed", -1.0).let { if (it.isFinite()) it else -1.0 }
        val rawAt = b.optLong("locAt").takeIf { it > 0L } ?: signalAtMillis
        val at = SosIncident.clampTimestamp(rawAt, now)
        val loc = ChildLocation(lat, lon, accuracy, speed, at)
        return if (loc.isValid) loc else null
    }

    /** Applies one decrypted message. Idempotent: ids and grants are applied once. */
    fun handle(incoming: Incoming, now: Long = System.currentTimeMillis(), usage: (Int, List<Int>) -> Unit = { _, _ -> }): Effect {
        incoming.caseId?.let { return handleCase(incoming, it, now) }
        val b = incoming.message.body
        val role = FamilyStore.state.value.role
        val wireType = incoming.message.type
        // 4.0: sender-role enforcement. New SOS 2.0 types fail closed on a null/unknown role;
        // legacy child-direction types are role-checked when the relay told us the role.
        val isSosType = wireType == WireMessage.SOS_INCIDENT || wireType == WireMessage.SOS_RESPONSE ||
            wireType == WireMessage.SOS_PRIMARY || wireType == WireMessage.SOS_PRIMARY_ACCEPT ||
            wireType == WireMessage.SOS_LOCATION ||
            wireType == WireMessage.SOS_CHAT || wireType == WireMessage.SOS_RESOLVE
        // 4.1.0 dispatcher demo: same fail-closed pattern, own role matrix (DispatcherRules).
        val isDispatcherType = wireType == WireMessage.DISPATCHER_CHAT ||
            wireType == WireMessage.DISPATCHER_STATUS || wireType == WireMessage.WITNESS_REPORT_ALERT ||
            wireType == WireMessage.DISPATCHER_REQUEST
        if (isSosType) {
            if (!SosRules.senderRoleAllowedForSosType(wireType, incoming.senderRole)) return Effect.None
        } else if (isDispatcherType) {
            if (!DispatcherRules.senderRoleAllowed(wireType, incoming.senderRole)) return Effect.None
        } else if (!SosRules.senderRoleAllowedForLegacyType(wireType, incoming.senderRole)) {
            return Effect.None
        }
        var effect: Effect = Effect.None
        when (incoming.message.type) {
            WireMessage.TIME_REQUEST -> if (role == DeviceRole.PARENT) {
                val id = b.optLong("id")
                if (id != 0L && FamilyStore.state.value.requests.none { it.id == id }) {
                    val r = TimeRequest(
                        id, b.optInt("minutes", 15).coerceIn(TimeRequest.MIN_MINUTES, TimeRequest.MAX_MINUTES),
                        b.optLong("requestedAt", now),
                        reason = RequestReason.entries.firstOrNull { it.name == b.optString("reason") },
                        kind = RequestKind.MORE_TIME
                    )
                    // The child's phone allows one open time request: a new one replaces any older open time request.
                    FamilyStore.update { s ->
                        val older = s.requests.map {
                            if (!it.isProtectionPause && it.status == RequestStatus.PENDING) it.copy(status = RequestStatus.EXPIRED) else it
                        }
                        s.copy(requests = (listOf(r) + older).take(50))
                    }
                    effect = Effect.NewRequest(r)
                }
            }
            WireMessage.TIME_ANSWER -> if (role == DeviceRole.CHILD) {
                val id = b.optLong("requestId")
                // An answer to a request that expired meanwhile still counts (2.7.0), but only once.
                val pending = FamilyStore.state.value.requests.firstOrNull {
                    it.id == id && !it.isProtectionPause && (it.status == RequestStatus.PENDING || it.status == RequestStatus.EXPIRED)
                }
                if (pending != null) { // a retried answer never grants twice
                    val approved = b.optBoolean("approved")
                    val minutes = b.optInt("grantedMinutes", pending.minutes)
                    val note = parseNote(b)
                    FamilyStore.answerRequest(id, approved, minutes, now, note)
                    effect = Effect.Answered(approved, minutes, RequestKind.MORE_TIME, note)
                }
            }
            WireMessage.PAUSE_REQUEST -> if (role == DeviceRole.PARENT) {
                val id = b.optLong("id")
                if (id != 0L && FamilyStore.state.value.requests.none { it.id == id }) {
                    val r = TimeRequest(
                        id = id,
                        minutes = 0,
                        requestedAt = b.optLong("requestedAt", now),
                        kind = RequestKind.PROTECTION_PAUSE
                    )
                    FamilyStore.update { s ->
                        val older = s.requests.map {
                            if (it.isProtectionPause && it.status == RequestStatus.PENDING) it.copy(status = RequestStatus.EXPIRED) else it
                        }
                        s.copy(requests = (listOf(r) + older).take(50))
                    }
                    effect = Effect.NewRequest(r)
                }
            }
            WireMessage.PAUSE_ANSWER -> if (role == DeviceRole.CHILD) {
                val id = b.optLong("requestId")
                val pending = FamilyStore.state.value.requests.firstOrNull {
                    it.id == id && it.isProtectionPause && (it.status == RequestStatus.PENDING || it.status == RequestStatus.EXPIRED)
                }
                if (pending != null) {
                    val approved = b.optBoolean("approved")
                    val note = parseNote(b)
                    FamilyStore.answerRequest(id, approved, null, now, note)
                    effect = Effect.Answered(approved, minutes = 0, kind = RequestKind.PROTECTION_PAUSE, note = note)
                }
            }
            // 3.7.6: a check-in from the child. Deduplicated by id; an unknown kind is ignored.
            WireMessage.CHECKIN -> if (role == DeviceRole.PARENT) {
                val c = CheckIns.fromWire(b.optLong("id"), b.opt("kind") as? String, b.optLong("atMillis"), b.opt("place") as? String, now)
                if (c != null) {
                    val before = FamilyStore.state.value
                    val resolved = c.copy(place = CheckIns.resolvePlace(c, before.places, before.insidePlaces))
                    val list = CheckIns.record(before.checkIns, resolved)
                    if (list != null) {
                        FamilyStore.update { it.copy(checkIns = CheckIns.record(it.checkIns, resolved) ?: it.checkIns) }
                        effect = Effect.NewCheckIn(resolved)
                    }
                }
            }
            WireMessage.SIGNAL -> if (role == DeviceRole.PARENT) {
                val c = SignalCategory.entries.firstOrNull { it.name == b.optString("category") }
                val sev = Severity.entries.firstOrNull { it.name == b.optString("severity") }
                val at = b.optLong("atMillis")
                if (c != null && sev != null && FamilyStore.state.value.signals.none { it.category == c && it.atMillis == at }) {
                    // 4.0.2: the SOS signal carries its own fix (lat/lon/accuracy/speed/locAt, sent
                    // since 2.10.1). Parsed and validated onto the signal itself — never written
                    // over FamilyState.location, so an old SOS fix cannot overwrite a newer one.
                    val signal = SafetySignal(c, sev, at, parseSignalLocation(b, at, now))
                    FamilyStore.update { it.copy(signals = (listOf(signal) + it.signals).take(200)) }
                    effect = Effect.NewSignal(signal)
                }
            }
            WireMessage.LIMITS_UPDATE -> if (role == DeviceRole.CHILD) {
                b.optJSONObject("limits")?.let { l ->
                    val name = cleanChildName(l.optString("childName").ifBlank { b.optString("childName") })
                    val rev = b.optLong("revision")
                    val parsed = parseLimits(l)
                    FamilyStore.update { s ->
                        val backup = s.protectionPauseBackup
                        if (backup == null) {
                            s.copy(
                                limits = parsed, childName = name.ifBlank { s.childName },
                                // 2.17.0: reported back in the heartbeat ("applied").
                                appliedLimitsRev = maxOf(s.appliedLimitsRev, rev)
                            )
                        } else {
                            // While paused the active limits stay zeroed. A real edit updates only
                            // the desired snapshot; an incidental pause-shaped re-send changes neither
                            // that snapshot nor the applied revision. A rename still arrives by name.
                            val nextBackup = if (parsed.hasProtectionPauseShape()) backup
                            else backup.copy(limits = parsed, limitsRevision = rev)
                            s.copy(childName = name.ifBlank { s.childName }, protectionPauseBackup = nextBackup)
                        }
                    }
                    effect = Effect.LimitsChanged
                }
            }
            // 2.17.0: the child phone's settings. A second parent phone mirrors them, so both
            // parents show the same switches.
            WireMessage.CHILD_SETTINGS -> b.optJSONObject("settings")?.let { o ->
                val current = FamilyStore.state.value.childSettings
                val next = parseSettings(o, current).let {
                    if (role == DeviceRole.CHILD) it.copy(detectionLog = true) else it
                }
                if (next.revision >= current.revision) {
                    if (role == DeviceRole.CHILD) {
                        FamilyStore.update { it.copy(childSettings = next, keyboardNudges = next.keyboardNudges, haptics = next.haptics) }
                        completeRemoteResumeIfReady()
                        effect = Effect.ChildSettingsChanged(next)
                    } else if (next.revision > current.revision) {
                        FamilyStore.update { it.copy(childSettings = next) }
                    }
                }
            }
            WireMessage.PARENT_HELLO -> if (role == DeviceRole.CHILD) {
                val a = b.optJSONArray("caps") ?: JSONArray()
                val caps = (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }.take(32).toSet()
                FamilyStore.update { s ->
                    // One parent that manages the moved settings is enough; an older second
                    // parent (no hello) never brings the local fallback back. 3.7.6: nor does it
                    // take away check-ins / answer notes another parent announced.
                    val merged = Caps.mergeParentHello(s.parentCaps, caps)
                    s.copy(parentCaps = merged, parentSeenAt = maxOf(s.parentSeenAt, incoming.message.sentAt.coerceAtMost(now)))
                }
            }
            WireMessage.AGREEMENT_UPDATE -> b.optJSONObject("agreement")?.let { a ->
                FamilyStore.update { it.copy(agreement = parseAgreement(a)) }
            }
            WireMessage.QUICK_ACTION -> if (role == DeviceRole.CHILD) {
                Quick.entries.firstOrNull { it.wire == b.optString("action") }?.let { q ->
                    // A parent phone whose clock runs ahead cannot start a pause in the future (2.7.0).
                    val at = b.optLong("at", now).coerceAtMost(now)
                    val minutes = b.optInt("minutes", 0).takeIf { it > 0 }
                    FamilyStore.update { apply(q, it, at, minutes) }
                }
            }
            WireMessage.PIN_UPDATE -> runCatching { // either direction; the vault keeps the newest
                effect = Effect.PinUpdate(
                    com.childsafety.engine.core.crypto.WireCrypto.unb64u(b.getString("salt")),
                    com.childsafety.engine.core.crypto.WireCrypto.unb64u(b.getString("hash")),
                    b.getInt("iter"), b.getLong("at")
                )
            }
            WireMessage.LOCATION -> if (role == DeviceRole.PARENT) {
                val l = ChildLocation(
                    b.optDouble("lat", Double.NaN), b.optDouble("lon", Double.NaN),
                    b.optDouble("accuracy", 0.0), b.optDouble("speed", -1.0), b.optLong("at")
                )
                // Only the newest position counts; a late, older one never moves the pin back. A
                // position from the future (wrong clock) or older than a day is not shown (2.7.0).
                val plausible = l.atMillis <= now + LOCATION_FUTURE_MS && now - l.atMillis < LOCATION_MAX_AGE_MS
                if (l.isValid && plausible && l.atMillis > (FamilyStore.state.value.location?.atMillis ?: 0L)) {
                    // 2.10.1: the same point also feeds the saved places (applyLocation).
                    effect = applyLocation(l)
                }
            }
            WireMessage.PROTECTION_UPDATE -> if (role == DeviceRole.CHILD) {
                b.optJSONObject("protection")?.let { o ->
                    val p = parseProtection(o)
                    // A late, older edit never overrides a newer one.
                    if (p.revision >= FamilyStore.state.value.protection.revision) {
                        FamilyStore.update { it.copy(protection = p) }
                        completeRemoteResumeIfReady()
                        effect = Effect.ProtectionChanged(p)
                    }
                }
            }
            WireMessage.APP_LIST -> if (role == DeviceRole.PARENT) {
                val a = b.optJSONArray("apps") ?: JSONArray()
                val apps = (0 until a.length()).mapNotNull { i ->
                    val o = a.optJSONObject(i) ?: return@mapNotNull null
                    val pkg = o.optString("p")
                    if (pkg.isBlank()) null else ChildApp(pkg, o.optString("l").ifBlank { pkg })
                }.sortedBy { it.label.lowercase() }
                FamilyStore.update { it.copy(childApps = apps) }
            }
            WireMessage.APP_LIST_REQUEST -> if (role == DeviceRole.CHILD) {
                effect = Effect.AppListRequested
            }
            // --- SOS 2.0 (4.0): shared incidents ---
            // 4.0.2 direction guard: sos_incident is child → family; only a PARENT receiver adopts
            // it. A second child in a legacy shared-key family must not adopt another child's
            // incident. The creating child's own incident is applied on the send path
            // (sosCreateIncident local echo), never via this receive path — the relay excludes the
            // sender — so the guard preserves the authenticated local echo.
            WireMessage.SOS_INCIDENT -> if (role == DeviceRole.PARENT) {
                val inc = SosRules.parseIncident(
                    b.optString("id").ifBlank { null },
                    b.optLong("createdAt"),
                    incoming.sender,
                    now
                )
                if (inc != null && FamilyStore.state.value.sosIncidents.none { it.incident.id == inc.id }) {
                    val state = SosIncidentState(inc)
                    FamilyStore.update { st ->
                        st.copy(sosIncidents = SosRules.pruneIncidents(listOf(state) + st.sosIncidents, now))
                    }
                    // 4.3.0 (§12): the child also opened a case at the dispatcher; its key came along.
                    if (DispatcherCaseWire.decodeKey(b.optString("caseKey")) != null) {
                        val case = DispatcherCase(inc.id, b.optString("caseKey"), incoming.sender, inc.createdAt)
                        FamilyStore.update { st -> DispatcherCaseRules.add(st.dispatcherCases, case, now)?.let { st.copy(dispatcherCases = it) } ?: st }
                    }
                    effect = Effect.SosIncidentOpened(inc)
                }
            }
            WireMessage.SOS_RESPONSE -> {
                val ev = SosRules.parseResponse(
                    b.optString("id").ifBlank { null },
                    b.optString("incidentId").ifBlank { null },
                    b.optString("response").ifBlank { null },
                    incoming.sender,
                    b.optString("alias").ifBlank { null },
                    b.optLong("atMillis"),
                    now
                )
                if (ev != null) {
                    val cur = FamilyStore.state.value.sosIncidents.firstOrNull { it.incident.id == ev.incidentId }
                    if (cur != null && cur.incident.isActive) {
                        val next = SosRules.applyResponse(cur.responses, ev)
                        if (next != null) {
                            FamilyStore.update { st ->
                                st.copy(sosIncidents = st.sosIncidents.map {
                                    if (it.incident.id != ev.incidentId) it else it.copy(responses = next)
                                })
                            }
                            effect = Effect.SosResponseReceived(ev)
                        }
                    }
                }
            }
            WireMessage.SOS_PRIMARY -> {
                val claim = SosRules.parsePrimaryClaim(
                    b.optString("id").ifBlank { null },
                    b.optString("incidentId").ifBlank { null },
                    incoming.sender,
                    b.optString("alias").ifBlank { null },
                    b.optLong("claimedAt"),
                    b.optString("supersedesId").ifBlank { null },
                    now
                )
                if (claim != null) {
                    val cur = FamilyStore.state.value.sosIncidents.firstOrNull { it.incident.id == claim.incidentId }
                    if (cur != null && cur.incident.isActive) {
                        val next = SosRules.applyPrimaryClaim(cur.primaryClaims, claim)
                        if (next != null) {
                            FamilyStore.update { st ->
                                st.copy(sosIncidents = st.sosIncidents.map {
                                    if (it.incident.id != claim.incidentId) it else it.copy(primaryClaims = next)
                                })
                            }
                            effect = Effect.SosPrimaryClaimReceived(claim)
                        }
                    }
                }
            }
            // 4.0: child-gated primary acceptance. Only the child who created the incident may
            // accept a claim; the claim must be PENDING. No notification effect — state update only.
            WireMessage.SOS_PRIMARY_ACCEPT -> {
                val parsed = SosRules.parsePrimaryAccept(
                    b.optString("incidentId").ifBlank { null },
                    b.optString("claimId").ifBlank { null },
                    b.optLong("acceptedAt"),
                    now
                )
                if (parsed != null) {
                    val (incidentId, claimId, _) = parsed
                    val cur = FamilyStore.state.value.sosIncidents.firstOrNull { it.incident.id == incidentId }
                    // Fail closed: incident must exist, be active, and be created by the
                    // authenticated sender (another child in a legacy shared-key family cannot
                    // accept). The claim must be PENDING.
                    if (cur != null && cur.incident.isActive && cur.incident.createdBy == incoming.sender) {
                        val next = SosRules.acceptClaim(cur.primaryClaims, claimId, now)
                        if (next != null) {
                            FamilyStore.update { st ->
                                st.copy(sosIncidents = st.sosIncidents.map {
                                    if (it.incident.id != incidentId) it else it.copy(primaryClaims = next)
                                })
                            }
                            // No new notification/alarm: state update only (documented in §10).
                            effect = Effect.SosPrimaryClaimReceived(
                                cur.primaryClaims.first { it.id == claimId }.copy(status = SosPrimaryClaimStatus.ACCEPTED)
                            )
                        }
                    }
                }
            }
            WireMessage.SOS_LOCATION -> if (role == DeviceRole.CHILD) {
                val share = SosRules.parseLocationShare(
                    b.optString("id").ifBlank { null },
                    b.optString("incidentId").ifBlank { null },
                    incoming.sender,
                    b.optDouble("lat", Double.NaN),
                    b.optDouble("lon", Double.NaN),
                    b.optDouble("accuracy", 0.0),
                    b.optLong("at"),
                    b.optLong("expiresAt"),
                    now
                )
                if (share != null) {
                    val cur = FamilyStore.state.value.sosIncidents.firstOrNull { it.incident.id == share.incidentId }
                    if (cur != null) {
                        val next = SosRules.applyLocationShare(cur.locationShares, share, now, cur.incident.isActive)
                        if (next != null) {
                            FamilyStore.update { st ->
                                st.copy(sosIncidents = st.sosIncidents.map {
                                    if (it.incident.id != share.incidentId) it else it.copy(locationShares = next)
                                })
                            }
                            effect = Effect.SosLocationReceived(share)
                        }
                    }
                }
            }
            WireMessage.SOS_CHAT -> {
                val s = FamilyStore.state.value
                val cur = s.sosIncidents.firstOrNull { it.incident.id == b.optString("incidentId") }
                // The capability belongs to the incident creator, not to whichever child heartbeat
                // happened to arrive last. A child receiver must also own the incident for free text.
                val localId = if (s.role == DeviceRole.CHILD && b.optString("kind") == SosChatKind.FREE_TEXT.name) {
                    localDeviceId()
                } else {
                    null
                }
                val freeTextAllowed = sosFreeTextAllowed(s, cur?.incident?.createdBy, localId, now)
                val msg = SosRules.parseChat(
                    b.optString("id").ifBlank { null },
                    b.optString("incidentId").ifBlank { null },
                    incoming.sender,
                    b.optString("alias").ifBlank { null },
                    b.optString("kind").ifBlank { null },
                    b.optString("text").ifBlank { null },
                    b.optLong("atMillis"),
                    now,
                    freeTextAllowed
                )
                if (msg != null) {
                    // 4.0.2 same-role guard: a CHILD sender may chat only into the incident it
                    // created (cur.incident.createdBy == authenticated sender) — a second child in
                    // a legacy shared-key family cannot inject chat into another child's incident.
                    // Parent senders are unchanged (parents coordinate); the role matrix and the
                    // send-path local echo are preserved.
                    if (cur != null &&
                        (msg.kind != SosChatKind.FREE_TEXT || s.role != DeviceRole.CHILD || cur.incident.createdBy == localId) &&
                        (incoming.senderRole != SosRules.ROLE_CHILD || cur.incident.createdBy == incoming.sender)
                    ) {
                        val next = SosRules.applyChat(cur.chat, msg, cur.incident.isActive)
                        if (next != null) {
                            FamilyStore.update { st ->
                                st.copy(sosIncidents = st.sosIncidents.map {
                                    if (it.incident.id != msg.incidentId) it else it.copy(chat = next)
                                })
                            }
                            effect = Effect.SosChatReceived(msg)
                        }
                    }
                }
            }
            WireMessage.SOS_RESOLVE -> {
                val incidentId = b.optString("incidentId").ifBlank { null }
                if (incidentId != null && SosIncident.isValidId(incidentId)) {
                    val cur = FamilyStore.state.value.sosIncidents.firstOrNull { it.incident.id == incidentId }
                    // 4.0.2: like sos_primary_accept — only the child that created the incident may
                    // resolve it (cur.incident.createdBy == authenticated sender). Another child in
                    // a legacy shared-key family, or a forged resolve, cannot end someone's incident.
                    if (cur != null && cur.incident.isActive && cur.incident.createdBy == incoming.sender) {
                        val resolvedAt = SosIncident.clampTimestamp(b.optLong("resolvedAt"), now)
                        FamilyStore.update { st ->
                            st.copy(sosIncidents = st.sosIncidents.map {
                                if (it.incident.id != incidentId) it
                                else SosRules.close(it, incoming.sender, resolvedAt)
                            })
                        }
                        effect = Effect.SosIncidentResolved(incidentId)
                    }
                }
            }
            // --- Dispatcher demo (4.1.0, docs/PAIRING_PROTOCOL.md §11) ---
            // DEMO ONLY: the dispatcher is simulated, not a real emergency service.
            WireMessage.DISPATCHER_CHAT -> {
                val msg = DispatcherRules.parseChat(
                    b.optString("id").ifBlank { null },
                    b.optString("incidentId").ifBlank { null },
                    incoming.sender,
                    b.optString("senderName").ifBlank { null },
                    b.optString("senderRole").ifBlank { null },
                    b.optString("message").ifBlank { null },
                    b.optLong("atMillis"),
                    now
                )
                if (msg != null) {
                    val next = DispatcherRules.applyChat(FamilyStore.state.value.dispatcherChat, msg)
                    if (next != null) {
                        FamilyStore.update { st -> st.copy(dispatcherChat = next) }
                        effect = Effect.DispatcherChatReceived(msg)
                    }
                }
            }
            WireMessage.DISPATCHER_STATUS -> {
                val update = DispatcherRules.parseStatus(
                    b.optString("incidentId").ifBlank { null },
                    b.optString("status").ifBlank { null },
                    b.optString("message").ifBlank { null },
                    if (b.has("estimatedArrivalMin")) b.optInt("estimatedArrivalMin") else null,
                    b.optLong("atMillis"),
                    now
                )
                if (update != null) {
                    val cur = FamilyStore.state.value.dispatcherStatuses[update.incidentId]
                    val next = DispatcherRules.applyStatus(cur, update)
                    if (next != null) {
                        FamilyStore.update { st ->
                            st.copy(dispatcherStatuses = st.dispatcherStatuses + (update.incidentId to next))
                        }
                        effect = Effect.DispatcherStatusReceived(next)
                    }
                }
            }
            // §11b: the child's quiet request (parents see it; never an alarm).
            WireMessage.DISPATCHER_REQUEST -> if (role == DeviceRole.PARENT) {
                val parsed = DispatcherRules.parseRequest(
                    b.optString("id").ifBlank { null },
                    if (b.has("active") && !b.isNull("active")) b.optBoolean("active") else null,
                    b.optLong("at"),
                    b.optDouble("lat", Double.NaN), b.optDouble("lon", Double.NaN),
                    incoming.sender, now
                )
                if (parsed != null) {
                    val (id, open) = parsed
                    val cur = FamilyStore.state.value.dispatcherRequests
                    if (open != null) {
                        DispatcherRules.applyRequestOpen(cur, open, now)?.let { next ->
                            FamilyStore.update { st -> st.copy(dispatcherRequests = next) }
                            effect = Effect.DispatcherRequestOpened(open)
                        }
                    } else {
                        DispatcherRules.applyRequestClose(cur, id, incoming.sender, SosIncident.clampTimestamp(b.optLong("at"), now))?.let { next ->
                            FamilyStore.update { st -> st.copy(dispatcherRequests = next) }
                        }
                    }
                }
            }
            WireMessage.WITNESS_REPORT_ALERT -> {
                val alert = DispatcherRules.parseWitnessReport(
                    b.optString("incidentId").ifBlank { null },
                    b.optString("reportId").ifBlank { null },
                    b.optBoolean("hasPhoto"),
                    b.optString("description").ifBlank { null },
                    b.optDouble("lat", Double.NaN),
                    b.optDouble("lon", Double.NaN),
                    b.optLong("atMillis"),
                    now
                )
                if (alert != null) {
                    val next = DispatcherRules.applyWitnessReport(FamilyStore.state.value.witnessReports, alert)
                    if (next != null) {
                        FamilyStore.update { st -> st.copy(witnessReports = next) }
                        effect = Effect.WitnessReportReceived(alert)
                    }
                }
            }
            WireMessage.HEARTBEAT -> if (role == DeviceRole.PARENT) {
                val before = FamilyStore.state.value.child
                val week = b.optJSONArray("week")?.let { a -> (0 until a.length()).map { a.optInt(it).coerceIn(0, 24 * 60) } } ?: emptyList()
                val sentAt = incoming.message.sentAt.takeIf { it > 0 }?.coerceAtMost(now) ?: now
                val status = before.copy(
                    lastSeenAt = maxOf(before.lastSeenAt, sentAt),
                    batteryPct = if (b.has("battery")) b.optInt("battery").coerceIn(0, 100) else before.batteryPct,
                    charging = if (b.has("charging")) b.optBoolean("charging") else before.charging,
                    versionCode = if (b.has("versionCode")) b.optInt("versionCode") else before.versionCode,
                    versionName = b.optString("versionName").ifBlank { before.versionName },
                    week = if (week.size == 7) week else before.week,
                    coveredToday = if (b.has("coveredToday")) b.optInt("coveredToday").coerceAtLeast(0) else before.coveredToday
                )
                val pct = status.batteryPct
                if (pct != null && pct <= BATTERY_ALERT_PCT && status.charging != true && (before.batteryPct ?: 100) > BATTERY_ALERT_PCT) {
                    effect = Effect.ChildBatteryLow(pct)
                }
                FamilyStore.update { s0 ->
                    // 2.17.0: what the child applied and runs. While this phone's own edit is still
                    // pending, its values stay on screen; afterwards the child's report wins, so a
                    // value set on the child before 2.17 (or by another parent) shows as it really is.
                    // Telemetry uses clamped sentAt above; authorization must see the RAW timestamp
                    // so a missing/zero value can never be turned into a fresh grant.
                    val s = applyChildReport(s0, b, incoming.sender, incoming.message.sentAt, now)
                    val limitsPending = s.childApplied?.let { it.limits < s.sent.limits } == true
                    val limitsPauseActive = s.protectionPauseBackup != null
                    s.copy(
                        child = status,
                        childProtectionRunning = if (b.has("screenProtection")) b.optBoolean("screenProtection") else s.childProtectionRunning,
                        childUsageAccess = if (b.has("usageAccess")) b.optBoolean("usageAccess") else s.childUsageAccess,
                        childName = if (limitsPending || limitsPauseActive) s.childName else cleanChildName(b.optString("childName")).ifBlank { s.childName },
                        // Mirror fields from the heartbeat, coerced like parseLimits: a buggy or
                        // tampered child build cannot wedge the parent's mirror with absurd values.
                        // A protection pause is the exception: its reported zeros are not an edit.
                        limits = if (limitsPending || limitsPauseActive) s.limits else s.limits.copy(
                            dailyLimitMinutes = b.optInt("limitMinutes", s.limits.dailyLimitMinutes)
                                .coerceIn(0, Limits.MAX_LIMIT_MINUTES)
                        ),
                        bonusMinutes = b.optInt("bonusMinutes", s.bonusMinutes).coerceIn(0, Limits.MAX_LIMIT_MINUTES),
                        bonusDay = b.optLong("bonusDay", s.bonusDay),
                        pauseUntil = b.optLong("pauseUntil", s.pauseUntil).coerceIn(0, now + 24 * 3_600_000L),
                        bedtimeFrom = b.optLong("bedtimeFrom", s.bedtimeFrom).coerceIn(0, now + 3_600_000L)
                    )
                }
                usage(b.optInt("usedMinutes"), week)
            }
        }
        // 2.17.0, child phone: when the parent's phone was last heard from (the PIN area shows
        // it). Only types a parent sends; the parent has no heartbeat, so this is its last message.
        if (role == DeviceRole.CHILD && incoming.message.type in FROM_PARENT && incoming.message.type != WireMessage.PARENT_HELLO) {
            val at = incoming.message.sentAt.coerceAtMost(now)
            if (at > FamilyStore.state.value.parentSeenAt) FamilyStore.update { it.copy(parentSeenAt = maxOf(it.parentSeenAt, at)) }
        }
        return effect
    }

    /**
     * 4.3.0 (§12): a message sealed with a case key. Only case types arrive here (the sync engine
     * drops the rest), and only the dispatcher this app was built for has the role DISPATCHER.
     */
    private fun handleCase(incoming: Incoming, caseId: String, now: Long): Effect {
        val b = incoming.message.body
        val s = FamilyStore.state.value
        val case = s.dispatcherCases.firstOrNull { it.incidentId == caseId } ?: return Effect.None
        val fromDispatcher = incoming.senderRole == DispatcherRules.ROLE_DISPATCHER
        // After the child ended its SOS its own phone keeps quiet about the case.
        val shown = s.role == DeviceRole.PARENT || DispatcherCaseRules.visibleToChild(case)
        when (incoming.message.type) {
            DispatcherCaseWire.STATUS -> {
                if (!fromDispatcher) return Effect.None
                val u = DispatcherCaseRules.parseStatus(
                    caseId, b.optString("status"), b.optString("organization"), b.optString("reason"), b.optString("note"), b.optLong("atMillis"), now
                ) ?: return Effect.None
                val next = DispatcherCaseRules.applyStatus(case, u) ?: return Effect.None
                FamilyStore.update { st -> st.copy(dispatcherCases = st.dispatcherCases.map { if (it.incidentId == caseId) next else it }) }
                return if (s.role == DeviceRole.PARENT) Effect.DispatcherCaseChanged(next) else Effect.None
            }
            DispatcherCaseWire.CHAT -> {
                if (!shown) return Effect.None
                val msg = DispatcherRules.parseChat(
                    b.optString("id"), caseId, incoming.sender, b.optString("senderName"), incoming.senderRole, b.optString("message"), b.optLong("atMillis"), now
                ) ?: return Effect.None
                val next = DispatcherRules.applyChat(s.dispatcherChat, msg) ?: return Effect.None
                FamilyStore.update { st -> st.copy(dispatcherChat = next) }
                return if (s.role == DeviceRole.PARENT) Effect.DispatcherChatReceived(msg) else Effect.None
            }
            DispatcherCaseWire.WITNESS -> {
                if (!fromDispatcher || !shown) return Effect.None
                val alert = DispatcherRules.parseWitnessReport(
                    caseId, b.optString("reportId"), b.optBoolean("hasPhoto"), b.optString("description"),
                    b.optDouble("lat", Double.NaN), b.optDouble("lon", Double.NaN), b.optLong("atMillis"), now
                ) ?: return Effect.None
                val next = DispatcherRules.applyWitnessReport(s.witnessReports, alert) ?: return Effect.None
                FamilyStore.update { st -> st.copy(witnessReports = next) }
                return Effect.WitnessReportReceived(alert)
            }
            else -> return Effect.None
        }
    }

    /** 4.3.0 (§12): the relay refused this case for good; the screens say the dispatcher does not have it. */
    fun dispatcherCaseRefused(caseId: String, code: String, opening: Boolean) = FamilyStore.update { st ->
        val case = st.dispatcherCases.firstOrNull { it.incidentId == caseId } ?: return@update st
        val next = DispatcherCaseRules.applyRefusal(case, code, opening) ?: return@update st
        st.copy(dispatcherCases = st.dispatcherCases.map { if (it.incidentId == caseId) next else it })
    }

    private val FROM_PARENT = setOf(
        WireMessage.TIME_ANSWER, WireMessage.PAUSE_ANSWER, WireMessage.LIMITS_UPDATE, WireMessage.AGREEMENT_UPDATE, WireMessage.QUICK_ACTION,
        WireMessage.PIN_UPDATE, WireMessage.PROTECTION_UPDATE, WireMessage.APP_LIST_REQUEST, WireMessage.CHILD_SETTINGS,
        WireMessage.PARENT_HELLO,
        // 4.0: SOS 2.0 types a parent sends (the child tracks parentSeenAt from these too).
        WireMessage.SOS_RESPONSE, WireMessage.SOS_PRIMARY, WireMessage.SOS_LOCATION, WireMessage.SOS_CHAT
    )

    /**
     * 2.17.0, parent phone: the heartbeat's report (caps, applied revisions, running values,
     * device status). Free-text authorization uses the authenticated sender and its high-water
     * [reportedAt] and [receivedAt]: future reports never grant or advance high-water, stale reports
     * cannot resurrect a grant, equal timestamps revoke fail-closed, and absent/capless newer reports
     * remove only that sender. Other telemetry keeps its existing optional-field semantics. Blank
     * identity/timestamp never preserves an earlier grant.
     */
    fun applyChildReport(
        s: FamilyState,
        b: JSONObject,
        senderId: String,
        reportedAt: Long,
        receivedAt: Long
    ): FamilyState {
        val capsArr = b.optJSONArray("caps")
        val caps = capsArr?.let { arr ->
            (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }.take(32).toSet()
        }
        val previousAt = s.sosFreeTextHeartbeatAt[senderId]
        val capabilityState = when {
            senderId.isBlank() -> s.copy(sosFreeTextChildIds = emptySet(), sosFreeTextHeartbeatAt = emptyMap())
            reportedAt <= 0L -> s.copy(
                // Revoke only the grant; keep high-water so an older delayed report cannot become new.
                sosFreeTextChildIds = s.sosFreeTextChildIds - senderId
            )
            reportedAt > receivedAt -> s.copy(
                // Future-dated authorization is invalid: revoke without advancing high-water.
                sosFreeTextChildIds = s.sosFreeTextChildIds - senderId
            )
            previousAt != null && reportedAt < previousAt -> s // delayed report: no authorization change
            previousAt == reportedAt -> s.copy( // equal/conflicting report: fail closed
                sosFreeTextChildIds = s.sosFreeTextChildIds - senderId,
                sosFreeTextHeartbeatAt = s.sosFreeTextHeartbeatAt + (senderId to reportedAt)
            )
            else -> s.copy(
                sosFreeTextChildIds = if (caps?.contains(Caps.SOS2_FREE_TEXT) == true) {
                    s.sosFreeTextChildIds + senderId
                } else {
                    s.sosFreeTextChildIds - senderId
                },
                sosFreeTextHeartbeatAt = s.sosFreeTextHeartbeatAt + (senderId to reportedAt)
            )
        }
        if (caps == null) return capabilityState
        val a = b.optJSONObject("applied")
        val applied = if (a == null) s.childApplied else AppliedRevisions(
            limits = a.optLong("limits").coerceAtLeast(0), protection = a.optLong("protection").coerceAtLeast(0),
            settings = a.optLong("settings").coerceAtLeast(0)
        )
        val reportedProtection = b.optJSONObject("protectionNow")?.let { parseProtection(it) }
        val reportedSettings = b.optJSONObject("settingsNow")?.let { parseSettings(it, s.childSettings) }
        // A different parent may have completed the resume. Only a current report proving both
        // protection and keyboard warnings are back may consume this phone's snapshot as well.
        val resumeConfirmed = applied != null && s.protectionPauseBackup != null &&
            reportedProtection?.enabled == true && reportedSettings?.keyboardNudges == true &&
            applied.protection >= s.protection.revision && applied.settings >= s.childSettings.revision
        var next = capabilityState.copy(
            childCaps = caps, childApplied = applied,
            childDevice = b.optJSONObject("device")?.let { parseDevice(it) } ?: s.childDevice,
            protectionPauseBackup = if (resumeConfirmed) null else s.protectionPauseBackup
        )
        if (applied != null) {
            // During a protection pause limitsNow is deliberately zeroed. It is not a new parent
            // edit and must not replace either the current desired rules or their local snapshot.
            if (applied.limits >= s.sent.limits && (s.protectionPauseBackup == null || resumeConfirmed)) {
                b.optJSONObject("limitsNow")?.let { l ->
                    // Name and the parent's own fields are not in limitsNow; only the rules are adopted.
                    next = next.copy(limits = parseLimits(l).let { p ->
                        if (l.has("allowedApps")) p else p.copy(alwaysAllowed = s.limits.alwaysAllowed)
                    })
                }
            }
            if (applied.protection >= s.sent.protection && reportedProtection != null) {
                next = next.copy(protection = reportedProtection)
            }
            if (applied.settings >= s.sent.settings && reportedSettings != null) {
                next = next.copy(childSettings = reportedSettings.copy(revision = maxOf(applied.settings, s.childSettings.revision)))
            }
        }
        return next
    }

    private const val LOCATION_FUTURE_MS = 5 * 60_000L
    private const val LOCATION_MAX_AGE_MS = 24 * 3_600_000L
    /** The parent is told once when the child's battery falls to this (2.7.0). */
    const val BATTERY_ALERT_PCT = 10

    // --- JSON in the iOS (Codable) shape ---

    /**
     * [withAllowed] (2.17.0): add `allowedApps`. A parent adds it only after the child's phone
     * reported its own list ([Caps.ALLOWED_APPS]), so a list a 2.16 parent filled with its own
     * apps never replaces the child's. The old `alwaysAllowed` key stays for older readers.
     */
    fun limitsJson(
        l: Limits,
        withName: Boolean = true,
        withAllowed: Boolean = FamilyStore.state.value.let { it.role == DeviceRole.PARENT && Caps.ALLOWED_APPS in it.childCaps }
    ): JSONObject = JSONObject()
        .apply {
            // The parent names the child; the child's phone shows that name.
            val s = FamilyStore.state.value
            if (withName && s.role == DeviceRole.PARENT && s.childName.isNotBlank()) put("childName", s.childName)
            if (withAllowed) put("allowedApps", JSONArray(l.alwaysAllowed.sorted()))
        }
        .put("dailyLimitMinutes", l.dailyLimitMinutes)
        .put("downtime", JSONObject().put("startMinute", l.downtime.startMinute).put("endMinute", l.downtime.endMinute).put("enabled", l.downtime.enabled))
        .put("alwaysAllowed", JSONArray(l.alwaysAllowed.toList()))
        .put("blockedCategories", JSONArray(l.blockedCategories.map { it.name }))
        // 2.7.0; an older app ignores both and keeps the weekday rules every day.
        .put("weekendLimitMinutes", l.weekendLimitMinutes)
        .put("downtimeWeekends", l.downtimeWeekends)
        // 2.10.1: school time. An older app ignores these keys and simply has no school block,
        // which is the safe direction (no unexpected blocking on an older phone).
        .put("school", JSONObject().put("startMinute", l.school.startMinute).put("endMinute", l.school.endMinute).put("enabled", l.school.enabled))
        .put("schoolBlocked", JSONArray(l.schoolBlocked.map { it.name }))

    fun parseLimits(o: JSONObject): Limits {
        val d = o.optJSONObject("downtime") ?: JSONObject()
        val sc = o.optJSONObject("school") ?: JSONObject()
        val weekend = o.optInt("weekendLimitMinutes", Limits.SAME_AS_WEEKDAY)
        return Limits(
            dailyLimitMinutes = o.optInt("dailyLimitMinutes", 120).coerceIn(0, Limits.MAX_LIMIT_MINUTES),
            weekendLimitMinutes = if (weekend < 0) Limits.SAME_AS_WEEKDAY else weekend.coerceAtMost(Limits.MAX_LIMIT_MINUTES),
            downtimeWeekends = o.optBoolean("downtimeWeekends", true),
            downtime = Schedule(d.optInt("startMinute", 21 * 60), d.optInt("endMinute", 7 * 60), d.optBoolean("enabled", true)),
            // A parent app older than 2.10.1 sends no school keys: the defaults (off) are what it meant.
            school = Schedule(sc.optInt("startMinute", 8 * 60), sc.optInt("endMinute", 14 * 60), sc.optBoolean("enabled", false)),
            schoolBlocked = o.optJSONArray("schoolBlocked")?.let { a ->
                (0 until a.length()).mapNotNull { i -> AppCategory.entries.firstOrNull { it.name == a.optString(i) } }.toSet()
            } ?: Limits.DEFAULT_SCHOOL_BLOCKED,
            // App lists are device-bound: `alwaysAllowed` from a 2.16 parent named the parent's own
            // apps, so it is never read. 2.17.0 parents send `allowedApps`, picked from the child's
            // own app list; without it the local list stays.
            alwaysAllowed = o.optJSONArray("allowedApps")?.let { a ->
                (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() }.take(MAX_APPS).toSet()
            } ?: FamilyStore.state.value.limits.alwaysAllowed,
            blockedCategories = (o.optJSONArray("blockedCategories") ?: JSONArray()).let { a ->
                (0 until a.length()).mapNotNull { i -> AppCategory.entries.firstOrNull { it.name == a.optString(i) } }.toSet()
            }
        )
    }

    fun protectionJson(p: ScreenProtection): JSONObject = JSONObject()
        .put("enabled", p.enabled)
        .put("allApps", p.allApps)
        .put("apps", JSONArray(p.watchedApps.sorted()))
        .put("frequency", p.frequency.name)
        // 2.10.1: the family DNS filter. Always written — an empty string is a real value ("off"),
        // so a parent switching the filter off reaches the child's phone just like switching it on.
        .put("familyDns", p.familyDns)
        .put("revision", p.revision)

    fun parseProtection(o: JSONObject): ScreenProtection {
        val apps = o.optJSONArray("apps") ?: JSONArray()
        return ScreenProtection(
            enabled = o.optBoolean("enabled"),
            allApps = o.optBoolean("allApps", true),
            watchedApps = (0 until apps.length()).map { apps.optString(it) }.filter { it.isNotBlank() }.toSet(),
            frequency = ScanFrequency.from(o.optString("frequency")),
            // An unknown provider id means off: the child's phone must never open a tunnel to a
            // resolver it does not know, and a newer parent must not break an older child app.
            familyDns = o.optString("familyDns").takeIf { it in DNS_PROVIDER_IDS }.orEmpty(),
            revision = o.optLong("revision")
        )
    }

    /** Provider ids `ScreenProtection.familyDns` may carry (see `dns/DnsPacket.kt`, `DnsProvider`). */
    private val DNS_PROVIDER_IDS = setOf("cleanbrowsing", "adguard", "cloudflare")

    fun agreementJson(a: Agreement): JSONObject = JSONObject()
        .put("rules", JSONArray(a.rules))
        .apply {
            a.parentConfirmedAt?.let { put("parentConfirmedAt", it) }
            a.childConfirmedAt?.let { put("childConfirmedAt", it) }
        }

    fun parseAgreement(o: JSONObject): Agreement {
        val rules = o.optJSONArray("rules") ?: JSONArray()
        return Agreement(
            (0 until rules.length()).map { rules.optString(it) },
            o.optLong("parentConfirmedAt").takeIf { it > 0 },
            o.optLong("childConfirmedAt").takeIf { it > 0 }
        ).sanitized()
    }
}
