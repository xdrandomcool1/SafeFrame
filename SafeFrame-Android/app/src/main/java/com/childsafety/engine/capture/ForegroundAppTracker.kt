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
 * Without usage access [current] stays null, which [com.childsafety.engine.family.ScreenProtection.watches]
 * treats as "watch": the protection fails closed.
 */
class ForegroundAppTracker(private val context: Context) {

    private val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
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

    /** Call from the capture thread; cheap when called more often than [POLL_MS]. */
    fun poll(now: Long = System.currentTimeMillis()) {
        if (now - polledAt < POLL_MS) return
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
        accessCheckedAt = 0L
    }

    private fun checkAccess(): Boolean = try {
        val ops = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        @Suppress("DEPRECATION")
        ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED
    } catch (_: Exception) {
        false
    }

    companion object {
        const val POLL_MS = 500L
        private const val ACCESS_CHECK_MS = 10_000L
        // Long enough to find the app that was already open when the protection started.
        private const val FIRST_LOOKBACK_MS = 60 * 60_000L
        private const val OVERLAP_MS = 2_000L
    }
}
