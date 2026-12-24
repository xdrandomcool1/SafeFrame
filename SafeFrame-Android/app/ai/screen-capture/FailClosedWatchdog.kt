package com.childsafety.engine.capture

import android.content.Context
import android.os.Handler
import android.os.SystemClock
import com.childsafety.engine.policy.PolicyEngine
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * 4.0.8: the independent fail-closed watchdog (AGENTS.md rule 33's open gap).
 *
 * The policy engine's own fail-closed cover ([PolicyEngine.FAIL_CLOSED_BLOCK_MS]) only advances
 * while `evaluate()` is called with `inferenceFailed = true`. When the capture pipeline dies
 * completely (the ImageReader stops delivering, the capture handler thread dies, the analysis
 * lane wedges before the policy is reached), `evaluate()` is never called again and the screen
 * stays open while the engine is blind.
 *
 * This watchdog runs on its own scheduled thread, independent of `evaluate()`, and covers the
 * whole screen when it has POSITIVE evidence that the pipeline is dead while it should be
 * capturing. Positive evidence only, on purpose: the VirtualDisplay delivers an image only when
 * the screen changes (FrameThrottle, AGENTS.md rule 37), so "no analysed frame for 8 s" alone is
 * the normal still-screen state (a child reading an article) and must never trigger a cover.
 *
 * Triggers ([WatchdogRules.trigger]):
 *  1. [WatchdogTrigger.CAPTURE_THREAD_DEAD] — the periodic ping posted to the capture handler is
 *     not executed within [WatchdogRules.PING_TIMEOUT_MS] (the handler thread is dead or its
 *     looper quit).
 *  2. [WatchdogTrigger.ANALYSIS_LANE_STUCK] — images keep arriving but no frame completed a
 *     successful analysis for [PolicyEngine.FAIL_CLOSED_BLOCK_MS] (the lane wedged, isProcessing
 *     stuck, the coroutine scope dead).
 *  3. [WatchdogTrigger.READER_SILENT_APP_CHANGED] — no image for the fail window AND the
 *     foreground app changed meanwhile (the watchdog's own usage-stats poll): the screen
 *     definitely redrew, so a healthy reader would have delivered a frame.
 *  4. [WatchdogTrigger.READER_SILENT_SURFACE_INVALID] — no image for the fail window AND the
 *     ImageReader surface reports invalid.
 *  5. [WatchdogTrigger.READER_ACQUIRE_FAILING] — `acquireLatestImage()` threw repeatedly.
 *  6. [WatchdogTrigger.READER_SILENT_AFTER_MOTION] — no image for the fail window AND the last
 *     analysed frames were a sustained motion run ending in a strong change (the pipeline died
 *     mid-scroll / mid-video). A single scene cut followed by stillness (open an app, read) is
 *     NOT a motion run and never fires; a scroll that settles always produces a final low-change
 *     frame which breaks the run.
 *
 * Residual blind spot (documented, accepted): a reader that falls silent while the handler
 * thread lives, the surface stays valid, no app switch happens and the last frames were still —
 * indistinguishable from a healthy still screen without false positives.
 *
 * No per-tick allocation (AGENTS.md rule 31): one reused ping [Runnable], primitive volatile
 * timestamps, the usage-stats poll only while the reader is already silent. When the watchdog
 * fires it latches ([WatchdogSignals.coverLatched]) so it never loops; the latch is released by
 * the processor only on a successfully analysed genuine scene cut (or when the capture service
 * stops). All state reads that fail are treated fail-closed by the caller.
 */

/** Why the watchdog covered the screen (logged, never sent to the parent as content). */
internal enum class WatchdogTrigger {
    CAPTURE_THREAD_DEAD,
    ANALYSIS_LANE_STUCK,
    READER_SILENT_APP_CHANGED,
    READER_SILENT_SURFACE_INVALID,
    READER_ACQUIRE_FAILING,
    READER_SILENT_AFTER_MOTION
}

/**
 * The watchdog's time source: milliseconds of CPU uptime. Not the wall clock (it jumps) and not
 * elapsedRealtime (it counts deep sleep): a sleeping phone runs neither the capture thread nor the
 * watchdog, so the sleep must not count against the pipeline.
 */
internal fun interface WatchdogClock {
    fun nowMs(): Long
}

/**
 * Cross-thread liveness signals. Written by the capture thread, the analysis lane and the
 * watchdog's ping; read by the watchdog thread. All volatile, all primitives/references already
 * allocated — a tick allocates nothing.
 */
internal class WatchdogSignals(private val clock: WatchdogClock = WatchdogClock { SystemClock.uptimeMillis() }) {
    /** The clock every timestamp here is written and read with. */
    fun now(): Long = clock.nowMs()

    /** Last time any image callback ran (analysis or not). 0 = none yet. */
    @Volatile var lastImageCallbackAtMs: Long = 0L
    /** Last time a frame completed without inference failure (skipped/blank frames count: the lane is alive). */
    @Volatile var lastSuccessfulAnalysisAtMs: Long = 0L
    /** Last time the ping posted to the capture handler actually ran there. */
    @Volatile var lastCapturePingAtMs: Long = 0L
    /** Foreground package when the last image arrived (app-change evidence). */
    @Volatile var foregroundAtLastImage: String? = null
    /** Consecutive `acquireLatestImage()` failures (reset by one success). */
    @Volatile var consecutiveAcquireFailures: Int = 0
    /** Consecutive really-analysed frames whose content changed (a motion run). */
    @Volatile var changingFrameRun: Int = 0
    /** Whether the last really-analysed frame changed strongly (scene-cut grade change). */
    @Volatile var lastFrameStrongChange: Boolean = false
    /** True while the watchdog's own full-screen cover is up: no re-fire, no re-signal. */
    @Volatile var coverLatched: Boolean = false

    /** Fresh fail window (screen off / unwatched app / pause): the grace restarts on resume. */
    fun resetWindow(nowMs: Long = now()) {
        lastImageCallbackAtMs = nowMs
        lastSuccessfulAnalysisAtMs = nowMs
        lastCapturePingAtMs = nowMs
        consecutiveAcquireFailures = 0
        changingFrameRun = 0
        lastFrameStrongChange = false
    }
}

/** The pure trigger decision, unit-tested without Android. */
internal object WatchdogRules {
    /** Tick period; also the ping period posted to the capture handler. */
    const val CHECK_INTERVAL_MS = 2_000L
    /** Three missed pings: the capture handler thread is dead. */
    const val PING_TIMEOUT_MS = 3 * CHECK_INTERVAL_MS
    /** Repeated acquire failures before the reader counts as broken. */
    const val MAX_ACQUIRE_FAILURES = 5
    /** Analysed changing frames in a row before silence counts as "died mid-motion". */
    const val MOTION_RUN_MIN = 3

    /**
     * @param nowMs watchdog-thread now ([WatchdogSignals.now], same clock as the signals).
     * @param failAfterMs the fail window ([PolicyEngine.FAIL_CLOSED_BLOCK_MS] in production).
     * @param capturing whether the capture should be running right now (screen on, protection
     *        enabled, foreground app watched, processor not released/paused). False: no trigger,
     *        and the caller resets the window.
     * @param currentForeground the watchdog's own usage-stats read; null when unknown or not
     *        polled (only polled while the reader is already silent).
     * @param surfaceValid the ImageReader surface state; true when unknown (no provider yet).
     */
    fun trigger(
        nowMs: Long,
        s: WatchdogSignals,
        failAfterMs: Long,
        capturing: Boolean,
        currentForeground: String?,
        surfaceValid: Boolean
    ): WatchdogTrigger? {
        if (!capturing || s.coverLatched) return null
        if (nowMs - s.lastCapturePingAtMs > PING_TIMEOUT_MS) {
            return WatchdogTrigger.CAPTURE_THREAD_DEAD
        }
        val silentForMs = nowMs - s.lastImageCallbackAtMs
        // Frames are arriving but nothing completes an analysis: the lane is wedged.
        if (silentForMs < failAfterMs) {
            return if (nowMs - s.lastSuccessfulAnalysisAtMs >= failAfterMs) {
                WatchdogTrigger.ANALYSIS_LANE_STUCK
            } else {
                null
            }
        }
        // Reader silent for the whole fail window: only positive evidence fires below.
        if (s.consecutiveAcquireFailures >= MAX_ACQUIRE_FAILURES) {
            return WatchdogTrigger.READER_ACQUIRE_FAILING
        }
        if (!surfaceValid) return WatchdogTrigger.READER_SILENT_SURFACE_INVALID
        val atLastImage = s.foregroundAtLastImage
        if (atLastImage != null && currentForeground != null && currentForeground != atLastImage) {
            return WatchdogTrigger.READER_SILENT_APP_CHANGED
        }
        if (s.lastFrameStrongChange && s.changingFrameRun >= MOTION_RUN_MIN) {
            return WatchdogTrigger.READER_SILENT_AFTER_MOTION
        }
        return null
    }
}

/**
 * The Android wrapper: one daemon scheduled thread ticking every [WatchdogRules.CHECK_INTERVAL_MS],
 * a reused ping [Runnable] on the capture handler, and the watchdog's own [ForegroundAppTracker]
 * (its own instance — the capture thread's tracker is thread-confined). Started and stopped with
 * the capture processor's lifecycle.
 */
internal class FailClosedWatchdog(
    context: Context,
    private val captureHandler: Handler,
    val signals: WatchdogSignals,
    private val shouldBeCapturing: () -> Boolean,
    private val surfaceValid: () -> Boolean,
    private val onFire: (WatchdogTrigger) -> Unit,
    /** Tests shorten it; production is [PolicyEngine.FAIL_CLOSED_BLOCK_MS]. */
    private val failAfterMs: Long = PolicyEngine.FAIL_CLOSED_BLOCK_MS
) {
    private val scheduler: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "SafeFrame-FailClosedWatchdog").apply { isDaemon = true }
        }

    /** Own instance, polled only from the watchdog thread and only while the reader is silent. */
    private val foregroundTracker = ForegroundAppTracker(context)

    /** Reused: one instance for the whole lifetime, never allocated per tick. */
    private val ping = Runnable { signals.lastCapturePingAtMs = signals.now() }

    @Volatile private var running = false

    fun start() {
        if (running) return
        running = true
        signals.resetWindow()
        scheduler.scheduleWithFixedDelay({ tick() }, WatchdogRules.CHECK_INTERVAL_MS,
            WatchdogRules.CHECK_INTERVAL_MS, TimeUnit.MILLISECONDS)
    }

    fun stop() {
        running = false
        scheduler.shutdownNow()
    }

    private fun tick() {
        // Nothing thrown here may kill the watchdog thread silently: a dead watchdog is worse
        // than a noisy one. The next tick retries.
        try {
            val now = signals.now()
            // Heartbeat: proves the capture handler thread is alive even when no image arrives.
            if (!captureHandler.post(ping)) signals.lastCapturePingAtMs = 0L
            if (!shouldBeCapturing()) {
                // Screen off, paused, unwatched app, released: fresh window on resume. The cover
                // latch is deliberately NOT reset — a cover stays up until a scene cut releases it.
                signals.resetWindow(now)
                return
            }
            var foreground: String? = null
            if (now - signals.lastImageCallbackAtMs >= failAfterMs) {
                // Only pay the usage-stats binder round trip while the reader is already silent.
                // Usage events are stamped with the wall clock.
                foregroundTracker.poll(System.currentTimeMillis(), force = true)
                foreground = foregroundTracker.current
            }
            val trigger = WatchdogRules.trigger(
                nowMs = now,
                s = signals,
                failAfterMs = failAfterMs,
                capturing = true,
                currentForeground = foreground,
                surfaceValid = surfaceValid()
            )
            if (trigger != null) onFire(trigger)
        } catch (_: Throwable) {
        }
    }
}
