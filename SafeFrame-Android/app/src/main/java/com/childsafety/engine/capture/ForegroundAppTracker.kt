package com.childsafety.engine.capture

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context

/**
 * Which app is in front, for the parent's "which apps to watch" choice. Reads UsageStatsManager
 * events only (no screen content, no accessibility service), at most every [POLL_MS] and only
 * over the events since the previous poll, so it stays off the per-frame cost of the capture path.
 *
 * Without usage access [current] stays null, which [com.childsafety.engine.family.ScreenProtection.watches]
 * treats as "watch": the protection fails closed.
 */
class ForegroundAppTracker(context: Context) {

    private val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
    private val event = UsageEvents.Event()
    private var queriedUntil = 0L
    private var polledAt = 0L

    @Volatile
    var current: String? = null
        private set

    /** Call from the capture thread; cheap when called more often than [POLL_MS]. */
    fun poll(now: Long = System.currentTimeMillis()) {
        if (now - polledAt < POLL_MS) return
        polledAt = now
        val manager = usm ?: return
        // First poll looks back a few minutes; later ones only overlap the previous window a little.
        val from = if (queriedUntil == 0L) now - FIRST_LOOKBACK_MS else queriedUntil - OVERLAP_MS
        val events = try {
            manager.queryEvents(from, now)
        } catch (_: Exception) {
            return
        } ?: return
        var last: String? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) last = event.packageName
        }
        if (last != null) current = last
        queriedUntil = now
    }

    /** Forces the next [poll] to query again (e.g. right after the screen turns on). */
    fun invalidate() {
        polledAt = 0L
    }

    companion object {
        const val POLL_MS = 500L
        // Long enough to find the app that was already open when the protection started.
        private const val FIRST_LOOKBACK_MS = 60 * 60_000L
        private const val OVERLAP_MS = 2_000L
    }
}
