package com.childsafety.engine

import com.childsafety.engine.capture.WatchdogRules
import com.childsafety.engine.capture.WatchdogSignals
import com.childsafety.engine.capture.WatchdogTrigger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 4.0.8: the independent fail-closed watchdog fires only on POSITIVE evidence of a dead capture
 * pipeline — never on a healthy still screen (the VirtualDisplay delivers images only when the
 * screen changes, so "no analysed frame for 8 s" alone is normal reading behaviour).
 */
class FailClosedWatchdogTest {

    private val failAfter = 8_000L

    /** A healthy, capturing pipeline: ping fresh, frames flowing, analyses completing. */
    private fun healthy(now: Long = 100_000L) = WatchdogSignals().apply {
        lastImageCallbackAtMs = now - 100L
        lastSuccessfulAnalysisAtMs = now - 100L
        lastCapturePingAtMs = now - 100L
        foregroundAtLastImage = "com.whatsapp"
    }

    private fun trigger(now: Long, s: WatchdogSignals, capturing: Boolean = true,
                        foreground: String? = "com.whatsapp", surfaceValid: Boolean = true) =
        WatchdogRules.trigger(now, s, failAfter, capturing, foreground, surfaceValid)

    @Test
    fun healthyPipelineNeverFires() {
        val now = 100_000L
        assertNull(trigger(now, healthy(now)))
    }

    @Test
    fun stillScreenIsNotAFailure() {
        // The child reads a static article: no images, no analyses for far longer than the window.
        val now = 100_000L
        val s = healthy(now).apply {
            lastImageCallbackAtMs = now - 60_000L
            lastSuccessfulAnalysisAtMs = now - 60_000L
            changingFrameRun = 0
            lastFrameStrongChange = false
        }
        assertNull(trigger(now, s))
        // A minute later, still nothing. The capture handler thread is alive — its ping keeps
        // running every tick — only the reader is quiet because the screen is static.
        val later = now + 60_000L
        s.lastCapturePingAtMs = later - 100L
        assertNull(trigger(later, s))
    }

    @Test
    fun deadCaptureThreadFires() {
        val now = 100_000L
        val s = healthy(now).apply { lastCapturePingAtMs = now - WatchdogRules.PING_TIMEOUT_MS - 1L }
        assertEquals(WatchdogTrigger.CAPTURE_THREAD_DEAD, trigger(now, s))
    }

    @Test
    fun pingWithinTimeoutDoesNotFire() {
        val now = 100_000L
        val s = healthy(now).apply { lastCapturePingAtMs = now - WatchdogRules.PING_TIMEOUT_MS }
        assertNull(trigger(now, s))
    }

    @Test
    fun wedgedAnalysisLaneFiresWhileFramesArrive() {
        // Images keep arriving (reader alive) but nothing completes an analysis for the window.
        val now = 100_000L
        val s = healthy(now).apply { lastSuccessfulAnalysisAtMs = now - failAfter }
        assertEquals(WatchdogTrigger.ANALYSIS_LANE_STUCK, trigger(now, s))
    }

    @Test
    fun wedgedLaneNeedsTheFullWindow() {
        val now = 100_000L
        val s = healthy(now).apply { lastSuccessfulAnalysisAtMs = now - failAfter + 1L }
        assertNull(trigger(now, s))
    }

    @Test
    fun silentReaderWithAppSwitchFires() {
        // No image for the window, and the foreground app changed: the screen definitely redrew.
        val now = 100_000L
        val s = healthy(now).apply {
            lastImageCallbackAtMs = now - failAfter
            lastSuccessfulAnalysisAtMs = now - failAfter
        }
        assertEquals(
            WatchdogTrigger.READER_SILENT_APP_CHANGED,
            trigger(now, s, foreground = "com.instagram")
        )
    }

    @Test
    fun silentReaderWithoutAppSwitchDoesNotFire() {
        val now = 100_000L
        val s = healthy(now).apply {
            lastImageCallbackAtMs = now - failAfter
            lastSuccessfulAnalysisAtMs = now - failAfter
        }
        assertNull(trigger(now, s, foreground = "com.whatsapp"))
        // Unknown foreground (no usage access) is not evidence either.
        assertNull(trigger(now, s, foreground = null))
    }

    @Test
    fun silentReaderWithInvalidSurfaceFires() {
        val now = 100_000L
        val s = healthy(now).apply {
            lastImageCallbackAtMs = now - failAfter
            lastSuccessfulAnalysisAtMs = now - failAfter
        }
        assertEquals(
            WatchdogTrigger.READER_SILENT_SURFACE_INVALID,
            trigger(now, s, surfaceValid = false)
        )
    }

    @Test
    fun repeatedAcquireFailuresFire() {
        val now = 100_000L
        val s = healthy(now).apply {
            lastImageCallbackAtMs = now - failAfter
            lastSuccessfulAnalysisAtMs = now - failAfter
            consecutiveAcquireFailures = WatchdogRules.MAX_ACQUIRE_FAILURES
        }
        assertEquals(WatchdogTrigger.READER_ACQUIRE_FAILING, trigger(now, s))
        // One below the threshold: not yet.
        val almost = healthy(now).apply {
            lastImageCallbackAtMs = now - failAfter
            lastSuccessfulAnalysisAtMs = now - failAfter
            consecutiveAcquireFailures = WatchdogRules.MAX_ACQUIRE_FAILURES - 1
        }
        assertNull(trigger(now, almost))
    }

    @Test
    fun diedMidMotionFiresButSingleCutThenStillDoesNot() {
        val now = 100_000L
        // A sustained motion run (scroll / video) ended in a strong change, then silence.
        val motion = healthy(now).apply {
            lastImageCallbackAtMs = now - failAfter
            lastSuccessfulAnalysisAtMs = now - failAfter
            changingFrameRun = WatchdogRules.MOTION_RUN_MIN
            lastFrameStrongChange = true
        }
        assertEquals(WatchdogTrigger.READER_SILENT_AFTER_MOTION, trigger(now, motion))
        // Open an app, then read: ONE strong-change frame (a cut), not a motion run.
        val cutThenStill = healthy(now).apply {
            lastImageCallbackAtMs = now - failAfter
            lastSuccessfulAnalysisAtMs = now - failAfter
            changingFrameRun = 1
            lastFrameStrongChange = true
        }
        assertNull(trigger(now, cutThenStill))
        // A scroll that settled: the final low-change frame broke the run.
        val settled = healthy(now).apply {
            lastImageCallbackAtMs = now - failAfter
            lastSuccessfulAnalysisAtMs = now - failAfter
            changingFrameRun = 0
            lastFrameStrongChange = false
        }
        assertNull(trigger(now, settled))
    }

    @Test
    fun notCapturingNeverFires() {
        // Screen off, paused, unwatched app, released: no cover, whatever the signals say.
        val now = 100_000L
        val s = healthy(now).apply {
            lastCapturePingAtMs = 0L
            lastImageCallbackAtMs = 0L
            lastSuccessfulAnalysisAtMs = 0L
            consecutiveAcquireFailures = 99
        }
        assertNull(trigger(now, s, capturing = false, foreground = null, surfaceValid = false))
    }

    @Test
    fun latchedCoverNeverRefires() {
        // The watchdog's own cover is up: no loop, no second signal.
        val now = 100_000L
        val s = healthy(now).apply {
            coverLatched = true
            lastCapturePingAtMs = 0L
        }
        assertNull(trigger(now, s))
    }

    @Test
    fun resetWindowStartsAFreshGracePeriod() {
        val now = 100_000L
        val s = WatchdogSignals().apply {
            lastImageCallbackAtMs = 1L
            lastSuccessfulAnalysisAtMs = 1L
            lastCapturePingAtMs = 1L
            consecutiveAcquireFailures = 99
            changingFrameRun = 99
            lastFrameStrongChange = true
            coverLatched = true
        }
        s.resetWindow(now)
        assertEquals(now, s.lastImageCallbackAtMs)
        assertEquals(now, s.lastSuccessfulAnalysisAtMs)
        assertEquals(now, s.lastCapturePingAtMs)
        assertEquals(0, s.consecutiveAcquireFailures)
        assertEquals(0, s.changingFrameRun)
        assertFalse(s.lastFrameStrongChange)
        // The cover latch deliberately survives a window reset (screen off does not lift a cover).
        assertTrue(s.coverLatched)
        // And right after the reset nothing fires (latch lifted for this check: the fresh
        // window itself must be quiet).
        s.coverLatched = false
        assertNull(trigger(now, s))
    }

    @Test
    fun resumeStartsAFreshWindowBeforeTheFirstTick() {
        // The phone slept: the last ping ran long ago and the one posted by the first tick after
        // the unlock has not run yet. Without a reset on resume that reads as a dead thread.
        var now = 100_000L
        val s = WatchdogSignals { now }
        s.resetWindow()
        now += 3_600_000L
        assertEquals(WatchdogTrigger.CAPTURE_THREAD_DEAD, trigger(now, s))
        s.resetWindow() // what ScreenFrameProcessor does when it is unpaused
        assertNull(trigger(now, s))
    }

}
