package com.childsafety.engine

import com.childsafety.engine.ai.LaneBody
import com.childsafety.engine.ai.LaneWorkers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** 2.13.1: the reusable tile-lane workers (B1 thread leak, B3 bounded join, B4 no per-frame alloc). */
class LaneWorkersTest {

    private fun liveThreadsNamed(prefix: String): Int =
        Thread.getAllStackTraces().keys.count { it.isAlive && it.name.startsWith(prefix) }

    private fun awaitIdle(w: LaneWorkers) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!w.isIdle() && System.currentTimeMillis() < deadline) Thread.sleep(5)
        assertTrue("workers did not become idle", w.isIdle())
    }

    @Test
    fun bothLanesRunAtTheSameTime() {
        // Each lane waits for the other one to have started: passes only if they run in parallel.
        val started = CountDownLatch(2)
        val w = LaneWorkers(2, "lw-par", LaneBody {
            started.countDown()
            check(started.await(2, TimeUnit.SECONDS)) { "lanes did not overlap" }
        })
        assertEquals(LaneWorkers.OK, w.runAll(2, 3_000))
        assertTrue(w.close(1_000))
    }

    @Test
    fun aThrowingLaneReportsFailedWithItsError() {
        val boom = IllegalStateException("inference failed")
        val w = LaneWorkers(2, "lw-fail", LaneBody { lane -> if (lane == 1) throw boom })
        assertEquals(LaneWorkers.FAILED, w.runAll(2, 1_000))
        assertSame(boom, w.lastError)
        // The next frame starts clean.
        val ok = LaneWorkers(2, "lw-fail2", LaneBody { })
        assertEquals(LaneWorkers.OK, ok.runAll(2, 1_000))
        assertTrue(w.close(1_000))
        assertTrue(ok.close(1_000))
    }

    @Test
    fun aStuckLaneTimesOutThenIsBusyThenRecovers() {
        val release = CountDownLatch(1)
        val runs = AtomicInteger()
        val w = LaneWorkers(2, "lw-stuck", LaneBody { lane ->
            runs.incrementAndGet()
            if (lane == 1 && runs.get() <= 2) release.await(5, TimeUnit.SECONDS)
        })
        val t0 = System.nanoTime()
        assertEquals(LaneWorkers.TIMED_OUT, w.runAll(2, 100))
        val waitedMs = (System.nanoTime() - t0) / 1_000_000
        assertTrue("join was not bounded: $waitedMs ms", waitedMs < 1_500)
        // Lane 1 is still busy: nothing new may start on it.
        assertFalse(w.isIdle())
        assertEquals(LaneWorkers.BUSY, w.runAll(2, 100))
        release.countDown()
        awaitIdle(w)
        assertEquals(LaneWorkers.OK, w.runAll(2, 1_000))
        assertTrue(w.close(1_000))
    }

    @Test
    fun aLateTaskOfATimedOutCallDoesNotCountForALaterCall() {
        val release = CountDownLatch(1)
        val lane1Runs = AtomicInteger()
        val w = LaneWorkers(2, "lw-late", LaneBody { lane ->
            if (lane == 1 && lane1Runs.incrementAndGet() == 1) {
                release.await(5, TimeUnit.SECONDS)
                throw IllegalStateException("late failure")
            }
        })
        assertEquals(LaneWorkers.TIMED_OUT, w.runAll(2, 50))
        // Only lane 0 this time: lane 1's stale task must neither finish this call early nor
        // hand it its error.
        assertEquals(LaneWorkers.OK, w.runAll(1, 1_000))
        release.countDown()
        awaitIdle(w)
        assertEquals(LaneWorkers.OK, w.runAll(2, 1_000))
        assertTrue(w.close(1_000))
    }

    @Test
    fun closeWaitsForTheRunningTaskThenStopsTheThreads() {
        val finished = AtomicInteger()
        val w = LaneWorkers(2, "lw-close", LaneBody {
            Thread.sleep(150)
            finished.incrementAndGet()
        })
        assertEquals(LaneWorkers.TIMED_OUT, w.runAll(2, 10))
        assertTrue(w.close(2_000))
        assertEquals("close() cut a lane task off", 2, finished.get())
        assertEquals(0, w.liveThreads())
        assertEquals(0, liveThreadsNamed("lw-close"))
    }

    @Test
    fun closeWithAStuckTaskIsBoundedAndTheThreadStillExitsLater() {
        val release = CountDownLatch(1)
        val w = LaneWorkers(2, "lw-hang", LaneBody { lane -> if (lane == 0) release.await(5, TimeUnit.SECONDS) })
        assertEquals(LaneWorkers.TIMED_OUT, w.runAll(2, 20))
        val t0 = System.nanoTime()
        assertFalse(w.close(100))
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 1_500)
        release.countDown()
        val deadline = System.currentTimeMillis() + 5_000
        while (liveThreadsNamed("lw-hang") > 0 && System.currentTimeMillis() < deadline) Thread.sleep(5)
        assertEquals(0, liveThreadsNamed("lw-hang"))
    }

    @Test
    fun tenStartStopCyclesLeaveNoThreadsBehind() {
        // The 2.13.0 leak: each capture restart / Proof Room detector left two pool threads.
        repeat(10) {
            val w = LaneWorkers(2, "lw-cycle", LaneBody { })
            assertEquals(LaneWorkers.OK, w.runAll(2, 1_000))
            assertTrue(w.close(1_000))
        }
        assertEquals(0, liveThreadsNamed("lw-cycle"))
    }

    @Test
    fun aClosedInstanceStartsFreshWorkersOnItsNextFrame() {
        val runs = AtomicInteger()
        val w = LaneWorkers(2, "lw-reuse", LaneBody { runs.incrementAndGet() })
        assertEquals(LaneWorkers.OK, w.runAll(2, 1_000))
        assertTrue(w.close(1_000))
        assertEquals(0, w.liveThreads())
        assertEquals(LaneWorkers.OK, w.runAll(2, 1_000))
        assertEquals(4, runs.get())
        assertEquals(2, w.liveThreads())
        assertTrue(w.close(1_000))
    }

    @Test
    fun manyFramesReuseTheSameTwoThreads() {
        val names = java.util.Collections.synchronizedSet(HashSet<String>())
        val w = LaneWorkers(2, "lw-many", LaneBody { names.add(Thread.currentThread().name) })
        repeat(200) { assertEquals(LaneWorkers.OK, w.runAll(2, 1_000)) }
        assertEquals(setOf("lw-many-0", "lw-many-1"), names.toSet())
        assertTrue(w.close(1_000))
    }

    // 3.3.0: one lane on its own worker, bounded like runAll (the old inline run had no limit).
    @Test
    fun runOneRunsOnlyThatLaneAndTimesOutWhenStuck() {
        val ran = java.util.concurrent.ConcurrentLinkedQueue<Int>()
        val release = CountDownLatch(1)
        val stuck = java.util.concurrent.atomic.AtomicBoolean(false)
        val w = LaneWorkers(2, "lw-one", LaneBody { lane ->
            ran.add(lane)
            if (stuck.get()) release.await(5, TimeUnit.SECONDS)
        })
        assertEquals(LaneWorkers.OK, w.runOne(1, 1_000))
        assertEquals(listOf(1), ran.toList())
        assertEquals(LaneWorkers.OK, w.runOne(0, 1_000))
        assertEquals(listOf(1, 0), ran.toList())

        stuck.set(true)
        assertEquals(LaneWorkers.TIMED_OUT, w.runOne(1, 100))
        assertFalse(w.isIdle())
        assertEquals(LaneWorkers.BUSY, w.runOne(1, 100))
        assertEquals(LaneWorkers.BUSY, w.runAll(2, 100))
        stuck.set(false)
        release.countDown()
        awaitIdle(w)
        assertEquals(LaneWorkers.OK, w.runOne(1, 1_000))
        assertTrue(w.close(1_000))
    }

    @Test
    fun runOneReportsALaneError() {
        val boom = IllegalStateException("run failed")
        val w = LaneWorkers(2, "lw-one-fail", LaneBody { throw boom })
        assertEquals(LaneWorkers.FAILED, w.runOne(0, 1_000))
        assertSame(boom, w.lastError)
        assertTrue(w.close(1_000))
    }
}
