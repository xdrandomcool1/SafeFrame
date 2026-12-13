package com.childsafety.engine.ai

/** The work one lane does for one frame; called on that lane's worker thread. */
fun interface LaneBody {
    fun run(lane: Int)
}

/**
 * 2.13.1: one dedicated worker thread per tile lane, reused for every frame.
 *
 * 2.13.0 submitted a capturing lambda to a fixed 2-thread pool and joined an `ArrayList<Future>`
 * without a timeout. That allocated a list, a lambda, a FutureTask and a queue node on every
 * two-tile frame (AGENTS.md: the hot path must not allocate), a stuck native run hung detect()
 * forever, and nobody ever shut the pool down, so every capture restart and every Proof Room
 * detector leaked two daemon threads. This class replaces it:
 *
 *  - no per-frame allocation: the per-frame parameters live in fields of the caller's lane
 *    objects (set before [runAll]); the handoff is a counter and two flag arrays under one
 *    monitor (`wait`/`notifyAll` do not allocate on the Java heap);
 *  - bounded join: [runAll] waits at most `timeoutMs` and answers [TIMED_OUT]; a lane that is
 *    still busy from a timed-out frame makes the next call answer [BUSY] at once, so a lane's
 *    scratch is never used by two frames together;
 *  - [close] first waits (bounded) for the running lane tasks, then stops the threads. A later
 *    [runAll] starts fresh threads, so a closed instance is still usable.
 *
 * Pure JVM code (no Android types): unit-tested in LaneWorkersTest.
 */
class LaneWorkers(
    private val laneCount: Int,
    private val threadName: String,
    private val body: LaneBody
) {
    companion object {
        const val OK = 0
        /** At least one lane task threw; see [lastError]. */
        const val FAILED = 1
        /** Not every lane task finished in time; they keep running and finish on their own. */
        const val TIMED_OUT = 2
        /** A lane is still running a task of an earlier (timed-out) call; nothing was started. */
        const val BUSY = 3
    }

    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private val gate = java.lang.Object()
    private val pending = BooleanArray(laneCount)
    private val running = BooleanArray(laneCount)
    private val threads = arrayOfNulls<Thread>(laneCount)
    /** The [runAll] call each lane's queued/running task belongs to. */
    private val taskCall = IntArray(laneCount)
    /** Id of the latest [runAll] call; a task of an older call never counts towards a newer one. */
    private var call = 0
    /** Lane tasks of the current call that have not finished yet. */
    private var remaining = 0
    /** Bumped by [close]: a worker of an older generation exits after its current task. */
    private var generation = 0

    /** First error of the last [runAll] that answered [FAILED] (null otherwise). */
    @Volatile var lastError: Throwable? = null
        private set

    /**
     * Runs `body.run(0)` .. `body.run(count - 1)` at the same time, one per lane worker, and
     * waits for all of them, at most [timeoutMs]. Never throws.
     */
    fun runAll(count: Int, timeoutMs: Long): Int {
        require(count in 1..laneCount)
        return runLanes(0, count, timeoutMs)
    }

    /**
     * 3.3.0: runs only `body.run(lane)` on that lane's worker, with the same bounded wait and
     * answers as [runAll]. A one-tile frame (and the tile-reuse frame that runs a single lane)
     * used to run inline on the analysis thread with no time limit, so one native run that never
     * returned froze the analysis for good; now it times out and the frame fails closed.
     */
    fun runOne(lane: Int, timeoutMs: Long): Int {
        require(lane in 0 until laneCount)
        return runLanes(lane, 1, timeoutMs)
    }

    private fun runLanes(first: Int, count: Int, timeoutMs: Long): Int {
        val end = first + count
        synchronized(gate) {
            for (i in first until end) if (pending[i] || running[i]) return BUSY
            lastError = null
            call++
            remaining = count
            for (i in first until end) {
                ensureThread(i)
                taskCall[i] = call
                pending[i] = true
            }
            gate.notifyAll()
            val deadline = System.nanoTime() + timeoutMs * 1_000_000L
            while (remaining > 0) {
                val left = deadline - System.nanoTime()
                if (left <= 0L) return TIMED_OUT
                try {
                    gate.wait(left / 1_000_000L, (left % 1_000_000L).toInt())
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return TIMED_OUT
                }
            }
            return if (lastError == null) OK else FAILED
        }
    }

    /** True when no lane task is queued or running. */
    fun isIdle(): Boolean = synchronized(gate) {
        for (i in 0 until laneCount) if (pending[i] || running[i]) return false
        true
    }

    /** Live worker threads (for tests and diagnostics). */
    fun liveThreads(): Int = synchronized(gate) { threads.count { it != null && it.isAlive } }

    /**
     * Waits until the running lane tasks are done (at most [timeoutMs]), then stops every worker.
     * Returns true when every worker has exited; false when a task was still stuck (its thread is
     * a daemon and exits as soon as the task returns).
     */
    fun close(timeoutMs: Long): Boolean {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        val toJoin: Array<Thread?>
        synchronized(gate) {
            while (true) {
                var busy = false
                for (i in 0 until laneCount) if (pending[i] || running[i]) busy = true
                if (!busy) break
                val left = deadline - System.nanoTime()
                if (left <= 0L) break
                try {
                    gate.wait(left / 1_000_000L, (left % 1_000_000L).toInt())
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
            generation++
            // A task that never got to run is dropped: its caller has already given up on it.
            for (i in 0 until laneCount) pending[i] = false
            call++
            remaining = 0
            toJoin = threads.copyOf()
            for (i in 0 until laneCount) threads[i] = null
            gate.notifyAll()
        }
        var allStopped = true
        for (t in toJoin) {
            if (t == null) continue
            val left = (deadline - System.nanoTime()) / 1_000_000L
            try {
                if (left > 0L) t.join(left)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            if (t.isAlive) allStopped = false
        }
        return allStopped
    }

    private fun ensureThread(lane: Int) {
        if (threads[lane]?.isAlive == true) return
        val gen = generation
        val t = Thread({ loop(lane, gen) }, "$threadName-$lane")
        t.isDaemon = true
        threads[lane] = t
        t.start()
    }

    private fun loop(lane: Int, gen: Int) {
        while (true) {
            synchronized(gate) {
                while (!pending[lane] && generation == gen) {
                    try {
                        gate.wait()
                    } catch (_: InterruptedException) {
                        // Nobody interrupts these threads on purpose; keep serving the lane.
                    }
                }
                if (generation != gen) return
                pending[lane] = false
                running[lane] = true
            }
            var error: Throwable? = null
            try {
                body.run(lane)
            } catch (t: Throwable) {
                error = t
            }
            synchronized(gate) {
                running[lane] = false
                // A task of a timed-out (older) call finishing late counts for nothing.
                if (taskCall[lane] == call) {
                    if (error != null && lastError == null) lastError = error
                    if (remaining > 0) remaining--
                }
                gate.notifyAll()
                if (generation != gen) return
            }
        }
    }
}
