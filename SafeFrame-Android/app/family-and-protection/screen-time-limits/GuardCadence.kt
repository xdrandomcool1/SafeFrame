package com.childsafety.engine.limits

/**
 * 4.0.3: how often the child's guard works in the background. Pure, unit-tested.
 *
 * The screen protection itself is not slowed down here: these are only the guard's own idle check
 * and its relay polls.
 */
object GuardCadence {
    /** Relay poll with the screen on, on Wi-Fi or during a fresh SOS. */
    const val SYNC_MS = 15_000L
    /** Same on mobile data: every poll keeps the modem powered for several seconds. */
    const val SYNC_METERED_MS = 30_000L
    /** While the child waits for an answer. */
    const val SYNC_PENDING_MS = 4_000L
    /** An SOS keeps the fast poll this long; one nobody closed must not drain the battery for days. */
    const val SOS_FAST_WINDOW_MS = 60 * 60_000L
    /** 4.3.0: how often an open SOS asks for the position again. */
    const val SOS_FIX_MS = 60_000L

    /** Screen off: the screen-on broadcast restarts the guard, this is only its safety net. */
    const val IDLE_MS = 5 * 60_000L
    const val IDLE_NO_EVENTS_MS = 15_000L

    fun syncMs(metered: Boolean, freshSos: Boolean): Long =
        if (metered && !freshSos) SYNC_METERED_MS else SYNC_MS

    fun idleMs(screenEvents: Boolean): Long = if (screenEvents) IDLE_MS else IDLE_NO_EVENTS_MS
}
