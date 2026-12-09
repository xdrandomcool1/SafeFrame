package com.childsafety.engine.capture

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process

/**
 * Which app is in front, for the parent's "which apps to watch" choice. Reads UsageStatsManager
 * events only (no screen content, no accessibility service), at most every [POLL_MS] and only
 * over the events since the previous poll, so it stays off the per-frame cost of the capture path.
 *
 * 2.8.0 (idea 57): 500 ms -> [POLL_MS] = 1500 ms, and a caller that knows nothing moved on screen
 * can pass `force = false`, which then only queries every [IDLE_POLL_MS] as a safety net (an app
 * cannot change while the picture does not, but a stuck "not watched" gate must still recover).
 * The usage-stats query is a binder round trip to the system, so at 5 FPS this was the most
 * expensive non-AI call on the capture thread.
 *
 * Without usage access [current] stays null, which [com.childsafety.engine.family.ScreenProtection.watches]
 * treats as "watch": the protection fails closed.
 */
class ForegroundAppTracker(private val context: Context) {

    private val usm = try {
        context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
    } catch (_: Throwable) {
        null
    }
    private val event = UsageEvents.Event()
    private var queriedUntil = 0L
    private var polledAt = 0L

    @Volatile
    var current: String? = null
        private set

    /** Usage access as of the last check (re-checked every [ACCESS_CHECK_MS]); false until then. */
    @Volatile
    var hasAccess: Boolean = false
        private set
    private var accessCheckedAt = 0L

    /**
     * Call from the capture thread; cheap when called more often than the current interval.
     * [force] false = the change detector saw nothing on the last analysed frame, so the query is
     * only made once per [IDLE_POLL_MS] instead of once per [POLL_MS]. The first poll after start
     * (or after [invalidate]) always queries, whatever the hint says.
     */
    fun poll(
        now: Long = System.currentTimeMillis(),
        force: Boolean = true,
        minIntervalMs: Long = POLL_MS
    ) {
        val intervalMs = if (force || queriedUntil == 0L) minIntervalMs else IDLE_POLL_MS
        if (now - polledAt < intervalMs) return
        polledAt = now
        if (accessCheckedAt == 0L || now - accessCheckedAt >= ACCESS_CHECK_MS) {
            accessCheckedAt = now
            hasAccess = checkAccess()
        }
        val manager = usm ?: return
        // First poll looks back a few minutes; later ones only overlap the previous window a little.
        val from = if (queriedUntil == 0L) now - FIRST_LOOKBACK_MS else queriedUntil - OVERLAP_MS
        val events = try {
            manager.queryEvents(from, now)
        } catch (_: Throwable) {
            return
        } ?: return
        var last: String? = null
        try {
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) last = event.packageName
            }
        } catch (_: Throwable) {
            return
        }
        if (last != null) current = last
        queriedUntil = now
    }

    /** Forces the next [poll] to query again (e.g. right after the screen turns on). */
    fun invalidate() {
        polledAt = 0L
        accessCheckedAt = 0L
    }

    private fun checkAccess(): Boolean = try {
        val ops = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        @Suppress("DEPRECATION")
        ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED
    } catch (_: Throwable) {
        false
    }

    companion object {
        /** 2.8.0 (idea 57): was 500 ms; the query is a binder call to the system service. */
        const val POLL_MS = 1_500L
        /** Faster poll while the VirtualDisplay surface is detached for an unwatched app. */
        const val DETACHED_POLL_MS = 500L
        /**
         * Ceiling for a caller that keeps saying "nothing changed". A visible app switch always
         * moves pixels, so the hint is right in practice; this bounds how long a screen that
         * changes without changing (two identical-looking apps) can keep a stale answer.
         */
        private const val IDLE_POLL_MS = 3_000L
        private const val ACCESS_CHECK_MS = 10_000L
        // Long enough to find the app that was already open when the protection started.
        private const val FIRST_LOOKBACK_MS = 60 * 60_000L
        private const val OVERLAP_MS = 2_000L
    }
}
