package com.childsafety.engine.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import com.childsafety.engine.BuildConfig
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.security.MessageDigest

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

    /** 2.11.0: the only detector model (FP32, GEMINI.md §3A). Its SHA-256 is pinned at build time. */
    const val MODEL_ASSET = "models/nudenet_320n.onnx"

    private const val WARMUP_RUNS = 3

    /**
     * Execution providers. Both are OFF: neither has been measured on the owner's phones with this
     * graph yet, and a wrong EP is worse than none (NNAPI silently falls back to CPU after a long
     * partition, XNNPACK re-orders the CPU kernels). Re-measure on-device (detection log, GEMINI.md
     * §3A) before turning either on; the try/catch stays for the devices where it throws.
     */
    private const val ENABLE_NNAPI = false
    private const val ENABLE_XNNPACK = false

    // Remembered thread count (2.8.0, one model from 2.11.0). Keyed by Build.MODEL + versionCode +
    // the model SHA-256, so a new build or a changed model file invalidates it by itself.
    private const val PREF_NAME = "sf_model_runtime"
    private const val KEY_MEMO_KEY = "memo_key"
    private const val KEY_MEMO_THREADS = "memo_threads"
    private const val KEY_MEMO_WARMUP_MS = "memo_warmup_ms"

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

        internal var session: OrtSession? = null
        internal var inputTensor: OnnxTensor? = null
        internal var outputTensor: OnnxTensor? = null
        internal var inputs: Map<String, OnnxTensor> = emptyMap()
        internal var pinnedOutputs: Map<String, OnnxTensor> = emptyMap()
        internal var usePinnedOutput = true

        /** The per-lane critical-section lock (pack + run + collect for one tile). */
        val lock = Any()
    }

    val lanes = Array(LANE_COUNT) { Lane(it) }

    /** The lock guarding pack + run + collect on one lane (one tile of a frame). */
    fun laneLock(index: Int): Any = lanes[index].lock

    @Volatile var activeAssetPath: String = ""
        private set

    /** Median warm-up latency of the model with the chosen thread count (ms), -1 until loaded. */
    @Volatile var warmupMs: Long = -1L
        private set

    /** Intra-op threads of each lane's session (1 or 2, measured once per phone and build). */
    @Volatile var intraOpThreads: Int = 2
        private set

    private var env: OrtEnvironment? = null

    // Detectors currently holding the session; releaseIfIdle() only frees it when this is 0.
    private var borrows = 0

    fun isReady(): Boolean = lanes[0].session != null && lanes[1].session != null

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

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
     * going away should use it (the tensors are cheap and stay until [shutdown]).
     */
    @Synchronized
    fun releaseIfIdle() {
        if (borrows > 0) return
        closeAllLanes()
    }

    /**
     * Process teardown only: drops the sessions and the tensors. The OrtEnvironment is a process
     * singleton returned by [OrtEnvironment.getEnvironment] (shared with any other ORT user), so
     * it is only dereferenced here, never closed.
     */
    @Synchronized
    fun shutdown() {
        closeAllLanes()
        closeTensors()
        env = null
        borrows = 0
    }

    /**
     * Model integrity failure / self-heal: drops the sessions AND the memo, so the retry loader
     * reloads the same model from the asset and measures the thread count again instead of
     * trusting a memo taken before the failure. Outstanding borrows are dropped with
     * it: the session they referred to is gone, and a detector that still wants one re-borrows on
     * its next load. The caller must have joined every lane task first (no run mid-flight).
     */
    @Synchronized
    fun invalidate(context: Context?) {
        closeAllLanes()
        borrows = 0
        if (context != null) clearMemo(context.applicationContext ?: context)
    }

    /**
     * Loads [MODEL_ASSET] once per process into both lanes. With a valid memo the remembered
     * thread count is used and each lane makes one untimed warm-up run; without one 2 and 1
     * threads are measured on the same model (GEMINI.md §3A) and the faster is remembered.
     * Must be called off the main thread.
     */
    @Synchronized
    fun ensureLoaded(context: Context): Boolean {
        if (isReady()) return true
        val appContext = context.applicationContext ?: context
        val environment = env ?: try {
            OrtEnvironment.getEnvironment()
        } catch (t: Throwable) {
            return false
        }
        env = environment
        if (!ensureTensors(environment)) return false
        lanes.forEach { fillWarmupPattern(it.inputBuffer) }

        val bytes = readModelBytes(context) ?: return false
        val memo = readMemo(appContext, memoKey())
        if (memo != null) {
            if (buildLanes(environment, bytes, memo.threads)) {
                adoptState(memo.threads, memo.warmupMs)
                return true
            }
            // The remembered setup can no longer run (damaged file, OS/driver change): forget it
            // and measure again, so the memo can never pin a broken session.
            closeAllLanes()
            clearMemo(appContext)
        }
        return measureAndBuild(appContext, environment, bytes)
    }

    /**
     * Runs lane [index]'s session. On success the raw output is in [Lane.outputBuffer]
     * (pinned-output path, no copy at all) or was copied there from the result tensor (copy
     * path). Returns false when the session is gone or the run threw. Reentrant with the lane
     * lock: the detector holds [laneLock] around the whole tile and calls this inside it.
     */
    fun runLane(index: Int): Boolean {
        val lane = lanes[index]
        synchronized(lane.lock) {
            val s = lane.session ?: return false
            return try {
                runOn(lane, s)
                true
            } catch (t: Throwable) {
                false
            }
        }
    }

    /** Writes the letterbox gray into lane [index]'s whole input buffer (once per geometry change). */
    fun resetPadding(index: Int) {
        val buf = lanes[index].inputBuffer
        val n = 3 * PLANE
        for (i in 0 until n) buf.put(i, PAD_VALUE)
    }

    // ---------------------------------------------------------------- loading

    /**
     * Measures the one model with 2 and with 1 intra-op threads and keeps the faster (GEMINI.md
     * §3A). A 320x320 graph is often as fast on one core, and leaving the second core asleep is
     * what keeps the phone cool. Measurement sessions are bound to lane 0's tensors (not yet in
     * use); the winning session is adopted as lane 0 as-is, lane 1 is built with the same options.
     */
    private fun measureAndBuild(context: Context, env: OrtEnvironment, bytes: ByteArray): Boolean {
        val probe = lanes[0]
        var best: OrtSession? = null
        var bestThreads = 2
        var bestMs = Long.MAX_VALUE

        val two = createSession(env, bytes, 2)
        if (two != null) {
            bindTo(probe, two)
            val ms = warmUp(probe, two, timed = true)
            if (ms >= 0) {
                best = two; bestMs = ms
            } else {
                closeQuietly(two)
            }
        }
        val one = createSession(env, bytes, 1)
        if (one != null) {
            bindTo(probe, one)
            val ms = warmUp(probe, one, timed = true)
            if (ms >= 0 && ms < bestMs) {
                closeQuietly(best)
                best = one; bestThreads = 1; bestMs = ms
            } else {
                closeQuietly(one)
            }
        }

        val winner = best ?: return false
        // Lane 0 keeps the measured winner (already bound and warmed); lane 1 joins it.
        probe.session = winner
        if (!buildLane(env, bytes, bestThreads, lanes[1])) {
            closeAllLanes()
            return false
        }
        adoptState(bestThreads, bestMs)
        writeMemo(context, memoKey(), bestThreads, bestMs)
        return true
    }

    /** Builds both lanes with the remembered thread count (memo hit; each lane warms once). */
    private fun buildLanes(env: OrtEnvironment, bytes: ByteArray, threads: Int): Boolean {
        if (!buildLane(env, bytes, threads, lanes[0])) return false
        if (!buildLane(env, bytes, threads, lanes[1])) {
            closeAllLanes()
            return false
        }
        return true
    }

    private fun buildLane(env: OrtEnvironment, bytes: ByteArray, threads: Int, lane: Lane): Boolean {
        val s = createSession(env, bytes, threads) ?: return false
        bindTo(lane, s)
        lane.session = s
        if (warmUp(lane, s, timed = false) < 0) {
            closeQuietly(s)
            lane.session = null
            return false
        }
        return true
    }

    private fun createSession(env: OrtEnvironment, bytes: ByteArray, intraOpThreads: Int): OrtSession? {
        val options = OrtSession.SessionOptions()
        return try {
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
            if (ENABLE_XNNPACK) {
                try { options.addXnnpack(emptyMap()) } catch (_: Exception) { }
            }
            // 2 performance cores by default: 4+ threads cause core thrashing and thermal buildup.
            options.setIntraOpNumThreads(intraOpThreads)
            options.setInterOpNumThreads(1)

            // Pinned at build time (app/build.gradle.kts fails the build when the model is missing),
            // so the pin is never empty in a real APK; a mismatch refuses the session.
            val expected = BuildConfig.MODEL_SHA256
            if (expected.isEmpty() || sha256Hex(bytes) != expected) return null
            env.createSession(bytes, options)
        } catch (t: Throwable) {
            null
        } finally {
            // The native session copies the options, so the handle can go at once (no leak per load).
            try { options.close() } catch (_: Throwable) { }
        }
    }

    /**
     * Reads [MODEL_ASSET] into one exactly-sized byte array.
     *
     * The .onnx file is stored uncompressed (`noCompress += "onnx"` in app/build.gradle.kts), so
     * `openFd` gives the exact length: one allocation instead of `readBytes()`'s growing buffer
     * (which copies the 12 MB FP32 file several times on the way). A memory map would avoid the
     * heap copy entirely, but onnxruntime-android 1.17 only offers `createSession(byte[])` and
     * `createSession(path)` — there is no `createSession(ByteBuffer)` overload to hand a mapped
     * buffer to, so the copy stays (once per process thanks to the session cache above).
     */
    private fun readModelBytes(context: Context): ByteArray? {
        try {
            context.assets.openFd(MODEL_ASSET).use { afd ->
                val length = afd.length
                if (length <= 0L || length > Int.MAX_VALUE) throw IllegalStateException("bad asset length")
                val bytes = ByteArray(length.toInt())
                afd.createInputStream().use { stream ->
                    var off = 0
                    while (off < bytes.size) {
                        val n = stream.read(bytes, off, bytes.size - off)
                        if (n <= 0) break
                        off += n
                    }
                    if (off != bytes.size) throw IllegalStateException("short read")
                }
                return bytes
            }
        } catch (t: Throwable) {
            // Compressed asset in some future build, or a vendor AssetManager quirk.
            return try {
                context.assets.open(MODEL_ASSET).use { it.readBytes() }
            } catch (t2: Throwable) {
                null
            }
        }
    }

    private fun ensureTensors(env: OrtEnvironment): Boolean {
        if (lanes[0].inputTensor != null) return true
        return try {
            lanes.forEach { lane ->
                lane.inputTensor = OnnxTensor.createTensor(
                    env, lane.inputBuffer, longArrayOf(1, 3, INPUT_SIZE.toLong(), INPUT_SIZE.toLong())
                )
                lane.outputTensor = OnnxTensor.createTensor(
                    env, lane.outputBuffer, longArrayOf(1, NUM_CHANNELS.toLong(), NUM_ANCHORS.toLong())
                )
            }
            true
        } catch (t: Throwable) {
            closeTensors()
            false
        }
    }

    /** Binds [session] to [lane]'s fixed input/output tensors. */
    private fun bindTo(lane: Lane, session: OrtSession) {
        lane.inputs = mapOf(session.inputNames.first() to lane.inputTensor!!)
        lane.pinnedOutputs = lane.outputTensor?.let { mapOf(session.outputNames.first() to it) } ?: emptyMap()
        lane.usePinnedOutput = true
    }

    private fun adoptState(threads: Int, ms: Long) {
        activeAssetPath = MODEL_ASSET
        intraOpThreads = threads
        warmupMs = ms
    }

    /**
     * Returns the median warm-up latency in ms, or -1 if the session cannot run. Timed runs are
     * only made while measuring the thread count; on a memo hit one untimed run is enough
     * (graph/arena init).
     */
    private fun warmUp(lane: Lane, session: OrtSession, timed: Boolean): Long {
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

    /** One run of [session] writing into [lane]'s output buffer (pinned path, or copy path). */
    private fun runOn(lane: Lane, session: OrtSession) {
        if (lane.usePinnedOutput && lane.pinnedOutputs.isNotEmpty()) {
            try {
                session.run(lane.inputs, lane.pinnedOutputs).close()
                return
            } catch (t: Throwable) {
                // Some EP/model combinations reject pre-bound outputs: use the copy path from now on.
                lane.usePinnedOutput = false
            }
        }
        session.run(lane.inputs).use { results ->
            copyOutputToBuffer((results[0] as OnnxTensor).floatBuffer, lane.outputBuffer)
        }
    }

    /**
     * Copy path only (pinned outputs rejected): one bulk copy from the result tensor into the
     * lane's output buffer, so the detector reads the same place either way.
     */
    private fun copyOutputToBuffer(fb: FloatBuffer, outputBuffer: FloatBuffer) {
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
            lane.inputs = emptyMap()
            lane.pinnedOutputs = emptyMap()
            lane.usePinnedOutput = true
        }
        activeAssetPath = ""
        warmupMs = -1L
    }

    private fun closeTensors() {
        lanes.forEach { lane ->
            try { lane.inputTensor?.close() } catch (_: Throwable) { }
            try { lane.outputTensor?.close() } catch (_: Throwable) { }
            lane.inputTensor = null
            lane.outputTensor = null
        }
    }

    private fun closeQuietly(session: OrtSession?) {
        try { session?.close() } catch (_: Throwable) { }
    }

    // ---------------------------------------------------------------- memo

    private class Memo(val threads: Int, val warmupMs: Long)

    /**
     * Identifies the hardware + build + model bytes the thread count was measured on. A new APK
     * (versionCode) or a changed model file (SHA) invalidates the memo by itself; Build.MODEL
     * covers a phone whose big.LITTLE layout differs.
     */
    private fun memoKey(): String =
        Build.MODEL + "|" + BuildConfig.VERSION_CODE + "|" + BuildConfig.MODEL_SHA256

    private fun prefs(context: Context): SharedPreferences? =
        try {
            context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        } catch (t: Throwable) {
            null
        }

    private fun readMemo(context: Context, key: String): Memo? {
        val p = prefs(context) ?: return null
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

    private fun writeMemo(context: Context, key: String, threads: Int, ms: Long) {
        val p = prefs(context) ?: return
        try {
            // clear() first: drops the pre-2.11.0 keys (the asset path and the model choice).
            p.edit()
                .clear()
                .putString(KEY_MEMO_KEY, key)
                .putInt(KEY_MEMO_THREADS, threads)
                .putLong(KEY_MEMO_WARMUP_MS, ms)
                .apply()
        } catch (t: Throwable) {
        }
    }

    private fun clearMemo(context: Context) {
        val p = prefs(context) ?: return
        try {
            p.edit().clear().apply()
        } catch (t: Throwable) {
        }
    }
}
