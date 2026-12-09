package com.childsafety.engine

import com.childsafety.engine.capture.FrameAnalysisLane
import com.childsafety.engine.capture.FrameThrottle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 3.2.1: the two hooks that join the 3.4.0 trailing frame to the capture lane: the lane reports
 * when it is idle again (so a held frame is woken), and a throttle reset lets the next frame run
 * at once (resume, surface re-attach, resize) without dropping what it holds.
 */
class CaptureMergeTest {

    @Test
    fun theLaneSaysWhenItIsIdleAfterAFrameAndAfterTheWarmUp() {
        val idle = CountDownLatch(2)
        var busyWhenIdle = true
        lateinit var lane: FrameAnalysisLane<String>
        lane = FrameAnalysisLane(
            threadName = "TestLane-Idle",
            onFrame = { _, _, _, _ -> },
            onRelease = { },
            onIdle = {
                busyWhenIdle = lane.isBusy
                idle.countDown()
            }
        )
        assertTrue(lane.submitWarmUp { })
        val deadline = System.currentTimeMillis() + 2_000
        while (lane.isBusy && System.currentTimeMillis() < deadline) Thread.sleep(1)
        assertTrue(lane.trySubmit("f", 5, 100, 200))
        assertTrue(idle.await(2, TimeUnit.SECONDS))
        assertFalse("isBusy is cleared before onIdle", busyWhenIdle)
        assertTrue(lane.close(2_000L))
    }

    @Test
    fun aThrowingIdleHookDoesNotStopTheLane() {
        val processed = CountDownLatch(2)
        val lane = FrameAnalysisLane<String>(
            threadName = "TestLane-IdleThrows",
            onFrame = { _, _, _, _ -> processed.countDown() },
            onRelease = { },
            onIdle = { throw IllegalStateException("boom") }
        )
        assertTrue(lane.trySubmit("a", 5, 1, 1))
        val deadline = System.currentTimeMillis() + 2_000
        while (lane.isBusy && System.currentTimeMillis() < deadline) Thread.sleep(1)
        assertTrue(lane.trySubmit("b", 5, 1, 1))
        assertTrue(processed.await(2, TimeUnit.SECONDS))
        assertTrue(lane.close(2_000L))
    }

    @Test
    fun resetLetsTheNextFrameRunAndKeepsTheHeldOne() {
        val discarded = mutableListOf<String>()
        val t = FrameThrottle<String> { discarded += it }
        assertTrue(t.offer("a", 0, 200))
        t.markAnalysed(0)
        assertFalse(t.offer("b", 50, 200)) // held until 200
        assertTrue(t.hasHeld)
        t.reset()
        assertTrue(t.hasHeld)
        // The next frame runs at once; the older held one is discarded (newer content wins).
        assertTrue(t.offer("c", 60, 200))
        assertEquals(listOf("b"), discarded)
        assertFalse(t.hasHeld)
    }
}
