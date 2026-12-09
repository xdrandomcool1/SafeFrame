package com.childsafety.engine

import com.childsafety.engine.capture.FrameAnalysisLane
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Pure-JVM tests for [FrameAnalysisLane]: serialization, backpressure, resize snapshots, crash-proofing. */
class FrameAnalysisLaneTest {

    @Test
    fun processesFramesSequentiallyPassesDimensionSnapshotAndReleasesFrame() {
        val processed = mutableListOf<String>()
        val released = mutableListOf<String>()
        val done = CountDownLatch(2)

        val lane = FrameAnalysisLane<String>(
            threadName = "TestLane-Seq",
            onFrame = { frame, fps, w, h ->
                processed.add("$frame:$fps:${w}x${h}")
            },
            onRelease = { frame ->
                released.add(frame)
                done.countDown()
            }
        )

        assertTrue(lane.trySubmit("f1", 5, 1080, 2400))
        // Wait for f1 to finish before submitting f2.
        waitUntilIdle(lane)
        assertTrue(lane.trySubmit("f2", 8, 2400, 1080))
        assertTrue(done.await(2, TimeUnit.SECONDS))
        waitUntilIdle(lane)

        assertEquals(listOf("f1:5:1080x2400", "f2:8:2400x1080"), processed)
        assertEquals(listOf("f1", "f2"), released)
        assertTrue(lane.close(2_000L))
    }

    @Test
    fun dropsSecondFrameWhileBusyAndBlocksDuringWarmUp() {
        val warmUpStarted = CountDownLatch(1)
        val allowWarmUpFinish = CountDownLatch(1)
        val processed = AtomicInteger(0)
        val released = AtomicInteger(0)

        val lane = FrameAnalysisLane<String>(
            threadName = "TestLane-Busy",
            onFrame = { _, _, _, _ -> processed.incrementAndGet() },
            onRelease = { released.incrementAndGet() }
        )

        assertTrue(lane.submitWarmUp {
            warmUpStarted.countDown()
            allowWarmUpFinish.await(2, TimeUnit.SECONDS)
        })
        assertTrue(warmUpStarted.await(2, TimeUnit.SECONDS))
        assertTrue(lane.isBusy)
        assertFalse(lane.trySubmit("dropped-during-warmup", 5, 1080, 2400))

        allowWarmUpFinish.countDown()
        waitUntilIdle(lane)

        val frameDone = CountDownLatch(1)
        val lane2 = FrameAnalysisLane<String>(
            threadName = "TestLane-Busy2",
            onFrame = { _, _, _, _ ->
                processed.incrementAndGet()
                frameDone.countDown()
            },
            onRelease = { released.incrementAndGet() }
        )
        assertTrue(lane2.trySubmit("accepted", 5, 1080, 2400))
        assertTrue(frameDone.await(2, TimeUnit.SECONDS))
        waitUntilIdle(lane2)
        assertEquals(1, processed.get())
        assertEquals(1, released.get())

        assertTrue(lane.close(2_000L))
        assertTrue(lane2.close(2_000L))
    }

    @Test
    fun errorThrownInFrameOrReleaseDoesNotKillWorkerOrLeakIdleState() {
        val errorSeen = AtomicReference<Throwable?>()
        val errorDims = AtomicReference<Pair<Int, Int>?>()
        val released = mutableListOf<String>()
        val secondDone = CountDownLatch(1)
        val processedCount = AtomicInteger(0)

        val lane = FrameAnalysisLane<String>(
            threadName = "TestLane-OOM",
            onFrame = { frame, _, _, _ ->
                if (frame == "boom") throw OutOfMemoryError("simulated native OOM")
                processedCount.incrementAndGet()
            },
            onRelease = { frame ->
                released.add(frame)
                if (frame == "boom") throw RuntimeException("release hiccup")
                secondDone.countDown()
            },
            onError = { t, w, h ->
                errorSeen.set(t)
                errorDims.set(w to h)
                throw IllegalStateException("error handler hiccup")
            }
        )

        assertTrue(lane.trySubmit("boom", 5, 1080, 2400))
        waitUntilIdle(lane)
        assertTrue(errorSeen.get() is OutOfMemoryError)
        assertEquals(1080 to 2400, errorDims.get())

        // Worker must still be alive and process the next frame cleanly.
        assertTrue(lane.trySubmit("healthy", 5, 1080, 2400))
        assertTrue(secondDone.await(2, TimeUnit.SECONDS))
        waitUntilIdle(lane)
        assertEquals(1, processedCount.get())
        assertEquals(listOf("boom", "healthy"), released)
        assertTrue(lane.close(2_000L))
    }

    @Test
    fun threadCreationFailureDoesNotWedgeBusyFlag() {
        val lane = FrameAnalysisLane<String>(
            threadName = "TestLane-NoThread",
            onFrame = { _, _, _, _ -> },
            onRelease = {},
            threadFactory = { _, _ -> throw OutOfMemoryError("pthread_create failed") }
        )

        assertFalse(lane.trySubmit("f1", 5, 1080, 2400))
        assertFalse(lane.isBusy)
        assertTrue(lane.close(1_000L))
    }

    @Test
    fun closeWaitsForInFlightFrameAndRejectsSubsequentSubmissions() {
        val started = CountDownLatch(1)
        val allowFinish = CountDownLatch(1)
        val released = AtomicInteger(0)

        val lane = FrameAnalysisLane<String>(
            threadName = "TestLane-Close",
            onFrame = { _, _, _, _ ->
                started.countDown()
                allowFinish.await(2, TimeUnit.SECONDS)
            },
            onRelease = { released.incrementAndGet() }
        )

        assertTrue(lane.trySubmit("in-flight", 5, 1080, 2400))
        assertTrue(started.await(2, TimeUnit.SECONDS))

        // Release in-flight work shortly after close() begins waiting.
        Thread {
            Thread.sleep(60)
            allowFinish.countDown()
        }.start()

        assertTrue(lane.close(2_000L))
        assertEquals(1, released.get())
        assertFalse(lane.trySubmit("after-close", 5, 1080, 2400))
    }

    private fun waitUntilIdle(lane: FrameAnalysisLane<*>) {
        val deadline = System.nanoTime() + 2_000_000_000L
        while (lane.isBusy && System.nanoTime() < deadline) {
            Thread.sleep(5)
        }
        assertFalse("Lane stayed busy past timeout", lane.isBusy)
    }
}
