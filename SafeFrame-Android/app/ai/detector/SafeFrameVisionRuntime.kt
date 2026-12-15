package com.childsafety.engine.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import com.childsafety.engine.BuildConfig
import com.childsafety.engine.nativebridge.SafeFrameNative
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/**
 * Process-wide ONNX Runtime state for the Tier 2 detector (2.8.0).
 *
 * Why it exists: MediaProjectionService is stopped and started again constantly (screen off/on,
 * capture consent, the parent pausing protection). Until 2.7.0 `PreciseSpatialDetector.close()`
 * closed the OrtSession, so every start re-read the model asset (12.1 MB FP32 since 2.11.0) and
 * re-ran graph optimization (ALL_OPT) on the inference lane: 0.5-1.5 s of CPU and heat at each
 * start, for a session that then runs for hours. The session is the most reused native object of
 * the app, so it now lives as long as the process (GEMINI.md §3A) and the detector only borrows it.
 *
 * 2.13.0: TWO lanes instead of one. A tall frame is analysed as two tiles; running the two
 * sessions at the same time finishes a tile pair in about the time of one run (measured on a
 * desktop CPU: two sessions x 2 intra-op threads 17 ms vs 31 ms sequential, GEMINI.md §3B).
 * A single session cannot do this — its intra-op thread pool serves concurrent Run calls
 * serially, so parallel tiles need parallel sessions. Each [Lane] owns its session, its
 * pinned input/output tensors and their direct buffers, and its own lock: the detector holds
 * the lock around a whole tile (pack + run + collect), so the two tiles of a frame never
 * touch one lane's buffers together and two detector instances (live capture and the Proof
 * Room) can never interleave on the same lane. The extra RAM is one more optimized session
 * (~a few tens of MB); the memoized thread count applies to both lanes.
 *
 * The shapes are fixed (1x3x320x320 in, 1x22x2100 out, GEMINI.md §3B). The detector writes the
 * packed tile straight into [Lane.inputBuffer] and reads the raw output straight from
 * [Lane.outputBuffer] (absolute `get(index)`), so the hot path neither allocates nor copies.
 *
 * 2.11.0: one model on every phone. Until 2.10.x a per-phone race picked between a quantized
 * file and the FP32 file, so the same screen could be scored differently on two phones. Now only
 * [MODEL_ASSET] ships and runs; the one choice left per phone is 1 vs 2 intra-op threads (per
 * lane), which changes speed and heat but never a score.
 *
 * 2.13.1: every path that creates or closes a lane's session ([ensureLoaded], [invalidate],
 * [releaseIfIdle], [shutdown]) first takes BOTH lane locks in a fixed order (lane 0, then lane 1,
 * then this object's monitor), with a bounded wait. 2.13.0 closed the sessions holding only the
 * monitor, so a Proof Room detector (a second instance sharing these lanes) could be mid-run on
 * a session being closed. A detector only ever holds one lane lock at a time, so the fixed order
 * cannot deadlock. The ONNX Runtime calls sit behind [SessionFactory] / [LaneSession] and the
 * memo behind [MemoStore], so the lane build, memo hit/miss, the pinned-output fallback and
 * invalidate/shutdown are unit-tested on the JVM (ModelRuntimeTest).
 */
object ModelRuntime {
    const val INPUT_SIZE = 320
    const val NUM_ANCHORS = 2100 // (320/8)^2 + (320/16)^2 + (320/32)^2
    const val NUM_CLASSES = 18
    const val NUM_CHANNELS = 4 + NUM_CLASSES
    const val PLANE = INPUT_SIZE * INPUT_SIZE

    /** 2.13.0: two lanes, one per tile of a two-tile frame (GEMINI.md §3B). */
    const val LANE_COUNT = 2

    // YOLO letterbox gray (114/255), written once per geometry change.
    private const val PAD_VALUE = 114f / 255f

    /**
     * 2.11.0: the only detector model (FP32, GEMINI.md §3A). Its SHA-256 is pinned at build time.
     * "SafeFrame Vision" is the NudeNet 320n model under the app's name; origin and license are in
     * assets/licenses/MODEL-NOTICE.txt.
     */
    const val MODEL_ASSET = "safeframe_vision_320.onnx"

    private const val WARMUP_RUNS = 3

    /**
     * One inference lane: its own session, tensors and direct buffers. [lock] guards pack + run +
     * collect for exactly one tile; the detector takes it around a whole tile.
     */
    class Lane internal constructor(val index: Int) {
        val inputBuffer: FloatBuffer = ByteBuffer.allocateDirect(3 * PLANE * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()

        /** Raw model output (4 box + 18 class planes x 2100 anchors), read via absolute `get`. */
        val outputBuffer: FloatBuffer = ByteBuffer.allocateDirect(NUM_CHANNELS * NUM_ANCHORS * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer()

        @Volatile internal var session: LaneSession? = null
        internal var usePinnedOutput = true

        /**
         * 2.13.1: which letterbox layout the gray padding of [inputBuffer] was written for (the
         * caller's geometry object), null = unknown. The lanes are shared by every detector
         * instance: in 2.13.0 a Proof Room photo with a different layout (or a warm-up pattern
         * after a reload) left its pixels in the live detector's padding, because the live
         * detector only knew about its OWN geometry changes. See [preparePadding].
         */
        internal var paddedFor: Any? = null

        /** The per-lane critical-section lock (pack + run + collect for one tile). */
        val lock = ReentrantLock()
    }

    val lanes = Array(LANE_COUNT) { Lane(it) }

    /** The lock guarding pack + run + collect on one lane (one tile of a frame). */
    fun laneLock(index: Int): ReentrantLock = lanes[index].lock

    /** Bounded wait for the lane locks on the create/close paths (a stuck native run must not hang them). */
    const val LOCK_TIMEOUT_MS = 2_000L

    @Volatile var activeAssetPath: String = ""
        private set

    /** Median warm-up latency of the model with the chosen thread count (ms), -1 until loaded. */
    @Volatile var warmupMs: Long = -1L
        private set

    /** Intra-op threads of each lane's session (1 or 2, measured once per phone and build). */
    @Volatile var intraOpThreads: Int = 2
        private set

    /** The ONNX Runtime binding (created on the first load); a test installs a fake one. */
    private var factory: SessionFactory? = null

    // Detectors currently holding the session; releaseIfIdle() only frees it when this is 0.
    private var borrows = 0

    fun isReady(): Boolean = lanes[0].session != null && lanes[1].session != null

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** The same digest over [model]'s remaining bytes; [model]'s position is left untouched. */
    fun sha256Hex(model: ByteBuffer): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(model.duplicate())
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * 3.4.0 (#4): the model the sessions were built from (a read-only map of the APK asset). Kept
     * referenced while any lane holds a session, so the mapping can never be unmapped by the GC
     * under the runtime; it is file-backed page cache, not Java heap.
     */
    private var modelBuffer: ByteBuffer? = null

    /** Marks that a detector is using the session (so [releaseIfIdle] leaves it alone). */
    @Synchronized
    fun borrow() {
        borrows++
    }

    /** The detector stopped: the session stays alive on purpose, the next start re-borrows it. */
    @Synchronized
    fun releaseBorrow() {
        if (borrows > 0) borrows--
    }

    /**
     * Frees the native sessions when no detector holds a borrow. Deliberately NOT called from the
     * service stop path: the whole point of this object is that the sessions outlive
     * MediaProjectionService restarts (GEMINI.md §3A). Only a caller that knows the process is
     * going away should use it (the tensors are cheap and stay until [shutdown]). Returns false
     * when a lane stayed busy longer than [LOCK_TIMEOUT_MS] (nothing was closed then).
     */
    fun releaseIfIdle(): Boolean = withAllLaneLocks(LOCK_TIMEOUT_MS) {
        synchronized(this) {
            if (borrows == 0) closeAllLanes()
        }
    }

    /**
     * Process teardown only: drops the sessions and the tensors. The OrtEnvironment is a process
     * singleton returned by [OrtEnvironment.getEnvironment] (shared with any other ORT user), so
     * it is only dereferenced here, never closed. Returns false (nothing closed) when a lane
     * stayed busy longer than [LOCK_TIMEOUT_MS].
     */
    fun shutdown(): Boolean = withAllLaneLocks(LOCK_TIMEOUT_MS) {
        synchronized(this) {
            closeAllLanes()
            try { factory?.close() } catch (_: Throwable) { }
            factory = null
            borrows = 0
        }
    }

    /**
     * Model integrity failure / self-heal: drops the sessions AND the memo, so the retry loader
     * reloads the same model from the asset and measures the thread count again instead of
     * trusting a memo taken before the failure. Outstanding borrows are dropped with
     * it: the session they referred to is gone, and a detector that still wants one re-borrows on
     * its next load.
     *
     * 2.13.1: takes both lane locks (fixed order, bounded by [timeoutMs]) before closing, so no
     * detector instance — the live one or the Proof Room's — can be mid-run on a session being
     * closed. Returns false, closing nothing, when a lane did not become free in time; the
     * caller tries again on its next failure.
     */
    fun invalidate(context: Context?, timeoutMs: Long = LOCK_TIMEOUT_MS): Boolean =
        invalidate(context?.let { PrefsMemoStore(it.applicationContext ?: it) }, timeoutMs)

    internal fun invalidate(memo: MemoStore?, timeoutMs: Long): Boolean = withAllLaneLocks(timeoutMs) {
        synchronized(this) {
            closeAllLanes()
            borrows = 0
            memo?.clear()
        }
    }

    /**
     * Loads [MODEL_ASSET] once per process into both lanes. With a valid memo the remembered
     * thread count is used and each lane makes one untimed warm-up run; without one 2 and 1
     * threads are measured on the same model (GEMINI.md §3A) and the faster is remembered.
     * Must be called off the main thread. 2.13.1: builds with both lane locks held, so no other
     * detector instance can run on a lane whose session and buffers are being (re)built.
     */
    fun ensureLoaded(context: Context): Boolean {
        if (isReady()) return true
        val appContext = context.applicationContext ?: context
        var loaded = false
        withAllLaneLocks(LOCK_TIMEOUT_MS) {
            synchronized(this) {
                if (isReady()) {
                    loaded = true
                    return@synchronized
                }
                val f = factory ?: OrtSessionFactory.create() ?: return@synchronized
                factory = f
                val model = readModel(context) ?: return@synchronized
                loaded = loadLocked(model, f, PrefsMemoStore(appContext), memoKey())
            }
        }
        return loaded
    }

    /**
     * Test entry point (ModelRuntimeTest): the same load as [ensureLoaded] with a fake ORT
     * binding and memo store, under the same locks.
     */
    internal fun loadWith(model: ByteBuffer, f: SessionFactory, memo: MemoStore, key: String): Boolean {
        var loaded = false
        withAllLaneLocks(LOCK_TIMEOUT_MS) {
            synchronized(this) {
                if (isReady()) {
                    loaded = true
                    return@synchronized
                }
                factory = f
                loaded = loadLocked(model, f, memo, key)
            }
        }
        return loaded
    }

    /** Caller holds both lane locks and the monitor. */
    private fun loadLocked(model: ByteBuffer, f: SessionFactory, memoStore: MemoStore, key: String): Boolean {
        lanes.forEach {
            fillWarmupPattern(it.inputBuffer)
            it.paddedFor = null // the warm-up pattern overwrote every detector's padding
        }
        val memo = try { memoStore.read(key) } catch (t: Throwable) { null }
        if (memo != null) {
            if (buildLanes(f, model, memo.threads)) {
                adoptState(memo.threads, memo.warmupMs, model)
                return true
            }
            // The remembered setup can no longer run (damaged file, OS/driver change): forget it
            // and measure again, so the memo can never pin a broken session.
            closeAllLanes()
            try { memoStore.clear() } catch (_: Throwable) { }
        }
        return measureAndBuild(f, memoStore, key, model)
    }

    /**
     * Takes lane 0's lock, then lane 1's (the one fixed order), each within what is left of
     * [timeoutMs], runs [block] and releases them. Returns false without running [block] when a
     * lane did not become free in time.
     */
    private inline fun withAllLaneLocks(timeoutMs: Long, block: () -> Unit): Boolean {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        var held = 0
        try {
            while (held < LANE_COUNT) {
                val left = (deadline - System.nanoTime()).coerceAtLeast(0L)
                val got = try {
                    lanes[held].lock.tryLock(left, TimeUnit.NANOSECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    false
                }
                if (!got) return false
                held++
            }
            block()
            return true
        } finally {
            for (i in held - 1 downTo 0) lanes[i].lock.unlock()
        }
    }

    /**
     * Runs lane [index]'s session. On success the raw output is in [Lane.outputBuffer]
     * (pinned-output path, no copy at all) or was copied there from the result tensor (copy
     * path). Returns false when the session is gone or the run threw. Reentrant with the lane
     * lock: the detector holds [laneLock] around the whole tile and calls this inside it.
     */
    fun runLane(index: Int): Boolean {
        val lane = lanes[index]
        lane.lock.lock()
        try {
            val s = lane.session ?: return false
            return try {
                runOn(lane, s)
                true
            } catch (t: Throwable) {
                false
            }
        } finally {
            lane.lock.unlock()
        }
    }

    /** Writes the letterbox gray into lane [index]'s whole input buffer. */
    fun resetPadding(index: Int) {
        val buf = lanes[index].inputBuffer
        if (SafeFrameNative.enabled && SafeFrameNative.nativeFillPadding(buf, INPUT_SIZE)) return
        val n = 3 * PLANE
        for (i in 0 until n) buf.put(i, PAD_VALUE)
    }

    /**
     * 2.13.1: makes lane [index]'s padding right for [layout] (the caller's letterbox geometry
     * object): rewrites the gray only when the lane was last padded for a different layout — by
     * this detector, by another detector instance, or by the warm-up pattern of a reload. The
     * caller must hold [laneLock]. Returns true when the padding was rewritten.
     */
    fun preparePadding(index: Int, layout: Any): Boolean {
        val lane = lanes[index]
        if (lane.paddedFor === layout) return false
        resetPadding(index)
        lane.paddedFor = layout
        return true
    }

    // ---------------------------------------------------------------- loading

    /**
     * Measures the one model with 2 and with 1 intra-op threads and keeps the faster (GEMINI.md
     * §3A). A 320x320 graph is often as fast on one core, and leaving the second core asleep is
     * what keeps the phone cool. Measurement sessions are bound to lane 0's tensors (not yet in
     * use); the winning session is adopted as lane 0 as-is, lane 1 is built with the same options.
     */
    private fun measureAndBuild(f: SessionFactory, memoStore: MemoStore, key: String, model: ByteBuffer): Boolean {
        val probe = lanes[0]
        var best: LaneSession? = null
        var bestThreads = 2
        var bestMs = Long.MAX_VALUE

        val two = f.create(model, 2, probe)
        if (two != null) {
            probe.usePinnedOutput = true
            val ms = warmUp(probe, two, timed = true)
            if (ms >= 0) {
                best = two; bestMs = ms
            } else {
                closeQuietly(two)
            }
        }
        val bestPinned = probe.usePinnedOutput
        val one = f.create(model, 1, probe)
        if (one != null) {
            probe.usePinnedOutput = true
            val ms = warmUp(probe, one, timed = true)
            if (ms >= 0 && ms < bestMs) {
                closeQuietly(best)
                best = one; bestThreads = 1; bestMs = ms
            } else {
                closeQuietly(one)
                probe.usePinnedOutput = bestPinned
            }
        }

        val winner = best ?: return false
        // Lane 0 keeps the measured winner (already bound and warmed); lane 1 joins it.
        probe.session = winner
        if (!buildLane(f, model, bestThreads, lanes[1])) {
            closeAllLanes()
            return false
        }
        adoptState(bestThreads, bestMs, model)
        try { memoStore.write(key, Memo(bestThreads, bestMs)) } catch (_: Throwable) { }
        return true
    }

    /** Builds both lanes with the remembered thread count (memo hit; each lane warms once). */
    private fun buildLanes(f: SessionFactory, model: ByteBuffer, threads: Int): Boolean {
        if (!buildLane(f, model, threads, lanes[0])) return false
        if (!buildLane(f, model, threads, lanes[1])) {
            closeAllLanes()
            return false
        }
        return true
    }

    private fun buildLane(f: SessionFactory, model: ByteBuffer, threads: Int, lane: Lane): Boolean {
        val s = f.create(model, threads, lane) ?: return false
        lane.usePinnedOutput = true
        lane.session = s
        if (warmUp(lane, s, timed = false) < 0) {
            closeQuietly(s)
            lane.session = null
            return false
        }
        return true
    }

    /**
     * 3.4.0 (#4): [MODEL_ASSET] as a read-only memory map of the APK entry.
     *
     * The .onnx file is stored uncompressed (`noCompress += "onnx"` in app/build.gradle.kts), so
     * `openFd` gives its offset and length inside the APK and the 12 MB FP32 file is mapped, not
     * copied onto the Java heap: onnxruntime-android 1.23 takes a direct `ByteBuffer`
     * (`createSession(ByteBuffer)`; 1.17 only had `byte[]`). The SHA-256 pin is checked on the
     * mapped bytes ([OrtSessionFactory.create]) exactly as on the array before. The mapping stays
     * valid after the channel is closed.
     *
     * Fallback (a compressed asset in some future build, a vendor AssetManager quirk): the bytes
     * are read and copied into a direct buffer, because the native call reads the buffer's address.
     */
    private fun readModel(context: Context): ByteBuffer? {
        try {
            context.assets.openFd(MODEL_ASSET).use { afd ->
                val length = afd.length
                if (length <= 0L || length > Int.MAX_VALUE) throw IllegalStateException("bad asset length")
                afd.createInputStream().use { stream ->
                    return stream.channel.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, length)
                }
            }
        } catch (t: Throwable) {
            return try {
                val bytes = context.assets.open(MODEL_ASSET).use { it.readBytes() }
                ByteBuffer.allocateDirect(bytes.size).put(bytes).also { it.flip() }
            } catch (t2: Throwable) {
                null
            }
        }
    }

    private fun adoptState(threads: Int, ms: Long, model: ByteBuffer) {
        modelBuffer = model
        activeAssetPath = MODEL_ASSET
        intraOpThreads = threads
        warmupMs = ms
    }

    /**
     * Returns the median warm-up latency in ms, or -1 if the session cannot run. Timed runs are
     * only made while measuring the thread count; on a memo hit one untimed run is enough
     * (graph/arena init).
     */
    private fun warmUp(lane: Lane, session: LaneSession, timed: Boolean): Long {
        return try {
            runOn(lane, session) // first run: graph/arena initialization, never timed
            if (!timed) return 0L
            val samples = LongArray(WARMUP_RUNS)
            for (i in 0 until WARMUP_RUNS) {
                val t0 = System.nanoTime()
                runOn(lane, session)
                samples[i] = (System.nanoTime() - t0) / 1_000_000
            }
            samples.sort()
            samples[WARMUP_RUNS / 2]
        } catch (t: Throwable) {
            -1L
        }
    }

    /**
     * One run of [session] writing into [lane]'s output buffer: the pinned path (the session
     * writes straight into the buffer) until it fails once, then the copy path for good.
     */
    private fun runOn(lane: Lane, session: LaneSession) {
        if (lane.usePinnedOutput) {
            try {
                session.runPinned()
                return
            } catch (t: Throwable) {
                // Some EP/model combinations reject pre-bound outputs: use the copy path from now on.
                lane.usePinnedOutput = false
            }
        }
        session.runCopy(lane.outputBuffer)
    }

    /**
     * Copy path only (pinned outputs rejected): one bulk copy from the result tensor into the
     * lane's output buffer, so the detector reads the same place either way.
     */
    internal fun copyOutputToBuffer(fb: FloatBuffer, outputBuffer: FloatBuffer) {
        fb.rewind()
        if (fb.remaining() > outputBuffer.capacity()) fb.limit(outputBuffer.capacity())
        outputBuffer.clear()
        outputBuffer.put(fb)
        outputBuffer.rewind()
    }

    /**
     * Warm-up input with real-ish content instead of uniform gray: a gradient plus a few boxes, so
     * the EP's conv/pool kernels run on varying values (constant input lets some paths take a
     * degenerate branch) and the first real frame is not the first non-uniform tensor. Absolute
     * puts, no allocation, written once per load.
     */
    private fun fillWarmupPattern(buf: FloatBuffer) {
        for (y in 0 until INPUT_SIZE) {
            val row = y * INPUT_SIZE
            val gy = 0.70f * y / (INPUT_SIZE - 1)
            for (x in 0 until INPUT_SIZE) {
                // Kept inside [0..1] like a real normalized frame; the blue channel lags, so the
                // three planes differ as they do on a screenshot.
                val v = 0.15f + gy + 0.15f * x / (INPUT_SIZE - 1)
                val i = row + x
                buf.put(i, v)
                buf.put(PLANE + i, v * 0.8f)
                buf.put(2 * PLANE + i, v * 0.65f)
            }
        }
        fillRect(buf, 32, 32, 160, 200, 0.08f, 0.09f, 0.12f) // dark "screen" block
        fillRect(buf, 176, 40, 288, 168, 0.86f, 0.68f, 0.58f) // skin-ish patch
        fillRect(buf, 60, 216, 140, 292, 0.95f, 0.95f, 0.95f) // high-contrast small box
    }

    private fun fillRect(buf: FloatBuffer, x0: Int, y0: Int, x1: Int, y1: Int, r: Float, g: Float, b: Float) {
        for (y in y0 until y1) {
            val row = y * INPUT_SIZE
            for (x in x0 until x1) {
                val i = row + x
                buf.put(i, r)
                buf.put(PLANE + i, g)
                buf.put(2 * PLANE + i, b)
            }
        }
    }

    /** Closes both lanes' sessions (the tensors stay until [shutdown], as before). */
    private fun closeAllLanes() {
        lanes.forEach { lane ->
            try { lane.session?.close() } catch (_: Throwable) { }
            lane.session = null
            lane.usePinnedOutput = true
        }
        modelBuffer = null
        activeAssetPath = ""
        warmupMs = -1L
    }

    private fun closeQuietly(session: LaneSession?) {
        try { session?.close() } catch (_: Throwable) { }
    }

    // ---------------------------------------------------------------- memo

    /**
     * Identifies the hardware + build + model bytes the thread count was measured on. A new APK
     * (versionCode) or a changed model file (SHA) invalidates the memo by itself; Build.MODEL
     * covers a phone whose big.LITTLE layout differs.
     */
    private fun memoKey(): String =
        Build.MODEL + "|" + BuildConfig.VERSION_CODE + "|" + BuildConfig.MODEL_SHA256 +
            // 3.4.0 (#5): an XNNPACK test build measures its own thread count.
            (if (BuildConfig.XNNPACK) "|xnnpack" else "")
}

/** The remembered thread count and its warm-up latency. */
internal class Memo(val threads: Int, val warmupMs: Long)

/** Where the memo lives (SharedPreferences on a phone, a map in ModelRuntimeTest). */
internal interface MemoStore {
    /** The memo stored under [key], or null when there is none or it was taken for another key. */
    fun read(key: String): Memo?
    fun write(key: String, memo: Memo)
    fun clear()
}

/**
 * One model session bound to one lane's input and output buffers (2.13.1 seam: the ORT objects
 * stay in [OrtSessionFactory], ModelRuntime only sees this).
 */
internal interface LaneSession : AutoCloseable {
    /** Runs with the output pre-bound to the lane's output buffer; throws when that is rejected. */
    fun runPinned()

    /** Runs and copies the raw output into [output] ([ModelRuntime.copyOutputToBuffer]). */
    fun runCopy(output: FloatBuffer)

    override fun close()
}

/** Builds [LaneSession]s; the ORT one also owns the per-lane tensors until [close]. */
internal interface SessionFactory : AutoCloseable {
    /**
     * A session of [model] (its remaining bytes; its position is not moved) with [threads]
     * intra-op threads, bound to [lane]'s buffers, or null when the bytes fail the SHA-256 pin or
     * the session cannot be built.
     */
    fun create(model: ByteBuffer, threads: Int, lane: ModelRuntime.Lane): LaneSession?

    override fun close()
}

private class PrefsMemoStore(private val context: Context) : MemoStore {
    private fun prefs(): SharedPreferences? =
        try {
            context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        } catch (t: Throwable) {
            null
        }

    override fun read(key: String): Memo? {
        val p = prefs() ?: return null
        return try {
            if (p.getString(KEY_MEMO_KEY, null) != key) return null
            if (!p.contains(KEY_MEMO_THREADS)) return null
            Memo(
                threads = p.getInt(KEY_MEMO_THREADS, 2).coerceIn(1, 2),
                warmupMs = p.getLong(KEY_MEMO_WARMUP_MS, -1L)
            )
        } catch (t: Throwable) {
            null
        }
    }

    override fun write(key: String, memo: Memo) {
        val p = prefs() ?: return
        try {
            // clear() first: drops the pre-2.11.0 keys (the asset path and the model choice).
            p.edit()
                .clear()
                .putString(KEY_MEMO_KEY, key)
                .putInt(KEY_MEMO_THREADS, memo.threads)
                .putLong(KEY_MEMO_WARMUP_MS, memo.warmupMs)
                .apply()
        } catch (t: Throwable) {
        }
    }

    override fun clear() {
        val p = prefs() ?: return
        try {
            p.edit().clear().apply()
        } catch (t: Throwable) {
        }
    }

    private companion object {
        // Remembered thread count (2.8.0, one model from 2.11.0). Keyed by Build.MODEL +
        // versionCode + the model SHA-256, so a new build or a changed model file invalidates it.
        const val PREF_NAME = "sf_model_runtime"
        const val KEY_MEMO_KEY = "memo_key"
        const val KEY_MEMO_THREADS = "memo_threads"
        const val KEY_MEMO_WARMUP_MS = "memo_warmup_ms"
    }
}

/**
 * The ONNX Runtime binding: session options (GEMINI.md §3A), the SHA-256 pin, and one input +
 * one output tensor per lane, wrapped once around the lane's direct buffers.
 */
private class OrtSessionFactory private constructor(private val env: OrtEnvironment) : SessionFactory {
    private val inputTensors = arrayOfNulls<OnnxTensor>(ModelRuntime.LANE_COUNT)
    private val outputTensors = arrayOfNulls<OnnxTensor>(ModelRuntime.LANE_COUNT)

    companion object {
        fun create(): OrtSessionFactory? = try {
            OrtSessionFactory(OrtEnvironment.getEnvironment())
        } catch (t: Throwable) {
            null
        }
    }

    private fun tensorsFor(lane: ModelRuntime.Lane): Pair<OnnxTensor, OnnxTensor>? {
        val i = lane.index
        if (inputTensors[i] == null) {
            try {
                inputTensors[i] = OnnxTensor.createTensor(
                    env, lane.inputBuffer,
                    longArrayOf(1, 3, ModelRuntime.INPUT_SIZE.toLong(), ModelRuntime.INPUT_SIZE.toLong())
                )
                outputTensors[i] = OnnxTensor.createTensor(
                    env, lane.outputBuffer,
                    longArrayOf(1, ModelRuntime.NUM_CHANNELS.toLong(), ModelRuntime.NUM_ANCHORS.toLong())
                )
            } catch (t: Throwable) {
                closeLaneTensors(i)
                return null
            }
        }
        val input = inputTensors[i] ?: return null
        val output = outputTensors[i] ?: return null
        return input to output
    }

    override fun create(model: ByteBuffer, threads: Int, lane: ModelRuntime.Lane): LaneSession? {
        // Pinned at build time (app/build.gradle.kts fails the build when the model is missing),
        // so the pin is never empty in a real APK; a mismatch refuses the session.
        val expected = BuildConfig.MODEL_SHA256
        if (expected.isEmpty() || ModelRuntime.sha256Hex(model) != expected) return null
        val (input, output) = tensorsFor(lane) ?: return null
        val options = try {
            OrtSessionOptions.build(threads, BuildConfig.XNNPACK)
        } catch (t: Throwable) {
            return null
        }
        return try {
            // A duplicate per session: ORT reads position..limit, the shared buffer never moves.
            val session = env.createSession(model.duplicate(), options)
            OrtLaneSession(
                session,
                mapOf(session.inputNames.first() to input),
                mapOf(session.outputNames.first() to output)
            )
        } catch (t: Throwable) {
            null
        } finally {
            // The native session copies the options, so the handle can go at once (no leak per load).
            try { options.close() } catch (_: Throwable) { }
        }
    }

    private fun closeLaneTensors(i: Int) {
        try { inputTensors[i]?.close() } catch (_: Throwable) { }
        try { outputTensors[i]?.close() } catch (_: Throwable) { }
        inputTensors[i] = null
        outputTensors[i] = null
    }

    override fun close() {
        for (i in 0 until ModelRuntime.LANE_COUNT) closeLaneTensors(i)
    }
}

private class OrtLaneSession(
    private val session: OrtSession,
    private val inputs: Map<String, OnnxTensor>,
    private val pinnedOutputs: Map<String, OnnxTensor>
) : LaneSession {
    override fun runPinned() {
        session.run(inputs, pinnedOutputs).close()
    }

    override fun runCopy(output: FloatBuffer) {
        session.run(inputs).use { results ->
            ModelRuntime.copyOutputToBuffer((results[0] as OnnxTensor).floatBuffer, output)
        }
    }

    override fun close() {
        session.close()
    }
}

/**
 * The app's ONNX Runtime session options (GEMINI.md §3A), in one place so the on-device EP
 * benchmark (androidTest `OrtEpBenchTest`) builds exactly the sessions the app runs. The caller
 * closes the returned options after `createSession` (the native session copies them).
 *
 * Execution providers: NNAPI stays OFF (deprecated from Android 15, silently falls back to CPU
 * after a long partition). XNNPACK is OFF unless the build says otherwise ([BuildConfig.XNNPACK],
 * `-Pxnnpack=true`, test builds only, 3.4.0 #5): it has not been measured on the owner's phones and
 * a wrong EP is worse than none. XNNPACK has its own thread pool, separate from ORT's intra-op pool,
 * so its `intra_op_num_threads` is set to the same measured count (1 or 2); with SEQUENTIAL
 * execution the two pools never run at once, so a lane still keeps at most that many threads busy.
 * The try/catch stays for the devices where adding the EP throws.
 */
internal object OrtSessionOptions {
    private const val INPUT_DIM = ModelRuntime.INPUT_SIZE.toLong()
    private const val ENABLE_NNAPI = false

    fun build(threads: Int, xnnpack: Boolean): OrtSession.SessionOptions {
        val options = OrtSession.SessionOptions()
        try {
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            options.setMemoryPatternOptimization(true)
            options.setCPUArenaAllocator(true)
            // One inference lane per session: the detector runs one tile per lane at a time, and
            // letting ORT split a single graph over threads only adds sync overhead at 320x320.
            try {
                options.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
            } catch (_: Exception) {
            }
            // ORT worker threads otherwise spin-wait for the next run between our frames. At a
            // 200 ms frame interval (GEMINI.md §3C) that is a whole core burning power for nothing,
            // the biggest hidden thermal cost of the app. Let them sleep instead.
            try {
                options.addConfigEntry("session.intra_op.allow_spinning", "0")
            } catch (_: Exception) {
            }
            if (ENABLE_NNAPI) {
                try { options.addNnapi() } catch (_: Exception) { }
            }
            if (xnnpack) {
                try {
                    options.addXnnpack(mapOf("intra_op_num_threads" to threads.toString()))
                } catch (_: Exception) {
                }
            }
            // The model file declares batch/height/width as free dimensions (an Ultralytics dynamic
            // export), so the optimizer cannot fold the anchor-grid subgraph (Shape, Range, Expand,
            // ... about 30 small nodes) and recomputes it on every run. The app only ever feeds
            // 1x3x320x320 (GEMINI.md §3B): pinning the dimensions in the session folds them once.
            // Same file, same SHA-256, same threads; outputs bit-identical, the optimized graph has
            // 175 nodes instead of 258. On a PC the time saved is within noise (-2..+1 %,
            // tools/eval/onnx_benchmark.py); the phone's gain is read from the PerfMetrics latency. A
            // runtime without the option simply keeps the old graph.
            try {
                options.setSymbolicDimensionValue("batch", 1)
                options.setSymbolicDimensionValue("height", INPUT_DIM)
                options.setSymbolicDimensionValue("width", INPUT_DIM)
            } catch (_: Throwable) {
            }
            // 2 performance cores by default: 4+ threads cause core thrashing and thermal buildup.
            options.setIntraOpNumThreads(threads)
            options.setInterOpNumThreads(1)
        } catch (t: Throwable) {
            try { options.close() } catch (_: Throwable) { }
            throw t
        }
        return options
    }
}
