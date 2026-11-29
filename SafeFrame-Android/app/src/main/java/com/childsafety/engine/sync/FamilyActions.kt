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
import com.childsafety.engine.family.Limits
import com.childsafety.engine.family.Place
import com.childsafety.engine.family.RequestReason
import com.childsafety.engine.family.RequestStatus
import com.childsafety.engine.family.ScanFrequency
import com.childsafety.engine.family.ScreenProtection
import com.childsafety.engine.family.SafetySignal
import com.childsafety.engine.family.Schedule
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.family.TimeRequest
import com.childsafety.engine.family.cleanChildName
import org.json.JSONArray
import org.json.JSONObject

/**
 * Every family change goes through here: local state first (works offline), then an encrypted
 * message. Message bodies and the idempotent apply rules match the iOS app
 * (SafeFrame-iOS/Shared/Sync/FamilyActions.swift, docs/ARCHITECTURE.md "Message bodies").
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
     *
     * 2.10.1 (from the family line): the battery is read here with [BatteryState.read], from the
     * context [init] stored or the one [context] passes. A refused read comes back as -1/false and
     * then nothing is sent: the parent keeps the last real value instead of a made-up 0 %.
     */
    fun heartbeat(
        usedMinutes: Int, week: List<Int>, lastFingerprint: String?, lastSentAt: Long,
        now: Long = System.currentTimeMillis(), protectionRunning: Boolean = false,
        usageAccess: Boolean = true, batteryPct: Int? = null, charging: Boolean? = null,
        context: android.content.Context? = null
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
        FamilyStore.update { it.copy(limits = limits) }
        FamilySync.send(WireMessage.LIMITS_UPDATE, JSONObject().put("limits", limitsJson(limits)).put("revision", now))
    }

    fun updateAgreement(agreement: Agreement, now: Long = System.currentTimeMillis()) {
        val clean = agreement.sanitized()
        FamilyStore.update { it.copy(agreement = clean) }
        FamilySync.send(WireMessage.AGREEMENT_UPDATE, JSONObject().put("agreement", agreementJson(clean)).put("revision", now))
    }

    /** Local edit from the Limits / Agreement screens; limit and agreement changes are synced. */
    fun edit(transform: (FamilyState) -> FamilyState) {
        val before = FamilyStore.state.value
        FamilyStore.update { s -> transform(s).let { it.copy(agreement = it.agreement.sanitized()) } }
        val after = FamilyStore.state.value
        val now = System.currentTimeMillis()
        if (after.limits != before.limits) {
            FamilySync.send(WireMessage.LIMITS_UPDATE, JSONObject().put("limits", limitsJson(after.limits)).put("revision", now))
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
        data class Answered(val approved: Boolean, val minutes: Int) : Effect
        data object LimitsChanged : Effect
        data object LocationUpdated : Effect
        /** Child phone: the parent changed the AI screen protection. */
        data class ProtectionChanged(val protection: ScreenProtection) : Effect
        /** Child phone: the parent wants the app list again. */
        data object AppListRequested : Effect
        /** Applied by SyncRunner, which has a Context for the PIN vault. */
        data class PinUpdate(val salt: ByteArray, val hash: ByteArray, val iterations: Int, val setAt: Long) : Effect
        /** Parent phone (2.7.0): the child's battery dropped to [pct] % and it is not charging. */
        data class ChildBatteryLow(val pct: Int) : Effect
        /** Parent phone (2.10.1): from one new position, the child arrived at / left saved places. */
        data class PlacesChanged(val entered: List<Place>, val left: List<Place>) : Effect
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
                    // The child's phone allows one open request: a new one replaces any older one still waiting here.
                    FamilyStore.update { s ->
                        val older = s.requests.map { if (it.status == RequestStatus.PENDING) it.copy(status = RequestStatus.EXPIRED) else it }
                        s.copy(requests = (listOf(r) + older).take(50))
                    }
                    effect = Effect.NewRequest(r)
                }
            }
            WireMessage.TIME_ANSWER -> if (role == DeviceRole.CHILD) {
                val id = b.optLong("requestId")
                // An answer to a request that expired meanwhile still counts (2.7.0), but only once.
                val pending = FamilyStore.state.value.requests.firstOrNull {
                    it.id == id && (it.status == RequestStatus.PENDING || it.status == RequestStatus.EXPIRED)
                }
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
                    val name = cleanChildName(l.optString("childName").ifBlank { b.optString("childName") })
                    FamilyStore.update { it.copy(limits = parseLimits(l), childName = name.ifBlank { it.childName }) }
                    effect = Effect.LimitsChanged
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
                FamilyStore.update { s ->
                    s.copy(
                        child = status,
                        childProtectionRunning = if (b.has("screenProtection")) b.optBoolean("screenProtection") else s.childProtectionRunning,
                        childUsageAccess = if (b.has("usageAccess")) b.optBoolean("usageAccess") else s.childUsageAccess,
                        childName = cleanChildName(b.optString("childName")).ifBlank { s.childName },
                        // Mirror fields from the heartbeat, coerced like parseLimits: a buggy or
                        // tampered child build cannot wedge the parent's mirror with absurd values.
                        limits = s.limits.copy(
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
        return effect
    }

    private const val LOCATION_FUTURE_MS = 5 * 60_000L
    private const val LOCATION_MAX_AGE_MS = 24 * 3_600_000L
    /** The parent is told once when the child's battery falls to this (2.7.0). */
    const val BATTERY_ALERT_PCT = 10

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
            // App lists are device-bound (iOS tokens, Android package names); keep the local ones.
            alwaysAllowed = FamilyStore.state.value.limits.alwaysAllowed,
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
