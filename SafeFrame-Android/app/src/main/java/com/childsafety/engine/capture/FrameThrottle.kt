package com.childsafety.engine.capture

/**
 * 3.4.0 (#3): the adaptive FPS throttle, keeping the last frame it drops.
 *
 * The VirtualDisplay only produces an image when the screen changes. The throttle used to close
 * every image arriving within the frame interval of the last analysed one, and every image arriving
 * while the lane was busy. When the last change of a burst landed there and the screen then stayed
 * still, no later image came and that content was never analysed: only the 8 s fail-closed cover
 * would have caught it. Same at 2 FPS still mode and under a slower parent `ScanFrequency`.
 *
 * Now the newest such frame is held and handed back when its interval ends, unless a newer frame
 * replaced it or was analysed first. Holding is chosen over an eager copy: it costs nothing per
 * dropped frame, a copy would cost one bitmap copy each (up to ~55 per second while scrolling), and
 * a buffer cannot be re-read once closed (it goes back to the compositor). At most one frame is
 * held, so the ImageReader (3 buffers) keeps two for the compositor and `acquireLatestImage`.
 *
 * The analysis rate never goes above the throttle's: a held frame is analysed instead of the next
 * one, never in addition, and the interval starts again when it is analysed.
 *
 * Capture thread only, except [hasHeld], which the lane reads to wake the capture thread when it
 * turns idle. Times are monotonic milliseconds. [discard] closes a frame that is not wanted any
 * more and must not throw.
 */
internal class FrameThrottle<T : Any>(private val discard: (T) -> Unit) {

    private var lastAnalysedAt = 0L
    // Volatile: reset() may come from another thread (resume, surface re-attach).
    @Volatile
    private var analysedOnce = false
    private var lastIntervalMs = 0L
    private var held: T? = null

    /** When the held frame becomes due; meaningful only while [hasHeld]. */
    var dueAt = 0L
        private set

    @Volatile
    var hasHeld = false
        private set

    /**
     * A frame at [now] with the lane free. True: analyse it now (an older held frame is discarded,
     * the newer content wins). False: it is held until [dueAt] instead (an older one is discarded).
     */
    fun offer(frame: T, now: Long, intervalMs: Long): Boolean {
        lastIntervalMs = intervalMs
        if (!analysedOnce || now - lastAnalysedAt >= intervalMs) {
            clear()
            return true
        }
        hold(frame, lastAnalysedAt + intervalMs)
        return false
    }

    /** A frame at [now] while the lane is busy: held, due when the current interval ends. */
    fun offerWhileBusy(frame: T, now: Long) {
        hold(frame, if (analysedOnce) lastAnalysedAt + lastIntervalMs else now)
    }

    /** The held frame if it is due at [now] and the lane is free (it is no longer held), else null. */
    fun takeDue(now: Long, busy: Boolean): T? {
        val frame = held ?: return null
        if (busy || now < dueAt) return null
        held = null
        hasHeld = false
        return frame
    }

    /** The frame [offer] accepted was read and queued at [now]: the next interval starts here. */
    fun markAnalysed(now: Long) {
        lastAnalysedAt = now
        analysedOnce = true
    }

    /**
     * 3.2.1: the next offered frame is analysed at once (resume, surface re-attach, resize), as if
     * none had been analysed yet. A held frame stays held (capture thread only).
     */
    fun reset() {
        analysedOnce = false
    }

    /** Pause, a frame outside the watched apps, release: the held frame is not wanted any more. */
    fun clear() {
        val frame = held ?: return
        held = null
        hasHeld = false
        discard(frame)
    }

    private fun hold(frame: T, due: Long) {
        clear()
        held = frame
        dueAt = due
        hasHeld = true
    }
}
