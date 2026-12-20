package com.childsafety.engine.sync

import android.content.Context
import com.childsafety.engine.family.HouseholdScope

/**
 * 4.0 (SOS 2.0): dedupes the legacy child SOS `signal` (category SOS/HIGH) against the new
 * `sos_incident` so the parent's phone alerts exactly once when the child's phone dual-sends
 * (legacy signal first, then `sos_incident`, both stamped with the same `now`).
 *
 * The child sends the legacy `signal` envelope first so older parent apps still announce the SOS
 * exactly as before, then the `sos_incident` for SOS 2.0-aware parents. Both carry the same
 * timestamp. Without dedupe the parent would sound the 5-second alarm twice for one press.
 *
 * **Family-scoped (review fix):** every key is prefixed with the family id so one child's SOS can
 * never suppress another child's alarm in a multi-child household (2.18.0). The family key comes
 * from [HouseholdScope] during sync rounds, falling back to the selected family, then to
 * [UNSCOPED_KEY] when unpaired. Fail-safe toward alerting: when in doubt the parent alerts.
 *
 * Pure logic is in [Sos2DedupeRules] so unit tests verify the decision table without Android.
 */
object Sos2ParentDedupe {

    private const val PREFS = "safeframe_sos2_dedupe"

    /** Fallback scope when no family is known (unpaired phone). Never shared between families. */
    const val UNSCOPED_KEY = "_unpaired"

    /**
     * The family scope key for dedupe storage. During a sync round this is the [HouseholdScope]
     * family id (each child's family is processed inside its own scope, 2.18.0); outside a round
     * it is the selected family; when unpaired it is [UNSCOPED_KEY]. Two different families never
     * share a scope key.
     */
    fun familyKey(): String {
        val scoped = HouseholdScope.get()?.familyId
        if (!scoped.isNullOrBlank()) return scoped
        val active = runCatching { FamilySync.household().active }.getOrNull()
        return if (!active.isNullOrBlank()) active else UNSCOPED_KEY
    }

    /** Explicit scope key override for call sites that already resolved the family (notifications). */
    fun familyKeyOr(familyId: String?): String =
        if (!familyId.isNullOrBlank()) familyId else familyKey()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * Decides whether the parent should fire the full SOS alert (alarm + heads-up notification)
     * for an incoming legacy SOS signal, given what was already alerted **in the same family**.
     *
     * Returns true when the caller should alert now (and record it via [recordLegacyAlert]).
     */
    fun shouldAlertForLegacySignal(
        context: Context,
        signalAtMillis: Long,
        familyId: String? = null,
        now: Long = System.currentTimeMillis()
    ): Boolean {
        val fk = familyKeyOr(familyId)
        val p = prefs(context)
        val lastIncidentAt = p.getLong(
            Sos2DedupeRules.scopedKey(fk, Sos2DedupeRules.KEY_LAST_INCIDENT_ALERT_AT), 0L)
        // An incident was already alerted for the exact same event timestamp in THIS family:
        // the legacy signal is the duplicate half of the dual-send. Another family's alert never
        // suppresses this one, and a different timestamp is always a new alert.
        if (lastIncidentAt > 0L && Sos2DedupeRules.isDuplicate(signalAtMillis, lastIncidentAt, now)) {
            return false
        }
        val lastLegacyAt = p.getLong(
            Sos2DedupeRules.scopedKey(fk, Sos2DedupeRules.KEY_LAST_LEGACY_ALERT_AT), 0L)
        if (lastLegacyAt > 0L && Sos2DedupeRules.isDuplicate(signalAtMillis, lastLegacyAt, now)) {
            return false
        }
        return true
    }

    /**
     * Decides whether the parent should fire the full SOS alert for a new sos_incident.
     * [incidentCreatedAt] is the incident's createdAt (the child's clock, clamped on receipt).
     * Scoped to [familyId] (or the current [HouseholdScope] family): another family's incident
     * with the same timestamp never suppresses this one.
     */
    fun shouldAlertForIncident(
        context: Context,
        incidentId: String,
        incidentCreatedAt: Long,
        familyId: String? = null,
        now: Long = System.currentTimeMillis()
    ): Boolean {
        val fk = familyKeyOr(familyId)
        val p = prefs(context)
        // Same incident already alerted in THIS family (retried envelope): never alert twice.
        if (p.getString(Sos2DedupeRules.scopedKey(fk, Sos2DedupeRules.KEY_LAST_INCIDENT_ID), null) == incidentId) return false
        // A different incident id is a genuine new incident, even when it arrives inside the
        // old time window. Only the legacy half (which has no incident id) is correlated by the
        // exact shared timestamp below; never suppress a distinct incident by arrival time.
        val lastLegacyAt = p.getLong(
            Sos2DedupeRules.scopedKey(fk, Sos2DedupeRules.KEY_LAST_LEGACY_ALERT_AT), 0L)
        // The legacy half of the same dual-send already sounded the alarm in THIS family.
        if (lastLegacyAt > 0L && Sos2DedupeRules.isDuplicate(incidentCreatedAt, lastLegacyAt, now)) {
            // Still remember the incident id so a retried incident envelope never re-alerts.
            p.edit().putString(Sos2DedupeRules.scopedKey(fk, Sos2DedupeRules.KEY_LAST_INCIDENT_ID), incidentId).apply()
            return false
        }
        return true
    }

    /** Records that the full alert fired for a legacy SOS signal stamped [signalAtMillis]. */
    fun recordLegacyAlert(context: Context, signalAtMillis: Long, familyId: String? = null) {
        val fk = familyKeyOr(familyId)
        prefs(context).edit()
            .putLong(Sos2DedupeRules.scopedKey(fk, Sos2DedupeRules.KEY_LAST_LEGACY_ALERT_AT), signalAtMillis)
            .apply()
    }

    /** Records that the full alert fired for incident [incidentId] created at [incidentCreatedAt]. */
    fun recordIncidentAlert(context: Context, incidentId: String, incidentCreatedAt: Long, familyId: String? = null) {
        val fk = familyKeyOr(familyId)
        prefs(context).edit()
            .putLong(Sos2DedupeRules.scopedKey(fk, Sos2DedupeRules.KEY_LAST_INCIDENT_ALERT_AT), incidentCreatedAt)
            .putString(Sos2DedupeRules.scopedKey(fk, Sos2DedupeRules.KEY_LAST_INCIDENT_ID), incidentId)
            .apply()
    }

    /** Forgets one family's dedupe state (unpair / remove child). */
    fun clearFamily(context: Context, familyId: String) {
        val p = prefs(context)
        val editor = p.edit()
        p.all.keys.filter { Sos2DedupeRules.belongsToFamily(it, familyId) }.forEach { editor.remove(it) }
        editor.apply()
    }

    /** Forgets all dedupe state (full wipe). */
    fun clear(context: Context) {
        prefs(context).edit().clear().apply()
    }
}

/**
 * 4.0 (SOS 2.0): collision-safe per-incident notification slot allocator.
 *
 * A raw hash of the incident id into the 256-slot SOS2 band has ~52% collision probability with
 * 20 concurrent incidents (birthday paradox) — two incidents could replace each other's
 * notification. This allocator assigns each incident a unique, stable slot persisted per family
 * in SharedPreferences, so two active incidents in the same family can never share a
 * notification ID.
 *
 * The pure allocation logic lives in [Sos2NotificationIdRules.allocateSlot] / [freeSlot] /
 * [reconcile]; this object only handles persistence.
 */
object Sos2NotificationSlotAllocator {

    private const val PREFS = "safeframe_sos2_notif_slots"
    private const val KEY_PREFIX = "slot@" // + familyKey + "@" + incidentId

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun key(familyKey: String, incidentId: String) = "$KEY_PREFIX$familyKey@$incidentId"

    /**
     * Returns the stable notification ID for [incidentId] in [familyId]'s scope, allocating a
     * free slot on first use. Slots are reconciled against [activeIncidentIds] on every call so
     * resolved/pruned incidents free their slots.
     *
     * Returns null only when the 256-slot band is full for this family (should not happen: max
     * 20 active incidents per SosRules.MAX_INCIDENTS).
     */
    @Synchronized
    fun notificationId(
        context: Context,
        incidentId: String,
        familyId: String?,
        idBase: Int,
        activeIncidentIds: Set<String>
    ): Int? {
        val fk = Sos2ParentDedupe.familyKeyOr(familyId)
        val p = prefs(context)
        // Load current assignments for this family.
        val prefix = "$KEY_PREFIX$fk@"
        val assignments = HashMap<String, Int>()
        p.all.forEach { (k, v) ->
            if (k.startsWith(prefix) && v is Int) {
                assignments[k.removePrefix(prefix)] = v
            }
        }
        // Reconcile: free slots of incidents that are no longer active.
        val reconciled = Sos2NotificationIdRules.reconcile(assignments, activeIncidentIds)
        if (reconciled != assignments) {
            // Persist the cleanup.
            val editor = p.edit()
            assignments.keys.filter { it !in reconciled }.forEach { editor.remove(key(fk, it)) }
            editor.apply()
        }
        // Allocate (stable: existing assignment is returned as-is).
        val slot = Sos2NotificationIdRules.allocateSlot(incidentId, reconciled) ?: return null
        if (reconciled[incidentId] != slot) {
            p.edit().putInt(key(fk, incidentId), slot).apply()
        }
        return Sos2NotificationIdRules.notificationIdForSlot(slot, idBase)
    }

    /**
     * Returns the persisted notification ID without allocating or reconciling a slot.
     * Resolve/cancel paths must use this before [free]; calling [notificationId] after the
     * incident left the active set would allocate a fresh ID and leave the old notification up.
     */
    @Synchronized
    fun existingNotificationId(
        context: Context,
        incidentId: String,
        familyId: String?,
        idBase: Int
    ): Int? {
        val fk = Sos2ParentDedupe.familyKeyOr(familyId)
        val slot = prefs(context).all[key(fk, incidentId)] as? Int ?: return null
        if (slot !in 0 until Sos2NotificationIdRules.SLOT_COUNT) return null
        return Sos2NotificationIdRules.notificationIdForSlot(slot, idBase)
    }

    /** Frees one incident's slot (resolved). No-op if not allocated. */
    @Synchronized
    fun free(context: Context, incidentId: String, familyId: String? = null) {
        val fk = Sos2ParentDedupe.familyKeyOr(familyId)
        prefs(context).edit().remove(key(fk, incidentId)).apply()
    }

    /** Clears one family's slot assignments (unpair). */
    @Synchronized
    fun clearFamily(context: Context, familyId: String) {
        val p = prefs(context)
        val prefix = "$KEY_PREFIX$familyId@"
        val editor = p.edit()
        p.all.keys.filter { it.startsWith(prefix) }.forEach { editor.remove(it) }
        editor.apply()
    }

    /** Clears all slot assignments (full wipe). */
    @Synchronized
    fun clearAll(context: Context) {
        prefs(context).edit().clear().apply()
    }
}

/**
 * Pure dedup decision rules for SOS 2.0, kept Android-free so unit tests verify them.
 *
 * The child dual-sends both envelopes with the exact same `now` timestamp. Network delivery can
 * reorder or delay them, but it does not change that event timestamp. Matching is therefore
 * exact: a time window would silence a genuine repeat SOS press (the child can press again after
 * only a few seconds). [now] is used only to reject an implausible future timestamp; it never
 * widens the match. Non-positive or unreliable timestamps fail safe toward alerting.
 */
object Sos2DedupeRules {

    /** Zero tolerance: only the exact shared dual-send timestamp is a duplicate. */
    const val DEDUPE_WINDOW_MS = 0L

    /** Future timestamps beyond the protocol's clock tolerance are not trusted for dedupe. */
    const val MAX_FUTURE_SKEW_MS = 5 * 60_000L

    /**
     * True only when [eventAt] and [alreadyAlertedAt] are the same positive timestamp and the
     * event is not implausibly far in the future relative to [now]. Arrival delay is irrelevant:
     * a delayed duplicate still matches, while a distinct press with a new timestamp always alerts.
     */
    fun isDuplicate(eventAt: Long, alreadyAlertedAt: Long, now: Long): Boolean {
        if (eventAt <= 0L || alreadyAlertedAt <= 0L) return false
        if (eventAt != alreadyAlertedAt) return false
        return eventAt <= now + MAX_FUTURE_SKEW_MS
    }

    // --- family-scoped storage keys (pure, unit-tested) ---

    /** Base key names (without the family prefix). */
    const val KEY_LAST_LEGACY_ALERT_AT = "last_legacy_alert_at"
    const val KEY_LAST_INCIDENT_ALERT_AT = "last_incident_alert_at"
    const val KEY_LAST_INCIDENT_ID = "last_incident_id"

    /**
     * The SharedPreferences key for one base name in one family's scope. Two different family
     * keys always produce different storage keys, so one child's SOS can never suppress another
     * child's alarm in a multi-child household.
     */
    fun scopedKey(familyKey: String, baseKey: String): String = "${familyKey}@$baseKey"

    /** True when [key] belongs to [familyKey]'s scope (used by clearFamily). */
    fun belongsToFamily(key: String, familyKey: String): Boolean = key.startsWith("${familyKey}@")
}

/**
 * Pure notification ID band rules for SOS 2.0, Android-free so unit tests verify no collisions
 * with existing notification IDs (review finding B/P2).
 *
 * Existing bands (per family, before idBase which is familyIndex * 10_000):
 * - 4210: ParentSyncService FGS
 * - 7001: Answered, 7002: ChildBatteryLow, 7101: legacy SOS, 7103: PlacesChanged
 * - 7199: SosAlertService FGS
 * - 7376: Checkin
 *
 * SOS 2.0 incident notifications use [SOS2_BASE] + (hash and [SOS2_HASH_MASK]), giving
 * [SOS2_BASE]..[SOS2_BASE + SOS2_HASH_MASK] — a dedicated band that overlaps none of the above.
 */
object Sos2NotificationIdRules {

    /** Dedicated SOS 2.0 notification ID band base. Clear of all existing IDs (max existing: 7376). */
    const val SOS2_BASE = 8600

    /** Hash mask: 256 distinct incident slots per family (max 20 active incidents per SosRules). */
    const val SOS2_HASH_MASK = 0xFF

    /** Existing notification ID bases that the SOS2 band must not overlap (per family, idBase=0). */
    val EXISTING_BASES = listOf(1001, 4201, 4210, 4215, 4301, 4302, 7001, 7002, 7101, 7103, 7199, 7301, 7376)

    /**
     * Raw-hash notification ID. **Superseded in production by [Sos2NotificationSlotAllocator]**
     * (collision-safe slot assignment); kept for band-overlap tests and documentation. A raw
     * 8-bit hash has ~52% collision probability at 20 concurrent incidents (birthday paradox) —
     * do not use this for posting notifications.
     */
    fun sos2NotificationId(incidentId: String, idBase: Int): Int =
        SOS2_BASE + idBase + (incidentId.hashCode() and SOS2_HASH_MASK)

    /** The inclusive range of SOS2 notification IDs for one family slot (idBase applied). */
    fun sos2Range(idBase: Int): IntRange =
        (SOS2_BASE + idBase)..(SOS2_BASE + idBase + SOS2_HASH_MASK)

    /**
     * True when the SOS2 band for [idBase] overlaps any existing notification ID base (also
     * with [idBase] applied). Used by the regression test to prove no collision.
     */
    fun overlapsExisting(idBase: Int): Boolean {
        val range = sos2Range(idBase)
        return EXISTING_BASES.any { base -> (base + idBase) in range }
    }

    /**
     * True when the SOS2 band for family slot [idBase] overlaps the SOS2 band of a different
     * family slot [otherIdBase]. Family slots are idBase = familyIndex * 10_000 apart, so the
     * 256-wide SOS2 band can never cross into another family's band.
     */
    fun overlapsOtherFamily(idBase: Int, otherIdBase: Int): Boolean {
        if (idBase == otherIdBase) return false
        val a = sos2Range(idBase)
        val b = sos2Range(otherIdBase)
        return a.any { it in b }
    }

    // --- collision-safe slot allocation (pure, unit-tested) ---
    //
    // A raw 8-bit hash has ~52% collision probability with 20 concurrent incidents (birthday
    // paradox: 1 - exp(-20*19/(2*256))). Two incidents hashing to the same slot would replace
    // each other's notification. The allocator below assigns each incident a unique, stable slot
    // from the 256-slot band, persisted per family, so two active incidents in the same family
    // can never share a notification ID.

    /** Number of assignable slots in the SOS2 band. */
    const val SLOT_COUNT = SOS2_HASH_MASK + 1 // 256

    /**
     * Allocates a slot for [incidentId] given the currently used slots.
     * - If [incidentId] already has a slot in [assignments], returns it (stable across calls).
     * - Otherwise returns the lowest-numbered free slot, or null when the band is full.
     *
     * [assignments] maps incidentId → slot. The caller persists this map per family.
     */
    fun allocateSlot(incidentId: String, assignments: Map<String, Int>): Int? {
        assignments[incidentId]?.let { return it } // stable: same incident keeps its slot
        val used = assignments.values.toSet()
        for (slot in 0 until SLOT_COUNT) {
            if (slot !in used) return slot
        }
        return null // band full (should not happen: max 20 active incidents, 256 slots)
    }

    /**
     * Frees the slot for [incidentId] (incident resolved/pruned). Returns the updated assignments.
     */
    fun freeSlot(incidentId: String, assignments: Map<String, Int>): Map<String, Int> =
        assignments - incidentId

    /**
     * Reconciles assignments with the currently active incident ids: drops slots for incidents
     * that no longer exist (resolved and pruned), keeping slots for active ones. Returns the
     * cleaned map. Prevents slot leakage over time.
     */
    fun reconcile(assignments: Map<String, Int>, activeIncidentIds: Set<String>): Map<String, Int> =
        assignments.filterKeys { it in activeIncidentIds }

    /** The notification ID for an allocated slot in a family slot. */
    fun notificationIdForSlot(slot: Int, idBase: Int): Int = SOS2_BASE + idBase + slot
}
