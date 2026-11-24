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
    /** The child pressed SOS (2.6.0); the position, when known, comes with it. */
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
    val atMillis: Long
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
    val alwaysAllowed: Set<String> = emptySet(),
    val blockedCategories: Set<AppCategory> = emptySet(),
    /** School time (2.6.0): on weekdays (Monday–Friday) only, [schoolBlocked] categories are paused. */
    val school: Schedule = Schedule(8 * 60, 14 * 60, enabled = false),
    val schoolBlocked: Set<AppCategory> = DEFAULT_SCHOOL_BLOCKED
) {
    companion object {
        val DEFAULT_SCHOOL_BLOCKED = setOf(AppCategory.GAME, AppCategory.SOCIAL, AppCategory.VIDEO)
    }
}

/**
 * How often the AI looks at the screen. [minIntervalMs] is a floor on the engine's own adaptive
 * rate (5 FPS, 8 FPS motion boost when cool, 2 FPS when still; GEMINI.md §3C): REALTIME keeps
 * that policy as it is, the others only ever look less often.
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
     * Family DNS filter on the child's phone (2.6.0): "" = off, else a provider id
     * ("cleanbrowsing", "adguard", "cloudflare"). Independent of [enabled].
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
}

enum class RequestStatus { PENDING, APPROVED, DENIED }

/** Optional, child-chosen reason. A fixed list, never free text, so nothing personal is stored. */
enum class RequestReason { HOMEWORK, FINISH_GAME, TALKING, MUSIC_SPORT, READING, CHORES }

data class TimeRequest(
    val id: Long,
    /** What the child asked for (5–120). */
    val minutes: Int,
    val requestedAt: Long,
    val status: RequestStatus = RequestStatus.PENDING,
    val reason: RequestReason? = null,
    /** What the parent actually granted; may differ from [minutes]. */
    val grantedMinutes: Int? = null
) {
    companion object {
        const val MIN_MINUTES = 5
        const val MAX_MINUTES = 120
        const val STEP_MINUTES = 5
    }
}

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
    /** Parent phone only: the child's last shared position (never a history). */
    val location: ChildLocation? = null,
    /** Parent phone only (heartbeat, 2.6.0): the child's battery in 5% steps, and whether it charges. */
    val childBatteryPct: Int? = null,
    val childCharging: Boolean? = null,
    /** Parent phone only: share of today's screen-on time the AI protection actually ran (0..100). */
    val childCoveragePct: Int? = null,
    /** Parent phone only: whether the family DNS filter runs on the child's phone (heartbeat). */
    val childDnsRunning: Boolean? = null,
    /** Parent phone only: when the child's phone last sent a heartbeat. */
    val childSeenAt: Long = 0L,
    /** Parent phone only: the child's minutes for the last 7 days, oldest first (today last). */
    val childWeek: List<Int> = emptyList(),
    /** Parent phone only: saved places (home, school) for arrive/leave notices. Never sent anywhere. */
    val places: List<Place> = emptyList(),
    /** Parent phone only: ids of the places the child was last seen inside. */
    val insidePlaces: Set<String> = emptySet()
)

/** A place the parent saved on their own phone (2.6.0): centre and radius in metres. */
data class Place(val id: String, val name: String, val latitude: Double, val longitude: Double, val radiusM: Double = Geofence.DEFAULT_RADIUS_M)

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
