package com.childsafety.engine.family

import com.childsafety.engine.text.RiskCategory
import com.childsafety.engine.text.RiskLevel

enum class DeviceRole { PARENT, CHILD }

/** What a parent can ever see: a category, a time and a severity. Never content. */
enum class SignalCategory {
    BULLYING, GROOMING, PERSONAL_DATA, SELF_HARM, EXPLICIT_IMAGE, LIMIT_REACHED,
    /** Uninstall protection was switched off on the child's phone outside SafeFrame. */
    PROTECTION_OFF,
    /** The AI screen protection the parent turned on stopped running on the child's phone. */
    SCREEN_PROTECTION_OFF,
    /**
     * 2.10.1 (from the family line): the child pressed SOS. The position, when the phone had a
     * fresh one, travels with it. HIGH severity by construction.
     */
    SOS;

    companion object {
        fun from(risk: RiskCategory): SignalCategory = when (risk) {
            RiskCategory.BULLYING -> BULLYING
            RiskCategory.GROOMING -> GROOMING
            RiskCategory.PERSONAL_DATA -> PERSONAL_DATA
            RiskCategory.SELF_HARM -> SELF_HARM
        }
    }
}

enum class Severity {
    LOW, MEDIUM, HIGH;

    companion object {
        fun from(level: RiskLevel): Severity = when (level) {
            RiskLevel.HIGH -> HIGH
            RiskLevel.MEDIUM -> MEDIUM
            else -> LOW
        }
    }
}

data class SafetySignal(
    val category: SignalCategory,
    val severity: Severity,
    val atMillis: Long,
    /**
     * 4.0.2: the fix the SOS signal itself carried (the child has repeated lat/lon/accuracy/speed/
     * locAt on the SOS `signal` body since 2.10.1). Null for every non-SOS signal and for SOS
     * signals that arrived without a valid fix (older children). Local state only — never a new
     * wire field; the parent UI prefers this over the current location for the SOS map focus, so
     * an old SOS fix can never overwrite a newer current location ([FamilyState.location]).
     */
    val location: ChildLocation? = null
)

/** Minutes after midnight; a schedule may wrap past midnight (21:00 -> 07:00). */
data class Schedule(val startMinute: Int, val endMinute: Int, val enabled: Boolean) {
    fun contains(minuteOfDay: Int): Boolean {
        if (!enabled || startMinute == endMinute) return false
        return if (startMinute < endMinute) minuteOfDay in startMinute until endMinute
        else minuteOfDay >= startMinute || minuteOfDay < endMinute
    }
}

/** Android app categories (ApplicationInfo.CATEGORY_*) a parent can block as a whole. */
enum class AppCategory { GAME, SOCIAL, VIDEO, AUDIO, NEWS, IMAGE, PRODUCTIVITY, MAPS }

data class Limits(
    /** 0 = no daily limit. */
    val dailyLimitMinutes: Int = 120,
    val downtime: Schedule = Schedule(21 * 60, 7 * 60, enabled = true),
    /**
     * Package names of the child's apps that are never blocked. Until 2.16 chosen only in the
     * child's parent mode; from 2.17.0 the parent picks them from the child's `app_list` and they
     * travel as `allowedApps` in `limits_update` (the old `alwaysAllowed` key is still ignored by
     * the child, because a 2.16 parent filled it with the parent phone's own apps).
     */
    val alwaysAllowed: Set<String> = emptySet(),
    val blockedCategories: Set<AppCategory> = emptySet(),
    /** 2.7.0: Saturday and Sunday limit; [SAME_AS_WEEKDAY] = the daily one, 0 = no limit. */
    val weekendLimitMinutes: Int = SAME_AS_WEEKDAY,
    /** 2.7.0: false = no downtime on the nights before Saturday and Sunday (Friday, Saturday). */
    val downtimeWeekends: Boolean = true,
    /**
     * 2.10.1 (from the family line): school time. On weekdays (Monday–Friday) only, the
     * [schoolBlocked] categories are paused inside the window. Off by default and never on at the
     * weekend, so a phone that never sets it behaves exactly as it did in 2.10.0.
     */
    val school: Schedule = Schedule(8 * 60, 14 * 60, enabled = false),
    val schoolBlocked: Set<AppCategory> = DEFAULT_SCHOOL_BLOCKED
) {
    /** The exact four fields cleared by an approved protection pause; app lists stay device-bound. */
    fun pausedForProtectionStop(): Limits = copy(
        dailyLimitMinutes = 0,
        weekendLimitMinutes = SAME_AS_WEEKDAY,
        downtime = downtime.copy(enabled = false),
        school = school.copy(enabled = false)
    )

    /** Recognises an incidental re-send of the pause shape, not a deliberate new limits edit. */
    fun hasProtectionPauseShape(): Boolean =
        dailyLimitMinutes == 0 && weekendLimitMinutes == SAME_AS_WEEKDAY && !downtime.enabled && !school.enabled

    companion object {
        const val SAME_AS_WEEKDAY = -1
        const val MAX_LIMIT_MINUTES = 12 * 60
        val DEFAULT_SCHOOL_BLOCKED = setOf(AppCategory.GAME, AppCategory.SOCIAL, AppCategory.VIDEO)
    }
}

/**
 * How often the AI looks at the screen. [minIntervalMs] is a floor on the engine's own adaptive
 * rate (10 FPS default, 15 FPS motion boost when allowed, 4 FPS when still; GEMINI.md §3C):
 * REALTIME keeps that policy as it is, the others only ever look less often.
 */
enum class ScanFrequency(val minIntervalMs: Long) {
    REALTIME(0L),
    BALANCED(500L),
    SAVER(1_000L),
    LOW(2_000L);

    companion object {
        fun from(name: String?): ScanFrequency = entries.firstOrNull { it.name == name } ?: REALTIME
    }
}

/**
 * The parent's AI screen protection settings for the child's phone. Chosen on the parent phone
 * only; the child's phone applies them. [watchedApps] are Android package names from the child's
 * own app list ([ChildApp]); with [allApps] every app is watched.
 */
data class ScreenProtection(
    val enabled: Boolean = false,
    val allApps: Boolean = true,
    val watchedApps: Set<String> = emptySet(),
    val frequency: ScanFrequency = ScanFrequency.REALTIME,
    /**
     * 2.10.1 (from the family line): family DNS filter on the child's phone. "" = off, else a
     * provider id ("cleanbrowsing", "adguard", "cloudflare"). Independent of [enabled]: the AI
     * protection and the DNS filter are switched on separately.
     */
    val familyDns: String = "",
    /** Parent's edit time; the child keeps the newest one only. */
    val revision: Long = 0L
) {
    /**
     * Whether the app in front gets scanned. An unknown foreground app (no usage access yet)
     * counts as watched: the protection fails closed rather than open.
     */
    fun watches(packageName: String?): Boolean =
        allApps || packageName == null || packageName in watchedApps
}

/** One app on the child's phone, as the parent's picker shows it. Name only, never usage. */
data class ChildApp(val packageName: String, val label: String)

data class Agreement(
    val rules: List<String>,
    val parentConfirmedAt: Long? = null,
    val childConfirmedAt: Long? = null
) {
    val isConfirmedByBoth: Boolean get() = parentConfirmedAt != null && childConfirmedAt != null

    /** 2.7.0: blank rules dropped, each at most [MAX_RULE_CHARS], at most [MAX_RULES] (also for incoming ones). */
    fun sanitized(): Agreement = copy(
        rules = rules.map { it.trim().replace(WHITESPACE, " ").take(MAX_RULE_CHARS) }.filter { it.isNotEmpty() }.take(MAX_RULES)
    )

    companion object {
        const val MAX_RULES = 20
        const val MAX_RULE_CHARS = 140
        private val WHITESPACE = Regex("\\s+")
    }
}

/** A child's name as every screen shows it: trimmed, single spaces, at most 30 characters, no control characters. */
fun cleanChildName(raw: String): String =
    raw.filter { !it.isISOControl() }.trim().replace(Regex("\\s+"), " ").take(30)

/** EXPIRED (2.7.0): nobody answered within [TimeRequest.EXPIRY_MS]; the child may ask again. */
enum class RequestStatus { PENDING, APPROVED, DENIED, EXPIRED }

/**
 * 3.7.0: distinguishes an extra screen-time request ("Több időt kérek") from a protection break
 * request ("Szünetet kérek", which asks the parent to turn AI screen protection off).
 */
enum class RequestKind { MORE_TIME, PROTECTION_PAUSE }

/**
 * Optional, child-chosen reason. A fixed list, never free text, so nothing personal is stored.
 * READING and FAMILY are 2.7.0; an older app shows the request without a reason.
 */
enum class RequestReason {
    HOMEWORK, FINISH_GAME, TALKING, MUSIC_SPORT, READING, FAMILY,
    /**
     * 3.7.6: "Filmet nézek" (the time-request widget's "Film +45" template). An older parent app
     * (Android before 3.7.6, iOS before 1.8.0) decodes an unknown reason as none and shows the
     * request without one, as with READING / FAMILY in 2.7.0.
     */
    MOVIE
}

data class TimeRequest(
    val id: Long,
    /** What the child asked for (5–120 for [RequestKind.MORE_TIME]; 0 for [RequestKind.PROTECTION_PAUSE]). */
    val minutes: Int,
    val requestedAt: Long,
    val status: RequestStatus = RequestStatus.PENDING,
    val reason: RequestReason? = null,
    /** What the parent actually granted; may differ from [minutes]. Null for [RequestKind.PROTECTION_PAUSE]. */
    val grantedMinutes: Int? = null,
    val kind: RequestKind = RequestKind.MORE_TIME,
    /**
     * 3.7.6: the parent's optional short note with the answer ([AnswerNote], at most 80
     * characters), e.g. "Holnap több lesz". Null = none (or an older parent app).
     */
    val parentNote: String? = null
) {
    /** True when the child asked for "Szünet" (turn screen protection off), not extra minutes. */
    val isProtectionPause: Boolean get() = kind == RequestKind.PROTECTION_PAUSE

    /** Still waiting, but older than [EXPIRY_MS]: shown as expired, a new request is allowed. */
    fun isStale(now: Long): Boolean = status == RequestStatus.PENDING && now - requestedAt > EXPIRY_MS

    /** Waiting for an answer and not stale. */
    fun isOpen(now: Long): Boolean = status == RequestStatus.PENDING && !isStale(now)

    /** A late answer to an expired request still counts, but an answered request never answers twice. */
    val canBeAnswered: Boolean get() = status == RequestStatus.PENDING || status == RequestStatus.EXPIRED

    companion object {
        const val MIN_MINUTES = 5
        const val MAX_MINUTES = 120
        const val STEP_MINUTES = 5
        const val EXPIRY_MS = 2 * 3_600_000L
    }
}

/**
 * Local-only limit snapshot taken before "Leállítás"; never travels in a wire message.
 * [limitsRevision] is the real wire revision of the desired snapshot, reported when a remote
 * resume applies it. Null is only for a legacy local save whose revision is unknown.
 * Protection settings are not duplicated: pausing changes only `FamilyState.protection.enabled`.
 */
data class ProtectionPauseBackup(
    val limits: Limits,
    val limitsRevision: Long? = null
)

data class FamilyState(
    val onboarded: Boolean = false,
    val role: DeviceRole = DeviceRole.CHILD,
    val childName: String = "",
    val limits: Limits = Limits(),
    val agreement: Agreement = Agreement(emptyList()),
    val signals: List<SafetySignal> = emptyList(),
    val requests: List<TimeRequest> = emptyList(),
    /** Extra minutes granted for [bonusDay] ("+15 perc", approved requests). */
    val bonusMinutes: Int = 0,
    val bonusDay: Long = 0,
    /** "Szünet most": everything but always-allowed apps is paused until this time. */
    val pauseUntil: Long = 0,
    /** "Alvásidő" pressed early: downtime starts now and lasts until the schedule ends. */
    val bedtimeFrom: Long = 0,
    val keyboardNudges: Boolean = true,
    /** This phone: the screen capture was started here (and should be running). */
    val screenProtectionEnabled: Boolean = false,
    /** Parent's AI screen protection settings (set on the parent phone, applied on the child's). */
    val protection: ScreenProtection = ScreenProtection(),
    /** Parent phone only: the child's launcher apps, for the protection app picker. */
    val childApps: List<ChildApp> = emptyList(),
    /** Parent phone only: whether the AI protection runs on the child's phone (from the heartbeat). */
    val childProtectionRunning: Boolean? = null,
    /**
     * Parent phone only: whether the child's phone has usage access (from the heartbeat, 2.6.0+).
     * Without it the child's phone cannot tell which app is in front, so the parent's app choice
     * is ignored and every app is watched (fail-closed). Null: not reported yet (older app).
     */
    val childUsageAccess: Boolean? = null,
    /** Parent phone only: the child's last shared position (never a history). */
    val location: ChildLocation? = null,
    /** Parent phone: signals newer than this are "new" (unread dot on the Today tab, 2.7.0). */
    val signalsSeenAt: Long = 0L,
    /** Parent phone only, from the heartbeat (2.7.0): what the child's phone last reported. */
    val child: ChildStatus = ChildStatus(),
    /** Child phone: how many times the screen protection covered something today (count only). */
    val coveredToday: Int = 0,
    val coveredDay: Long = 0L,
    /** Parent phone: notification preferences (2.7.0). */
    val notify: NotifyPrefs = NotifyPrefs(),
    /** This phone: short vibrations on taps and answers. */
    val haptics: Boolean = true,
    /**
     * 2.10.1 (from the family line): parent phone only, the saved places (home, school) used for
     * arrive/leave notices. Worked out on the parent's phone from the position the child already
     * shares; a place is never sent anywhere.
     */
    val places: List<Place> = emptyList(),
    /** Parent phone only: ids of the places the child was last seen inside. */
    val insidePlaces: Set<String> = emptySet(),
    /**
     * 2.17.0 (RemoteControl.kt). Parent phone: the child phone's settings as this parent wants
     * them (mirrored from the child's report while nothing is pending). Child phone: the last
     * `child_settings` applied (its [ChildSettings.revision] is what the heartbeat reports).
     */
    val childSettings: ChildSettings = ChildSettings(),
    /** 2.17.0, parent phone: this phone's last sent revisions. */
    val sent: SentRevisions = SentRevisions(),
    /** 2.17.0, parent phone: the child's applied revisions; null = the child does not report them. */
    val childApplied: AppliedRevisions? = null,
    /** 2.17.0, parent phone: what the child's app announces (empty = older than 2.17.0). */
    val childCaps: Set<String> = emptySet(),
    /** 2.17.0, parent phone: the child phone's permissions and system switches. */
    val childDevice: ChildDeviceStatus = ChildDeviceStatus(),
    /** 2.17.0, child phone: the newest `limits_update` revision applied. */
    val appliedLimitsRev: Long = 0L,
    /** 2.17.0, child phone: what the parent apps announced (`parent_hello`); empty = only older ones. */
    val parentCaps: Set<String> = emptySet(),
    val parentSeenAt: Long = 0L,
    /**
     * 2.18.0, parent phone: child devices in this family at the last sync (-1 = not known). More
     * than one = two children paired into one family before 2.18.0: they share limits and key.
     */
    val familyChildren: Int = -1,
    /**
     * 3.7.6 ([CheckIns]). Parent phone: the child's last [CheckIns.MAX_KEPT] check-ins, newest
     * first. Child phone: the ones this phone sent (the rate limit and the widget read the newest).
     */
    val checkIns: List<CheckIn> = emptyList(),
    /** Previous limits kept locally while an approved "Leállítás" has switched protection off. */
    val protectionPauseBackup: ProtectionPauseBackup? = null,
    /**
     * 4.0 (SOS 2.0): shared SOS incidents, newest first. Both roles keep the incidents of their
     * family; resolved ones are pruned after [SosRules.RESOLVED_RETENTION_MS].
     */
    val sosIncidents: List<SosIncidentState> = emptyList(),
    /**
     * 4.0.6, parent phone: authenticated child device ids whose newest heartbeat announced
     * `sos2_free_text`. Free text is authorized per incident creator, never by another child's cap.
     * Trailing local-only properties preserve the original positional constructor prefix.
     */
    val sosFreeTextChildIds: Set<String> = emptySet(),
    /** Newest processed heartbeat timestamp per authenticated child, for stale-report rejection. */
    val sosFreeTextHeartbeatAt: Map<String, Long> = emptyMap(),
    /**
     * 4.1.0 dispatcher demo: dispatcher ↔ family chat messages, newest last, across all
     * incidents (capped per incident by [DispatcherRules.MAX_CHAT_PER_INCIDENT]).
     */
    val dispatcherChat: List<DispatcherChatMessage> = emptyList(),
    /** 4.1.0 dispatcher demo: the latest dispatcher status per incident id. */
    val dispatcherStatuses: Map<String, DispatcherStatusUpdate> = emptyMap(),
    /** 4.1.0 dispatcher demo: witness report alerts, newest first. */
    val witnessReports: List<WitnessReportAlert> = emptyList(),
    /** §11b: the child's quiet dispatcher requests (child: its own; parent: the child's), newest first. */
    val dispatcherRequests: List<DispatcherRequest> = emptyList(),
    /** The family's DISPATCHER member device id at the last sync (null = none). Not persisted. */
    val dispatcherMemberId: String? = null,
    /** 4.3.0 (§12): the SOS cases the dispatcher has or had, newest first. */
    val dispatcherCases: List<DispatcherCase> = emptyList(),
    /** 4.3.0: the relay's last word on the dispatcher and this child's switch (null = never heard). */
    val dispatcherInfo: DispatcherInfo? = null
) {
    /** Newest local, sent or child-confirmed limits revision; recorded when a pause snapshot is captured. */
    val limitsRevision: Long
        get() = maxOf(sent.limits, appliedLimitsRev, childApplied?.limits ?: 0L)
}

/**
 * One saved place on the parent's phone (2.10.1). [radiusM] is the "is here" radius; leaving needs
 * a little more than that, so a fix wobbling on the edge does not notify in and out.
 */
data class Place(
    val id: String,
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val radiusM: Double = Geofence.DEFAULT_RADIUS_M
)

/**
 * The child's phone as the parent's heartbeat shows it. Numbers only: battery, app version,
 * minutes per day of the last week and how often the protection covered something today.
 * Null fields: an older app on the child's phone that does not send them.
 */
data class ChildStatus(
    val lastSeenAt: Long = 0L,
    val batteryPct: Int? = null,
    val charging: Boolean? = null,
    val versionCode: Int? = null,
    val versionName: String? = null,
    /** Minutes per day, oldest first, the last entry is today. */
    val week: List<Int> = emptyList(),
    val coveredToday: Int? = null
) {
    /** No heartbeat for this long: the phone is probably off or offline. */
    fun isStale(now: Long): Boolean = lastSeenAt > 0 && now - lastSeenAt > STALE_MS

    val batteryLow: Boolean get() = (batteryPct ?: 100) <= LOW_BATTERY_PCT && charging != true

    companion object {
        const val STALE_MS = 2 * 3_600_000L
        const val LOW_BATTERY_PCT = 15
    }
}

/** Parent notifications: [quietHours] keeps non-urgent signals silent 22:00–07:00. */
data class NotifyPrefs(
    val quietHours: Boolean = false,
    val onlyHigh: Boolean = false
) {
    /** Whether a signal of [severity] should ring at [minuteOfDay]. HIGH always does. */
    fun rings(severity: Severity, minuteOfDay: Int): Boolean {
        if (severity == Severity.HIGH) return true
        if (onlyHigh) return false
        return !(quietHours && QUIET.contains(minuteOfDay))
    }

    companion object {
        val QUIET = Schedule(22 * 60, 7 * 60, enabled = true)
    }
}

/** The child's position and speed, shared end-to-end encrypted with the parent phones. */
data class ChildLocation(
    val latitude: Double,
    val longitude: Double,
    /** Metres, 68 % confidence radius. */
    val accuracy: Double,
    /** Metres per second; negative = unknown. */
    val speed: Double,
    val atMillis: Long
) {
    enum class Motion { STILL, WALKING, CYCLING, VEHICLE, UNKNOWN }

    val kmh: Int? get() = if (speed < 0) null else Math.round(speed * 3.6).toInt()

    /** Same bands as the iOS app (SafeFrameKit ChildLocation.motion). */
    val motion: Motion get() {
        val k = kmh ?: return Motion.UNKNOWN
        return when {
            k < 2 -> Motion.STILL
            k < 8 -> Motion.WALKING
            k < 25 -> Motion.CYCLING
            else -> Motion.VEHICLE
        }
    }

    val isValid: Boolean get() = latitude in -90.0..90.0 && longitude in -180.0..180.0 && accuracy >= 0
}
