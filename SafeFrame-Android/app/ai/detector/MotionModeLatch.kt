package com.childsafety.engine.ai

/**
 * 3.6.3 (fixed): the motion state of the live frame loop, kept apart from Android so the timeline
 * is unit-tested (ScrollAndVideoMotionTest). Inference lane only; the volatile fields are read by
 * the follow-up scheduling on the capture thread.
 *
 * - A broad scroll or page cut (`ChangeDetector.lastFrameBroadScroll`) switches the grid to the 3
 *   big squares ([scrollMode]) and gives every plate the large moving padding ([shieldHold]).
 * - After [REFINE_MS] without broad motion the grid leaves big-square mode and the 8 small squares
 *   are swept again ([smallSquaresDue]); the large padding stays until [HOLD_MS], so plates never
 *   shrink earlier than 3.6.3 intended, but the precise pass looks at the screen after 0.32 s
 *   instead of 2.5 s.
 * - Localized motion (a video, GIF or ad in one area) never switches the whole screen: only its
 *   own 8x8 blocks get the moving padding ([movingBlockMask]) for [HOLD_MS], and the small squares
 *   keep running everywhere.
 */
class MotionModeLatch {
    companion object {
        /** Stillness after broad motion before the small squares run again (3.5.8–3.6.2 value). */
        const val REFINE_MS = 320L

        /** How long plates keep the large moving padding after the last moving frame (3.6.3). */
        const val HOLD_MS = 2_500L
    }

    /** The grid runs only the 3 big squares (broad scroll / cut, less than [REFINE_MS] ago). */
    @Volatile var scrollMode = false
        private set

    /** Every plate keeps the large moving padding (broad motion less than [HOLD_MS] ago). */
    @Volatile var shieldHold = false
        private set

    /** 8x8 blocks with localized motion in the last [HOLD_MS] (bit `row * 8 + col`). */
    @Volatile var localMask = 0L
        private set

    @Volatile var lastBroadAtMs = 0L
        private set

    @Volatile private var lastLocalAtMs = 0L

    /** Set by [update]: this frame's broad motion continues broad motion seen within the window. */
    var continuousBroad = false
        private set

    /** Set by [update]: this frame's localized blocks when they continue earlier local motion, else 0. */
    var continuousLocalMask = 0L
        private set

    /** Set by [update]: the 8 small squares must be swept again now. */
    var smallSquaresDue = false
        private set

    /** The policy's moving mask: everything while broad motion holds, else the local blocks. */
    val movingBlockMask: Long get() = if (scrollMode || shieldHold) -1L else localMask

    /** A milestone (small squares back, padding ends) is still ahead: keep a follow-up scheduled. */
    val refinePending: Boolean get() = scrollMode || shieldHold || localMask != 0L

    /**
     * One analysed frame. Returns true when a milestone was reached on this frame (the frame must
     * be analysed, never answered from the cache, and is the same scene for the overlay).
     */
    fun update(nowMs: Long, blank: Boolean, broad: Boolean, strongMask: Long, continuousWindowMs: Long): Boolean {
        continuousBroad = false
        continuousLocalMask = 0L
        smallSquaresDue = false
        if (blank) {
            scrollMode = false
            shieldHold = false
            localMask = 0L
            return false
        }
        var refined = false
        if (broad) {
            continuousBroad = continuousWindowMs > 0L && lastBroadAtMs != 0L && nowMs - lastBroadAtMs <= continuousWindowMs
            scrollMode = true
            shieldHold = true
            lastBroadAtMs = nowMs
        } else {
            if (scrollMode && nowMs - lastBroadAtMs >= REFINE_MS) {
                scrollMode = false
                smallSquaresDue = true
                refined = true
            }
            if (shieldHold && nowMs - lastBroadAtMs >= HOLD_MS) {
                shieldHold = false
                refined = true
            }
        }
        if (!broad && strongMask != 0L) {
            if (continuousWindowMs > 0L && lastLocalAtMs != 0L && nowMs - lastLocalAtMs <= continuousWindowMs) {
                continuousLocalMask = strongMask
            }
            localMask = localMask or strongMask
            lastLocalAtMs = nowMs
        } else if (localMask != 0L && nowMs - lastLocalAtMs >= HOLD_MS) {
            localMask = 0L
            smallSquaresDue = true
            refined = true
        }
        return refined
    }

    /** Milliseconds until the next milestone (+20 ms so it has passed when the frame runs); 0 = none. */
    fun refineDelayMs(nowMs: Long): Long {
        var next = Long.MAX_VALUE
        if (scrollMode) next = minOf(next, lastBroadAtMs + REFINE_MS)
        if (shieldHold) next = minOf(next, lastBroadAtMs + HOLD_MS)
        if (localMask != 0L) next = minOf(next, lastLocalAtMs + HOLD_MS)
        if (next == Long.MAX_VALUE) return 0L
        return (next - nowMs + 20L).coerceIn(20L, HOLD_MS + 20L)
    }

    fun reset() {
        scrollMode = false
        shieldHold = false
        localMask = 0L
        lastBroadAtMs = 0L
        lastLocalAtMs = 0L
        continuousBroad = false
        continuousLocalMask = 0L
        smallSquaresDue = false
    }
}
