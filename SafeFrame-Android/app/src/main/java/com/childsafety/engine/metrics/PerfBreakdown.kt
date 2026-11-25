package com.childsafety.engine.metrics

import com.childsafety.engine.logging.AppLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 2.8.0: where a frame's time goes (capture, letterbox pack, inference, post-processing).
 *
 * The single "Latency" number of the PerfMetrics line (GEMINI.md §5) cannot say whether a slow
 * frame is the screen copy, the tensor pack or the model; every optimisation needs that split
 * first. The four stages are recorded from the frame lane, which is strictly serial, so a frame
 * is closed by [post]: one capture, one pack, (maybe) one inference, one post.
 *
 * The recording path must stay allocation-free like the rest of the hot path (AGENTS.md §3):
 * fixed-size primitive rings, percentiles computed into a pre-allocated scratch array at most
 * once per second (the UI and the 10 s log line read them, not every frame).
 */
object PerfBreakdown {

    /** Samples kept per stage; ~3 s of frames at 5 FPS is enough for a p90. */
    private const val CAPACITY = 64

    /** Same 10 s rhythm as the PerfMetrics line (idea 93): one extra line per interval. */
    private const val LOG_INTERVAL_MS = 10_000L

    /** p50/p90 are only read by humans and the UI: recomputing them per frame would be waste. */
    private const val PERCENTILE_REFRESH_MS = 1_000L

    /** A frame stage longer than a minute is a stall, not a measurement; clamp so Int is safe. */
    private const val MAX_MS = 60_000

    /**
     * One frame's split (the last sample of each stage) and the p90 of the last [CAPACITY] frames.
     *
     * The p50 fields are appended at the end on purpose: the first eight fields are the published
     * contract, so a caller that builds a Snapshot positionally keeps working.
     */
    data class Snapshot(
        val captureMs: Int = 0,
        val packMs: Int = 0,
        val inferMs: Int = 0,
        val postMs: Int = 0,
        val p90CaptureMs: Int = 0,
        val p90PackMs: Int = 0,
        val p90InferMs: Int = 0,
        val p90PostMs: Int = 0,
        // p50 is what "usually" happens, p90 is what hurts (GEMINI.md §3C).
        val p50CaptureMs: Int = 0,
        val p50PackMs: Int = 0,
        val p50InferMs: Int = 0,
        val p50PostMs: Int = 0
    )

    /** Fixed-size ring of one stage's samples (ms), no boxing, no per-frame allocation. */
    private class Ring {
        private val samples = IntArray(CAPACITY)
        private val scratch = IntArray(CAPACITY)
        private var head = 0
        private var count = 0

        /** Records one sample and returns it clamped, so the caller can keep it for this frame. */
        fun add(ms: Long): Int {
            val v = ms.coerceIn(0L, MAX_MS.toLong()).toInt()
            samples[head] = v
            head = (head + 1) % CAPACITY
            if (count < CAPACITY) count++
            return v
        }

        /** p90 of the ringed samples; 0 before the first one. Sorts in the scratch array only. */
        fun percentile90(): Int = percentile(9, 10)

        /** p50 of the ringed samples; 0 before the first one. */
        fun percentile50(): Int = percentile(1, 2)

        private fun percentile(num: Int, den: Int): Int {
            if (count == 0) return 0
            // Copy in ring order (oldest first) into the scratch array, then sort in place.
            val first = if (count < CAPACITY) 0 else head
            val tail = minOf(count, CAPACITY - first)
            System.arraycopy(samples, first, scratch, 0, tail)
            if (count > tail) System.arraycopy(samples, 0, scratch, tail, count - tail)
            java.util.Arrays.sort(scratch, 0, count)
            return scratch[((count - 1) * num) / den]
        }

        fun clear() {
            head = 0
            count = 0
        }
    }

    private val captureRing = Ring()
    private val packRing = Ring()
    private val inferRing = Ring()
    private val postRing = Ring()

    // The frame being recorded and the last closed one. Committing the stages in [post] keeps the
    // snapshot coherent: a frame the model skipped reports Infer: 0 instead of the previous frame's
    // number, which would make a static screen look like it was analysed.
    private var frameCaptureMs = 0
    private var framePackMs = 0
    private var frameInferMs = 0
    private var lastCaptureMs = 0
    private var lastPackMs = 0
    private var lastInferMs = 0
    private var lastPostMs = 0

    private var p50CaptureMs = 0
    private var p50PackMs = 0
    private var p50InferMs = 0
    private var p50PostMs = 0
    private var p90CaptureMs = 0
    private var p90PackMs = 0
    private var p90InferMs = 0
    private var p90PostMs = 0

    private var lastRefreshAt = 0L
    private var lastLogAt = 0L

    private val _flow = MutableStateFlow(Snapshot())

    /** The same values as [snapshot], pushed at most once per second so Compose can collect it. */
    val flow: StateFlow<Snapshot> = _flow.asStateFlow()

    /** Image -> Bitmap copy (ScreenFrameProcessor). One sample per frame. */
    @Synchronized
    fun capture(ms: Long) {
        frameCaptureMs = captureRing.add(ms)
    }

    /** Letterbox pack of all tiles (PreciseSpatialDetector). One sample per frame. */
    @Synchronized
    fun pack(ms: Long) {
        framePackMs = packRing.add(ms)
    }

    /** OrtSession.run total for the frame (all tiles). Absent on frames the model skipped. */
    @Synchronized
    fun infer(ms: Long) {
        frameInferMs = inferRing.add(ms)
    }

    /**
     * Collect + NMS + mask rules for the frame. This call closes the frame (frames are strictly
     * serialized on one lane) and runs the once-per-interval work: the percentiles and the log line.
     */
    @Synchronized
    fun post(ms: Long) {
        lastPostMs = postRing.add(ms)
        // Commit this frame's stages. A stage the frame did not record stays 0 (a skipped frame
        // has no inference), so the snapshot never shows a neighbour frame's number.
        lastCaptureMs = frameCaptureMs
        lastPackMs = framePackMs
        lastInferMs = frameInferMs
        frameCaptureMs = 0
        framePackMs = 0
        frameInferMs = 0

        val now = System.currentTimeMillis()
        if (lastLogAt == 0L) {
            // First closed frame: the interval starts here, so the first line is one full 10 s in.
            lastLogAt = now
            return
        }
        if (now - lastLogAt < LOG_INTERVAL_MS) return

        lastLogAt = now
        refreshLocked(now)
        // Reaching here means this frame closed the interval, so the interval had at least one
        // frame: a paused engine closes no frames at all and therefore never repeats old numbers.
        logLocked()
    }

    /** Last frame's split plus the p50/p90 of the recent frames; cheap enough for a composable read. */
    val snapshot: Snapshot
        get() = synchronized(this) {
            refreshLocked(System.currentTimeMillis())
            buildLocked()
        }

    /** Under the lock: percentiles at most once per second, and the UI flow with them. */
    private fun refreshLocked(now: Long) {
        if (now - lastRefreshAt < PERCENTILE_REFRESH_MS) return
        lastRefreshAt = now
        p50CaptureMs = captureRing.percentile50()
        p50PackMs = packRing.percentile50()
        p50InferMs = inferRing.percentile50()
        p50PostMs = postRing.percentile50()
        p90CaptureMs = captureRing.percentile90()
        p90PackMs = packRing.percentile90()
        p90InferMs = inferRing.percentile90()
        p90PostMs = postRing.percentile90()
        _flow.value = buildLocked()
    }

    /** One Snapshot object per call: only the UI read, the once-per-second refresh and the log use it. */
    private fun buildLocked(): Snapshot = Snapshot(
        captureMs = lastCaptureMs,
        packMs = lastPackMs,
        inferMs = lastInferMs,
        postMs = lastPostMs,
        p50CaptureMs = p50CaptureMs,
        p50PackMs = p50PackMs,
        p50InferMs = p50InferMs,
        p50PostMs = p50PostMs,
        p90CaptureMs = p90CaptureMs,
        p90PackMs = p90PackMs,
        p90InferMs = p90InferMs,
        p90PostMs = p90PostMs
    )

    private fun logLocked() {
        val s = buildLocked()
        // The frame lane must survive a logging failure (a dead writer or an unmocked Log in a
        // JVM test): the breakdown is diagnostics, never a reason to drop frames.
        runCatching {
            AppLogger.metric(
                "Breakdown",
                "Capture: ${s.captureMs}ms | Pack: ${s.packMs}ms | Infer: ${s.inferMs}ms | Post: ${s.postMs}ms " +
                        "(p90 C/P/I/Po: ${s.p90CaptureMs}/${s.p90PackMs}/${s.p90InferMs}/${s.p90PostMs} ms)"
            )
        }
    }

    /** Engine restart: the old frame's numbers mean nothing for the new session. */
    @Synchronized
    fun reset() {
        captureRing.clear()
        packRing.clear()
        inferRing.clear()
        postRing.clear()
        p50CaptureMs = 0
        p50PackMs = 0
        p50InferMs = 0
        p50PostMs = 0
        p90CaptureMs = 0
        p90PackMs = 0
        p90InferMs = 0
        p90PostMs = 0
        lastRefreshAt = 0L
        lastLogAt = 0L
        frameCaptureMs = 0
        framePackMs = 0
        frameInferMs = 0
        lastCaptureMs = 0
        lastPackMs = 0
        lastInferMs = 0
        lastPostMs = 0
        _flow.value = Snapshot()
    }
}
