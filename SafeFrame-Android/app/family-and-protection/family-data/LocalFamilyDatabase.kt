package com.childsafety.engine.family

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local, private storage for everything the family sets up. One JSON document in app-private
 * SharedPreferences (allowBackup=false); the keyboard service shares it because it runs in
 * the same process. No content is ever stored: signals are category + time + severity only.
 *
 * 2.18.0, several children on a parent phone: one document per child ("slot",
 * [com.childsafety.engine.core.sync.Household.slotOf]). The primary child keeps the original
 * [KEY_STATE] (a 2.17 phone needs no migration, a child's phone only ever has that one); the
 * others are `state@<familyId>`. [state] is the selected child, or the child of the current
 * [HouseholdScope] (a sync round working on another child).
 */
object FamilyStore {

    private const val PREFS = "safeframe_family_v1"
    private const val KEY_STATE = "state"
    private const val KEY_ACTIVE = "active_slot"
    private const val MAX_SIGNALS = 200
    /** 2.7.0: signals and answered requests older than this are forgotten (privacy, smaller state). */
    const val RETENTION_MS = 30L * 24 * 3_600_000L
    private const val PRIMARY = com.childsafety.engine.core.sync.Household.PRIMARY_SLOT

    private var prefs: SharedPreferences? = null
    /**
     * 4.0.8: process-local dedup keys per signal category (the keyboard's text hashes). Never
     * persisted, never synced; empty after a process restart, which only costs one merged repeat.
     * Guarded by the same monitor as [update] (only ever touched inside recordSignal's transform).
     */
    private val signalKeys = HashMap<SignalCategory, Int>()
    /** What the screens show: always the selected child's document. */
    private val _state = MutableStateFlow(FamilyState())
    private val view: StateFlow<FamilyState> = _state.asStateFlow() // one stable object for collectAsState
    /** Every loaded child's document by slot; the selected one is also mirrored in [_state]. */
    private val slots = HashMap<String, MutableStateFlow<FamilyState>>()
    @Volatile private var activeSlot: String = PRIMARY
    private val _revision = MutableStateFlow(0L)
    /** 2.18.0: changes whenever any child's document or the selection changes (the switcher). */
    val revision: StateFlow<Long> = _revision.asStateFlow()

    /** The selected child, or the child the current [HouseholdScope] works on. */
    val state: StateFlow<FamilyState>
        get() {
            val scoped = HouseholdScope.get()?.slot
            return if (scoped == null || scoped == activeSlot) view else slotFlow(scoped)
        }

    /** The selected child's slot ([PRIMARY] on a child's phone and with one child). */
    val selectedSlot: String get() = activeSlot

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        // 3.7.10: Direct Boot (lock screen right after reboot): credential-encrypted prefs are not
        // available yet; leave prefs null so the real load runs once ACTION_USER_UNLOCKED fires.
        if (!com.childsafety.engine.ChildSafetyApplication.isUserUnlocked(context)) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        slots[PRIMARY] = MutableStateFlow(load(p, PRIMARY))
        activeSlot = p.getString(KEY_ACTIVE, PRIMARY)?.takeIf { it == PRIMARY || p.contains(keyOf(it)) } ?: PRIMARY
        _state.value = slotFlow(activeSlot).value
    }

    private fun keyOf(slot: String) = if (slot == PRIMARY) KEY_STATE else "$KEY_STATE@$slot"

    private fun load(p: SharedPreferences, slot: String): FamilyState =
        p.getString(keyOf(slot), null)?.let { runCatching { decode(JSONObject(it)) }.getOrNull() }
            ?.let { prune(it, System.currentTimeMillis()) }
            ?: FamilyState()

    @Synchronized
    private fun slotFlow(slot: String): MutableStateFlow<FamilyState> =
        slots.getOrPut(slot) { MutableStateFlow(prefs?.let { load(it, slot) } ?: FamilyState()) }

    /** One child's document without selecting it (the child switcher, notifications). */
    fun stateOf(slot: String): FamilyState = slotFlow(slot).value

    /** 2.18.0: shows [slot]'s child on every screen. */
    @Synchronized
    fun select(slot: String) {
        activeSlot = slot
        _state.value = slotFlow(slot).value
        _revision.value = _revision.value + 1
        prefs?.edit()?.putString(KEY_ACTIVE, slot)?.apply()
    }

    /**
     * 2.18.0: a new child's document. Settings that belong to the parent and this phone (role,
     * onboarding, notification choices, haptics, saved places) come from [from]; everything about
     * the child starts empty, as on a first pairing.
     */
    @Synchronized
    fun createSlot(slot: String, from: FamilyState, replace: Boolean = false) {
        if (!replace && prefs?.contains(keyOf(slot)) == true) return
        val fresh = FamilyState(
            onboarded = from.onboarded, role = from.role, notify = from.notify, haptics = from.haptics,
            places = from.places
        )
        slotFlow(slot).value = fresh
        if (slot == activeSlot) _state.value = fresh
        persist(slot, fresh)
    }

    /** 2.18.0: forgets a removed child's document. */
    @Synchronized
    fun deleteSlot(slot: String) {
        if (slot == PRIMARY) return
        slots.remove(slot)
        prefs?.edit()?.remove(keyOf(slot))?.apply()
        if (activeSlot == slot) select(PRIMARY)
    }

    /**
     * 2.18.0: the primary child was removed: [slot]'s child becomes primary and its document moves
     * to [KEY_STATE] (Household.promotedBy).
     */
    @Synchronized
    fun promoteToPrimary(slot: String) {
        val moved = slotFlow(slot).value
        slots.remove(slot)
        prefs?.edit()?.remove(keyOf(slot))?.apply()
        slotFlow(PRIMARY).value = moved
        persist(PRIMARY, moved)
        if (activeSlot == slot || activeSlot == PRIMARY) select(PRIMARY)
    }

    private fun persist(slot: String, s: FamilyState) {
        _revision.value = _revision.value + 1
        prefs?.edit()?.putString(keyOf(slot), encode(s).toString())?.apply()
    }

    /** Synchronously commits the current slot to disk (used by background widget callbacks). */
    @Synchronized
    fun commitNow() {
        val slot = HouseholdScope.get()?.slot ?: activeSlot
        val s = slotFlow(slot).value
        prefs?.edit()?.putString(keyOf(slot), encode(s).toString())?.commit()
    }

    /**
     * Drops signals and finished requests older than [RETENTION_MS] and marks requests nobody
     * answered within [TimeRequest.EXPIRY_MS] as expired. Pure; applied on load and on new requests.
     */
    fun prune(s: FamilyState, now: Long): FamilyState {
        val signals = s.signals.filter { now - it.atMillis < RETENTION_MS }
        val requests = s.requests
            .filter { it.status == RequestStatus.PENDING || now - it.requestedAt < RETENTION_MS }
            .map { if (it.isStale(now)) it.copy(status = RequestStatus.EXPIRED) else it }
        // 3.7.6: check-ins follow the signals' retention.
        val checkIns = s.checkIns.filter { now - it.atMillis < RETENTION_MS }
        // 4.0: SOS incidents have their own (shorter post-resolution) retention.
        val sosIncidents = SosRules.pruneIncidents(s.sosIncidents, now)
        val dispatcherRequests = com.childsafety.engine.family.DispatcherRules.pruneRequests(s.dispatcherRequests, now)
        // 4.3.0: a dispatcher case that is dropped takes its key and its conversation along.
        val cases = com.childsafety.engine.family.DispatcherCaseRules.prune(s.dispatcherCases, now)
        val dropped = s.dispatcherCases.map { it.incidentId }.toSet() - cases.map { it.incidentId }.toSet()
        return if (signals.size == s.signals.size && requests == s.requests && checkIns.size == s.checkIns.size
            && sosIncidents.size == s.sosIncidents.size && dispatcherRequests.size == s.dispatcherRequests.size && dropped.isEmpty()) s
        else s.copy(
            signals = signals, requests = requests, checkIns = checkIns, sosIncidents = sosIncidents, dispatcherRequests = dispatcherRequests,
            dispatcherCases = cases, dispatcherChat = s.dispatcherChat.filterNot { it.incidentId in dropped },
            witnessReports = s.witnessReports.filterNot { it.incidentId in dropped }
        )
    }

    /** Child phone: one more "the protection covered something" for today's count (2.7.0). */
    fun countCovered(now: Long = System.currentTimeMillis()) = update { s ->
        val today = LimitPolicy.dayKey(now)
        s.copy(coveredToday = (if (s.coveredDay == today) s.coveredToday else 0) + 1, coveredDay = today)
    }

    fun coveredToday(s: FamilyState, now: Long): Int = if (s.coveredDay == LimitPolicy.dayKey(now)) s.coveredToday else 0

    /** Changes the selected child's document, or the current [HouseholdScope]'s. */
    @Synchronized
    fun update(transform: (FamilyState) -> FamilyState) {
        val slot = HouseholdScope.get()?.slot ?: activeSlot
        val flow = slotFlow(slot)
        val next = transform(flow.value)
        flow.value = next
        if (slot == activeSlot) _state.value = next
        persist(slot, next)
    }

    /**
     * Demo mode only (debug builds, `sf_demo`): changes the in-memory state exactly like
     * [update], so every screen recomposes at once, but never writes the SharedPreferences
     * document. A process restart therefore returns to the real family state, and a real
     * sync round that persists for another reason cannot be silently overwritten by a demo
     * tap either — the next real [update] still starts from whatever is on disk then.
     * The revision still advances so revision-collecting surfaces (widgets) redraw.
     */
    @Synchronized
    fun updateMemoryOnly(transform: (FamilyState) -> FamilyState) {
        val slot = HouseholdScope.get()?.slot ?: activeSlot
        val flow = slotFlow(slot)
        val next = transform(flow.value)
        flow.value = next
        if (slot == activeSlot) _state.value = next
        _revision.value = _revision.value + 1
    }

    /**
     * Demo mode only: drops every in-memory document and re-reads the real ones from disk,
     * reversing [updateMemoryOnly] without a process restart. Slot flows reload lazily from the
     * same SharedPreferences on next use, so nothing real is lost. No-op before [init].
     */
    @Synchronized
    fun reloadFromDisk() {
        val p = prefs ?: return
        slots.clear()
        activeSlot = p.getString(KEY_ACTIVE, PRIMARY)?.takeIf { it == PRIMARY || p.contains(keyOf(it)) } ?: PRIMARY
        _state.value = slotFlow(activeSlot).value
        _revision.value = _revision.value + 1
    }

    /**
     * Called by the keyboard and the limit guard. Repeats within 10 minutes are merged
     * ([SignalDedup]).
     *
     * 4.0.8: [dedupKey] is a content-derived key (the keyboard passes the classified text's
     * hash): a keyed signal merges only into a recent same-category signal with the SAME key, so
     * a different risky text is a new signal while the same text re-submitted still merges. The
     * key lives only in the process-local [signalKeys] map — never in [SafetySignal], never
     * persisted, never synced; the parent still sees category + time + severity only.
     */
    fun recordSignal(
        category: SignalCategory,
        severity: Severity,
        now: Long = System.currentTimeMillis(),
        dedupKey: Int = 0
    ) = update { s ->
        val recent = s.signals.firstOrNull {
            it.category == category && now - it.atMillis < SignalDedup.DEDUP_MS
        }
        val merge = recent != null && SignalDedup.merges(
            recent.atMillis, now, signalKeys[category] ?: 0, dedupKey
        )
        val signals = if (merge) {
            if (severity > recent.severity) s.signals.map { if (it === recent) it.copy(severity = severity) else it }
            else s.signals
        } else {
            (listOf(SafetySignal(category, severity, now)) + s.signals).take(MAX_SIGNALS)
        }
        if (!merge) signalKeys[category] = dedupKey
        s.copy(signals = signals)
    }

    fun addBonusMinutes(minutes: Int, now: Long = System.currentTimeMillis()) = update { s ->
        val today = LimitPolicy.dayKey(now)
        val current = if (s.bonusDay == today) s.bonusMinutes else 0
        s.copy(bonusMinutes = current + minutes, bonusDay = today)
    }

    /** The child asks for any number of minutes (clamped to 5–120); one pending time request at a time. */
    fun requestMoreTime(minutes: Int, reason: RequestReason? = null, now: Long = System.currentTimeMillis()) = update { raw ->
        val s = prune(raw, now) // a request nobody answered for 2 hours no longer blocks a new one
        val m = minutes.coerceIn(TimeRequest.MIN_MINUTES, TimeRequest.MAX_MINUTES)
        if (s.requests.any { !it.isProtectionPause && it.status == RequestStatus.PENDING }) s
        else {
            val id = uniqueRequestId(s.requests, now)
            s.copy(requests = (listOf(TimeRequest(id, m, now, reason = reason, kind = RequestKind.MORE_TIME)) + s.requests).take(50))
        }
    }

    /**
     * 3.7.0: the child asks for "Szünet" — turning AI screen protection off. Separate from extra
     * time requests: one pending pause request at a time, zero minutes, never adds bonus time.
     */
    fun requestProtectionPause(now: Long = System.currentTimeMillis()) = update { raw ->
        val s = prune(raw, now)
        if (s.requests.any { it.isProtectionPause && it.status == RequestStatus.PENDING }) s
        else {
            val id = uniqueRequestId(s.requests, now)
            s.copy(requests = (listOf(TimeRequest(id, 0, now, kind = RequestKind.PROTECTION_PAUSE)) + s.requests).take(50))
        }
    }

    private fun uniqueRequestId(existing: List<TimeRequest>, now: Long): Long {
        var id = now.coerceAtLeast(1L)
        val taken = existing.mapTo(HashSet(existing.size)) { it.id }
        while (id in taken) id++
        return id
    }

    /**
     * The parent approves (optionally with a different amount for time requests) or declines.
     * [note] (3.7.6): the parent's optional short note, kept on the request ([AnswerNote.clean]).
     */
    fun answerRequest(id: Long, approve: Boolean, grantedMinutes: Int? = null, now: Long = System.currentTimeMillis(), note: String? = null) {
        val request = state.value.requests.firstOrNull { it.id == id } ?: return
        // Answered once: a late retry never grants twice (an expired request may still be answered).
        if (!request.canBeAnswered) return
        val cleanNote = AnswerNote.clean(note)
        if (request.isProtectionPause) {
            update { s ->
                val updated = s.requests.map {
                    if (it.id != id) it
                    else it.copy(status = if (approve) RequestStatus.APPROVED else RequestStatus.DENIED, grantedMinutes = null, parentNote = cleanNote)
                }
                if (approve) {
                    // 3.7.11: "Leállítás" turns off censorship, keyboard nudges/warnings (keeping
                    // SafeFrame Keyboard active), and all screen-time limits until the parent turns
                    // them back on. Never stamp the child's local clock onto parent-owned revisions:
                    // if the child's clock runs ahead, a local timestamp would cause later parent
                    // resume/protection/settings updates to be dropped as "older".
                    s.copy(
                        requests = updated,
                        protectionPauseBackup = s.protectionPauseBackup ?: ProtectionPauseBackup(s.limits, s.limitsRevision),
                        protection = s.protection.copy(enabled = false),
                        screenProtectionEnabled = false,
                        keyboardNudges = false,
                        childSettings = s.childSettings.copy(keyboardNudges = false),
                        limits = s.limits.pausedForProtectionStop()
                    )
                } else {
                    s.copy(requests = updated)
                }
            }
            return
        }
        val granted = (grantedMinutes ?: request.minutes).coerceIn(TimeRequest.MIN_MINUTES, TimeRequest.MAX_MINUTES)
        update { s ->
            s.copy(requests = s.requests.map {
                if (it.id != id) it
                else if (approve) it.copy(status = RequestStatus.APPROVED, grantedMinutes = granted, parentNote = cleanNote)
                else it.copy(status = RequestStatus.DENIED, parentNote = cleanNote)
            })
        }
        if (approve) addBonusMinutes(granted, now)
    }

    /**
     * Parent-side answer transition. The status check and the write happen in the same
     * [update] critical section; the caller sends a wire message only when this returns true.
     * A repeated tap therefore cannot send a second answer or a second protection update.
     */
    fun answerParentRequest(
        id: Long,
        approve: Boolean,
        grantedMinutes: Int? = null,
        note: String? = null
    ): Boolean {
        var accepted = false
        val cleanNote = AnswerNote.clean(note)
        update { s ->
            val request = s.requests.firstOrNull { it.id == id }
            if (request == null || !request.canBeAnswered) return@update s
            accepted = true
            val granted = (grantedMinutes ?: request.minutes).coerceIn(TimeRequest.MIN_MINUTES, TimeRequest.MAX_MINUTES)
            s.copy(
                requests = s.requests.map {
                    if (it.id != id) it
                    else if (request.isProtectionPause) {
                        it.copy(
                            status = if (approve) RequestStatus.APPROVED else RequestStatus.DENIED,
                            grantedMinutes = null,
                            parentNote = cleanNote
                        )
                    } else if (approve) {
                        it.copy(status = RequestStatus.APPROVED, grantedMinutes = granted, parentNote = cleanNote)
                    } else {
                        it.copy(status = RequestStatus.DENIED, parentNote = cleanNote)
                    }
                },
                protectionPauseBackup = if (approve && request.isProtectionPause) {
                    s.protectionPauseBackup ?: ProtectionPauseBackup(s.limits, s.limitsRevision)
                } else {
                    s.protectionPauseBackup
                }
            )
        }
        return accepted
    }

    @Synchronized
    fun wipe() {
        prefs?.edit()?.clear()?.apply()
        slots.clear()
        slots[PRIMARY] = MutableStateFlow(FamilyState())
        activeSlot = PRIMARY
        _state.value = FamilyState()
    }

    // --- JSON ---

    /** Internal for the local persistence round-trip unit test; no wire or relay representation. */
    internal fun encode(s: FamilyState): JSONObject = JSONObject().apply {
        put("onboarded", s.onboarded)
        put("role", s.role.name)
        put("childName", s.childName)
        put("limits", JSONObject().apply {
            put("daily", s.limits.dailyLimitMinutes)
            put("dtStart", s.limits.downtime.startMinute)
            put("dtEnd", s.limits.downtime.endMinute)
            put("dtOn", s.limits.downtime.enabled)
            put("allowed", JSONArray(s.limits.alwaysAllowed.toList()))
            put("blocked", JSONArray(s.limits.blockedCategories.map { it.name }))
            put("weekend", s.limits.weekendLimitMinutes)
            put("dtWeekends", s.limits.downtimeWeekends)
            // 2.10.1: school time. Written unconditionally so an older build reading this file
            // simply ignores the keys, and a newer build never loses a window a parent set.
            put("schoolStart", s.limits.school.startMinute)
            put("schoolEnd", s.limits.school.endMinute)
            put("schoolOn", s.limits.school.enabled)
            put("schoolBlocked", JSONArray(s.limits.schoolBlocked.map { it.name }))
        })
        put("agreement", JSONObject().apply {
            put("rules", JSONArray(s.agreement.rules))
            put("parentAt", s.agreement.parentConfirmedAt ?: 0L)
            put("childAt", s.agreement.childConfirmedAt ?: 0L)
        })
        put("signals", JSONArray().apply {
            s.signals.forEach {
                put(
                    JSONObject().put("c", it.category.name).put("s", it.severity.name).put("t", it.atMillis)
                        // 4.0.2: the SOS signal's own fix survives a process restart (round-trip
                        // tested). Same shape as the state location below; absent when null.
                        .apply {
                            it.location?.let { loc ->
                                put("loc", JSONObject().put("lat", loc.latitude).put("lon", loc.longitude)
                                    .put("acc", loc.accuracy).put("spd", loc.speed).put("t", loc.atMillis))
                            }
                        }
                )
            }
        })
        put("requests", JSONArray().apply {
            s.requests.forEach {
                put(
                    JSONObject().put("id", it.id).put("m", it.minutes).put("t", it.requestedAt).put("st", it.status.name)
                        .put("r", it.reason?.name ?: "").put("g", it.grantedMinutes ?: 0)
                        .put("k", it.kind.name)
                        .apply { it.parentNote?.let { n -> put("n", n) } }
                )
            }
        })
        put("bonus", s.bonusMinutes)
        put("bonusDay", s.bonusDay)
        put("pauseUntil", s.pauseUntil)
        put("bedtimeFrom", s.bedtimeFrom)
        put("nudges", s.keyboardNudges)
        put("screen", s.screenProtectionEnabled)
        put("protection", com.childsafety.engine.sync.FamilyActions.protectionJson(s.protection))
        // Local only: preserves the pre-pause limits and their revision across a restart.
        s.protectionPauseBackup?.let { backup ->
            put("protectionPauseBackup", JSONObject()
                .put("limits", com.childsafety.engine.sync.FamilyActions.limitsJson(backup.limits, withName = false, withAllowed = true))
                .apply { backup.limitsRevision?.let { put("limitsRevision", it) } })
        }
        put("childApps", JSONArray().apply { s.childApps.forEach { put(JSONObject().put("p", it.packageName).put("l", it.label)) } })
        s.childProtectionRunning?.let { put("childScreen", it) }
        s.childUsageAccess?.let { put("childUsage", it) }
        s.location?.let {
            put("loc", JSONObject().put("lat", it.latitude).put("lon", it.longitude).put("acc", it.accuracy).put("spd", it.speed).put("t", it.atMillis))
        }
        put("seenAt", s.signalsSeenAt)
        // 2.10.1: the parent's saved places. They live only on this phone (never in an envelope,
        // never on the relay), so this file is their only home — without these keys a restart
        // silently loses them.
        put("places", JSONArray().apply {
            s.places.forEach {
                put(
                    JSONObject().put("id", it.id).put("n", it.name).put("lat", it.latitude)
                        .put("lon", it.longitude).put("r", it.radiusM)
                )
            }
        })
        put("inside", JSONArray(s.insidePlaces.toList()))
        put("child", JSONObject().apply {
            val c = s.child
            put("seen", c.lastSeenAt)
            c.batteryPct?.let { put("bat", it) }
            c.charging?.let { put("chg", it) }
            c.versionCode?.let { put("vc", it) }
            c.versionName?.let { put("vn", it) }
            put("week", JSONArray(c.week))
            c.coveredToday?.let { put("cov", it) }
        })
        put("covered", s.coveredToday)
        put("coveredDay", s.coveredDay)
        put("notify", JSONObject().put("quiet", s.notify.quietHours).put("high", s.notify.onlyHigh))
        put("haptics", s.haptics)
        // 2.17.0: remote control of the child phone (family/RemoteControl.kt).
        put("childSettings", com.childsafety.engine.sync.FamilyActions.settingsJson(s.childSettings))
        put("sent", JSONObject().put("l", s.sent.limits).put("p", s.sent.protection).put("s", s.sent.settings))
        s.childApplied?.let { put("applied", JSONObject().put("l", it.limits).put("p", it.protection).put("s", it.settings)) }
        put("childCaps", JSONArray(s.childCaps.sorted()))
        put("sosFreeTextChildIds", JSONArray(s.sosFreeTextChildIds.sorted()))
        put("sosFreeTextHeartbeatAt", JSONObject().apply {
            s.sosFreeTextHeartbeatAt.forEach { (deviceId, atMillis) -> put(deviceId, atMillis) }
        })
        put("childDevice", com.childsafety.engine.sync.FamilyActions.deviceJson(s.childDevice))
        put("appliedLimitsRev", s.appliedLimitsRev)
        put("parentCaps", JSONArray(s.parentCaps.sorted()))
        put("parentSeenAt", s.parentSeenAt)
        put("familyChildren", s.familyChildren)
        // 3.7.6: check-ins (kind, time and a place name only).
        put("checkIns", JSONArray().apply {
            s.checkIns.forEach {
                put(JSONObject().put("id", it.id).put("k", it.kind.name).put("t", it.atMillis).apply { it.place?.let { p -> put("p", p) } })
            }
        })
        // 4.1.0 dispatcher demo: the chat (last 200) and the newest status per incident.
        put("dispatcherChat", JSONArray().apply {
            s.dispatcherChat.takeLast(200).forEach { m ->
                put(JSONObject().put("id", m.id).put("inc", m.incidentId).put("snd", m.senderId).put("n", m.senderName)
                    .put("r", m.senderRole.name).put("m", m.message).put("t", m.atMillis))
            }
        })
        put("dispatcherStatuses", JSONArray().apply {
            s.dispatcherStatuses.values.sortedByDescending { it.atMillis }.take(50).forEach { u ->
                put(JSONObject().put("inc", u.incidentId).put("s", u.status.name).put("t", u.atMillis).apply {
                    u.message?.let { put("m", it) }
                    u.estimatedArrivalMin?.let { put("eta", it) }
                })
            }
        })
        put("witnessReports", JSONArray().apply {
            s.witnessReports.take(com.childsafety.engine.family.DispatcherRules.MAX_WITNESS_REPORTS).forEach { w ->
                put(JSONObject().put("inc", w.incidentId).put("rid", w.reportId).put("hp", w.hasPhoto).put("t", w.atMillis).apply {
                    w.description?.let { put("d", it) }
                    if (w.lat != null && w.lon != null) { put("lat", w.lat); put("lon", w.lon) }
                })
            }
        })
        // §11b: the child's quiet dispatcher requests (id, device, times, an optional position).
        put("dispatcherRequests", JSONArray().apply {
            s.dispatcherRequests.forEach { r ->
                put(JSONObject().put("id", r.id).put("by", r.createdBy).put("at", r.createdAt).apply {
                    r.closedAt?.let { put("closed", it) }
                    if (r.lat != null && r.lon != null) { put("lat", r.lat); put("lon", r.lon) }
                })
            }
        })
        // 4.3.0 (§12): the dispatcher's cases, each with the key of that one case, and the switch.
        put("dispatcherCases", JSONArray().apply {
            s.dispatcherCases.forEach { c ->
                put(JSONObject().put("inc", c.incidentId).put("k", c.key).put("by", c.createdBy).put("at", c.openedAt).put("sAt", c.statusAt).apply {
                    c.status?.let { put("s", it.name) }
                    c.organization?.let { put("org", it) }
                    c.reason?.let { put("r", it.name) }
                    c.note?.let { put("n", it) }
                    c.endedAt?.let { put("end", it) }
                    c.failure?.let { put("f", it) }
                })
            }
        })
        s.dispatcherInfo?.let { put("dispatcherInfo", JSONObject().put("a", it.available).put("s", it.sharing).put("d", it.deviceId ?: "")) }
        // 4.0: SOS 2.0 shared incidents.
        put("sosIncidents", JSONArray().apply {
            s.sosIncidents.forEach { st ->
                put(JSONObject().apply {
                    put("id", st.incident.id)
                    put("by", st.incident.createdBy)
                    put("at", st.incident.createdAt)
                    put("status", st.incident.status.name)
                    st.incident.resolvedAt?.let { put("resAt", it) }
                    st.incident.resolvedBy?.let { put("resBy", it) }
                    put("responses", JSONArray().apply {
                        st.responses.forEach { r ->
                            put(JSONObject().put("id", r.id).put("snd", r.senderId)
                                .put("r", r.response.name).put("t", r.atMillis)
                                .apply { r.senderAlias?.let { a -> put("al", a) } })
                        }
                    })
                    put("claims", JSONArray().apply {
                        st.primaryClaims.forEach { c ->
                            put(JSONObject().put("id", c.id).put("snd", c.claimantId)
                                .put("t", c.claimedAt).put("st", c.status.name)
                                .apply {
                                    c.claimantAlias?.let { a -> put("al", a) }
                                    c.supersedesId?.let { s -> put("sup", s) }
                                })
                        }
                    })
                    put("locations", JSONArray().apply {
                        st.locationShares.forEach { l ->
                            put(JSONObject().put("id", l.id).put("snd", l.senderId)
                                .put("lat", l.latitude).put("lon", l.longitude).put("acc", l.accuracy)
                                .put("t", l.atMillis).put("exp", l.expiresAt))
                        }
                    })
                    put("chat", JSONArray().apply {
                        st.chat.forEach { m ->
                            put(JSONObject().put("id", m.id).put("snd", m.senderId)
                                .put("k", m.kind.name).put("x", m.text).put("t", m.atMillis)
                                .apply { m.senderAlias?.let { a -> put("al", a) } })
                        }
                    })
                })
            }
        })
    }

    /** Internal counterpart of [encode], exercised by the persistence round-trip unit test. */
    internal fun decode(o: JSONObject): FamilyState {
        val l = o.optJSONObject("limits") ?: JSONObject()
        val a = o.optJSONObject("agreement") ?: JSONObject()
        return FamilyState(
            onboarded = o.optBoolean("onboarded"),
            role = enumOr(o.optString("role"), DeviceRole.CHILD),
            childName = o.optString("childName"),
            limits = Limits(
                dailyLimitMinutes = l.optInt("daily", 120),
                downtime = Schedule(l.optInt("dtStart", 21 * 60), l.optInt("dtEnd", 7 * 60), l.optBoolean("dtOn", true)),
                alwaysAllowed = l.optJSONArray("allowed").strings().toSet(),
                blockedCategories = l.optJSONArray("blocked").strings()
                    .mapNotNull { n -> AppCategory.entries.firstOrNull { it.name == n } }.toSet(),
                weekendLimitMinutes = l.optInt("weekend", Limits.SAME_AS_WEEKDAY),
                downtimeWeekends = l.optBoolean("dtWeekends", true),
                // 2.10.1: a file written before this release has no school keys; the defaults
                // (off, 08:00–14:00, game/social/video) are exactly what such a file meant.
                school = Schedule(
                    l.optInt("schoolStart", 8 * 60), l.optInt("schoolEnd", 14 * 60),
                    l.optBoolean("schoolOn", false)
                ),
                schoolBlocked = l.optJSONArray("schoolBlocked")?.strings()
                    ?.mapNotNull { n -> AppCategory.entries.firstOrNull { it.name == n } }?.toSet()
                    ?: Limits.DEFAULT_SCHOOL_BLOCKED
            ),
            agreement = Agreement(
                rules = a.optJSONArray("rules").strings(),
                parentConfirmedAt = a.optLong("parentAt").takeIf { it > 0 },
                childConfirmedAt = a.optLong("childAt").takeIf { it > 0 }
            ),
            signals = o.optJSONArray("signals").objects().map {
                SafetySignal(
                    enumOr(it.optString("c"), SignalCategory.BULLYING),
                    enumOr(it.optString("s"), Severity.LOW),
                    it.optLong("t"),
                    // 4.0.2: the signal's own persisted fix, validated on read; absent/invalid → null.
                    it.optJSONObject("loc")?.let { l ->
                        ChildLocation(
                            l.optDouble("lat", Double.NaN), l.optDouble("lon", Double.NaN),
                            l.optDouble("acc", -1.0), l.optDouble("spd", -1.0), l.optLong("t")
                        ).takeIf { loc -> loc.isValid }
                    }
                )
            },
            requests = o.optJSONArray("requests").objects().map {
                TimeRequest(
                    it.optLong("id"), it.optInt("m"), it.optLong("t"), enumOr(it.optString("st"), RequestStatus.PENDING),
                    reason = RequestReason.entries.firstOrNull { r -> r.name == it.optString("r") },
                    grantedMinutes = it.optInt("g").takeIf { g -> g > 0 },
                    kind = RequestKind.entries.firstOrNull { k -> k.name == it.optString("k") } ?: RequestKind.MORE_TIME,
                    parentNote = AnswerNote.clean(it.opt("n") as? String)
                )
            },
            bonusMinutes = o.optInt("bonus"),
            bonusDay = o.optLong("bonusDay"),
            pauseUntil = o.optLong("pauseUntil"),
            bedtimeFrom = o.optLong("bedtimeFrom"),
            keyboardNudges = o.optBoolean("nudges", true),
            screenProtectionEnabled = o.optBoolean("screen"),
            protection = o.optJSONObject("protection")?.let { com.childsafety.engine.sync.FamilyActions.parseProtection(it) } ?: ScreenProtection(),
            childApps = o.optJSONArray("childApps").objects().map { ChildApp(it.optString("p"), it.optString("l")) }.filter { it.packageName.isNotBlank() },
            childProtectionRunning = if (o.has("childScreen")) o.optBoolean("childScreen") else null,
            childUsageAccess = if (o.has("childUsage")) o.optBoolean("childUsage") else null,
            location = o.optJSONObject("loc")?.let {
                ChildLocation(it.optDouble("lat"), it.optDouble("lon"), it.optDouble("acc"), it.optDouble("spd", -1.0), it.optLong("t"))
            },
            signalsSeenAt = o.optLong("seenAt"),
            child = o.optJSONObject("child")?.let { c ->
                ChildStatus(
                    lastSeenAt = c.optLong("seen"),
                    batteryPct = if (c.has("bat")) c.optInt("bat") else null,
                    charging = if (c.has("chg")) c.optBoolean("chg") else null,
                    versionCode = if (c.has("vc")) c.optInt("vc") else null,
                    versionName = c.optString("vn").ifBlank { null },
                    week = c.optJSONArray("week").ints(),
                    coveredToday = if (c.has("cov")) c.optInt("cov") else null
                )
            } ?: ChildStatus(),
            coveredToday = o.optInt("covered"),
            coveredDay = o.optLong("coveredDay"),
            notify = o.optJSONObject("notify")?.let { NotifyPrefs(it.optBoolean("quiet"), it.optBoolean("high")) } ?: NotifyPrefs(),
            haptics = o.optBoolean("haptics", true),
            // 2.10.1: the parent's saved places. A file from before this release has no keys and
            // decodes to "no places", which is what it meant.
            places = o.optJSONArray("places").objects().mapNotNull { p ->
                val id = p.optString("id")
                if (id.isBlank()) null else Place(
                    id = id,
                    name = p.optString("n"),
                    latitude = p.optDouble("lat", Double.NaN),
                    longitude = p.optDouble("lon", Double.NaN),
                    radiusM = p.optDouble("r", Geofence.DEFAULT_RADIUS_M)
                )
            }.filter { it.latitude.isFinite() && it.longitude.isFinite() },
            insidePlaces = o.optJSONArray("inside").strings().toSet(),
            // 2.17.0: a file from an older build has none of these keys; the defaults mean
            // "nothing sent, nothing confirmed", which is what such a file meant.
            childSettings = o.optJSONObject("childSettings")?.let { com.childsafety.engine.sync.FamilyActions.parseSettings(it) }
                ?: ChildSettings(keyboardNudges = o.optBoolean("nudges", true), haptics = o.optBoolean("haptics", true)),
            sent = o.optJSONObject("sent")?.let { SentRevisions(it.optLong("l"), it.optLong("p"), it.optLong("s")) } ?: SentRevisions(),
            childApplied = o.optJSONObject("applied")?.let { AppliedRevisions(it.optLong("l"), it.optLong("p"), it.optLong("s")) },
            childCaps = o.optJSONArray("childCaps").strings().toSet(),
            sosFreeTextChildIds = o.optJSONArray("sosFreeTextChildIds").strings().toSet(),
            sosFreeTextHeartbeatAt = o.optJSONObject("sosFreeTextHeartbeatAt")?.let { reports ->
                reports.keys().asSequence().mapNotNull { deviceId ->
                    reports.optLong(deviceId).takeIf { it > 0L }?.let { atMillis -> deviceId to atMillis }
                }.toMap()
            } ?: emptyMap(),
            childDevice = o.optJSONObject("childDevice")?.let { com.childsafety.engine.sync.FamilyActions.parseDevice(it) } ?: ChildDeviceStatus(),
            appliedLimitsRev = o.optLong("appliedLimitsRev"),
            parentCaps = o.optJSONArray("parentCaps").strings().toSet(),
            parentSeenAt = o.optLong("parentSeenAt"),
            familyChildren = o.optInt("familyChildren", -1),
            // 3.7.6: a file from an older build has no check-ins, which is what it meant.
            checkIns = o.optJSONArray("checkIns").objects().mapNotNull {
                val kind = CheckInKind.entries.firstOrNull { k -> k.name == it.optString("k") } ?: return@mapNotNull null
                val id = it.optLong("id")
                if (id <= 0L) null else CheckIn(id, kind, it.optLong("t"), CheckIns.cleanPlace(it.opt("p") as? String))
            }.sortedByDescending { it.atMillis }.take(CheckIns.MAX_KEPT),
            protectionPauseBackup = o.optJSONObject("protectionPauseBackup")?.let { backup ->
                val limits = backup.optJSONObject("limits") ?: return@let null
                ProtectionPauseBackup(
                    com.childsafety.engine.sync.FamilyActions.parseLimits(limits),
                    if (backup.has("limitsRevision")) backup.optLong("limitsRevision") else null
                )
            },
            dispatcherChat = o.optJSONArray("dispatcherChat").objects().mapNotNull { m ->
                val role = com.childsafety.engine.family.DispatcherSenderRole.entries.firstOrNull { it.name == m.optString("r") }
                val id = m.optString("id")
                val inc = m.optString("inc")
                if (role == null || id.isBlank() || !SosIncident.isValidId(inc)) return@mapNotNull null
                com.childsafety.engine.family.DispatcherChatMessage(
                    id, inc, m.optString("snd"), m.optString("n"), role, m.optString("m"), m.optLong("t")
                )
            },
            dispatcherStatuses = o.optJSONArray("dispatcherStatuses").objects().mapNotNull { u ->
                val st = com.childsafety.engine.family.DispatcherStatus.entries.firstOrNull { it.name == u.optString("s") }
                val inc = u.optString("inc")
                if (st == null || !SosIncident.isValidId(inc)) return@mapNotNull null
                inc to com.childsafety.engine.family.DispatcherStatusUpdate(
                    inc, st, u.optString("m").ifBlank { null },
                    if (u.has("eta")) u.optInt("eta") else null, u.optLong("t")
                )
            }.toMap(),
            witnessReports = o.optJSONArray("witnessReports").objects().mapNotNull { w ->
                val inc = w.optString("inc")
                val rid = w.optString("rid")
                if (!SosIncident.isValidId(inc) || rid.isBlank()) return@mapNotNull null
                val lat = w.optDouble("lat", Double.NaN).takeIf { it.isFinite() && it in -90.0..90.0 }
                val lon = w.optDouble("lon", Double.NaN).takeIf { it.isFinite() && it in -180.0..180.0 }
                com.childsafety.engine.family.WitnessReportAlert(
                    inc, rid, w.optBoolean("hp"), w.optString("d").ifBlank { null },
                    if (lat != null && lon != null) lat else null,
                    if (lat != null && lon != null) lon else null,
                    w.optLong("t")
                )
            }.take(com.childsafety.engine.family.DispatcherRules.MAX_WITNESS_REPORTS),
            dispatcherRequests = o.optJSONArray("dispatcherRequests").objects().mapNotNull { r ->
                val id = r.optString("id")
                if (!SosIncident.isValidId(id) || r.optString("by").isBlank()) return@mapNotNull null
                val lat = r.optDouble("lat", Double.NaN)
                val lon = r.optDouble("lon", Double.NaN)
                com.childsafety.engine.family.DispatcherRequest(
                    id, r.optString("by"), r.optLong("at"),
                    closedAt = r.optLong("closed").takeIf { it > 0 },
                    lat = lat.takeIf { it.isFinite() }, lon = lon.takeIf { it.isFinite() }
                )
            },
            dispatcherCases = o.optJSONArray("dispatcherCases").objects().mapNotNull { c ->
                val inc = c.optString("inc")
                if (!SosIncident.isValidId(inc) || c.optString("by").isBlank()) return@mapNotNull null
                com.childsafety.engine.family.DispatcherCase(
                    inc, c.optString("k"), c.optString("by"), c.optLong("at"),
                    status = com.childsafety.engine.family.DispatcherCaseStatus.entries.firstOrNull { it.name == c.optString("s") },
                    organization = c.optString("org").ifBlank { null },
                    reason = com.childsafety.engine.family.DispatcherCloseReason.entries.firstOrNull { it.name == c.optString("r") },
                    note = c.optString("n").ifBlank { null },
                    statusAt = c.optLong("sAt"),
                    endedAt = c.optLong("end").takeIf { it > 0 },
                    failure = c.optString("f").ifBlank { null }
                )
            },
            dispatcherInfo = o.optJSONObject("dispatcherInfo")?.let {
                com.childsafety.engine.family.DispatcherInfo(it.optBoolean("a"), it.optBoolean("s"), it.optString("d").ifBlank { null })
            },
            // 4.0: a file from an older build has no SOS incidents, which is what it meant.
            sosIncidents = o.optJSONArray("sosIncidents").objects().mapNotNull { si ->
                val id = si.optString("id")
                if (!SosIncident.isValidId(id)) return@mapNotNull null
                val status = SosIncidentStatus.entries.firstOrNull { it.name == si.optString("status") }
                    ?: SosIncidentStatus.ACTIVE
                val incident = SosIncident(
                    id = id,
                    createdBy = si.optString("by"),
                    createdAt = si.optLong("at"),
                    status = status,
                    resolvedAt = si.optLong("resAt").takeIf { it > 0 },
                    resolvedBy = si.optString("resBy").ifBlank { null }
                )
                SosIncidentState(
                    incident = incident,
                    responses = si.optJSONArray("responses").objects().mapNotNull { r ->
                        val rid = r.optString("id")
                        val resp = SosResponse.entries.firstOrNull { it.name == r.optString("r") }
                        if (rid.isBlank() || resp == null) null
                        else SosResponseEvent(rid, id, r.optString("snd"), r.optString("al").ifBlank { null }, resp, r.optLong("t"))
                    },
                    primaryClaims = si.optJSONArray("claims").objects().mapNotNull { c ->
                        val cid = c.optString("id")
                        val cst = SosPrimaryClaimStatus.entries.firstOrNull { it.name == c.optString("st") }
                        if (cid.isBlank() || cst == null) null
                        else SosPrimaryClaim(cid, id, c.optString("snd"), c.optString("al").ifBlank { null },
                            c.optLong("t"), cst, c.optString("sup").ifBlank { null })
                    },
                    locationShares = si.optJSONArray("locations").objects().mapNotNull { l ->
                        val lid = l.optString("id")
                        if (lid.isBlank()) null
                        else SosLocationShare(lid, id, l.optString("snd"), l.optDouble("lat", Double.NaN),
                            l.optDouble("lon", Double.NaN), l.optDouble("acc", 0.0), l.optLong("t"), l.optLong("exp"))
                    }.filter { it.isValid() },
                    chat = si.optJSONArray("chat").objects().mapNotNull { m ->
                        val mid = m.optString("id")
                        val mk = SosChatKind.entries.firstOrNull { it.name == m.optString("k") }
                        if (mid.isBlank() || mk == null) null
                        else SosChatMessage(mid, id, m.optString("snd"), m.optString("al").ifBlank { null },
                            mk, m.optString("x"), m.optLong("t"))
                    }
                ).let(SosRules::withoutClosedChat)
            }
        )
    }

    private fun JSONArray?.ints(): List<Int> =
        if (this == null) emptyList() else (0 until length()).map { optInt(it) }

    private inline fun <reified E : Enum<E>> enumOr(name: String, fallback: E): E =
        enumValues<E>().firstOrNull { it.name == name } ?: fallback

    private fun JSONArray?.strings(): List<String> =
        if (this == null) emptyList() else (0 until length()).map { getString(it) }

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
}
