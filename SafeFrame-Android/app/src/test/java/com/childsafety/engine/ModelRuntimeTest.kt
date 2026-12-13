package com.childsafety.engine

import com.childsafety.engine.ai.LaneSession
import com.childsafety.engine.ai.Memo
import com.childsafety.engine.ai.MemoStore
import com.childsafety.engine.ai.ModelRuntime
import com.childsafety.engine.ai.SessionFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 2.13.1: ModelRuntime had no test since 2.13.0 rewrote it for two lanes. The ONNX Runtime sits
 * behind SessionFactory/LaneSession, so the lane build, the memo hit/miss, the pinned-output
 * fallback and invalidate/shutdown (with the fixed-order lane locks, B2) run on the JVM.
 */
class ModelRuntimeTest {

    private class FakeSession(
        val lane: ModelRuntime.Lane,
        val threads: Int,
        private val delayMs: Long,
        private val pinnedThrows: Boolean,
        var runThrows: Boolean = false
    ) : LaneSession {
        var pinnedRuns = 0
        var copyRuns = 0
        var closed = false

        override fun runPinned() {
            if (runThrows) throw IllegalStateException("native run failed")
            if (pinnedThrows) throw IllegalStateException("pre-bound output rejected")
            pinnedRuns++
            if (delayMs > 0) Thread.sleep(delayMs)
            lane.outputBuffer.put(0, 100f + lane.index)
        }

        override fun runCopy(output: FloatBuffer) {
            if (runThrows) throw IllegalStateException("native run failed")
            copyRuns++
            if (delayMs > 0) Thread.sleep(delayMs)
            output.put(0, 200f + lane.index)
        }

        override fun close() {
            closed = true
        }
    }

    private class FakeFactory(
        val delayMs: (threads: Int) -> Long = { 0L },
        val refuseThreads: Set<Int> = emptySet(),
        val refuseLanes: Set<Int> = emptySet(),
        val pinnedThrows: Boolean = false
    ) : SessionFactory {
        val created = ArrayList<FakeSession>()
        var closed = false

        override fun create(model: ByteBuffer, threads: Int, lane: ModelRuntime.Lane): LaneSession? {
            if (threads in refuseThreads || lane.index in refuseLanes) return null
            return FakeSession(lane, threads, delayMs(threads), pinnedThrows).also { created += it }
        }

        override fun close() {
            closed = true
        }
    }

    private class MapMemo(var key: String? = null, var memo: Memo? = null) : MemoStore {
        var writes = 0
        var clears = 0
        override fun read(key: String): Memo? = if (key == this.key) memo else null
        override fun write(key: String, memo: Memo) {
            writes++; this.key = key; this.memo = memo
        }
        override fun clear() {
            clears++; key = null; memo = null
        }
    }

    private val model = ByteBuffer.wrap(ByteArray(16) { it.toByte() })
    private val key = "Pixel 7|64|abc"

    private fun session(lane: Int) = ModelRuntime.lanes[lane].session as FakeSession?

    @Before
    fun setUp() {
        assertTrue(ModelRuntime.shutdown())
    }

    @After
    fun tearDown() {
        ModelRuntime.shutdown()
    }

    @Test
    fun memoMissMeasuresBothThreadCountsAndRemembersTheFaster() {
        val f = FakeFactory(delayMs = { if (it == 2) 25L else 0L })
        val memo = MapMemo()
        assertTrue(ModelRuntime.loadWith(model, f, memo, key))
        assertTrue(ModelRuntime.isReady())
        assertEquals(1, ModelRuntime.intraOpThreads)
        assertEquals(ModelRuntime.MODEL_ASSET, ModelRuntime.activeAssetPath)
        // 2 measurement sessions + lane 1: still only one extra session for the measuring.
        assertEquals(3, f.created.size)
        assertTrue("the slower measurement session must be closed", f.created[0].closed)
        assertSame(f.created[1], session(0)) // the winner is adopted as lane 0 as-is
        assertEquals(1, session(1)!!.threads)
        assertEquals(1, memo.writes)
        assertEquals(key, memo.key)
        assertEquals(1, memo.memo!!.threads)
    }

    @Test
    fun memoMissKeepsTwoThreadsWhenThatIsFaster() {
        val f = FakeFactory(delayMs = { if (it == 1) 25L else 0L })
        val memo = MapMemo()
        assertTrue(ModelRuntime.loadWith(model, f, memo, key))
        assertEquals(2, ModelRuntime.intraOpThreads)
        assertEquals(2, session(0)!!.threads)
        assertEquals(2, session(1)!!.threads)
        assertTrue(f.created.single { it.threads == 1 }.closed)
        assertEquals(2, memo.memo!!.threads)
    }

    @Test
    fun memoHitBuildsBothLanesWithTheRememberedThreadsWithoutMeasuring() {
        val f = FakeFactory()
        val memo = MapMemo(key, Memo(threads = 1, warmupMs = 41))
        assertTrue(ModelRuntime.loadWith(model, f, memo, key))
        assertEquals(2, f.created.size)
        assertTrue(f.created.all { it.threads == 1 && !it.closed })
        assertEquals(1, ModelRuntime.intraOpThreads)
        assertEquals(41L, ModelRuntime.warmupMs)
        assertEquals(0, memo.writes)
        assertEquals(0, memo.clears)
    }

    @Test
    fun aMemoOfAnotherBuildOrPhoneIsIgnored() {
        val f = FakeFactory()
        val memo = MapMemo("Pixel 7|63|abc", Memo(threads = 1, warmupMs = 41))
        assertTrue(ModelRuntime.loadWith(model, f, memo, key))
        assertEquals(3, f.created.size) // measured again
        assertEquals(1, memo.writes)
        assertEquals(key, memo.key)
    }

    @Test
    fun aMemoThatCanNoLongerBuildIsForgottenAndMeasuredAgain() {
        val f = FakeFactory(refuseThreads = setOf(1))
        val memo = MapMemo(key, Memo(threads = 1, warmupMs = 41))
        assertTrue(ModelRuntime.loadWith(model, f, memo, key))
        assertEquals(1, memo.clears)
        assertEquals(2, ModelRuntime.intraOpThreads)
        assertEquals(2, memo.memo!!.threads)
    }

    @Test
    fun aRefusedModelLeavesTheRuntimeNotReady() {
        // SHA-256 pin mismatch / unbuildable session: the factory answers null.
        val f = FakeFactory(refuseThreads = setOf(1, 2))
        assertFalse(ModelRuntime.loadWith(model, f, MapMemo(), key))
        assertFalse(ModelRuntime.isReady())
        assertEquals("", ModelRuntime.activeAssetPath)
        assertFalse(ModelRuntime.runLane(0))
    }

    @Test
    fun whenLaneOneCannotBeBuiltLaneZeroIsClosedToo() {
        val f = FakeFactory(refuseLanes = setOf(1))
        val memo = MapMemo()
        assertFalse(ModelRuntime.loadWith(model, f, memo, key))
        assertFalse(ModelRuntime.isReady())
        assertNull(session(0))
        assertTrue(f.created.all { it.closed })
        assertEquals(0, memo.writes)
    }

    @Test
    fun aWarmUpThatThrowsMeansNoSession() {
        val f = object : SessionFactory {
            override fun create(model: ByteBuffer, threads: Int, lane: ModelRuntime.Lane): LaneSession =
                FakeSession(lane, threads, 0, pinnedThrows = false, runThrows = true)
            override fun close() {}
        }
        assertFalse(ModelRuntime.loadWith(model, f, MapMemo(), key))
        assertFalse(ModelRuntime.isReady())
    }

    @Test
    fun thePinnedPathWritesStraightIntoTheLaneBuffer() {
        assertTrue(ModelRuntime.loadWith(model, FakeFactory(), MapMemo(key, Memo(2, 30)), key))
        assertTrue(ModelRuntime.runLane(1))
        assertEquals(101f, ModelRuntime.lanes[1].outputBuffer.get(0), 0f)
        assertEquals(0, session(1)!!.copyRuns)
    }

    @Test
    fun aRejectedPinnedOutputFallsBackToTheCopyPathForGood() {
        assertTrue(ModelRuntime.loadWith(model, FakeFactory(pinnedThrows = true), MapMemo(key, Memo(2, 30)), key))
        assertTrue(ModelRuntime.runLane(0))
        assertEquals(200f, ModelRuntime.lanes[0].outputBuffer.get(0), 0f)
        assertTrue(ModelRuntime.runLane(0))
        val s = session(0)!!
        assertEquals(0, s.pinnedRuns)
        assertEquals(3, s.copyRuns) // warm-up + 2 runs, pinned tried only once
    }

    @Test
    fun aFailedRunAnswersFalseInsteadOfThrowing() {
        assertTrue(ModelRuntime.loadWith(model, FakeFactory(), MapMemo(key, Memo(2, 30)), key))
        session(0)!!.runThrows = true
        assertFalse(ModelRuntime.runLane(0))
        assertTrue(ModelRuntime.runLane(1))
    }

    @Test
    fun copyOutputFillsTheLaneBufferFromTheStart() {
        val src = FloatBuffer.wrap(floatArrayOf(1f, 2f, 3f))
        val dst = FloatBuffer.allocate(5)
        ModelRuntime.copyOutputToBuffer(src, dst)
        assertEquals(0, dst.position())
        assertEquals(2f, dst.get(1), 0f)
        assertEquals(3f, dst.get(2), 0f)
    }

    @Test
    fun invalidateClosesBothLanesAndForgetsTheMemo() {
        val f = FakeFactory()
        val memo = MapMemo()
        assertTrue(ModelRuntime.loadWith(model, f, memo, key))
        val s0 = session(0)!!
        val s1 = session(1)!!
        ModelRuntime.borrow()
        assertTrue(ModelRuntime.invalidate(memo, 500))
        assertTrue(s0.closed && s1.closed)
        assertFalse(ModelRuntime.isReady())
        assertNull(memo.memo)
        assertFalse(f.closed) // the tensors stay until shutdown
        // The next load measures again (no memo) and works.
        assertTrue(ModelRuntime.loadWith(model, f, memo, key))
        assertTrue(ModelRuntime.isReady())
        assertEquals(2, memo.writes) // first load + the re-measure after the invalidate
        assertEquals(key, memo.key)
    }

    @Test
    fun invalidateWaitsForABusyLaneAndClosesNothingWhenItStaysBusy() {
        assertTrue(ModelRuntime.loadWith(model, FakeFactory(), MapMemo(key, Memo(2, 30)), key))
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        // Another detector (the Proof Room) is mid-run on lane 1.
        val other = Thread {
            val lock = ModelRuntime.laneLock(1)
            lock.lock()
            try {
                held.countDown()
                release.await(5, TimeUnit.SECONDS)
            } finally {
                lock.unlock()
            }
        }
        other.start()
        assertTrue(held.await(2, TimeUnit.SECONDS))
        val t0 = System.nanoTime()
        assertFalse(ModelRuntime.invalidate(null as MemoStore?, 100))
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 1_500)
        assertTrue("nothing may be closed under a running lane", ModelRuntime.isReady())
        assertFalse(session(1)!!.closed)
        // Lane 0 was released again: the live detector is not blocked by a failed invalidate.
        assertTrue(ModelRuntime.runLane(0))
        release.countDown()
        other.join(2_000)
        assertTrue(ModelRuntime.invalidate(null as MemoStore?, 500))
        assertFalse(ModelRuntime.isReady())
    }

    @Test
    fun invalidateTakesTheLocksInOneOrderSoTwoHealersCannotDeadlock() {
        repeat(20) {
            assertTrue(ModelRuntime.loadWith(model, FakeFactory(), MapMemo(key, Memo(2, 30)), key))
            val results = BooleanArray(2)
            val a = Thread { results[0] = ModelRuntime.invalidate(null as MemoStore?, 2_000) }
            val b = Thread { results[1] = ModelRuntime.invalidate(null as MemoStore?, 2_000) }
            a.start(); b.start()
            a.join(5_000); b.join(5_000)
            assertFalse(a.isAlive || b.isAlive)
            assertTrue(results[0] && results[1])
            assertFalse(ModelRuntime.isReady())
        }
    }

    @Test
    fun shutdownClosesTheSessionsAndTheTensors() {
        val f = FakeFactory()
        assertTrue(ModelRuntime.loadWith(model, f, MapMemo(key, Memo(2, 30)), key))
        assertTrue(ModelRuntime.shutdown())
        assertTrue(f.created.all { it.closed })
        assertTrue(f.closed)
        assertFalse(ModelRuntime.isReady())
        assertEquals(-1L, ModelRuntime.warmupMs)
    }

    @Test
    fun releaseIfIdleKeepsBorrowedSessions() {
        val f = FakeFactory()
        assertTrue(ModelRuntime.loadWith(model, f, MapMemo(key, Memo(2, 30)), key))
        ModelRuntime.borrow()
        assertTrue(ModelRuntime.releaseIfIdle())
        assertTrue(ModelRuntime.isReady())
        ModelRuntime.releaseBorrow()
        assertTrue(ModelRuntime.releaseIfIdle())
        assertFalse(ModelRuntime.isReady())
    }

    @Test
    fun paddingIsRewrittenOnlyForANewLayoutOrAfterAReload() {
        val live = Any()
        val photo = Any()
        assertTrue(ModelRuntime.preparePadding(0, live))
        assertFalse(ModelRuntime.preparePadding(0, live))
        assertEquals(114f / 255f, ModelRuntime.lanes[0].inputBuffer.get(0), 0f)
        // A Proof Room photo with another layout used the lane: the live detector re-pads.
        assertTrue(ModelRuntime.preparePadding(0, photo))
        assertTrue(ModelRuntime.preparePadding(0, live))
        // Lane 1 is tracked on its own.
        assertTrue(ModelRuntime.preparePadding(1, live))
        // A reload writes the warm-up pattern over every lane: everyone re-pads.
        assertTrue(ModelRuntime.loadWith(model, FakeFactory(), MapMemo(key, Memo(2, 30)), key))
        assertNotNull(session(0))
        assertTrue(ModelRuntime.preparePadding(0, live))
        assertTrue(ModelRuntime.preparePadding(1, live))
    }

    /**
     * 3.4.0 (#4): the model is memory-mapped, so the SHA-256 pin runs over a ByteBuffer. It must
     * give the array digest for the same bytes and leave the shared buffer's position alone (every
     * session and the pin read the same mapped buffer).
     */
    @Test
    fun bufferDigestMatchesArrayDigestAndKeepsPosition() {
        val bytes = ByteArray(100_000) { (it * 31 + 7).toByte() }
        val file = java.io.File.createTempFile("sf-model", ".bin")
        try {
            file.writeBytes(bytes)
            val mapped = java.io.RandomAccessFile(file, "r").use {
                it.channel.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, 0, bytes.size.toLong())
            }
            val expected = ModelRuntime.sha256Hex(bytes)
            assertEquals(expected, ModelRuntime.sha256Hex(mapped))
            assertEquals(0, mapped.position())
            assertEquals(expected, ModelRuntime.sha256Hex(mapped)) // twice: nothing was consumed
            val direct = ByteBuffer.allocateDirect(bytes.size).put(bytes).also { it.flip() }
            assertEquals(expected, ModelRuntime.sha256Hex(direct))
            assertEquals(bytes.size, direct.remaining())
        } finally {
            file.delete()
        }
    }
}
