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
 */
object FamilyStore {

    private const val PREFS = "safeframe_family_v1"
    private const val KEY_STATE = "state"
    private const val MAX_SIGNALS = 200
    private const val SIGNAL_DEDUP_MS = 10 * 60_000L

    private var prefs: SharedPreferences? = null
    private val _state = MutableStateFlow(FamilyState())
    val state: StateFlow<FamilyState> = _state.asStateFlow()

    @Synchronized
    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        _state.value = p.getString(KEY_STATE, null)?.let { runCatching { decode(JSONObject(it)) }.getOrNull() }
            ?: FamilyState()
    }

    @Synchronized
    fun update(transform: (FamilyState) -> FamilyState) {
        val next = transform(_state.value)
        _state.value = next
        prefs?.edit()?.putString(KEY_STATE, encode(next).toString())?.apply()
    }

    /** Called by the keyboard and the limit guard. Repeats within 10 minutes are merged. */
    fun recordSignal(category: SignalCategory, severity: Severity, now: Long = System.currentTimeMillis()) = update { s ->
        val recent = s.signals.firstOrNull { it.category == category && now - it.atMillis < SIGNAL_DEDUP_MS }
        val signals = if (recent != null) {
            if (severity > recent.severity) s.signals.map { if (it === recent) it.copy(severity = severity) else it }
            else s.signals
        } else {
            (listOf(SafetySignal(category, severity, now)) + s.signals).take(MAX_SIGNALS)
        }
        s.copy(signals = signals)
    }

    fun addBonusMinutes(minutes: Int, now: Long = System.currentTimeMillis()) = update { s ->
        val today = LimitPolicy.dayKey(now)
        val current = if (s.bonusDay == today) s.bonusMinutes else 0
        s.copy(bonusMinutes = current + minutes, bonusDay = today)
    }

    /** The child asks for any number of minutes (clamped to 5–120); one pending request at a time. */
    fun requestMoreTime(minutes: Int, reason: RequestReason? = null, now: Long = System.currentTimeMillis()) = update { s ->
        val m = minutes.coerceIn(TimeRequest.MIN_MINUTES, TimeRequest.MAX_MINUTES)
        if (s.requests.any { it.status == RequestStatus.PENDING }) s
        else s.copy(requests = (listOf(TimeRequest(now, m, now, reason = reason)) + s.requests).take(50))
    }

    /** The parent approves (optionally with a different amount) or declines. */
    fun answerRequest(id: Long, approve: Boolean, grantedMinutes: Int? = null, now: Long = System.currentTimeMillis()) {
        val request = _state.value.requests.firstOrNull { it.id == id } ?: return
        val granted = (grantedMinutes ?: request.minutes).coerceIn(TimeRequest.MIN_MINUTES, TimeRequest.MAX_MINUTES)
        update { s ->
            s.copy(requests = s.requests.map {
                if (it.id != id) it
                else if (approve) it.copy(status = RequestStatus.APPROVED, grantedMinutes = granted)
                else it.copy(status = RequestStatus.DENIED)
            })
        }
        if (approve) addBonusMinutes(granted, now)
    }

    @Synchronized
    fun wipe() {
        prefs?.edit()?.clear()?.apply()
        _state.value = FamilyState()
    }

    // --- JSON ---

    private fun encode(s: FamilyState): JSONObject = JSONObject().apply {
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
            put("scStart", s.limits.school.startMinute)
            put("scEnd", s.limits.school.endMinute)
            put("scOn", s.limits.school.enabled)
            put("scBlocked", JSONArray(s.limits.schoolBlocked.map { it.name }))
        })
        put("agreement", JSONObject().apply {
            put("rules", JSONArray(s.agreement.rules))
            put("parentAt", s.agreement.parentConfirmedAt ?: 0L)
            put("childAt", s.agreement.childConfirmedAt ?: 0L)
        })
        put("signals", JSONArray().apply {
            s.signals.forEach { put(JSONObject().put("c", it.category.name).put("s", it.severity.name).put("t", it.atMillis)) }
        })
        put("requests", JSONArray().apply {
            s.requests.forEach {
                put(
                    JSONObject().put("id", it.id).put("m", it.minutes).put("t", it.requestedAt).put("st", it.status.name)
                        .put("r", it.reason?.name ?: "").put("g", it.grantedMinutes ?: 0)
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
        put("childApps", JSONArray().apply { s.childApps.forEach { put(JSONObject().put("p", it.packageName).put("l", it.label)) } })
        s.childProtectionRunning?.let { put("childScreen", it) }
        s.location?.let {
            put("loc", JSONObject().put("lat", it.latitude).put("lon", it.longitude).put("acc", it.accuracy).put("spd", it.speed).put("t", it.atMillis))
        }
        s.childBatteryPct?.let { put("childBat", it) }
        s.childCharging?.let { put("childChg", it) }
        s.childCoveragePct?.let { put("childCov", it) }
        s.childDnsRunning?.let { put("childDns", it) }
        put("childSeen", s.childSeenAt)
        put("childWeek", JSONArray(s.childWeek))
        put("places", JSONArray().apply {
            s.places.forEach { put(JSONObject().put("id", it.id).put("n", it.name).put("lat", it.latitude).put("lon", it.longitude).put("r", it.radiusM)) }
        })
        put("inside", JSONArray(s.insidePlaces.toList()))
    }

    private fun decode(o: JSONObject): FamilyState {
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
                school = Schedule(l.optInt("scStart", 8 * 60), l.optInt("scEnd", 14 * 60), l.optBoolean("scOn", false)),
                schoolBlocked = if (l.has("scBlocked")) l.optJSONArray("scBlocked").strings()
                    .mapNotNull { n -> AppCategory.entries.firstOrNull { it.name == n } }.toSet() else Limits.DEFAULT_SCHOOL_BLOCKED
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
                    it.optLong("t")
                )
            },
            requests = o.optJSONArray("requests").objects().map {
                TimeRequest(
                    it.optLong("id"), it.optInt("m"), it.optLong("t"), enumOr(it.optString("st"), RequestStatus.PENDING),
                    reason = RequestReason.entries.firstOrNull { r -> r.name == it.optString("r") },
                    grantedMinutes = it.optInt("g").takeIf { g -> g > 0 }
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
            location = o.optJSONObject("loc")?.let {
                ChildLocation(it.optDouble("lat"), it.optDouble("lon"), it.optDouble("acc"), it.optDouble("spd", -1.0), it.optLong("t"))
            },
            childBatteryPct = if (o.has("childBat")) o.optInt("childBat") else null,
            childCharging = if (o.has("childChg")) o.optBoolean("childChg") else null,
            childCoveragePct = if (o.has("childCov")) o.optInt("childCov") else null,
            childDnsRunning = if (o.has("childDns")) o.optBoolean("childDns") else null,
            childSeenAt = o.optLong("childSeen"),
            childWeek = o.optJSONArray("childWeek")?.let { a -> (0 until a.length()).map { a.optInt(it) } } ?: emptyList(),
            places = o.optJSONArray("places").objects().mapNotNull {
                val id = it.optString("id")
                if (id.isBlank()) null else Place(id, it.optString("n"), it.optDouble("lat"), it.optDouble("lon"), it.optDouble("r", Geofence.DEFAULT_RADIUS_M))
            },
            insidePlaces = o.optJSONArray("inside").strings().toSet()
        )
    }

    private inline fun <reified E : Enum<E>> enumOr(name: String, fallback: E): E =
        enumValues<E>().firstOrNull { it.name == name } ?: fallback

    private fun JSONArray?.strings(): List<String> =
        if (this == null) emptyList() else (0 until length()).map { getString(it) }

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
}
