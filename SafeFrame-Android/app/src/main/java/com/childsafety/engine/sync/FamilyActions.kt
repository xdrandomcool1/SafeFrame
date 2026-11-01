package com.childsafety.engine.sync

import com.childsafety.engine.core.sync.Incoming
import com.childsafety.engine.core.sync.WireMessage
import com.childsafety.engine.family.Agreement
import com.childsafety.engine.family.AppCategory
import com.childsafety.engine.family.ChildLocation
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.Limits
import com.childsafety.engine.family.RequestReason
import com.childsafety.engine.family.RequestStatus
import com.childsafety.engine.family.SafetySignal
import com.childsafety.engine.family.Schedule
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.family.TimeRequest
import org.json.JSONArray
import org.json.JSONObject

/**
 * Every family change goes through here: local state first (works offline), then an encrypted
 * message. Message bodies and the idempotent apply rules match the iOS app
 * (SafeFrame-iOS/Shared/Sync/FamilyActions.swift, docs/ARCHITECTURE.md "Message bodies").
 */
object FamilyActions {

    enum class Quick(val wire: String) { PLUS_15("PLUS_15"), PAUSE_NOW("PAUSE_NOW"), PAUSE_END("PAUSE_END"), BEDTIME_NOW("BEDTIME_NOW"), BEDTIME_END("BEDTIME_END") }

    // --- child ---

    fun requestMoreTime(minutes: Int, reason: RequestReason?, now: Long = System.currentTimeMillis()) {
        val before = FamilyStore.state.value.requests.size
        FamilyStore.requestMoreTime(minutes, reason, now)
        val created = FamilyStore.state.value.requests.firstOrNull()?.takeIf { FamilyStore.state.value.requests.size > before } ?: return
        FamilySync.send(
            WireMessage.TIME_REQUEST,
            JSONObject().put("id", created.id).put("minutes", created.minutes).put("requestedAt", created.requestedAt)
                .apply { created.reason?.let { put("reason", it.name) } }
        )
    }

    /** Signals recorded by the keyboard / guard since the last sync: category, severity, time. */
    fun sendNewSignals(lastSentAt: Long): Long {
        val fresh = FamilyStore.state.value.signals.filter { it.atMillis > lastSentAt }.sortedBy { it.atMillis }
        fresh.forEach {
            FamilySync.send(WireMessage.SIGNAL, JSONObject().put("category", it.category.name).put("severity", it.severity.name).put("atMillis", it.atMillis), deliverNow = false)
        }
        return fresh.lastOrNull()?.atMillis ?: lastSentAt
    }

    /**
     * Today's minutes for the parent's "Ma". Sent only when something changed, or at most every
     * 15 minutes as a keep-alive; returns the fingerprint to remember.
     */
    fun heartbeat(usedMinutes: Int, week: List<Int>, lastFingerprint: String?, lastSentAt: Long, now: Long = System.currentTimeMillis()): Pair<String, Long>? {
        val s = FamilyStore.state.value
        if (s.role != DeviceRole.CHILD) return null
        val body = JSONObject().put("usedMinutes", usedMinutes).put("dayKey", LimitPolicy.dayKey(now)).put("week", JSONArray(week))
            .put("limitMinutes", s.limits.dailyLimitMinutes).put("bonusMinutes", s.bonusMinutes).put("bonusDay", s.bonusDay)
            .put("pauseUntil", s.pauseUntil).put("bedtimeFrom", s.bedtimeFrom).put("childName", s.childName)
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
    }

    // --- parent (or the local parent mode on the child's phone) ---

    fun answer(requestId: Long, approve: Boolean, granted: Int? = null) {
        val request = FamilyStore.state.value.requests.firstOrNull { it.id == requestId } ?: return
        val minutes = (granted ?: request.minutes).coerceIn(TimeRequest.MIN_MINUTES, TimeRequest.MAX_MINUTES)
        if (FamilyStore.state.value.role == DeviceRole.CHILD) {
            FamilyStore.answerRequest(requestId, approve, minutes)
        } else {
            FamilyStore.update { s ->
                s.copy(requests = s.requests.map {
                    if (it.id != requestId) it
                    else if (approve) it.copy(status = RequestStatus.APPROVED, grantedMinutes = minutes)
                    else it.copy(status = RequestStatus.DENIED)
                })
            }
        }
        FamilySync.send(WireMessage.TIME_ANSWER, JSONObject().put("requestId", requestId).put("approved", approve).put("grantedMinutes", minutes))
    }

    fun quick(action: Quick, now: Long = System.currentTimeMillis()) {
        FamilyStore.update { apply(action, it, now) }
        FamilySync.send(WireMessage.QUICK_ACTION, JSONObject().put("action", action.wire).put("at", now))
    }

    fun updateLimits(limits: Limits, now: Long = System.currentTimeMillis()) {
        FamilyStore.update { it.copy(limits = limits) }
        FamilySync.send(WireMessage.LIMITS_UPDATE, JSONObject().put("limits", limitsJson(limits)).put("revision", now))
    }

    fun updateAgreement(agreement: Agreement, now: Long = System.currentTimeMillis()) {
        FamilyStore.update { it.copy(agreement = agreement) }
        FamilySync.send(WireMessage.AGREEMENT_UPDATE, JSONObject().put("agreement", agreementJson(agreement)).put("revision", now))
    }

    /** Local edit from the Limits / Agreement screens; limit and agreement changes are synced. */
    fun edit(transform: (FamilyState) -> FamilyState) {
        val before = FamilyStore.state.value
        FamilyStore.update(transform)
        val after = FamilyStore.state.value
        val now = System.currentTimeMillis()
        if (after.limits != before.limits) {
            FamilySync.send(WireMessage.LIMITS_UPDATE, JSONObject().put("limits", limitsJson(after.limits)).put("revision", now))
        }
        if (after.agreement != before.agreement) {
            FamilySync.send(WireMessage.AGREEMENT_UPDATE, JSONObject().put("agreement", agreementJson(after.agreement)).put("revision", now))
        }
    }

    // --- rules shared with incoming messages ---

    fun apply(action: Quick, s: FamilyState, now: Long): FamilyState = when (action) {
        Quick.PLUS_15 -> {
            val today = LimitPolicy.dayKey(now)
            s.copy(bonusMinutes = (if (s.bonusDay == today) s.bonusMinutes else 0) + 15, bonusDay = today)
        }
        Quick.PAUSE_NOW -> s.copy(pauseUntil = now + 12 * 3_600_000L)
        Quick.PAUSE_END -> s.copy(pauseUntil = 0)
        Quick.BEDTIME_NOW -> s.copy(bedtimeFrom = now)
        Quick.BEDTIME_END -> s.copy(bedtimeFrom = 0)
    }

    /** Result of applying a message, for notifications. */
    sealed interface Effect {
        data class NewRequest(val request: TimeRequest) : Effect
        data class NewSignal(val signal: SafetySignal) : Effect
        data class Answered(val approved: Boolean, val minutes: Int) : Effect
        data object LimitsChanged : Effect
        data object LocationUpdated : Effect
        /** Applied by SyncRunner, which has a Context for the PIN vault. */
        data class PinUpdate(val salt: ByteArray, val hash: ByteArray, val iterations: Int, val setAt: Long) : Effect
        data object None : Effect
    }

    /** Applies one decrypted message. Idempotent: ids and grants are applied once. */
    fun handle(incoming: Incoming, now: Long = System.currentTimeMillis(), usage: (Int, List<Int>) -> Unit = { _, _ -> }): Effect {
        val b = incoming.message.body
        val role = FamilyStore.state.value.role
        var effect: Effect = Effect.None
        when (incoming.message.type) {
            WireMessage.TIME_REQUEST -> if (role == DeviceRole.PARENT) {
                val id = b.optLong("id")
                if (id != 0L && FamilyStore.state.value.requests.none { it.id == id }) {
                    val r = TimeRequest(
                        id, b.optInt("minutes", 15).coerceIn(TimeRequest.MIN_MINUTES, TimeRequest.MAX_MINUTES),
                        b.optLong("requestedAt", now),
                        reason = RequestReason.entries.firstOrNull { it.name == b.optString("reason") }
                    )
                    FamilyStore.update { it.copy(requests = (listOf(r) + it.requests).take(50)) }
                    effect = Effect.NewRequest(r)
                }
            }
            WireMessage.TIME_ANSWER -> if (role == DeviceRole.CHILD) {
                val id = b.optLong("requestId")
                val pending = FamilyStore.state.value.requests.firstOrNull { it.id == id && it.status == RequestStatus.PENDING }
                if (pending != null) { // a retried answer never grants twice
                    val approved = b.optBoolean("approved")
                    val minutes = b.optInt("grantedMinutes", pending.minutes)
                    FamilyStore.answerRequest(id, approved, minutes, now)
                    effect = Effect.Answered(approved, minutes)
                }
            }
            WireMessage.SIGNAL -> if (role == DeviceRole.PARENT) {
                val c = SignalCategory.entries.firstOrNull { it.name == b.optString("category") }
                val sev = Severity.entries.firstOrNull { it.name == b.optString("severity") }
                val at = b.optLong("atMillis")
                if (c != null && sev != null && FamilyStore.state.value.signals.none { it.category == c && it.atMillis == at }) {
                    val signal = SafetySignal(c, sev, at)
                    FamilyStore.update { it.copy(signals = (listOf(signal) + it.signals).take(200)) }
                    effect = Effect.NewSignal(signal)
                }
            }
            WireMessage.LIMITS_UPDATE -> if (role == DeviceRole.CHILD) {
                b.optJSONObject("limits")?.let { l ->
                    val name = l.optString("childName").ifBlank { b.optString("childName") }
                    FamilyStore.update { it.copy(limits = parseLimits(l), childName = name.ifBlank { it.childName }) }
                    effect = Effect.LimitsChanged
                }
            }
            WireMessage.AGREEMENT_UPDATE -> b.optJSONObject("agreement")?.let { a ->
                FamilyStore.update { it.copy(agreement = parseAgreement(a)) }
            }
            WireMessage.QUICK_ACTION -> if (role == DeviceRole.CHILD) {
                Quick.entries.firstOrNull { it.wire == b.optString("action") }?.let { q ->
                    FamilyStore.update { apply(q, it, b.optLong("at", now)) }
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
                // Only the newest position counts; a late, older one never moves the pin back.
                if (l.isValid && l.atMillis > (FamilyStore.state.value.location?.atMillis ?: 0L)) {
                    FamilyStore.update { it.copy(location = l) }
                    effect = Effect.LocationUpdated
                }
            }
            WireMessage.HEARTBEAT -> if (role == DeviceRole.PARENT) {
                FamilyStore.update { s ->
                    s.copy(
                        childName = b.optString("childName").ifBlank { s.childName },
                        limits = s.limits.copy(dailyLimitMinutes = b.optInt("limitMinutes", s.limits.dailyLimitMinutes)),
                        bonusMinutes = b.optInt("bonusMinutes", s.bonusMinutes),
                        bonusDay = b.optLong("bonusDay", s.bonusDay),
                        pauseUntil = b.optLong("pauseUntil", s.pauseUntil),
                        bedtimeFrom = b.optLong("bedtimeFrom", s.bedtimeFrom)
                    )
                }
                val week = b.optJSONArray("week")?.let { a -> (0 until a.length()).map { a.optInt(it) } } ?: emptyList()
                usage(b.optInt("usedMinutes"), week)
            }
        }
        return effect
    }

    // --- JSON in the iOS (Codable) shape ---

    fun limitsJson(l: Limits): JSONObject = JSONObject()
        .apply {
            // The parent names the child; the child's phone shows that name.
            val s = FamilyStore.state.value
            if (s.role == DeviceRole.PARENT && s.childName.isNotBlank()) put("childName", s.childName)
        }
        .put("dailyLimitMinutes", l.dailyLimitMinutes)
        .put("downtime", JSONObject().put("startMinute", l.downtime.startMinute).put("endMinute", l.downtime.endMinute).put("enabled", l.downtime.enabled))
        .put("alwaysAllowed", JSONArray(l.alwaysAllowed.toList()))
        .put("blockedCategories", JSONArray(l.blockedCategories.map { it.name }))

    fun parseLimits(o: JSONObject): Limits {
        val d = o.optJSONObject("downtime") ?: JSONObject()
        return Limits(
            dailyLimitMinutes = o.optInt("dailyLimitMinutes", 120),
            downtime = Schedule(d.optInt("startMinute", 21 * 60), d.optInt("endMinute", 7 * 60), d.optBoolean("enabled", true)),
            // App lists are device-bound (iOS tokens, Android package names); keep the local ones.
            alwaysAllowed = FamilyStore.state.value.limits.alwaysAllowed,
            blockedCategories = (o.optJSONArray("blockedCategories") ?: JSONArray()).let { a ->
                (0 until a.length()).mapNotNull { i -> AppCategory.entries.firstOrNull { it.name == a.optString(i) } }.toSet()
            }
        )
    }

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
        )
    }
}
