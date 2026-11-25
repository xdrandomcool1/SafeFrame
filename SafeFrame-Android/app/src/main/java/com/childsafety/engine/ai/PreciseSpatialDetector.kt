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
        /** Package in front (set by the frame processor), for the per-app rules. */
        @Volatile
        var foregroundApp: String = ""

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
        /** 2.7.0: this many failed runs in a row and the session is rebuilt (self-heal). */
        private const val MAX_CONSECUTIVE_FAILURES = 5

        /**
         * 2.7.0: SHA-256 of the model files, computed from the assets at build time. A model whose
         * bytes differ (a wrong or damaged file in a build) is not loaded; the other one is tried.
         */
        private val EXPECTED_SHA256 = mapOf(
            "models/nudenet_320n_int8.onnx" to com.childsafety.engine.BuildConfig.MODEL_INT8_SHA256,
            "models/nudenet_320n.onnx" to com.childsafety.engine.BuildConfig.MODEL_FP32_SHA256
        )

        fun sha256Hex(bytes: ByteArray): String =
            java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }

    private var ortEnv: OrtEnvironment? = null
    private var ortSession: OrtSession? = null
    private var lastLoadAttemptMs = 0L
    @Volatile private var loadInProgress = false

    /** Asset path of the model that is actually running ("" until loaded). */
    @Volatile var activeModelName: String = ""
        private set

    /** 2.7.0: median warm-up latency of the chosen model, and why it was chosen. */
    @Volatile var warmupMs: Long = -1L
        private set
    @Volatile var modelChoice: ModelChoice = ModelChoice.NONE
        private set

    enum class ModelChoice { NONE, INT8, FP32_FASTER, FP32_FALLBACK }

    private var consecutiveFailures = 0
    // Frame size of the current detect() call, for the box shape in screen pixels.
    private var frameW = 1
    private var frameH = 1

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
    private val temporal = TemporalConfirm()

    /** Tiles used on the last analysed frame (1 or 2). */
    @Volatile var lastTiles = 0
        private set

    // Candidate / face scratch (source-normalized coordinates)
    private val candScore = FloatArray(MAX_CANDIDATES)
    private val candL = FloatArray(MAX_CANDIDATES)
    private val candT = FloatArray(MAX_CANDIDATES)
    private val candR = FloatArray(MAX_CANDIDATES)
    private val candB = FloatArray(MAX_CANDIDATES)
    private val candCls = IntArray(MAX_CANDIDATES)
    /** Skin share in each candidate's box (SkinTone.ratio, -1 = colour cannot decide). */
    private val candSkin = FloatArray(MAX_CANDIDATES)
    /** Body part of each candidate (TemporalConfirm.part): the NMS groups by it (2.7.0). */
    private val candPart = IntArray(MAX_CANDIDATES)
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

            var chosen: OrtSession? = null
            var chosenName = ""
            var chosenMs = Long.MAX_VALUE
            var choice = ModelChoice.NONE

            createSession(env, primaryOnnxAssetPath)?.let { s ->
                val ms = warmUp(s)
                if (ms >= 0) { chosen = s; chosenName = primaryOnnxAssetPath; chosenMs = ms; choice = ModelChoice.INT8 } else s.close()
            }
            if (chosen == null || chosenMs > INT8_SLOW_THRESHOLD_MS) {
                val primaryFailed = chosen == null
                createSession(env, fallbackOnnxAssetPath)?.let { s ->
                    val ms = warmUp(s)
                    if (ms >= 0 && ms < chosenMs) {
                        chosen?.close()
                        chosen = s; chosenName = fallbackOnnxAssetPath; chosenMs = ms
                        choice = if (primaryFailed) ModelChoice.FP32_FALLBACK else ModelChoice.FP32_FASTER
                    } else {
                        s.close()
                    }
                }
            }

            val session = chosen ?: return false
            bindIo(session)
            ortSession = session
            activeModelName = chosenName
            warmupMs = chosenMs
            modelChoice = choice
            consecutiveFailures = 0
            return true
        } catch (t: Throwable) {
            return false
        }
    }

    private fun createSession(env: OrtEnvironment, assetPath: String): OrtSession? {
        return try {
            val options = OrtSession.SessionOptions().apply {
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                setMemoryPatternOptimization(true)
                setCPUArenaAllocator(true)
                try { addNnapi() } catch (_: Exception) { }
                // 2 performance cores: 4+ threads cause core thrashing and thermal buildup
                setIntraOpNumThreads(2)
                setInterOpNumThreads(1)
            }
            val bytes = context.assets.open(assetPath).use { it.readBytes() }
            // Pinned at build time; an empty pin (model missing at build) skips the check.
            val expected = EXPECTED_SHA256[assetPath].orEmpty()
            if (expected.isNotEmpty() && sha256Hex(bytes) != expected) return null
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
     */
    @Synchronized
    fun detect(srcBitmap: Bitmap): SpatialDetectionResult {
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

        // Two overlapping tiles on a tall (or wide) screen, one on a squarer frame (FrameTiling).
        // The remote config or the thermal guard may allow only one.
        val srcW = srcBitmap.width
        val srcH = srcBitmap.height
        frameW = srcW.coerceAtLeast(1)
        frameH = srcH.coerceAtLeast(1)
        val tiles = min(FrameTiling.tileCount(srcW, srcH), min(tuning.tiles, thermal.tiles))
        lastTiles = tiles
        val vertical = srcH >= srcW
        val tileLen = if (tiles == 1) 0 else FrameTiling.tileLength(if (vertical) srcH else srcW)

        var inferenceFailed = false
        var detections: List<DetectedObject> = emptyList()
        temporal.begin(System.currentTimeMillis())
        try {
            var count = 0
            for (tile in 0 until tiles) {
                when {
                    tiles == 1 -> tileRect.set(0, 0, srcW, srcH)
                    vertical -> { val top = if (tile == 0) 0 else srcH - tileLen; tileRect.set(0, top, srcW, top + tileLen) }
                    else -> { val left = if (tile == 0) 0 else srcW - tileLen; tileRect.set(left, 0, left + tileLen, srcH) }
                }
                val g = prepareGeometry(tileRect.width(), tileRect.height())
                packTile(srcBitmap, g)
                runInference(session)
                count = collect(
                    g, count, logging,
                    offX = tileRect.left.toFloat() / srcW, offY = tileRect.top.toFloat() / srcH,
                    spanX = tileRect.width().toFloat() / srcW, spanY = tileRect.height().toFloat() / srcH
                )
            }
            detections = finish(count, logging, tuning, tiles)
            temporal.end()
            consecutiveFailures = 0
        } catch (t: Throwable) {
            // Fail-closed: signal the failure instead of returning an empty (safe-looking) result
            inferenceFailed = true
            temporal.reset()
            // 2.7.0 self-heal: a session that keeps failing is dropped; the next frame reloads it
            // in the background (the policy keeps the last masks meanwhile).
            if (++consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                consecutiveFailures = 0
                try { ortSession?.close() } catch (_: Throwable) { }
                ortSession = null
                activeModelName = ""
                lastLoadAttemptMs = 0L
            }
        }

        val latencyMs = (System.nanoTime() - startTime) / 1_000_000
        if (!inferenceFailed) {
            val tempC = PerformanceMonitor.metrics.value.batteryTempC
            thermal.addLatency(latencyMs, tiles)
            val allowed = thermal.update(tempC, PerformanceMonitor.thermalStatus)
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
            // alarms: a missed explicit region is worse than an extra mask. From 2.7.0 bare
            // genitalia/anus never are: a face in the same picture does not make them a portrait.
            if (best < 0.55f && !MaskRules.isExplicitExposed(cls) && isPortraitFalseAlarm(l, t, r, b, cls, best, faceCount)) continue

            var slot = count
            if (count >= MAX_CANDIDATES) {
                // Full: replace the weakest candidate if this one is stronger
                var minIdx = 0
                for (i in 1 until MAX_CANDIDATES) if (candScore[i] < candScore[minIdx]) minIdx = i
                if (candScore[minIdx] >= best) continue
                slot = minIdx
            } else {
                count++
            }
            candScore[slot] = best; candCls[slot] = cls; candPart[slot] = TemporalConfirm.part(cls)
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
        val app = foregroundApp

        val kept = DetectionMath.greedyNms(
            candScore, candL, candT, candR, candB, count, IOU_THRESHOLD, nmsOrder, nmsKeep, MAX_DETECTIONS, candPart
        )
        val result = ArrayList<DetectedObject>(kept)
        for (k in 0 until kept) {
            val i = nmsKeep[k]
            val cls = candCls[i]
            val score = candScore[i]
            val area = (candR[i] - candL[i]) * (candB[i] - candT[i])
            // Per-app rule (remote config, 2.6.0): only ever raises the class threshold.
            val th = AppRules.threshold(classThreshold[cls], tuning.boost(app, cls))
            val aspect = MaskRules.aspect((candR[i] - candL[i]) * frameW, (candB[i] - candT[i]) * frameH)
            var decision = MaskRules.decide(cls, score, area, candSkin[i], th, tuning, aspect)
            if (decision != MaskRules.BELOW) temporal.add(cls, candL[i], candT[i], candR[i], candB[i])
            if (decision == MaskRules.MASK && temporal.mustWait(
                    cls, score, SizeRule.threshold(th, area, tuning), tuning.confirmMargin,
                    candL[i], candT[i], candR[i], candB[i]
                )
            ) decision = MaskRules.SKIP_UNCONFIRMED
            if (logging) DetectionLog.record(cls, score, area, decision == MaskRules.MASK, candSkin[i], tiles, decision)
            if (decision != MaskRules.MASK) continue
            val category = mapNudeNetClassToCategory(cls) ?: continue
            result.add(
                DetectedObject(
                    category, score, RectF(candL[i], candT[i], candR[i], candB[i]), cls,
                    skin = candSkin[i], threshold = SizeRule.threshold(th, area, tuning)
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

    /**
     * 2.7.0: forgets the previous frame's boxes, e.g. when another app comes to the front, so a
     * box in the old app can never "confirm" a weak one in the new app.
     */
    @Synchronized
    fun resetTemporal() {
        temporal.reset()
    }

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
    }
}
