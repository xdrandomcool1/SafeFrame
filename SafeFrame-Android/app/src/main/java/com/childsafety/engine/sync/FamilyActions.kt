package com.childsafety.engine.sync

import com.childsafety.engine.core.sync.Incoming
import com.childsafety.engine.core.sync.WireMessage
import com.childsafety.engine.family.Agreement
import com.childsafety.engine.family.AppCategory
import com.childsafety.engine.family.ChildApp
import com.childsafety.engine.family.ChildLocation
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.Geofence
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.Place
import com.childsafety.engine.family.Limits
import com.childsafety.engine.family.RequestReason
import com.childsafety.engine.family.RequestStatus
import com.childsafety.engine.family.ScanFrequency
import com.childsafety.engine.family.ScreenProtection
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
    fun heartbeat(
        usedMinutes: Int, week: List<Int>, lastFingerprint: String?, lastSentAt: Long,
        now: Long = System.currentTimeMillis(), protectionRunning: Boolean = false,
        /** 2.6.0: battery in 5% steps (-1 unknown), charging, protection coverage today (null unknown). */
        batteryPct: Int = -1, charging: Boolean = false, coveragePct: Int? = null
    ): Pair<String, Long>? {
        val s = FamilyStore.state.value
        if (s.role != DeviceRole.CHILD) return null
        val body = JSONObject().put("usedMinutes", usedMinutes).put("dayKey", LimitPolicy.dayKey(now)).put("week", JSONArray(week))
            .put("limitMinutes", s.limits.dailyLimitMinutes).put("bonusMinutes", s.bonusMinutes).put("bonusDay", s.bonusDay)
            .put("pauseUntil", s.pauseUntil).put("bedtimeFrom", s.bedtimeFrom).put("childName", s.childName)
            .put("screenProtection", protectionRunning)
            .put("familyDns", com.childsafety.engine.dns.FamilyDnsService.isRunning)
            .apply {
                if (batteryPct in 0..100) put("battery", batteryPct / 5 * 5).put("charging", charging)
                if (coveragePct != null && s.protection.enabled) put("coverage", coveragePct)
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
    }

    /**
     * Child phone: SOS (2.6.0). Sent at once, with the position when the phone has a recent one;
     * the parent's phone shows a loud notification and the map. Recorded here as a signal too.
     */
    fun sos(location: ChildLocation?, now: Long = System.currentTimeMillis()) {
        if (FamilyStore.state.value.role != DeviceRole.CHILD) return
        FamilyStore.recordSignal(SignalCategory.SOS, Severity.HIGH, now)
        FamilySync.send(
            WireMessage.SOS,
            JSONObject().put("at", now).apply {
                if (location != null && location.isValid) {
                    put("lat", location.latitude).put("lon", location.longitude).put("accuracy", location.accuracy)
                        .put("speed", location.speed).put("locAt", location.atMillis)
                }
            }
        )
    }

    /** Parent phone: a place for arrive/leave notices, kept on this phone only (2.6.0). */
    fun addPlace(name: String, latitude: Double, longitude: Double, radiusM: Double = Geofence.DEFAULT_RADIUS_M) {
        val place = Place("p" + System.currentTimeMillis(), name.take(40), latitude, longitude, radiusM)
        FamilyStore.update { s ->
            val inside = s.location?.let { l -> Geofence.update(listOf(place), emptySet(), l).inside } ?: emptySet()
            s.copy(places = (s.places + place).takeLast(MAX_PLACES), insidePlaces = s.insidePlaces + inside)
        }
    }

    fun removePlace(id: String) {
        FamilyStore.update { s -> s.copy(places = s.places.filter { it.id != id }, insidePlaces = s.insidePlaces - id) }
    }

    private const val MAX_PLACES = 8

    /** Parent phone: pause everything but always-allowed apps for [minutes] (2.6.0, "Vacsoraidő"). */
    fun pauseFor(minutes: Int, now: Long = System.currentTimeMillis()) {
        val m = minutes.coerceIn(5, 12 * 60)
        FamilyStore.update { it.copy(pauseUntil = now + m * 60_000L) }
        FamilySync.send(WireMessage.QUICK_ACTION, JSONObject().put("action", PAUSE_FOR).put("minutes", m).put("at", now))
    }

    const val PAUSE_FOR = "PAUSE_FOR"

    /**
     * Child phone: the launcher apps for the parent's protection picker (package + name only).
     * Sent when the list changed or the parent asked for it; returns the new fingerprint, or null
     * when nothing was sent.
     */
    fun sendAppList(apps: List<ChildApp>, lastFingerprint: String?): String? {
        if (FamilyStore.state.value.role != DeviceRole.CHILD) return null
        val sorted = apps.distinctBy { it.packageName }.sortedBy { it.packageName }.take(MAX_APPS)
        val fingerprint = sorted.joinToString("|") { it.packageName + "=" + it.label }
        if (fingerprint == lastFingerprint) return null
        val list = JSONArray()
        sorted.forEach { list.put(JSONObject().put("p", it.packageName).put("l", it.label.take(60))) }
        FamilySync.send(WireMessage.APP_LIST, JSONObject().put("apps", list).put("at", System.currentTimeMillis()), deliverNow = false)
        return fingerprint
    }

    private const val MAX_APPS = 400

    // --- parent (or the local parent mode on the child's phone) ---

    /** Parent phone: AI screen protection on/off, which apps and how often, to the child's phone. */
    fun updateProtection(protection: ScreenProtection, now: Long = System.currentTimeMillis()) {
        val p = protection.copy(revision = now)
        FamilyStore.update { it.copy(protection = p) }
        FamilySync.send(WireMessage.PROTECTION_UPDATE, JSONObject().put("protection", protectionJson(p)))
    }

    /** Parent phone: ask the child's phone for its app list again (refresh in the picker). */
    fun requestAppList() {
        FamilySync.send(WireMessage.APP_LIST_REQUEST, JSONObject().put("at", System.currentTimeMillis()))
    }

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
        /** Child phone: the parent changed the AI screen protection. */
        data class ProtectionChanged(val protection: ScreenProtection) : Effect
        /** Child phone: the parent wants the app list again. */
        data object AppListRequested : Effect
        /** Parent phone: the child pressed SOS (2.6.0). */
        data class Sos(val location: ChildLocation?, val atMillis: Long) : Effect
        /** Parent phone: the child's battery fell under [LOW_BATTERY_PCT] while not charging. */
        data class LowBattery(val pct: Int) : Effect
        /** Parent phone: the child arrived at / left saved places (from a new position). */
        data class PlacesChanged(val entered: List<Place>, val left: List<Place>) : Effect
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
                if (b.optString("action") == PAUSE_FOR) {
                    val m = b.optInt("minutes", 30).coerceIn(5, 12 * 60)
                    FamilyStore.update { it.copy(pauseUntil = b.optLong("at", now) + m * 60_000L) }
                }
                Quick.entries.firstOrNull { it.wire == b.optString("action") }?.let { q ->
                    FamilyStore.update { apply(q, it, b.optLong("at", now)) }
                }
            }
            WireMessage.SOS -> if (role == DeviceRole.PARENT) {
                val at = b.optLong("at", now)
                val l = if (b.has("lat")) ChildLocation(
                    b.optDouble("lat", Double.NaN), b.optDouble("lon", Double.NaN),
                    b.optDouble("accuracy", 0.0), b.optDouble("speed", -1.0), b.optLong("locAt", at)
                ).takeIf { it.isValid } else null
                if (FamilyStore.state.value.signals.none { it.category == SignalCategory.SOS && it.atMillis == at }) {
                    FamilyStore.update { s ->
                        s.copy(
                            signals = (listOf(SafetySignal(SignalCategory.SOS, Severity.HIGH, at)) + s.signals).take(200),
                            location = if (l != null && l.atMillis > (s.location?.atMillis ?: 0L)) l else s.location
                        )
                    }
                    effect = Effect.Sos(l, at)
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
                    val before = FamilyStore.state.value
                    val g = Geofence.update(before.places, before.insidePlaces, l)
                    FamilyStore.update { it.copy(location = l, insidePlaces = g.inside) }
                    effect = if (g.entered.isNotEmpty() || g.left.isNotEmpty()) Effect.PlacesChanged(g.entered, g.left) else Effect.LocationUpdated
                }
            }
            WireMessage.PROTECTION_UPDATE -> if (role == DeviceRole.CHILD) {
                b.optJSONObject("protection")?.let { o ->
                    val p = parseProtection(o)
                    // A late, older edit never overrides a newer one.
                    if (p.revision >= FamilyStore.state.value.protection.revision) {
                        FamilyStore.update { it.copy(protection = p) }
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
            WireMessage.HEARTBEAT -> if (role == DeviceRole.PARENT) {
                val beforeBattery = FamilyStore.state.value.childBatteryPct
                val battery = if (b.has("battery")) b.optInt("battery", -1).takeIf { it in 0..100 } else null
                val charging = if (b.has("charging")) b.optBoolean("charging") else null
                if (battery != null && battery <= LOW_BATTERY_PCT && charging != true && (beforeBattery == null || beforeBattery > LOW_BATTERY_PCT)) {
                    effect = Effect.LowBattery(battery)
                }
                val weekIn = b.optJSONArray("week")?.let { a -> (0 until a.length()).map { a.optInt(it).coerceIn(0, 24 * 60) } }
                FamilyStore.update { s ->
                    s.copy(
                        childBatteryPct = battery ?: s.childBatteryPct,
                        childCharging = charging ?: s.childCharging,
                        childCoveragePct = if (b.has("coverage")) b.optInt("coverage").coerceIn(0, 100) else s.childCoveragePct,
                        childDnsRunning = if (b.has("familyDns")) b.optBoolean("familyDns") else s.childDnsRunning,
                        childSeenAt = maxOf(s.childSeenAt, now),
                        childWeek = weekIn?.takeIf { it.isNotEmpty() }?.takeLast(7) ?: s.childWeek
                    )
                }
                FamilyStore.update { s ->
                    s.copy(
                        childProtectionRunning = if (b.has("screenProtection")) b.optBoolean("screenProtection") else s.childProtectionRunning,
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

    /** The parent is told once when the child's battery falls to this (5% steps) while not charging. */
    const val LOW_BATTERY_PCT = 15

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
        .put("school", JSONObject().put("startMinute", l.school.startMinute).put("endMinute", l.school.endMinute).put("enabled", l.school.enabled))
        .put("schoolBlocked", JSONArray(l.schoolBlocked.map { it.name }))

    fun parseLimits(o: JSONObject): Limits {
        val d = o.optJSONObject("downtime") ?: JSONObject()
        return Limits(
            dailyLimitMinutes = o.optInt("dailyLimitMinutes", 120),
            downtime = Schedule(d.optInt("startMinute", 21 * 60), d.optInt("endMinute", 7 * 60), d.optBoolean("enabled", true)),
            // App lists are device-bound (iOS tokens, Android package names); keep the local ones.
            alwaysAllowed = FamilyStore.state.value.limits.alwaysAllowed,
            blockedCategories = (o.optJSONArray("blockedCategories") ?: JSONArray()).let { a ->
                (0 until a.length()).mapNotNull { i -> AppCategory.entries.firstOrNull { it.name == a.optString(i) } }.toSet()
            },
            school = o.optJSONObject("school")?.let { sc ->
                Schedule(sc.optInt("startMinute", 8 * 60), sc.optInt("endMinute", 14 * 60), sc.optBoolean("enabled", false))
            } ?: Schedule(8 * 60, 14 * 60, false),
            schoolBlocked = o.optJSONArray("schoolBlocked")?.let { a ->
                (0 until a.length()).mapNotNull { i -> AppCategory.entries.firstOrNull { it.name == a.optString(i) } }.toSet()
            } ?: Limits.DEFAULT_SCHOOL_BLOCKED
        )
    }

    fun protectionJson(p: ScreenProtection): JSONObject = JSONObject()
        .put("enabled", p.enabled)
        .put("allApps", p.allApps)
        .put("apps", JSONArray(p.watchedApps.sorted()))
        .put("frequency", p.frequency.name)
        .put("dns", p.familyDns)
        .put("revision", p.revision)

    fun parseProtection(o: JSONObject): ScreenProtection {
        val apps = o.optJSONArray("apps") ?: JSONArray()
        return ScreenProtection(
            enabled = o.optBoolean("enabled"),
            allApps = o.optBoolean("allApps", true),
            watchedApps = (0 until apps.length()).map { apps.optString(it) }.filter { it.isNotBlank() }.toSet(),
            frequency = ScanFrequency.from(o.optString("frequency")),
            familyDns = o.optString("dns").take(32),
            revision = o.optLong("revision")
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
