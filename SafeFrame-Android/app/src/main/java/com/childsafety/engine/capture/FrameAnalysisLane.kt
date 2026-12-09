package com.childsafety.engine.capture

/**
 * Consumer invoked on the single analysis worker thread for each accepted frame.
 * Pure JVM SAM interface so [FrameAnalysisLane] can be unit-tested without Android types.
 */
internal fun interface FrameConsumer<T : Any> {
    fun process(frame: T, targetFps: Int, screenWidth: Int, screenHeight: Int)
}

/**
 * Single-slot, zero-per-frame-allocation analysis worker thread between `ImageReader` and the
 * synchronous AI cascade.
 *
 * Replaces `CoroutineScope(Dispatchers.Default.limitedParallelism(1)).launch { ... }` in
 * [ScreenFrameProcessor]: because the cascade is completely synchronous, launching a coroutine
 * per frame allocated a `StandaloneCoroutine`, a capturing lambda, a continuation, and a
 * dispatcher queue node 5-8 times per second. Here the per-frame arguments live in reusable slot
 * fields under one monitor, following the pattern of `ai/LaneWorkers.kt`.
 *
 * Crash-proofing: every callback (`warmUp`, `onFrame`, `onError`, `onRelease`) and worker thread
 * creation is wrapped in `catch (_: Throwable)` so an `OutOfMemoryError` or native error can never
 * kill the worker, leak a pooled frame, or wedge [isBusy] true.
 */
internal class FrameAnalysisLane<T : Any>(
    private val threadName: String = "SafeFrame-AnalysisLane",
    private val onFrame: FrameConsumer<T>,
    private val onRelease: (T) -> Unit,
    private val onError: (Throwable, Int, Int) -> Unit = { _, _, _ -> },
    /** 3.2.1: after each frame or the warm-up, once [isBusy] is false again (never throws out). */
    private val onIdle: () -> Unit = {},
    private val threadFactory: (Runnable, String) -> Thread = { r, name ->
        Thread(r, name).apply { isDaemon = true }
    }
) {
    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private val gate = java.lang.Object()

    private var closed = false
    private var busy = false

    /** Lock-free mirror of [busy] for the fast drop check on the capture thread. */
    @Volatile
    var isBusy: Boolean = false
        private set

    private var hasWarmUp = false
    private var warmUpTask: (() -> Unit)? = null

    private var hasFrame = false
    private var pendingFrame: T? = null
    private var pendingTargetFps = 0
    private var pendingScreenWidth = 0
    private var pendingScreenHeight = 0

    private var worker: Thread? = null

    /**
     * Submits a one-time startup warm-up task on the lane. While warm-up runs, [isBusy] is true so
     * incoming frames are dropped cleanly, matching the original 3.2.0 contract.
     */
    fun submitWarmUp(task: () -> Unit): Boolean = synchronized(gate) {
        if (closed || busy) return false
        busy = true
        isBusy = true
        warmUpTask = task
        hasWarmUp = true
        if (!ensureThreadLocked()) {
            warmUpTask = null
            hasWarmUp = false
            busy = false
            isBusy = false
            return false
        }
        gate.notifyAll()
        true
    }

    /**
     * Hands a single frame to the worker thread without heap allocation. Returns false immediately
     * when the lane is already busy, closed, or unable to start its worker thread (caller must
     * release [frame]).
     */
    fun trySubmit(
        frame: T,
        targetFps: Int,
        screenWidth: Int,
        screenHeight: Int
    ): Boolean = synchronized(gate) {
        if (closed || busy) return false
        busy = true
        isBusy = true
        pendingFrame = frame
        pendingTargetFps = targetFps
        pendingScreenWidth = screenWidth
        pendingScreenHeight = screenHeight
        hasFrame = true
        if (!ensureThreadLocked()) {
            pendingFrame = null
            hasFrame = false
            busy = false
            isBusy = false
            return false
        }
        gate.notifyAll()
        true
    }

    /**
     * Stops accepting new frames, waits up to [timeoutMs] for any in-flight frame to finish so
     * native ONNX sessions are never closed mid-run, and stops the daemon worker thread.
     * Returns true when the worker exited cleanly within [timeoutMs].
     */
    fun close(timeoutMs: Long): Boolean {
        val deadline = System.nanoTime() + timeoutMs.coerceAtLeast(0L) * 1_000_000L
        var droppedPending: T? = null
        val threadToJoin: Thread?
        synchronized(gate) {
            closed = true
            // Drop any queued-but-not-yet-started work so shutdown does not start new inference.
            if (hasWarmUp) {
                hasWarmUp = false
                warmUpTask = null
                busy = false
                isBusy = false
            }
            if (hasFrame) {
                droppedPending = pendingFrame
                pendingFrame = null
                hasFrame = false
                busy = false
                isBusy = false
            }
            gate.notifyAll()

            while (busy) {
                val leftNs = deadline - System.nanoTime()
                if (leftNs <= 0L) break
                try {
                    gate.wait(leftNs / 1_000_000L, (leftNs % 1_000_000L).toInt())
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
            threadToJoin = worker
            worker = null
            gate.notifyAll()
        }

        if (droppedPending != null) {
            try {
                onRelease(droppedPending!!)
            } catch (_: Throwable) {
            }
        }

        if (threadToJoin != null) {
            val leftMs = (deadline - System.nanoTime()) / 1_000_000L
            if (leftMs > 0L) {
                try {
                    threadToJoin.join(leftMs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
            return !threadToJoin.isAlive
        }
        return true
    }

    private fun ensureThreadLocked(): Boolean {
        val current = worker
        if (current != null && current.isAlive) return true
        return try {
            val t = threadFactory(Runnable { loop() }, threadName)
            t.start()
            worker = t
            true
        } catch (_: Throwable) {
            worker = null
            false
        }
    }

    private fun loop() {
        while (true) {
            var runWarmUp: (() -> Unit)? = null
            var frame: T? = null
            var fps = 0
            var screenW = 0
            var screenH = 0

            synchronized(gate) {
                while (!closed && !hasWarmUp && !hasFrame) {
                    try {
                        gate.wait()
                    } catch (_: InterruptedException) {
                        // Keep serving until close() sets closed = true.
                    }
                }
                if (closed) return
                if (hasWarmUp) {
                    runWarmUp = warmUpTask
                    warmUpTask = null
                    hasWarmUp = false
                } else if (hasFrame) {
                    frame = pendingFrame
                    fps = pendingTargetFps
                    screenW = pendingScreenWidth
                    screenH = pendingScreenHeight
                    pendingFrame = null
                    hasFrame = false
                }
            }

            if (runWarmUp != null) {
                try {
                    runWarmUp!!.invoke()
                } catch (_: Throwable) {
                } finally {
                    finishItem()
                }
            } else if (frame != null) {
                try {
                    onFrame.process(frame!!, fps, screenW, screenH)
                } catch (t: Throwable) {
                    try {
                        onError(t, screenW, screenH)
                    } catch (_: Throwable) {
                    }
                } finally {
                    try {
                        onRelease(frame!!)
                    } catch (_: Throwable) {
                    }
                    finishItem()
                }
            }
        }
    }

    private fun finishItem() {
        synchronized(gate) {
            busy = false
            isBusy = false
            gate.notifyAll()
        }
        try {
            onIdle()
        } catch (_: Throwable) {
        }
    }
}
