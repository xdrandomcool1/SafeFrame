package com.childsafety.engine

import com.childsafety.engine.capture.FrameThrottle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 3.4.0 (#3): the throttle keeps the last frame it drops. [Sim] drives [FrameThrottle] the way
 * ScreenFrameProcessor does: a frame callback, a timer posted at [FrameThrottle.dueAt], a wake on
 * the lane's idle edge, and an analysis that keeps the lane busy for [Sim.inferenceMs].
 */
class FrameThrottleTest {

    private class Sim(val intervalMs: Long, val inferenceMs: Long = 40L) {
        val discarded = mutableListOf<String>()
        val throttle = FrameThrottle<String> { discarded += it }
        /** (time, frame) of every analysis. */
        val analysed = mutableListOf<Pair<Long, String>>()
        private var busyUntil = Long.MIN_VALUE
        private var timerAt: Long? = null
        private var idleWakeAt: Long? = null

        private fun busy(now: Long) = now < busyUntil

        private fun handle(frame: String, now: Long) {
            if (busy(now)) {
                throttle.offerWhileBusy(frame, now)
                timerAt = maxOf(now, throttle.dueAt)
                return
            }
            if (!throttle.offer(frame, now, intervalMs)) {
                timerAt = maxOf(now, throttle.dueAt)
                return
            }
            throttle.markAnalysed(now)
            analysed += now to frame
            busyUntil = now + inferenceMs
            idleWakeAt = busyUntil
        }

        private fun wake(now: Long) {
            if (!throttle.hasHeld) return
            val frame = throttle.takeDue(now, busy(now))
            if (frame == null) {
                if (!busy(now)) timerAt = throttle.dueAt
                return
            }
            handle(frame, now)
        }

        /** Runs every ms up to [endMs]; [frames] maps the time of a screen change to its content. */
        fun run(frames: Map<Long, String>, endMs: Long) {
            for (now in 0L..endMs) {
                if (idleWakeAt == now) {
                    idleWakeAt = null
                    if (throttle.hasHeld) wake(now)
                }
                if (timerAt == now) {
                    timerAt = null
                    wake(now)
                }
                frames[now]?.let { handle(it, now) }
            }
        }
    }

    @Test
    fun lastChangeInsideTheIntervalIsAnalysedWhenTheIntervalEnds() {
        // Change at t, second change at t+50 ms, then a still screen (no more images).
        val t = 1_000L
        val sim = Sim(intervalMs = 200L)
        sim.run(mapOf(t to "first", t + 50 to "second"), endMs = 3_000L)

        assertEquals(listOf(t to "first", t + 200 to "second"), sim.analysed)
        assertFalse(sim.throttle.hasHeld)
        assertTrue(sim.discarded.isEmpty())
    }

    @Test
    fun stillModeAndASlowParentFrequencyAlsoAnalyseTheLastChange() {
        for (interval in longArrayOf(500L, 2_000L)) {
            val sim = Sim(intervalMs = interval)
            sim.run(mapOf(0L to "a", 30L to "b", 90L to "c"), endMs = 5_000L)
            assertEquals(listOf(0L to "a", interval to "c"), sim.analysed)
            // "b" was replaced by the newer "c" and closed, never analysed.
            assertEquals(listOf("b"), sim.discarded)
        }
    }

    @Test
    fun aChangeWhileTheLaneIsBusyIsAnalysedWhenItIsFree() {
        // A slow analysis (300 ms) longer than the interval: the change at 100 waits for the lane.
        val sim = Sim(intervalMs = 200L, inferenceMs = 300L)
        sim.run(mapOf(0L to "a", 100L to "b"), endMs = 2_000L)
        assertEquals(listOf(0L to "a", 300L to "b"), sim.analysed)
    }

    @Test
    fun noExtraRunsWhenFramesKeepComing() {
        // 60 Hz scrolling for 3 s at 5 FPS: one analysis per interval, never more.
        val interval = 200L
        val frames = (0L until 3_000L step 16L).associateWith { "f$it" }
        val sim = Sim(intervalMs = interval)
        sim.run(frames, endMs = 4_000L)

        val times = sim.analysed.map { it.first }
        for (i in 1 until times.size) {
            assertTrue("runs ${times[i - 1]} and ${times[i]} closer than the interval", times[i] - times[i - 1] >= interval)
        }
        // 3 s of motion plus the trailing frame: at most 3000 / 200 + 1 runs.
        assertTrue("too many runs: ${times.size}", times.size <= 3_000 / interval.toInt() + 1)
        // The last content shown is the last one analysed.
        assertEquals("f${frames.keys.maxOf { it }}", sim.analysed.last().second)
    }

    @Test
    fun aFrameAfterTheIntervalIsAnalysedAtOnceAndNothingIsHeld() {
        val sim = Sim(intervalMs = 200L)
        sim.run(mapOf(0L to "a", 250L to "b"), endMs = 1_000L)
        assertEquals(listOf(0L to "a", 250L to "b"), sim.analysed)
        assertFalse(sim.throttle.hasHeld)
    }

    @Test
    fun clearClosesTheHeldFrame() {
        val discarded = mutableListOf<String>()
        val throttle = FrameThrottle<String> { discarded += it }
        assertTrue(throttle.offer("a", 0L, 200L))
        throttle.markAnalysed(0L)
        assertFalse(throttle.offer("b", 10L, 200L))
        assertTrue(throttle.hasHeld)
        throttle.clear()
        assertFalse(throttle.hasHeld)
        assertEquals(listOf("b"), discarded)
        assertNull(throttle.takeDue(1_000L, busy = false))
    }

    @Test
    fun aHeldFrameIsNotHandedOutEarlyOrWhileBusy() {
        val throttle = FrameThrottle<String> { }
        throttle.offer("a", 0L, 200L)
        throttle.markAnalysed(0L)
        throttle.offer("b", 50L, 200L)
        assertEquals(200L, throttle.dueAt)
        assertNull(throttle.takeDue(199L, busy = false))
        assertNull(throttle.takeDue(200L, busy = true))
        assertEquals("b", throttle.takeDue(200L, busy = false))
        assertFalse(throttle.hasHeld)
    }

    @Test
    fun aFailedReadDoesNotAdvanceTheThrottle() {
        // The processor calls markAnalysed only after the copy worked: the next frame goes at once.
        val throttle = FrameThrottle<String> { }
        assertTrue(throttle.offer("a", 0L, 200L))
        throttle.markAnalysed(0L)
        assertTrue(throttle.offer("b", 300L, 200L)) // copy fails, no markAnalysed
        assertTrue(throttle.offer("c", 310L, 200L))
    }
}
