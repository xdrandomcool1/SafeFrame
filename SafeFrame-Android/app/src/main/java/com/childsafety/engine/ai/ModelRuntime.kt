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
 * closed the OrtSession, so every start re-read the model asset (3.2 MB INT8 / 12.1 MB FP32) and
 * re-ran graph optimization (ALL_OPT) on the inference lane: 0.5-1.5 s of CPU and heat at each
 * start, for a session that then runs for hours. The session is the most reused native object of
 * the app, so it now lives as long as the process (GEMINI.md §3A) and the detector only borrows it.
 *
 * It also owns the shared input/output tensors and their direct buffers: the shapes are fixed
 * (1x3x320x320 in, 1x18x2100 out, GEMINI.md §3B), so one set per process is enough. The detector
 * writes the packed tile straight into [inputBuffer] and reads the raw output straight from
 * [outputBuffer] (absolute `get(index)`), so the hot path neither allocates nor copies.
 *
 * One detector runs at a time (single inference lane, ScreenFrameProcessor), so a single session
 * and buffer set is all this needs.
 */
object ModelRuntime {
    const val INPUT_SIZE = 320
    const val NUM_ANCHORS = 2100 // (320/8)^2 + (320/16)^2 + (320/32)^2
    const val NUM_CLASSES = 18
    const val NUM_CHANNELS = 4 + NUM_CLASSES
    const val PLANE = INPUT_SIZE * INPUT_SIZE

    // YOLO letterbox gray (114/255), written once per geometry change.
    private const val PAD_VALUE = 114f / 255f

    /** The INT8 model is dynamically quantized (ConvInteger); over this warm-up median the FP32 model is raced too. */
    private const val INT8_SLOW_THRESHOLD_MS = 80L
    private const val WARMUP_RUNS = 3

    /**
     * Execution providers. Both are OFF: neither has been measured on the owner's phones with this
     * graph yet, and a wrong EP is worse than none (NNAPI silently falls back to CPU after a long
     * partition, XNNPACK re-orders the CPU kernels). Re-measure on-device (detection log, GEMINI.md
     * §3A) before turning either on; the try/catch stays for the devices where it throws.
     */
    private const val ENABLE_NNAPI = false
    private const val ENABLE_XNNPACK = false

    // Remembered model choice (2.8.0). Keyed by Build.MODEL + versionCode + both model SHA-256s,
    // so a new build or a re-quantized model invalidates it by itself.
    private const val PREF_NAME = "sf_model_runtime"
    private const val KEY_MEMO_KEY = "memo_key"
    private const val KEY_MEMO_ASSET = "memo_asset"
    private const val KEY_MEMO_THREADS = "memo_threads"
    private const val KEY_MEMO_WARMUP_MS = "memo_warmup_ms"
    private const val KEY_MEMO_CHOICE = "memo_choice"

    /** Why a model is running (shown on the Metrics screen, PerformanceMonitor.setActiveModel). */
    enum class ModelChoice { NONE, INT8, FP32_FASTER, FP32_FALLBACK }

    /**
     * Input tensor memory (CHW floats). The padding area is written by [resetPadding] once per
     * geometry change, the content rect per tile; both are absolute puts, so the position never moves.
     */
    val inputBuffer: FloatBuffer = ByteBuffer.allocateDirect(3 * PLANE * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()

    /** Raw model output (4 box + 18 class planes x 2100 anchors), read via absolute `get`. */
    val outputBuffer: FloatBuffer = ByteBuffer.allocateDirect(NUM_CHANNELS * NUM_ANCHORS * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()

    @Volatile var activeAssetPath: String = ""
        private set

    /** Median warm-up latency of the chosen model (ms), -1 until loaded. */
    @Volatile var warmupMs: Long = -1L
        private set

    @Volatile var modelChoice: ModelChoice = ModelChoice.NONE
        private set

    /** Intra-op threads of the running session (1 or 2, measured once during the race). */
    @Volatile var intraOpThreads: Int = 2
        private set

    private var env: OrtEnvironment? = null
    @Volatile private var session: OrtSession? = null
    private var inputTensor: OnnxTensor? = null
    private var outputTensor: OnnxTensor? = null
    private var inputs: Map<String, OnnxTensor> = emptyMap()
    private var pinnedOutputs: Map<String, OnnxTensor> = emptyMap()
    private var usePinnedOutput = true

    // Detectors currently holding the session; releaseIfIdle() only frees it when this is 0.
    private var borrows = 0

    private val EXPECTED_SHA256 = mapOf(
        "models/nudenet_320n_int8.onnx" to BuildConfig.MODEL_INT8_SHA256,
        "models/nudenet_320n.onnx" to BuildConfig.MODEL_FP32_SHA256
    )

    fun isReady(): Boolean = session != null

    /**
     * 2.10.0: the input/output tensors and the session are process-wide, so exactly one thread may
     * pack, run and read them at a time. The live capture path and the Proof Room both take this
     * lock around a whole tile (pack + run + collect); a second detector instance has its own
     * scratch buffers but must never touch these tensors concurrently.
     *
     * Uncontended (the normal case) this costs nothing measurable; when the Proof Room analyses a
     * photo while the service is analysing a frame, the frame waits instead of reading a
     * half-written tensor.
     */
    val inferenceLock = Any()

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
     * Frees the native session when no detector holds a borrow. Deliberately NOT called from the
     * service stop path: the whole point of this object is that the session outlives
     * MediaProjectionService restarts (GEMINI.md §3A). Only a caller that knows the process is
     * going away should use it (the tensors are cheap and stay until [shutdown]).
     */
    @Synchronized
    fun releaseIfIdle() {
        if (borrows > 0) return
        closeSession()
    }

    /**
     * Process teardown only: drops the session and the tensors. The OrtEnvironment is a process
     * singleton returned by [OrtEnvironment.getEnvironment] (shared with any other ORT user), so
     * it is only dereferenced here, never closed.
     */
    @Synchronized
    fun shutdown() {
        closeSession()
        closeTensors()
        env = null
        borrows = 0
    }

    /**
     * Model integrity failure / self-heal: drops the session AND the memo, so the retry loader
     * races again instead of pinning the same broken model. Outstanding borrows are dropped with
     * it: the session they referred to is gone, and a detector that still wants one re-borrows on
     * its next load.
     */
    @Synchronized
    fun invalidate(context: Context?) {
        closeSession()
        borrows = 0
        if (context != null) clearMemo(context.applicationContext ?: context)
    }

    /**
     * Loads the model once per process. With a valid memo only the remembered model is loaded and
     * one untimed warm-up run is made; without one the INT8/FP32 race runs (INT8 first, GEMINI.md
     * §3A) and its winner is remembered. Must be called off the main thread.
     */
    @Synchronized
    fun ensureLoaded(context: Context, primaryAssetPath: String, fallbackAssetPath: String): Boolean {
        if (session != null) return true
        val appContext = context.applicationContext ?: context
        val environment = env ?: try {
            OrtEnvironment.getEnvironment()
        } catch (t: Throwable) {
            return false
        }
        env = environment
        if (!ensureTensors(environment)) return false
        fillWarmupPattern()
        usePinnedOutput = true // new session: probe the pinned-output path once more

        val key = memoKey()
        val memo = readMemo(appContext, key)
        if (memo != null) {
            val s = createSession(appContext, environment, memo.assetPath, memo.threads)
            if (s != null && warmUp(s, timed = false) >= 0) {
                adopt(s, memo.assetPath, memo.threads, memo.warmupMs, choiceOf(memo.choiceName))
                return true
            }
            // The remembered model can no longer run (damaged file, OS/driver change): forget it
            // and race, so the memo can never pin a broken choice.
            closeQuietly(s)
            clearMemo(appContext)
        }
        return race(appContext, environment, primaryAssetPath, fallbackAssetPath)
    }

    /**
     * Runs the session on the shared buffers. On success the raw output is in [outputBuffer]
     * (pinned-output path, no copy at all) or was copied there from the fallback run's tensor.
     * Returns false when the session is gone or the run threw.
     */
    @Synchronized
    fun run(): Boolean {
        val s = session ?: return false
        if (usePinnedOutput && pinnedOutputs.isNotEmpty()) {
            try {
                s.run(inputs, pinnedOutputs).close()
                return true
            } catch (t: Throwable) {
                // Some EP/model combinations reject pre-bound outputs: fall back permanently.
                usePinnedOutput = false
            }
        }
        return try {
            s.run(inputs).use { results ->
                copyOutputToBuffer((results[0] as OnnxTensor).floatBuffer)
            }
            true
        } catch (t: Throwable) {
            false
        }
    }

    /**
     * Fallback only (pinned outputs rejected): one bulk copy from the result tensor into the
     * shared output buffer, so the detector reads the same place either way.
     */
    private fun copyOutputToBuffer(fb: FloatBuffer) {
        fb.rewind()
        if (fb.remaining() > outputBuffer.capacity()) fb.limit(outputBuffer.capacity())
        outputBuffer.clear()
        outputBuffer.put(fb)
        outputBuffer.rewind()
    }

    /** Writes the letterbox gray into the whole input buffer (once per geometry change). */
    fun resetPadding() {
        val buf = inputBuffer
        val n = 3 * PLANE
        for (i in 0 until n) buf.put(i, PAD_VALUE)
    }

    // ---------------------------------------------------------------- loading

    /**
     * INT8 first, FP32 only when INT8 cannot load/run or is slower than [INT8_SLOW_THRESHOLD_MS]
     * (GEMINI.md §3A). The thread count (1 vs 2) is measured here once and stored in the memo: a
     * 320x320 graph is often as fast on one core, and leaving the second core asleep is what keeps
     * the phone cool. [bytesCache] keeps the current model's bytes for its 1-thread re-load (so the
     * file is read once per family, not twice) and is cleared before the next family, keeping the
     * peak heap at one model, as before.
     */
    private fun race(context: Context, env: OrtEnvironment, primaryAssetPath: String, fallbackAssetPath: String): Boolean {
        var best: OrtSession? = null
        var bestPath = ""
        var bestThreads = 2
        var bestMs = Long.MAX_VALUE
        var choice = ModelChoice.NONE
        val bytesCache = HashMap<String, ByteArray>(2)

        val primary = createSession(context, env, primaryAssetPath, 2, bytesCache)
        if (primary != null) {
            val ms = warmUp(primary, timed = true)
            if (ms >= 0) {
                best = primary; bestPath = primaryAssetPath; bestMs = ms; bestThreads = 2
                choice = ModelChoice.INT8
                val alt = createSession(context, env, primaryAssetPath, 1, bytesCache)
                if (alt != null) {
                    val altMs = warmUp(alt, timed = true)
                    if (altMs >= 0 && altMs < ms) {
                        closeQuietly(primary)
                        best = alt; bestThreads = 1; bestMs = altMs
                    } else {
                        closeQuietly(alt)
                    }
                }
            } else {
                closeQuietly(primary)
            }
        }

        if (best == null || bestMs > INT8_SLOW_THRESHOLD_MS) {
            val primaryFailed = best == null
            // Drop the INT8 bytes before reading FP32: one model in memory at a time.
            bytesCache.clear()
            val fallback = createSession(context, env, fallbackAssetPath, 2, bytesCache)
            if (fallback != null) {
                val ms = warmUp(fallback, timed = true)
                if (ms >= 0 && ms < bestMs) {
                    closeQuietly(best)
                    best = fallback; bestPath = fallbackAssetPath; bestMs = ms; bestThreads = 2
                    choice = if (primaryFailed) ModelChoice.FP32_FALLBACK else ModelChoice.FP32_FASTER
                    val alt = createSession(context, env, fallbackAssetPath, 1, bytesCache)
                    if (alt != null) {
                        val altMs = warmUp(alt, timed = true)
                        if (altMs >= 0 && altMs < ms) {
                            closeQuietly(fallback)
                            best = alt; bestThreads = 1; bestMs = altMs
                        } else {
                            closeQuietly(alt)
                        }
                    }
                } else {
                    closeQuietly(fallback)
                }
            }
        }

        val winner = best ?: return false
        adopt(winner, bestPath, bestThreads, bestMs, choice)
        writeMemo(context, memoKey(), bestPath, bestThreads, bestMs, choice.name)
        return true
    }

    private fun createSession(
        context: Context,
        env: OrtEnvironment,
        assetPath: String,
        intraOpThreads: Int,
        bytesCache: MutableMap<String, ByteArray>? = null
    ): OrtSession? {
        val options = OrtSession.SessionOptions()
        return try {
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            options.setMemoryPatternOptimization(true)
            options.setCPUArenaAllocator(true)
            // One inference lane: the detector runs one tile at a time, and letting ORT split a
            // single graph over threads only adds sync overhead at 320x320.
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

            val bytes = bytesCache?.get(assetPath)
                ?: (readModelBytes(context, assetPath) ?: return null).also { bytesCache?.put(assetPath, it) }
            // Pinned at build time; an empty pin (model missing at build) skips the check.
            val expected = EXPECTED_SHA256[assetPath].orEmpty()
            if (expected.isNotEmpty() && sha256Hex(bytes) != expected) return null
            env.createSession(bytes, options)
        } catch (t: Throwable) {
            null
        } finally {
            // The native session copies the options, so the handle can go at once (no leak per load).
            try { options.close() } catch (_: Throwable) { }
        }
    }

    /**
     * Reads a model asset into one exactly-sized byte array.
     *
     * The .onnx files are stored uncompressed (`noCompress += "onnx"` in app/build.gradle.kts), so
     * `openFd` gives the exact length: one allocation instead of `readBytes()`'s growing buffer
     * (which copies the 12 MB FP32 file several times on the way). A memory map would avoid the
     * heap copy entirely, but onnxruntime-android 1.17 only offers `createSession(byte[])` and
     * `createSession(path)` — there is no `createSession(ByteBuffer)` overload to hand a mapped
     * buffer to, so the copy stays (once per process thanks to the session cache above).
     */
    private fun readModelBytes(context: Context, assetPath: String): ByteArray? {
        try {
            context.assets.openFd(assetPath).use { afd ->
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
                context.assets.open(assetPath).use { it.readBytes() }
            } catch (t2: Throwable) {
                null
            }
        }
    }

    private fun ensureTensors(env: OrtEnvironment): Boolean {
        if (inputTensor != null && outputTensor != null) return true
        return try {
            inputTensor = OnnxTensor.createTensor(
                env, inputBuffer, longArrayOf(1, 3, INPUT_SIZE.toLong(), INPUT_SIZE.toLong())
            )
            outputTensor = OnnxTensor.createTensor(
                env, outputBuffer, longArrayOf(1, NUM_CHANNELS.toLong(), NUM_ANCHORS.toLong())
            )
            true
        } catch (t: Throwable) {
            closeTensors()
            false
        }
    }

    private fun bindIo(session: OrtSession) {
        val inTensor = inputTensor ?: return
        inputs = mapOf(session.inputNames.first() to inTensor)
        pinnedOutputs = outputTensor?.let { mapOf(session.outputNames.first() to it) } ?: emptyMap()
    }

    private fun adopt(
        session: OrtSession,
        assetPath: String,
        threads: Int,
        ms: Long,
        choice: ModelChoice
    ) {
        bindIo(session)
        this.session = session
        activeAssetPath = assetPath
        intraOpThreads = threads
        warmupMs = ms
        modelChoice = choice
    }

    /**
     * Returns the median warm-up latency in ms, or -1 if the session cannot run. Timed runs are
     * only made during the race; on a memo hit one untimed run is enough (graph/arena init).
     */
    private fun warmUp(session: OrtSession, timed: Boolean): Long {
        return try {
            bindIo(session)
            usePinnedOutput = true
            runOn(session) // first run: graph/arena initialization, never timed
            if (!timed) return 0L
            val samples = LongArray(WARMUP_RUNS)
            for (i in 0 until WARMUP_RUNS) {
                val t0 = System.nanoTime()
                runOn(session)
                samples[i] = (System.nanoTime() - t0) / 1_000_000
            }
            samples.sort()
            samples[WARMUP_RUNS / 2]
        } catch (t: Throwable) {
            -1L
        }
    }

    /** One run on a candidate session (the winner is not [session] yet, so [run] cannot be used). */
    private fun runOn(session: OrtSession) {
        if (usePinnedOutput && pinnedOutputs.isNotEmpty()) {
            try {
                session.run(inputs, pinnedOutputs).close()
                return
            } catch (t: Throwable) {
                usePinnedOutput = false
            }
        }
        session.run(inputs).use { results ->
            copyOutputToBuffer((results[0] as OnnxTensor).floatBuffer)
        }
    }

    /**
     * Warm-up input with real-ish content instead of uniform gray: a gradient plus a few boxes, so
     * the EP's conv/pool kernels run on varying values (constant input lets some paths take a
     * degenerate branch) and the first real frame is not the first non-uniform tensor. Absolute
     * puts, no allocation, written once per load.
     */
    private fun fillWarmupPattern() {
        val buf = inputBuffer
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

    private fun closeSession() {
        try { session?.close() } catch (_: Throwable) { }
        session = null
        inputs = emptyMap()
        pinnedOutputs = emptyMap()
        activeAssetPath = ""
        warmupMs = -1L
        modelChoice = ModelChoice.NONE
    }

    private fun closeTensors() {
        try { inputTensor?.close() } catch (_: Throwable) { }
        try { outputTensor?.close() } catch (_: Throwable) { }
        inputTensor = null
        outputTensor = null
    }

    private fun closeQuietly(session: OrtSession?) {
        try { session?.close() } catch (_: Throwable) { }
    }

    // ---------------------------------------------------------------- memo

    private class Memo(val assetPath: String, val threads: Int, val warmupMs: Long, val choiceName: String)

    /**
     * Identifies the hardware + build + model bytes the choice was measured on. A new APK
     * (versionCode) or a re-quantized model (SHA) invalidates the memo by itself; Build.MODEL
     * covers a phone whose big.LITTLE layout differs.
     */
    private fun memoKey(): String =
        Build.MODEL + "|" + BuildConfig.VERSION_CODE + "|" + BuildConfig.MODEL_INT8_SHA256 + "|" + BuildConfig.MODEL_FP32_SHA256

    private fun choiceOf(name: String): ModelChoice =
        ModelChoice.values().firstOrNull { it.name == name } ?: ModelChoice.NONE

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
            val asset = p.getString(KEY_MEMO_ASSET, null)
            if (asset.isNullOrEmpty()) return null
            Memo(
                assetPath = asset,
                threads = p.getInt(KEY_MEMO_THREADS, 2).coerceIn(1, 2),
                warmupMs = p.getLong(KEY_MEMO_WARMUP_MS, -1L),
                choiceName = p.getString(KEY_MEMO_CHOICE, null).orEmpty()
            )
        } catch (t: Throwable) {
            null
        }
    }

    private fun writeMemo(context: Context, key: String, assetPath: String, threads: Int, ms: Long, choiceName: String) {
        val p = prefs(context) ?: return
        try {
            p.edit()
                .putString(KEY_MEMO_KEY, key)
                .putString(KEY_MEMO_ASSET, assetPath)
                .putInt(KEY_MEMO_THREADS, threads)
                .putLong(KEY_MEMO_WARMUP_MS, ms)
                .putString(KEY_MEMO_CHOICE, choiceName)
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
