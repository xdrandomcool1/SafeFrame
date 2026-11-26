package com.childsafety.engine.ai

import com.childsafety.engine.metrics.PerformanceMonitor
import com.childsafety.engine.metrics.PerfBreakdown
import com.childsafety.engine.telemetry.DecisionLedger
import com.childsafety.engine.telemetry.DetectionLog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.childsafety.engine.policy.SafetyCategory
import kotlin.math.max
import kotlin.math.min

/**
 * Tier 2: NudeNet YOLOv8 spatial detector.
 *
 * Fixed 320x320 letterboxed input (2100 anchors). All per-frame buffers (pixel scratch,
 * candidate arrays) are pre-allocated; the ONNX session, its tensors and the direct
 * input/output buffers live in [ModelRuntime] for the whole process (2.8.0), so this class
 * only packs the tile into the shared input buffer and reads the raw output back. The hot
 * path does not allocate except for the (small) final detection list.
 */
class PreciseSpatialDetector(
    private val context: Context,
    private val primaryOnnxAssetPath: String = "models/nudenet_320n_int8.onnx",
    private val fallbackOnnxAssetPath: String = "models/nudenet_320n.onnx",
    val defaultConfidenceThreshold: Float = 0.35f
) {
    companion object {
        const val INPUT_SIZE = ModelRuntime.INPUT_SIZE
        private const val NUM_ANCHORS = ModelRuntime.NUM_ANCHORS
        private const val NUM_CLASSES = ModelRuntime.NUM_CLASSES
        private const val PLANE = ModelRuntime.PLANE

        private const val MAX_DETECTIONS = 60
        private const val MAX_CANDIDATES = 256
        private const val MAX_FACES = 32
        /** Package in front (set by the frame processor), for the per-app rules. */
        @Volatile
        var foregroundApp: String = ""

        private const val IOU_THRESHOLD = 0.45f
        private const val FACE_THRESHOLD = 0.25f
        /** 2.8.0: the same face found in both overlapping tiles is collected once (IoU, normalized). */
        private const val FACE_DEDUP_IOU = 0.5f
        private val SENSITIVE_CLASSES = intArrayOf(0, 2, 3, 4, 5, 6, 13, 14, 15, 16, 17)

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

        fun sha256Hex(bytes: ByteArray): String = ModelRuntime.sha256Hex(bytes)
    }

    private var lastLoadAttemptMs = 0L
    @Volatile private var loadInProgress = false
    /** Whether this detector holds a borrow on the process-wide [ModelRuntime] session. */
    private var borrowed = false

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

    // Input/output: the direct buffers (and the tensors wrapping them) are process-wide in
    // ModelRuntime. packTile writes the tile straight into inputBuffer and collect reads the raw
    // output straight from outputBuffer with absolute gets, so neither side copies or allocates.
    // ModelRuntime.run() lands the output in outputBuffer on both paths (pinned, and the fallback
    // run copied from the result tensor), so there is no separate heap copy to keep in sync.
    private val inputBuffer = ModelRuntime.inputBuffer
    private val outputBuffer = ModelRuntime.outputBuffer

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
    /** 2.8.0: luma spread of the box (SkinTone.spread, -1 = no information): flat fill = clothing. */
    private val candSpread = FloatArray(MAX_CANDIDATES)
    /** 2.8.0: edge density of the box (EdgeDensity.ratio, -1 = no information): text and icons. */
    private val candEdge = FloatArray(MAX_CANDIDATES)
    /** Body part of each candidate (TemporalConfirm.part): the NMS groups by it (2.7.0). */
    private val candPart = IntArray(MAX_CANDIDATES)
    private val nmsOrder = IntArray(MAX_CANDIDATES)
    private val nmsKeep = IntArray(MAX_DETECTIONS)
    // Faces of the current frame, collected from every tile (2.8.0: de-duplicated across tiles).
    private var faceCount = 0
    private val faceL = FloatArray(MAX_FACES)
    private val faceT = FloatArray(MAX_FACES)
    private val faceR = FloatArray(MAX_FACES)
    private val faceB = FloatArray(MAX_FACES)

    fun isModelLoaded(): Boolean = ModelRuntime.isReady()

    /**
     * Borrows the process-wide model session (see [ModelRuntime]): the first call loads it — from
     * the remembered choice when possible, otherwise with the INT8/FP32 race — and later calls
     * (after a MediaProjectionService restart) return at once. Must be called off the main thread.
     */
    @Synchronized
    fun ensureLoaded(): Boolean {
        if (ModelRuntime.isReady()) {
            adoptRuntime()
            return true
        }
        val ok = try {
            ModelRuntime.ensureLoaded(context, primaryOnnxAssetPath, fallbackOnnxAssetPath)
        } catch (t: Throwable) {
            false
        }
        if (!ok) return false
        adoptRuntime()
        geometry = null
        consecutiveFailures = 0
        return true
    }

    /** Mirrors the runtime's choice into the public fields the Metrics screen reads. */
    private fun adoptRuntime() {
        if (!borrowed) {
            ModelRuntime.borrow()
            borrowed = true
        }
        activeModelName = ModelRuntime.activeAssetPath
        warmupMs = ModelRuntime.warmupMs
        modelChoice = when (ModelRuntime.modelChoice) {
            ModelRuntime.ModelChoice.INT8 -> ModelChoice.INT8
            ModelRuntime.ModelChoice.FP32_FASTER -> ModelChoice.FP32_FASTER
            ModelRuntime.ModelChoice.FP32_FALLBACK -> ModelChoice.FP32_FALLBACK
            ModelRuntime.ModelChoice.NONE -> ModelChoice.NONE
        }
    }

    /**
     * Runs the session on the shared buffers. On success the raw output is readable from
     * [outputBuffer]; the pinned-output path leaves it there without any copy.
     */
    private fun runInference() {
        // The runtime swallows the native exception and answers false; re-throwing keeps the
        // detect() failure path (fail-closed + self-heal counter) exactly as it was.
        if (!ModelRuntime.run()) throw IllegalStateException("inference failed")
    }

    private fun prepareGeometry(srcW: Int, srcH: Int): LetterboxGeometry {
        geometry?.let { if (it.matches(srcW, srcH)) return it }
        val g = LetterboxGeometry(srcW, srcH, INPUT_SIZE)
        // Letterbox gray, written once per geometry change (never per frame).
        ModelRuntime.resetPadding()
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
    /**
     * 2.10.0 (competition): the same analysis, but every NMS survivor's decision trace is appended
     * to [lab] instead of being discarded. Used only by [DetectorLab] (the Proof Room).
     *
     * Lab mode deliberately diverges from the live path in three ways, all of them required:
     *  - it never writes the detection log (a photo is not a screen, it must not pollute the tuning
     *    statistics the relay collects);
     *  - it never touches the temporal-confirm history (that history belongs to the live screen, and
     *    a photo confirming or poisoning a live box would change real masking behaviour);
     *  - it reports every candidate, including the ones under the class threshold, because the
     *    point of the screen is to show the skips too.
     */
    fun detect(srcBitmap: Bitmap, lab: MutableList<BoxExplanation>?): SpatialDetectionResult =
        detectInternal(srcBitmap, lab)

    fun detect(srcBitmap: Bitmap): SpatialDetectionResult = detectInternal(srcBitmap, null)

    private fun detectInternal(srcBitmap: Bitmap, lab: MutableList<BoxExplanation>?): SpatialDetectionResult {
        val startTime = System.nanoTime()

        if (!ModelRuntime.isReady()) {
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
        // A detector built after the process-wide session was already loaded (service restart)
        // mirrors the runtime's choice before its first frame.
        if (!borrowed || activeModelName.isEmpty()) adoptRuntime()

        val logging = lab == null && DetectionLog.enabled
        // 2.10.0: the local ledger counts every analysed screen frame, whether or not the tuning
        // log is on. A Proof Room photo is not a screen frame, so it is excluded (lab != null).
        if (lab == null) DecisionLedger.frame()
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
        faceCount = 0 // one face list per frame, shared by both tiles (deduplicated in collect)
        // Lab mode keeps its own history out of the live one: a photo must never confirm, unconfirm
        // or reset the temporal state of the running screen (GEMINI.md §12).
        if (lab == null) temporal.begin(System.currentTimeMillis())
        try {
            var count = 0
            // 2.8.0 stage timing (PerfBreakdown): the single "Latency" number cannot say whether a
            // slow frame is the pack or the model, and every optimisation needs that split.
            var packNs = 0L
            var inferNs = 0L
            val postStart = System.nanoTime()
            for (tile in 0 until tiles) {
                when {
                    tiles == 1 -> tileRect.set(0, 0, srcW, srcH)
                    vertical -> { val top = if (tile == 0) 0 else srcH - tileLen; tileRect.set(0, top, srcW, top + tileLen) }
                    else -> { val left = if (tile == 0) 0 else srcW - tileLen; tileRect.set(left, 0, left + tileLen, srcH) }
                }
                val g = prepareGeometry(tileRect.width(), tileRect.height())
                // 2.10.0: the tensors are process-wide, so pack + run + collect is one critical
                // section. A second detector (the Proof Room) has its own scratch arrays but must
                // never read these tensors while this frame is writing them.
                synchronized(ModelRuntime.inferenceLock) {
                    var t0 = System.nanoTime()
                    packTile(srcBitmap, g)
                    packNs += System.nanoTime() - t0
                    t0 = System.nanoTime()
                    runInference()
                    inferNs += System.nanoTime() - t0
                    count = collect(
                        g, count, logging, admitLow = logging || lab != null,
                        offX = tileRect.left.toFloat() / srcW, offY = tileRect.top.toFloat() / srcH,
                        spanX = tileRect.width().toFloat() / srcW, spanY = tileRect.height().toFloat() / srcH
                    )
                }
            }
            detections = finish(count, logging, tuning, tiles, lab)
            PerfBreakdown.pack(packNs / 1_000_000)
            PerfBreakdown.infer(inferNs / 1_000_000)
            PerfBreakdown.post((System.nanoTime() - postStart) / 1_000_000)
            if (lab == null) temporal.end()
            consecutiveFailures = 0
        } catch (t: Throwable) {
            // Fail-closed: signal the failure instead of returning an empty (safe-looking) result
            inferenceFailed = true
            if (lab == null) temporal.reset()
            // 2.7.0 self-heal: a session that keeps failing is dropped; the next frame reloads it
            // in the background (the policy keeps the last masks meanwhile). From 2.8.0 the drop
            // also clears the ModelRuntime session and the remembered choice, so the retry races
            // again instead of pinning the same model that keeps failing.
            if (++consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                consecutiveFailures = 0
                ModelRuntime.invalidate(context)
                borrowed = false
                activeModelName = ""
                warmupMs = -1L
                modelChoice = ModelChoice.NONE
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

    /**
     * Scales [tileRect] of the frame into the letterbox content and packs it as normalized CHW
     * straight into the shared input buffer. The padding area was written by [prepareGeometry]
     * (once per geometry change), so only the content rect is touched here; absolute puts keep
     * the buffer position untouched and nothing is allocated or copied (GEMINI.md §3B).
     */
    private fun packTile(srcBitmap: Bitmap, g: LetterboxGeometry) {
        val bmp = contentBitmap!!
        contentCanvas!!.drawBitmap(srcBitmap, tileRect, contentRect, scalePaint)
        val dw = g.drawWidth
        val dh = g.drawHeight
        bmp.getPixels(contentPixels, 0, dw, 0, 0, dw, dh)
        val buf = inputBuffer
        val lut = normLookup
        var src = 0
        for (y in 0 until dh) {
            var dst = (y + g.padY) * INPUT_SIZE + g.padX
            for (x in 0 until dw) {
                val px = contentPixels[src++]
                buf.put(dst, lut[(px shr 16) and 0xFF])
                buf.put(PLANE + dst, lut[(px shr 8) and 0xFF])
                buf.put(2 * PLANE + dst, lut[px and 0xFF])
                dst++
            }
        }
    }

    /**
     * Adds this tile's candidates to the shared candidate arrays (frame-normalized coordinates:
     * the tile spans [offX, offX + spanX] x [offY, offY + spanY]). Returns the new count.
     *
     * The raw output is read straight from the direct [outputBuffer] with absolute `get(index)`
     * calls: an absolute get neither moves the position nor copies anything, so the ~600 KB
     * (18 x 2100 floats) heap copy of 2.7.0 is gone (2.8.0).
     */
    private fun collect(
        g: LetterboxGeometry, countIn: Int, logging: Boolean, admitLow: Boolean,
        offX: Float, offY: Float, spanX: Float, spanY: Float
    ): Int {
        val out = outputBuffer
        val n = NUM_ANCHORS

        // Pass 1: faces (for portrait false-alarm suppression). Both tiles feed one frame-level
        // list; the overlap region shows the same face twice, so a face that already is in the
        // list (IoU > FACE_DEDUP_IOU) is skipped instead of eating MAX_FACES slots.
        for (col in 0 until n) {
            val faceScore = max(out.get((4 + 1) * n + col), out.get((4 + 12) * n + col))
            if (faceScore >= FACE_THRESHOLD && faceCount < MAX_FACES) {
                val cx = out.get(col); val cy = out.get(n + col)
                val w = out.get(2 * n + col); val h = out.get(3 * n + col)
                val l = offX + g.toNormX(cx - w / 2f) * spanX
                val t = offY + g.toNormY(cy - h / 2f) * spanY
                val r = offX + g.toNormX(cx + w / 2f) * spanX
                val b = offY + g.toNormY(cy + h / 2f) * spanY
                if (isDuplicateFace(l, t, r, b)) continue
                faceL[faceCount] = l
                faceT[faceCount] = t
                faceR[faceCount] = r
                faceB[faceCount] = b
                faceCount++
            }
        }

        // Pass 2: sensitive candidates, early-rejected by per-class threshold
        var count = countIn
        for (col in 0 until n) {
            var best = 0f
            var cls = -1
            for (c in SENSITIVE_CLASSES) {
                val s = out.get((4 + c) * n + col)
                if (s > best) { best = s; cls = c }
            }
            // With the detection log on, weaker candidates are kept too (logged, never masked).
            // The Proof Room (2.10.0) does the same without logging: showing the boxes the model
            // nearly masked is the whole point of that screen.
            if (cls == -1 || best < (if (admitLow) min(DetectionLog.LOG_MIN_SCORE, classThreshold[cls]) else classThreshold[cls])) continue

            val cx = out.get(col); val cy = out.get(n + col)
            val w = out.get(2 * n + col); val h = out.get(3 * n + col)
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
            // Box measures on this tile's letterbox content (contentPixels holds it until the next
            // tile is packed): model space minus the padding, stride drawWidth. The three measures
            // share the same clamped box, so skin, flatness and edge density describe the same pixels.
            val dw = g.drawWidth
            val dh = g.drawHeight
            val x0 = (cx - w / 2f - g.padX).toInt().coerceIn(0, dw)
            val y0 = (cy - h / 2f - g.padY).toInt().coerceIn(0, dh)
            val x1 = (cx + w / 2f - g.padX).toInt().coerceIn(0, dw)
            val y1 = (cy + h / 2f - g.padY).toInt().coerceIn(0, dh)
            candSkin[slot] = SkinTone.ratio(contentPixels, dw, x0, y0, x1, y1)
            candSpread[slot] = SkinTone.spread(contentPixels, dw, x0, y0, x1, y1)
            candEdge[slot] = EdgeDensity.ratio(contentPixels, dw, x0, y0, x1, y1)
        }
        return count
    }

    /**
     * 2.8.0: true when [l, t, r, b] (normalized) is the same face as one already collected for
     * this frame. The two tiles overlap by 10% (FrameTiling), so the overlap's faces arrive twice;
     * without this they would fill MAX_FACES and change the portrait rule's verdict. Pure
     * arithmetic over at most MAX_FACES boxes, no allocation.
     */
    private fun isDuplicateFace(l: Float, t: Float, r: Float, b: Float): Boolean {
        for (f in 0 until faceCount) {
            if (DetectionMath.iou(faceL[f], faceT[f], faceR[f], faceB[f], l, t, r, b) > FACE_DEDUP_IOU) return true
        }
        return false
    }

    /**
     * One NMS over every tile's candidates (overlap duplicates collapse), then per survivor the
     * class threshold, the size rule and the skin check (MaskRules), and the log.
     */
    private fun finish(
        count: Int, logging: Boolean, tuning: DetectionTuning, tiles: Int,
        lab: MutableList<BoxExplanation>? = null
    ): List<DetectedObject> {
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
            // 2.8.0 rules (all off by default through MaskRules' defaults): a box in the status/nav
            // bar, a flat skin-coloured fill (clothing), and a small high-edge box (text, icons).
            val chrome = ScreenBands.isInChrome(candT[i], candB[i], frameW.toFloat() / frameH)
            var decision = MaskRules.decide(
                cls, score, area, candSkin[i], th, tuning, aspect,
                spread = candSpread[i], edgeDensity = candEdge[i], chrome = chrome
            )
            if (lab == null) {
                if (decision != MaskRules.BELOW) temporal.add(cls, candL[i], candT[i], candR[i], candB[i])
                if (decision == MaskRules.MASK && temporal.mustWait(
                        cls, score, SizeRule.threshold(th, area, tuning), tuning.confirmMargin,
                        candL[i], candT[i], candR[i], candB[i]
                    )
                ) decision = MaskRules.SKIP_UNCONFIRMED
            }
            if (logging) DetectionLog.record(cls, score, area, decision == MaskRules.MASK, candSkin[i], tiles, decision)
            // 2.10.0: the local decision ledger. Always on, never uploaded, never persisted — it is
            // the wall the parent can scroll through in the Decision Ledger screen. The Proof Room
            // (lab != null) is a photo, not the screen, so it stays out of the ledger.
            if (lab == null) DecisionLedger.record(cls, score, area, candSkin[i], decision)
            if (lab != null) {
                // 2.10.0: the trace the live path throws away. Allocated only for a photo.
                lab.add(
                    BoxExplanation(
                        classId = cls, score = score, area = area, skin = candSkin[i],
                        threshold = th, required = SizeRule.threshold(th, area, tuning),
                        aspect = aspect, decision = decision,
                        box = RectF(candL[i], candT[i], candR[i], candB[i])
                    )
                )
            }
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

    /**
     * Releases this detector's per-instance resources (letterbox bitmap, geometry).
     *
     * From 2.8.0 it deliberately does NOT close the OrtSession: the session, the OrtEnvironment
     * and the tensors belong to [ModelRuntime] and outlive MediaProjectionService restarts, which
     * is the whole point (a restart would otherwise re-read the model asset and re-run graph
     * optimization). Only a process teardown or a model-integrity failure frees them.
     */
    @Synchronized
    fun close() {
        if (borrowed) {
            ModelRuntime.releaseBorrow()
            borrowed = false
        }
        activeModelName = ""
        warmupMs = -1L
        modelChoice = ModelChoice.NONE
        consecutiveFailures = 0
        faceCount = 0
        contentBitmap?.let { if (!it.isRecycled) it.recycle() }
        contentBitmap = null
        contentCanvas = null
        geometry = null
    }
}
