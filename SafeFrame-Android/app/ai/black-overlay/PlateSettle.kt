package com.childsafety.engine.overlay

/**
 * 3.6.0 anti-flicker rules of the plate overlay, kept pure so they are unit-tested without a
 * WindowManager (see `MaskFlickerRegressionTest`).
 *
 * Root cause of the one-frame flashes fixed in 3.6.0:
 *
 * 1. Make-before-break. When a merged scroll shield refines into several small still plates (or a
 *    plate is replaced by two), the overlay used to shrink the existing window and add the new
 *    windows in the same main-thread pass. `updateViewLayout` on an existing window reaches the
 *    compositor one frame earlier than a brand-new window (surface creation + first draw), so the
 *    part of the content that only the new plate covers was visible for a frame. Now an existing
 *    plate never shrinks in a pass that adds plates: it may only grow ([settledBounds] = union of
 *    where it is and where it should be) until [SETTLE_MS] later, when the new windows are on screen.
 *    Growth and new plates are applied at once, so a mask still appears with zero added delay.
 *
 * 2. "Mode refined" is not a scene cut. After scrolling or local motion settles the cascade sets
 *    `modeRefined`; the capture pipeline passed it to the overlay as `sceneCut`, which wiped the
 *    debounce filter and removed every plate not matched on that one frame immediately, bypassing
 *    the 350 ms plate expiry. A box the model missed for a single frame on that frame therefore
 *    flashed off and on. Only a real scene cut ([overlaySceneCut]) removes plates at once now.
 */
object PlateSettle {
    /** How long a plate keeps its old extent after new plates were added (> 2 vsyncs at 60 Hz). */
    const val SETTLE_MS = 50L

    /** The overlay's scene-cut flag for a cascade result: only a real scene cut, never a refinement. */
    fun overlaySceneCut(sceneCut: Boolean, @Suppress("UNUSED_PARAMETER") modeRefined: Boolean): Boolean = sceneCut

    /** Raw content change becomes an overlay cut only for a genuine, non-continuous hard cut. */
    fun hardOverlayCut(contentSceneCut: Boolean, translated: Boolean, continuousCut: Boolean): Boolean =
        contentSceneCut && !translated && !continuousCut

    /** Whether a plate not matched on this pass is removed now. */
    fun expireNow(sceneCut: Boolean, nowMs: Long, lastSeenMs: Long, expiryMs: Long): Boolean =
        sceneCut || nowMs - lastSeenMs > expiryMs

    /**
     * 4.0.1: whether the expiry timer may remove a plate. The capture delivers no frame while the
     * screen stands still, so "no update for [expiryMs]" proves nothing: until 4.0.0 that alone took
     * the plate down about 0.4 s after the last frame, the content showed, the redraw produced a
     * frame, the model found it again and the plate came back, over and over. A [live] plate (the
     * last analysis confirmed its box) therefore has no timer; only a plate the last analysis no
     * longer reported, or that is merely bridged by a grace, runs out.
     */
    fun timerExpires(live: Boolean, nowMs: Long, lastSeenMs: Long, expiryMs: Long): Boolean =
        !live && nowMs - lastSeenMs > expiryMs

    /** Delay until the next expiry sweep, including the scheduler extra; never negative. */
    fun expiryDelayMs(nowMs: Long, lastSeenMs: Long, expiryMs: Long, scheduleExtraMs: Long): Long =
        (lastSeenMs + expiryMs + scheduleExtraMs - nowMs).coerceAtLeast(0L)

    /** Arm a missing callback or move a later one earlier; keep an already-earlier callback. */
    fun shouldArmExpiry(armed: Boolean, scheduledDueAtMs: Long, earliestDueAtMs: Long): Boolean =
        !armed || scheduledDueAtMs > earliestDueAtMs

    /**
     * The extent to lay a plate out at: [desired] (x, y, w, h), or while [holding] the union of
     * [current] and [desired] so the plate only grows. Writes x, y, w, h into [out].
     */
    fun settledBounds(
        curX: Int, curY: Int, curW: Int, curH: Int,
        desX: Int, desY: Int, desW: Int, desH: Int,
        holding: Boolean,
        out: IntArray
    ) {
        if (!holding || curW <= 0 || curH <= 0) {
            out[0] = desX; out[1] = desY; out[2] = desW; out[3] = desH
            return
        }
        val l = minOf(curX, desX)
        val t = minOf(curY, desY)
        val r = maxOf(curX + curW, desX + desW)
        val b = maxOf(curY + curH, desY + desH)
        out[0] = l; out[1] = t; out[2] = r - l; out[3] = b - t
    }
}
