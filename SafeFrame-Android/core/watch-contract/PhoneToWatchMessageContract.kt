package com.childsafety.engine.core.watch

import org.json.JSONObject

/**
 * Phone ⇄ Wear OS watch over the Wear Data Layer (Bluetooth / the phone's own link). The watch
 * never talks to the relay: the phone publishes a [WatchSnapshot] and executes [WatchAction]s
 * with the same rules as its own UI. Text is already localised on the phone.
 */
object WatchPaths {
    const val STATE = "/safeframe/state"
    const val ACTION = "/safeframe/action"
}

/** 3.7.6: the AI screen protection as the phone knows it. */
enum class WatchProtection { RUNNING, STOPPED, OFF }

data class WatchSnapshot(
    val isParent: Boolean,
    val paired: Boolean,
    val childName: String,
    val usedMinutes: Int,
    /** 0 = no daily limit. */
    val limitMinutes: Int,
    val leftMinutes: Int?,
    val pendingId: Long? = null,
    val pendingMinutes: Int? = null,
    val pendingReason: String? = null,
    /** 3.7.0: true when the pending request asks to turn protection off ("Szünet"), not extra minutes. */
    val pendingProtectionPause: Boolean = false,
    val paused: Boolean = false,
    val bedtime: Boolean = false,
    /** Latest signal, already localised: "Zaklatás · magas". */
    val signalTitle: String? = null,
    val signalTime: String? = null,
    val signalHigh: Boolean = false,
    val updatedAt: Long = 0,
    // 3.7.6, all optional: an older phone sends none of them and the watch shows what it did before.
    /** False: [usedMinutes] and [leftMinutes] are placeholders (no usage access, no report today). */
    val usedKnown: Boolean = true,
    /** Null = not reported. */
    val protection: WatchProtection? = null,
    /** Minute of day the next rest time starts today, or ends when [resting]; null = none. */
    val restMinute: Int? = null,
    val resting: Boolean = false,
    /** Parent: how many requests are open, the pending one included. */
    val openRequests: Int? = null,
    // 4.0 (SOS 2.0), all optional and locale-neutral: an older phone sends none of them and the
    // watch shows no SOS row. The phone sends STRUCTURED data only — never pre-localised strings —
    // so the watch localises every user-facing word with its own resources (HU/EN parity).
    // No precise location, no chat text — those stay on the phone by default.
    /** How many SOS incidents are currently active (0 = none). */
    val sosActiveCount: Int = 0,
    /** Incident id of the newest active incident; null when none. */
    val sosIncidentId: String? = null,
    /** Child name for the parent watch (family scope); null on the child's own watch. */
    val sosChildName: String? = null,
    /** When the newest active incident was created (epoch ms); 0 = none. */
    val sosCreatedAt: Long = 0,
    /** How many parents have responded to the newest active incident (0 = none yet). */
    val sosResponseCount: Int = 0,
    /** Display alias of the parent with the latest response; null = no alias shared. */
    val sosLatestResponseAlias: String? = null,
    /** Enum name of the latest response (SEEN/CAN_GO/CANNOT_GO/GOING); null = no response yet. */
    val sosLatestResponseName: String? = null,
    /** Claim state: NONE / PENDING_ONE / COMPETING / ACCEPTED; null = no active incident. */
    val sosClaimStateName: String? = null,
    /** Display alias of the accepted primary responder; null = none or no alias shared. */
    val sosPrimaryAlias: String? = null,
    /** Number of competing PENDING primary claims (0 = no conflict). */
    val sosCompetingCount: Int = 0
) {
    val openCount: Int get() = openRequests ?: if (pendingId != null) 1 else 0

    /** True when there is at least one active SOS incident the watch should surface. */
    val hasActiveSos: Boolean get() = sosActiveCount > 0 && sosIncidentId != null

    val progress: Float get() = if (limitMinutes <= 0) 0f else (usedMinutes.toFloat() / limitMinutes).coerceIn(0f, 1f)

    fun toJson(): String = JSONObject()
        .put("isParent", isParent).put("paired", paired).put("childName", childName)
        .put("used", usedMinutes).put("limit", limitMinutes).put("left", leftMinutes ?: -1)
        .put("pendingId", pendingId ?: 0L).put("pendingMinutes", pendingMinutes ?: 0).put("pendingReason", pendingReason ?: "")
        .put("pendingProtectionPause", pendingProtectionPause)
        .put("paused", paused).put("bedtime", bedtime)
        .put("signalTitle", signalTitle ?: "").put("signalTime", signalTime ?: "").put("signalHigh", signalHigh)
        .put("updatedAt", updatedAt)
        .put("usedKnown", usedKnown).put("protection", protection?.name ?: "")
        .put("restMinute", restMinute ?: -1).put("resting", resting)
        .put("openRequests", openRequests ?: -1)
        .put("sosActiveCount", sosActiveCount)
        .put("sosIncidentId", sosIncidentId ?: "")
        .put("sosChildName", sosChildName ?: "")
        .put("sosCreatedAt", sosCreatedAt)
        .put("sosResponseCount", sosResponseCount)
        .put("sosLatestResponseAlias", sosLatestResponseAlias ?: "")
        .put("sosLatestResponseName", sosLatestResponseName ?: "")
        .put("sosClaimStateName", sosClaimStateName ?: "")
        .put("sosPrimaryAlias", sosPrimaryAlias ?: "")
        .put("sosCompetingCount", sosCompetingCount)
        .toString()

    companion object {
        val EMPTY = WatchSnapshot(isParent = false, paired = false, childName = "", usedMinutes = 0, limitMinutes = 0, leftMinutes = null)

        fun parse(json: String): WatchSnapshot? = runCatching {
            val o = JSONObject(json)
            WatchSnapshot(
                isParent = o.optBoolean("isParent"),
                paired = o.optBoolean("paired"),
                childName = o.optString("childName"),
                usedMinutes = o.optInt("used"),
                limitMinutes = o.optInt("limit"),
                leftMinutes = o.optInt("left", -1).takeIf { it >= 0 },
                pendingId = o.optLong("pendingId").takeIf { it != 0L },
                pendingMinutes = o.optInt("pendingMinutes").takeIf { it > 0 },
                pendingReason = o.optString("pendingReason").ifBlank { null },
                pendingProtectionPause = o.optBoolean("pendingProtectionPause"),
                paused = o.optBoolean("paused"),
                bedtime = o.optBoolean("bedtime"),
                signalTitle = o.optString("signalTitle").ifBlank { null },
                signalTime = o.optString("signalTime").ifBlank { null },
                signalHigh = o.optBoolean("signalHigh"),
                updatedAt = o.optLong("updatedAt"),
                usedKnown = o.optBoolean("usedKnown", true),
                protection = WatchProtection.entries.firstOrNull { it.name == o.optString("protection") },
                restMinute = o.optInt("restMinute", -1).takeIf { it in 0 until 24 * 60 },
                resting = o.optBoolean("resting"),
                openRequests = o.optInt("openRequests", -1).takeIf { it >= 0 },
                sosActiveCount = o.optInt("sosActiveCount", 0),
                sosIncidentId = o.optString("sosIncidentId").ifBlank { null },
                sosChildName = o.optString("sosChildName").ifBlank { null },
                sosCreatedAt = o.optLong("sosCreatedAt", 0L),
                sosResponseCount = o.optInt("sosResponseCount", 0),
                sosLatestResponseAlias = o.optString("sosLatestResponseAlias").ifBlank { null },
                sosLatestResponseName = o.optString("sosLatestResponseName").ifBlank { null },
                sosClaimStateName = o.optString("sosClaimStateName").ifBlank { null },
                sosPrimaryAlias = o.optString("sosPrimaryAlias").ifBlank { null },
                sosCompetingCount = o.optInt("sosCompetingCount", 0)
            )
        }.getOrNull()
    }
}

/** What the watch asks the phone to do. The phone checks the role before acting. */
sealed interface WatchAction {
    /** Parent: answer the pending request ("Mehet" = its own amount, "+15" = 15 minutes). */
    data class Answer(val requestId: Long, val approve: Boolean, val minutes: Int?) : WatchAction
    /** Parent: PLUS_15, PAUSE_NOW, PAUSE_END, BEDTIME_NOW, BEDTIME_END. */
    data class Quick(val action: String) : WatchAction
    /** Child: ask for more time from the crown picker. */
    data class Request(val minutes: Int) : WatchAction
    /** 4.0 (SOS 2.0): parent responds to an active SOS incident (SEEN / CAN_GO / CANNOT_GO / GOING). */
    data class SosRespond(val incidentId: String, val response: String) : WatchAction

    fun toJson(): String = when (this) {
        is Answer -> JSONObject().put("type", "answer").put("id", requestId).put("approve", approve).put("minutes", minutes ?: 0)
        is Quick -> JSONObject().put("type", "quick").put("action", action)
        is Request -> JSONObject().put("type", "request").put("minutes", minutes)
        is SosRespond -> JSONObject().put("type", "sos_respond").put("incidentId", incidentId).put("response", response)
    }.toString()

    companion object {
        fun parse(json: String): WatchAction? = runCatching {
            val o = JSONObject(json)
            when (o.getString("type")) {
                "answer" -> Answer(o.getLong("id"), o.getBoolean("approve"), o.optInt("minutes").takeIf { it > 0 })
                "quick" -> Quick(o.getString("action"))
                "request" -> Request(o.getInt("minutes"))
                "sos_respond" -> SosRespond(o.getString("incidentId"), o.getString("response"))
                else -> null
            }
        }.getOrNull()
    }
}
