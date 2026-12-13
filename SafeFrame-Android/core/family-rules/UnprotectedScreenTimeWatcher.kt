package com.childsafety.engine.family

/**
 * 3.0.0: tells the parent when the child's phone is in use without the screen protection the
 * parent turned on, in the cases the capture service cannot report itself.
 *
 * Android 15 QPR1+ ends every screen capture when the phone locks, and a new capture needs a new
 * consent from the person holding the phone. A capture the system ends while the screen is off is
 * not news for the parent (MediaProjectionService only reports a stop while the phone is in use),
 * but the time after the next unlock is: until the child allows the capture again, nothing is
 * covered. The same holds after a reboot or an OEM kill. The limit guard feeds this watch on
 * every screen-on tick; once the phone has been in use for [graceMs] of screen-on time without
 * the protection, the parent gets one SCREEN_PROTECTION_OFF signal for that episode.
 *
 * An episode ends when the protection runs again or is no longer wanted. A signal the capture
 * service recorded itself for the same stop (within [SAME_STOP_SLACK_MS] before the episode began,
 * or during it) counts as the episode's signal, so the parent is never told twice.
 *
 * Pure and clock-free (the caller passes the time), so it is unit-tested in core.
 */
class UnprotectedUseWatch(private val graceMs: Long = GRACE_MS) {

    private var unprotectedMs = 0L
    private var episodeStartAt = 0L
    private var told = false

    /**
     * One screen-on tick. [elapsedMs] is the screen-on time since the previous tick (0 on the
     * first tick after the screen came on). [lastSignalAt] is the time of the newest
     * SCREEN_PROTECTION_OFF signal already recorded on this phone, or 0. Returns true exactly
     * once per episode: the moment the caller should record the signal.
     */
    fun onScreenOnTick(
        wanted: Boolean,
        running: Boolean,
        elapsedMs: Long,
        now: Long,
        lastSignalAt: Long
    ): Boolean {
        if (!wanted || running) {
            reset()
            return false
        }
        if (episodeStartAt == 0L) episodeStartAt = now
        if (told) return false
        if (lastSignalAt > 0L && lastSignalAt >= episodeStartAt - SAME_STOP_SLACK_MS) {
            // The capture service already told the parent about this stop.
            told = true
            return false
        }
        // A long gap (process paused, clock change) counts as one tick at most: the watch must not
        // turn one stale gap into "used unprotected for an hour".
        unprotectedMs += elapsedMs.coerceIn(0L, MAX_STEP_MS)
        if (unprotectedMs < graceMs) return false
        told = true
        return true
    }

    /** Screen-on time without protection in the current episode (for tests and diagnostics). */
    val unprotectedMillis: Long get() = unprotectedMs

    private fun reset() {
        unprotectedMs = 0L
        episodeStartAt = 0L
        told = false
    }

    companion object {
        /**
         * Two minutes of screen-on use: enough for the child to answer the "allow screen capture"
         * reminder after an unlock, short enough that the parent hears about real unprotected use.
         * Not measured on a phone yet.
         */
        const val GRACE_MS = 2 * 60_000L

        /** The guard ticks every 4 s while the screen is on; anything longer is a gap. */
        const val MAX_STEP_MS = 15_000L

        /** A signal recorded this long before the episode's first tick belongs to the same stop. */
        const val SAME_STOP_SLACK_MS = 60_000L
    }
}
