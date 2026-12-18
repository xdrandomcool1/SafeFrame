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
    val updatedAt: Long = 0
) {
    val progress: Float get() = if (limitMinutes <= 0) 0f else (usedMinutes.toFloat() / limitMinutes).coerceIn(0f, 1f)

    fun toJson(): String = JSONObject()
        .put("isParent", isParent).put("paired", paired).put("childName", childName)
        .put("used", usedMinutes).put("limit", limitMinutes).put("left", leftMinutes ?: -1)
        .put("pendingId", pendingId ?: 0L).put("pendingMinutes", pendingMinutes ?: 0).put("pendingReason", pendingReason ?: "")
        .put("pendingProtectionPause", pendingProtectionPause)
        .put("paused", paused).put("bedtime", bedtime)
        .put("signalTitle", signalTitle ?: "").put("signalTime", signalTime ?: "").put("signalHigh", signalHigh)
        .put("updatedAt", updatedAt)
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
                updatedAt = o.optLong("updatedAt")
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

    fun toJson(): String = when (this) {
        is Answer -> JSONObject().put("type", "answer").put("id", requestId).put("approve", approve).put("minutes", minutes ?: 0)
        is Quick -> JSONObject().put("type", "quick").put("action", action)
        is Request -> JSONObject().put("type", "request").put("minutes", minutes)
    }.toString()

    companion object {
        fun parse(json: String): WatchAction? = runCatching {
            val o = JSONObject(json)
            when (o.getString("type")) {
                "answer" -> Answer(o.getLong("id"), o.getBoolean("approve"), o.optInt("minutes").takeIf { it > 0 })
                "quick" -> Quick(o.getString("action"))
                "request" -> Request(o.getInt("minutes"))
                else -> null
            }
        }.getOrNull()
    }
}
