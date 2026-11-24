package com.childsafety.engine.ai

import com.childsafety.engine.metrics.PerformanceMonitor
import com.childsafety.engine.telemetry.DetectionLog
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.childsafety.engine.policy.SafetyCategory
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min

/**
 * Tier 2: NudeNet YOLOv8 spatial detector.
 *
 * Fixed 320x320 letterboxed input (2100 anchors). All per-frame buffers (input/output
 * tensors, pixel scratch, candidate arrays) are pre-allocated; the ONNX input and output
 * tensors wrap direct buffers and are reused across runs, so the hot path does not
 * allocate except for the (small) final detection list.
 */
class PreciseSpatialDetector(
    private val context: Context,
    private val primaryOnnxAssetPath: String = "models/nudenet_320n_int8.onnx",
    private val fallbackOnnxAssetPath: String = "models/nudenet_320n.onnx",
    val defaultConfidenceThreshold: Float = 0.35f
) {
    companion object {
        const val INPUT_SIZE = 320
        private const val NUM_ANCHORS = 2100 // (320/8)^2 + (320/16)^2 + (320/32)^2
        private const val NUM_CLASSES = 18
        private const val NUM_CHANNELS = 4 + NUM_CLASSES
        private const val PLANE = INPUT_SIZE * INPUT_SIZE

        private const val MAX_DETECTIONS = 60
        private const val MAX_CANDIDATES = 256
        private const val MAX_FACES = 32
        private const val IOU_THRESHOLD = 0.45f
        private const val FACE_THRESHOLD = 0.25f
        private val SENSITIVE_CLASSES = intArrayOf(0, 2, 3, 4, 5, 6, 13, 14, 15, 16, 17)

        // YOLO letterbox gray
        private const val PAD_VALUE = 114f / 255f

        // The INT8 model is dynamically quantized (ConvInteger). On CPUs without a fast
        // integer GEMM path it can be several times slower than FP32. If its warm-up median
        // exceeds this budget the FP32 model is benchmarked too and the faster one is kept.
        private const val INT8_SLOW_THRESHOLD_MS = 80L
        private const val WARMUP_RUNS = 3

        fun getPerClassThreshold(classId: Int): Float {
            return when (classId) {
                4, 14, 6 -> 0.30f
                3, 2 -> 0.32f
                0, 15 -> 0.35f
                16, 17 -> 0.38f
                5 -> 0.50f
                13 -> 0.55f
                else -> 0.35f
            }
        }

        /** Short NudeNet class names for the debug label on the masks (OverlayDebug). */
        val CLASS_LABELS = arrayOf(
            "GENITALIA_COVERED", "FACE_F", "BUTTOCKS", "BREAST", "GENITALIA_F", "MALE_CHEST",
            "ANUS", "FEET", "BELLY_COVERED", "FEET_COVERED", "ARMPITS_COVERED", "ARMPITS",
            "FACE_M", "BELLY", "GENITALIA_M", "ANUS_COVERED", "BREAST_COVERED", "BUTTOCKS_COVERED"
        )

        private fun mapNudeNetClassToCategory(classId: Int): SafetyCategory? {
            return when (classId) {
                0, 4, 6, 14, 15 -> SafetyCategory.EXPLICIT_SEXUAL
                2, 3, 5, 13, 16, 17 -> SafetyCategory.NUDITY
                else -> null
            }
        }

        private const val MODEL_RETRY_INTERVAL_MS = 30_000L
        /** A reused tile analysis is never older than the forced full rescan interval. */
        const val TILE_CACHE_MAX_MS = 2_000L
    }

    private var ortEnv: OrtEnvironment? = null
    private var ortSession: OrtSession? = null
    private var lastLoadAttemptMs = 0L
    @Volatile private var loadInProgress = false

    /** Asset path of the model that is actually running ("" until loaded). */
    @Volatile var activeModelName: String = ""
        private set

    /** Execution provider of the running session. */
    @Volatile var activeProvider: EngineChoice.Provider = EngineChoice.Provider.DEFAULT
        private set

    // Input: CHW float tensor over a reusable direct buffer. The padding area of
    // inputArray is written once per geometry change, only the content rect per frame.
    private val inputArray = FloatArray(3 * PLANE)
    private val inputBuffer: FloatBuffer = ByteBuffer.allocateDirect(3 * PLANE * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val outputArray = FloatArray(NUM_CHANNELS * NUM_ANCHORS)
    private val outputBuffer: FloatBuffer = ByteBuffer.allocateDirect(NUM_CHANNELS * NUM_ANCHORS * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer()
    private var inputTensor: OnnxTensor? = null
    private var outputTensor: OnnxTensor? = null
    private var inputs: Map<String, OnnxTensor> = emptyMap()
    private var pinnedOutputs: Map<String, OnnxTensor> = emptyMap()
    private var usePinnedOutput = true

    private val normLookup = FloatArray(256) { it * (1.0f / 255.0f) }
    private val contentPixels = IntArray(PLANE)
    private var geometry: LetterboxGeometry? = null
    private var contentBitmap: Bitmap? = null
    private var contentCanvas: Canvas? = null
    private val contentRect = Rect()
    private val tileRect = Rect()
    private val scalePaint = Paint(Paint.FILTER_BITMAP_FLAG)

    private val classThreshold = FloatArray(NUM_CLASSES) { getPerClassThreshold(it) }

    /** One tile instead of two while the phone is hot or slow (GEMINI.md §11). */
    val thermal = ThermalGuard()

    /** Tiles used on the last analysed frame (1 or 2). */
    @Volatile var lastTiles = 0
        private set

    /** Model runs on the last analysed frame (0..tiles; a reused tile costs none). */
    @Volatile var lastRuns = 0
        private set

    private val regionRect = Rect()
    private val tileCache = TileCache(2, MAX_CANDIDATES)
    /** Set by [collect] when a full list made it replace a candidate (possibly another tile's). */
    private var overflowed = false

    // Candidate / face scratch (source-normalized coordinates)
    private val candScore = FloatArray(MAX_CANDIDATES)
    private val candL = FloatArray(MAX_CANDIDATES)
    private val candT = FloatArray(MAX_CANDIDATES)
    private val candR = FloatArray(MAX_CANDIDATES)
    private val candB = FloatArray(MAX_CANDIDATES)
    private val candCls = IntArray(MAX_CANDIDATES)
    /** Skin share in each candidate's box (SkinTone.ratio, -1 = colour cannot decide). */
    private val candSkin = FloatArray(MAX_CANDIDATES)
    private val nmsOrder = IntArray(MAX_CANDIDATES)
    private val nmsKeep = IntArray(MAX_DETECTIONS)
    private val faceL = FloatArray(MAX_FACES)
    private val faceT = FloatArray(MAX_FACES)
    private val faceR = FloatArray(MAX_FACES)
    private val faceB = FloatArray(MAX_FACES)

    fun isModelLoaded(): Boolean = ortSession != null

    /**
     * Loads the INT8 model first (FP32 as fallback), creates the reusable tensors and runs
     * warm-up inferences so the first real frame is not slow. Must be called off the main thread.
     *
     * Model choice (unchanged rule, AGENTS.md 3.): INT8 first; FP32 is tried only when INT8 fails
     * or its warm-up median is over 80 ms, and the faster one is kept. From 2.6.0 the winner is
     * also tried on the XNNPACK execution provider and kept there if that is clearly faster, and
     * the result is remembered per phone build and app version ([EngineChoice]), so later starts
     * warm up only the winner instead of benchmarking every candidate again.
     */
    @Synchronized
    fun ensureLoaded(): Boolean {
        if (ortSession != null) return true
        try {
            val env = OrtEnvironment.getEnvironment()
            ortEnv = env
            if (inputTensor == null) {
                inputTensor = OnnxTensor.createTensor(
                    env, inputBuffer, longArrayOf(1, 3, INPUT_SIZE.toLong(), INPUT_SIZE.toLong())
                )
                outputTensor = OnnxTensor.createTensor(
                    env, outputBuffer, longArrayOf(1, NUM_CHANNELS.toLong(), NUM_ANCHORS.toLong())
                )
            }
            // Warm-up input: uniform letterbox gray
            java.util.Arrays.fill(inputArray, PAD_VALUE)
            geometry = null

            val key = EngineChoice.key(android.os.Build.FINGERPRINT, com.childsafety.engine.BuildConfig.VERSION_CODE)
            val prefs = context.getSharedPreferences(EngineChoice.PREFS, Context.MODE_PRIVATE)
            val cached = EngineChoice.parse(prefs.getString(key, null))
            if (cached != null) {
                val s = createSession(env, cached.model, cached.provider)
                val ms = s?.let { warmUp(it) } ?: -1L
                if (s != null && ms >= 0) {
                    return adopt(s, cached.model, cached.provider)
                }
                s?.close()
                prefs.edit().remove(key).apply()
            }

            var chosen: OrtSession? = null
            var chosenName = ""
            var chosenMs = Long.MAX_VALUE

            createSession(env, primaryOnnxAssetPath, EngineChoice.Provider.DEFAULT)?.let { s ->
                val ms = warmUp(s)
                if (ms >= 0) { chosen = s; chosenName = primaryOnnxAssetPath; chosenMs = ms } else s.close()
            }
            if (chosen == null || chosenMs > INT8_SLOW_THRESHOLD_MS) {
                createSession(env, fallbackOnnxAssetPath, EngineChoice.Provider.DEFAULT)?.let { s ->
                    val ms = warmUp(s)
                    if (ms >= 0 && ms < chosenMs) {
                        chosen?.close()
                        chosen = s; chosenName = fallbackOnnxAssetPath; chosenMs = ms
                    } else {
                        s.close()
                    }
                }
            }
            if (chosen == null) return false

            var provider = EngineChoice.Provider.DEFAULT
            createSession(env, chosenName, EngineChoice.Provider.XNNPACK)?.let { s ->
                val ms = warmUp(s)
                if (EngineChoice.prefer(chosenMs, ms)) {
                    chosen?.close()
                    chosen = s; chosenMs = ms; provider = EngineChoice.Provider.XNNPACK
                } else {
                    s.close()
                }
            }

            prefs.edit().putString(key, EngineChoice(chosenName, provider, chosenMs).format()).apply()
            return adopt(chosen!!, chosenName, provider)
        } catch (t: Throwable) {
            return false
        }
    }

    private fun adopt(session: OrtSession, model: String, provider: EngineChoice.Provider): Boolean {
        bindIo(session)
        ortSession = session
        activeModelName = model
        activeProvider = provider
        return true
    }

    private fun createSession(env: OrtEnvironment, assetPath: String, provider: EngineChoice.Provider): OrtSession? {
        return try {
            val options = OrtSession.SessionOptions().apply {
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                setMemoryPatternOptimization(true)
                setCPUArenaAllocator(true)
                // Pool threads sleep between frames instead of spinning: at 2-8 FPS a spinning
                // pool only burns battery (and heat) waiting for the next run.
                try { addConfigEntry("session.intra_op.allow_spinning", "0") } catch (_: Throwable) { }
                setInterOpNumThreads(1)
                when (provider) {
                    EngineChoice.Provider.DEFAULT -> {
                        try { addNnapi() } catch (_: Exception) { }
                        // 2 performance cores: 4+ threads cause core thrashing and thermal buildup
                        setIntraOpNumThreads(2)
                    }
                    EngineChoice.Provider.XNNPACK -> {
                        // XNNPACK has its own pool: ORT's stays at 1 so there are still 2 threads.
                        setIntraOpNumThreads(1)
                        addXnnpack(mapOf("intra_op_num_threads" to "2"))
                    }
                }
            }
            val bytes = context.assets.open(assetPath).use { it.readBytes() }
            env.createSession(bytes, options)
        } catch (t: Throwable) {
            null
        }
    }

    private fun bindIo(session: OrtSession) {
        val inTensor = inputTensor ?: return
        inputs = mapOf(session.inputNames.first() to inTensor)
        pinnedOutputs = outputTensor?.let { mapOf(session.outputNames.first() to it) } ?: emptyMap()
    }

    /** Returns the median warm-up latency in ms, or -1 if the session cannot run. */
    private fun warmUp(session: OrtSession): Long {
        return try {
            bindIo(session)
            usePinnedOutput = true
            runInference(session) // first run: graph/arena initialization, not timed
            val samples = LongArray(WARMUP_RUNS)
            for (i in 0 until WARMUP_RUNS) {
                val t0 = System.nanoTime()
                runInference(session)
                samples[i] = (System.nanoTime() - t0) / 1_000_000
            }
            samples.sort()
            samples[WARMUP_RUNS / 2]
        } catch (t: Throwable) {
            -1L
        }
    }

    /** Copies inputArray into the tensor buffer, runs the session, leaves output in outputArray. */
    private fun runInference(session: OrtSession) {
        inputBuffer.clear()
        inputBuffer.put(inputArray)
        inputBuffer.rewind()

        if (usePinnedOutput && pinnedOutputs.isNotEmpty()) {
            try {
                session.run(inputs, pinnedOutputs).close()
                outputBuffer.rewind()
                outputBuffer.get(outputArray)
                return
            } catch (t: Throwable) {
                // Some EP/model combinations reject pre-bound outputs: fall back permanently.
                usePinnedOutput = false
            }
        }
        session.run(inputs).use { results ->
            val fb = (results[0] as OnnxTensor).floatBuffer
            fb.rewind()
            fb.get(outputArray, 0, minOf(outputArray.size, fb.remaining()))
        }
    }

    private fun prepareGeometry(srcW: Int, srcH: Int): LetterboxGeometry {
        geometry?.let { if (it.matches(srcW, srcH)) return it }
        val g = LetterboxGeometry(srcW, srcH, INPUT_SIZE)
        java.util.Arrays.fill(inputArray, PAD_VALUE)
        contentBitmap?.let { if (!it.isRecycled) it.recycle() }
        val bmp = Bitmap.createBitmap(g.drawWidth, g.drawHeight, Bitmap.Config.ARGB_8888)
        contentBitmap = bmp
        contentCanvas = Canvas(bmp)
        contentRect.set(0, 0, g.drawWidth, g.drawHeight)
        geometry = g
        return g
    }

    /**
     * Detects objects in the source bitmap.
     * Fail-closed: when inference or the model itself is unavailable, [SpatialDetectionResult.inferenceFailed]
     * is set so downstream policy can keep existing masks instead of treating the frame as safe.
     *
     * [region] (2.6.0): the content rectangle in source pixels (letterbox bars cut off, ContentCrop);
     * null = the whole frame. [changes]: when given, a tile whose area did not change since its last
     * analysis (less than [TILE_CACHE_MAX_MS] ago, same geometry) reuses that analysis instead of
     * running the model again.
     */
    @Synchronized
    fun detect(srcBitmap: Bitmap, region: Rect? = null, changes: ChangeDetector? = null): SpatialDetectionResult {
        val startTime = System.nanoTime()

        val session = ortSession
        if (session == null) {
            // Model unavailable: do not report a silent "safe" frame. Retry loading in the
            // background so a transient load failure cannot leave the engine blind forever.
            val now = System.currentTimeMillis()
            if (!loadInProgress && now - lastLoadAttemptMs > MODEL_RETRY_INTERVAL_MS) {
                lastLoadAttemptMs = now
                loadInProgress = true
                Thread { try { ensureLoaded() } finally { loadInProgress = false } }.start()
            }
            return SpatialDetectionResult(emptyList(), (System.nanoTime() - startTime) / 1_000_000, true)
        }

        val logging = DetectionLog.enabled
        if (logging) {
            DetectionLog.model = activeModelName
            DetectionLog.frame()
        }

        // One snapshot per frame: the remote config may swap it meanwhile.
        val tuning = DetectionTuning.current

        // Two overlapping tiles on a tall (or wide) area, one on a squarer one (FrameTiling).
        // The remote config or the thermal guard may allow only one.
        val srcW = srcBitmap.width
        val srcH = srcBitmap.height
        val area = regionRect
        if (region == null) area.set(0, 0, srcW, srcH) else area.set(
            region.left.coerceIn(0, srcW - 1), region.top.coerceIn(0, srcH - 1),
            region.right.coerceIn(1, srcW), region.bottom.coerceIn(1, srcH)
        )
        val aw = area.width()
        val ah = area.height()
        val tiles = min(FrameTiling.tileCount(aw, ah), min(tuning.tiles, thermal.tiles))
        lastTiles = tiles
        val vertical = ah >= aw
        val tileLen = if (tiles == 1) 0 else FrameTiling.tileLength(if (vertical) ah else aw)
        val nowMs = System.currentTimeMillis()

        var inferenceFailed = false
        var runs = 0
        var detections: List<DetectedObject> = emptyList()
        try {
            var count = 0
            overflowed = false
            for (tile in 0 until tiles) {
                when {
                    tiles == 1 -> tileRect.set(area)
                    vertical -> { val top = if (tile == 0) area.top else area.bottom - tileLen; tileRect.set(area.left, top, area.right, top + tileLen) }
                    else -> { val left = if (tile == 0) area.left else area.right - tileLen; tileRect.set(left, area.top, left + tileLen, area.bottom) }
                }
                val reuse = changes != null && tileCache.valid(tile, tileRect, tiles, nowMs, TILE_CACHE_MAX_MS) &&
                    !changes.regionChanged(
                        tileRect.left.toFloat() / srcW, tileRect.top.toFloat() / srcH,
                        tileRect.right.toFloat() / srcW, tileRect.bottom.toFloat() / srcH
                    )
                if (reuse) {
                    count = tileCache.restore(tile, count, candScore, candL, candT, candR, candB, candCls, candSkin, MAX_CANDIDATES)
                    continue
                }
                val start = count
                val g = prepareGeometry(tileRect.width(), tileRect.height())
                packTile(srcBitmap, g)
                runInference(session)
                runs++
                count = collect(
                    g, count, logging,
                    offX = tileRect.left.toFloat() / srcW, offY = tileRect.top.toFloat() / srcH,
                    spanX = tileRect.width().toFloat() / srcW, spanY = tileRect.height().toFloat() / srcH
                )
                tileCache.save(tile, tileRect, tiles, nowMs, start, count, candScore, candL, candT, candR, candB, candCls, candSkin)
            }
            // A full candidate list replaced slots of the other tile: the cached ranges are stale.
            if (overflowed) tileCache.invalidate()
            detections = finish(count, logging, tuning, tiles)
        } catch (t: Throwable) {
            // Fail-closed: signal the failure instead of returning an empty (safe-looking) result
            inferenceFailed = true
            tileCache.invalidate()
        }
        lastRuns = runs

        val latencyMs = (System.nanoTime() - startTime) / 1_000_000
        if (!inferenceFailed) {
            val m = PerformanceMonitor.metrics.value
            val tempC = m.batteryTempC
            // Only frames that ran the model say something about its cost.
            if (runs > 0) thermal.addLatency(latencyMs, runs)
            val allowed = thermal.update(tempC, m.thermalHeadroom, m.thermalStatus)
            PerformanceMonitor.setTiles(tiles, allowed, thermal.p90Ms)
            if (logging) DetectionLog.latency(latencyMs, tempC, allowed)
        }
        return SpatialDetectionResult(detections, latencyMs, inferenceFailed)
    }

    /** Scales [tileRect] of the frame into the letterbox content and packs it as normalized CHW. */
    private fun packTile(srcBitmap: Bitmap, g: LetterboxGeometry) {
        val bmp = contentBitmap!!
        contentCanvas!!.drawBitmap(srcBitmap, tileRect, contentRect, scalePaint)
        val dw = g.drawWidth
        val dh = g.drawHeight
        bmp.getPixels(contentPixels, 0, dw, 0, 0, dw, dh)
        val arr = inputArray
        val lut = normLookup
        var src = 0
        for (y in 0 until dh) {
            var dst = (y + g.padY) * INPUT_SIZE + g.padX
            for (x in 0 until dw) {
                val px = contentPixels[src++]
                arr[dst] = lut[(px shr 16) and 0xFF]
                arr[PLANE + dst] = lut[(px shr 8) and 0xFF]
                arr[2 * PLANE + dst] = lut[px and 0xFF]
                dst++
            }
        }
    }

    /**
     * Adds this tile's candidates to the shared candidate arrays (frame-normalized coordinates:
     * the tile spans [offX, offX + spanX] x [offY, offY + spanY]). Returns the new count.
     */
    private fun collect(
        g: LetterboxGeometry, countIn: Int, logging: Boolean,
        offX: Float, offY: Float, spanX: Float, spanY: Float
    ): Int {
        val out = outputArray
        val n = NUM_ANCHORS

        // Pass 1: faces (for portrait false-alarm suppression)
        var faceCount = 0
        for (col in 0 until n) {
            val faceScore = max(out[(4 + 1) * n + col], out[(4 + 12) * n + col])
            if (faceScore >= FACE_THRESHOLD && faceCount < MAX_FACES) {
                val cx = out[col]; val cy = out[n + col]; val w = out[2 * n + col]; val h = out[3 * n + col]
                faceL[faceCount] = offX + g.toNormX(cx - w / 2f) * spanX
                faceT[faceCount] = offY + g.toNormY(cy - h / 2f) * spanY
                faceR[faceCount] = offX + g.toNormX(cx + w / 2f) * spanX
                faceB[faceCount] = offY + g.toNormY(cy + h / 2f) * spanY
                faceCount++
            }
        }

        // Pass 2: sensitive candidates, early-rejected by per-class threshold
        var count = countIn
        for (col in 0 until n) {
            var best = 0f
            var cls = -1
            for (c in SENSITIVE_CLASSES) {
                val s = out[(4 + c) * n + col]
                if (s > best) { best = s; cls = c }
            }
            // With the detection log on, weaker candidates are kept too (logged, never masked).
            if (cls == -1 || best < (if (logging) min(DetectionLog.LOG_MIN_SCORE, classThreshold[cls]) else classThreshold[cls])) continue

            val cx = out[col]; val cy = out[n + col]; val w = out[2 * n + col]; val h = out[3 * n + col]
            val l = offX + g.toNormX(cx - w / 2f) * spanX
            val t = offY + g.toNormY(cy - h / 2f) * spanY
            val r = offX + g.toNormX(cx + w / 2f) * spanX
            val b = offY + g.toNormY(cy + h / 2f) * spanY
            val bw = r - l
            val bh = b - t
            if (bw * bh < 0.00010f || bw < 0.009f || bh < 0.009f) continue

            // High-confidence detections are never suppressed as portrait false
            // alarms: a missed explicit region is worse than an extra mask.
            if (best < 0.55f && isPortraitFalseAlarm(l, t, r, b, cls, best, faceCount)) continue

            var slot = count
            if (count >= MAX_CANDIDATES) {
                // Full: replace the weakest candidate if this one is stronger
                var minIdx = 0
                for (i in 1 until MAX_CANDIDATES) if (candScore[i] < candScore[minIdx]) minIdx = i
                if (candScore[minIdx] >= best) continue
                slot = minIdx
                overflowed = true
            } else {
                count++
            }
            candScore[slot] = best; candCls[slot] = cls
            candL[slot] = l; candT[slot] = t; candR[slot] = r; candB[slot] = b
            // Skin share inside the box, on this tile's letterbox content (contentPixels holds
            // it until the next tile is packed): model space minus the padding, stride drawWidth.
            val dw = g.drawWidth
            val dh = g.drawHeight
            candSkin[slot] = SkinTone.ratio(
                contentPixels, dw,
                (cx - w / 2f - g.padX).toInt().coerceIn(0, dw), (cy - h / 2f - g.padY).toInt().coerceIn(0, dh),
                (cx + w / 2f - g.padX).toInt().coerceIn(0, dw), (cy + h / 2f - g.padY).toInt().coerceIn(0, dh)
            )
        }
        return count
    }

    /**
     * One NMS over every tile's candidates (overlap duplicates collapse), then per survivor the
     * class threshold, the size rule and the skin check (MaskRules), and the log.
     */
    private fun finish(count: Int, logging: Boolean, tuning: DetectionTuning, tiles: Int): List<DetectedObject> {
        if (count == 0) return emptyList()

        val kept = DetectionMath.greedyNms(
            candScore, candL, candT, candR, candB, count, IOU_THRESHOLD, nmsOrder, nmsKeep, MAX_DETECTIONS
        )
        val result = ArrayList<DetectedObject>(kept)
        for (k in 0 until kept) {
            val i = nmsKeep[k]
            val cls = candCls[i]
            val score = candScore[i]
            val area = (candR[i] - candL[i]) * (candB[i] - candT[i])
            val decision = MaskRules.decide(cls, score, area, candSkin[i], classThreshold[cls], tuning)
            if (logging) DetectionLog.record(cls, score, area, decision == MaskRules.MASK, candSkin[i], tiles, decision)
            if (decision != MaskRules.MASK) continue
            val category = mapNudeNetClassToCategory(cls) ?: continue
            result.add(
                DetectedObject(
                    category, score, RectF(candL[i], candT[i], candR[i], candB[i]), cls,
                    skin = candSkin[i], threshold = SizeRule.threshold(classThreshold[cls], area, tuning)
                )
            )
        }
        return result
    }

    private fun isPortraitFalseAlarm(
        l: Float, t: Float, r: Float, b: Float, cls: Int, score: Float, faceCount: Int
    ): Boolean {
        val cx = (l + r) / 2f
        val cy = (t + b) / 2f
        for (f in 0 until faceCount) {
            if (DetectionMath.iou(faceL[f], faceT[f], faceR[f], faceB[f], l, t, r, b) > 0.12f) return true
            val fw = faceR[f] - faceL[f]
            val fh = faceB[f] - faceT[f]
            val neckBottom = faceB[f] + fh * 1.25f
            val neckLeft = faceL[f] - fw * 0.35f
            val neckRight = faceR[f] + fw * 0.35f
            if (cx in neckLeft..neckRight && cy in faceT[f]..neckBottom) {
                if ((cls == 5 || cls == 13) && score < 0.50f) return true
            }
        }
        return false
    }

    /** Forget the per-tile analyses (the change history no longer matches them). */
    @Synchronized
    fun invalidateTiles() = tileCache.invalidate()

    @Synchronized
    fun close() {
        try { ortSession?.close() } catch (_: Throwable) { }
        ortSession = null
        try { inputTensor?.close() } catch (_: Throwable) { }
        try { outputTensor?.close() } catch (_: Throwable) { }
        inputTensor = null
        outputTensor = null
        inputs = emptyMap()
        pinnedOutputs = emptyMap()
        try { ortEnv?.close() } catch (_: Throwable) { }
        ortEnv = null
        activeModelName = ""
        contentBitmap?.let { if (!it.isRecycled) it.recycle() }
        contentBitmap = null
        contentCanvas = null
        geometry = null
        tileCache.invalidate()
    }
}
