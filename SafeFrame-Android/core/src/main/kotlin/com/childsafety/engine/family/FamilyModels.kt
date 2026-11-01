package com.childsafety.engine.family

import com.childsafety.engine.text.RiskCategory
import com.childsafety.engine.text.RiskLevel

enum class DeviceRole { PARENT, CHILD }

/** What a parent can ever see: a category, a time and a severity. Never content. */
enum class SignalCategory {
    BULLYING, GROOMING, PERSONAL_DATA, SELF_HARM, EXPLICIT_IMAGE, LIMIT_REACHED,
    /** Uninstall protection was switched off on the child's phone outside SafeFrame. */
    PROTECTION_OFF;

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
    val blockedCategories: Set<AppCategory> = emptySet()
)

data class Agreement(
    val rules: List<String>,
    val parentConfirmedAt: Long? = null,
    val childConfirmedAt: Long? = null
) {
    val isConfirmedByBoth: Boolean get() = parentConfirmedAt != null && childConfirmedAt != null
}

enum class RequestStatus { PENDING, APPROVED, DENIED }

/** Optional, child-chosen reason. A fixed list, never free text, so nothing personal is stored. */
enum class RequestReason { HOMEWORK, FINISH_GAME, TALKING, MUSIC_SPORT }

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
    val screenProtectionEnabled: Boolean = false,
    /** Parent phone only: the child's last shared position (never a history). */
    val location: ChildLocation? = null
)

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
