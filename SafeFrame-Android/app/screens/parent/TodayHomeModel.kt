package com.childsafety.engine.ui.parent

import com.childsafety.engine.family.SafetySignal
import com.childsafety.engine.family.SosIncidentState

/**
 * 4.0.0: pure content-order decisions for the simplified parent "Ma" screen. The screen shows
 * attention items first, then one unified protection/status presentation, one day hero, the
 * recent-signals preview and one compact quick-action row. Unit-tested here, not in Compose.
 */
internal object TodayHomeModel {
    /** Attention items in display order: what needs the parent now comes first. */
    enum class Attention { SOS, REQUESTS, PROTECTION_OFF, PROTECTION_STOPPED, OFFLINE, CHILD_WARNINGS }

    /**
     * Which attention items are present, in the order the screen renders them: an active SOS
     * first, then open requests, then protection warnings, the offline notice and the child-phone
     * warnings. Absent items are simply not in the list.
     */
    fun attentionOrder(
        hasActiveSos: Boolean,
        hasOpenRequests: Boolean,
        protectionOff: Boolean,
        protectionStopped: Boolean,
        online: Boolean,
        hasChildWarnings: Boolean
    ): List<Attention> = buildList {
        if (hasActiveSos) add(Attention.SOS)
        if (hasOpenRequests) add(Attention.REQUESTS)
        if (protectionOff) add(Attention.PROTECTION_OFF)
        if (protectionStopped) add(Attention.PROTECTION_STOPPED)
        if (!online) add(Attention.OFFLINE)
        if (hasChildWarnings) add(Attention.CHILD_WARNINGS)
    }

    /** How many recent signals the "Ma" preview shows; the full list stays one tap away. */
    const val SIGNALS_PREVIEW_COUNT = 3

    /** The recent-signals preview: the newest [count] signals (the store keeps newest first). */
    fun signalsPreview(signals: List<SafetySignal>, count: Int = SIGNALS_PREVIEW_COUNT): List<SafetySignal> =
        signals.take(count.coerceAtLeast(0))

    /**
     * 4.0.2: the child dual-sends every new SOS as legacy `signal` + `sos_incident` with the same
     * timestamp, so an active incident [windowMs] around the signal's time covers it — the legacy
     * SOS map banner must not duplicate the incident card. Old children (no incidents) and old
     * signals (outside the window) still get the banner. 4.0.3: a closed incident covers its signal
     * too, so closing an SOS takes the "SOS-t küldött" card off "Ma" at once instead of an hour later.
     */
    const val SOS_DUAL_SEND_WINDOW_MS = 5 * 60_000L

    fun legacySosBannerNeeded(
        activeSos: SafetySignal?,
        incidents: List<SosIncidentState>,
        windowMs: Long = SOS_DUAL_SEND_WINDOW_MS
    ): Boolean {
        if (activeSos == null) return false
        return incidents.none { inc ->
            kotlin.math.abs(inc.incident.createdAt - activeSos.atMillis) <= windowMs
        }
    }
}
