package com.childsafety.engine.ai

import com.childsafety.engine.metrics.PerformanceMonitor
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

    /** 2.7.0: median warm-up latency of the model (2.11.0: one model, ModelRuntime.MODEL_ASSET). */
    @Volatile var warmupMs: Long = -1L
        private set

    private var consecutiveFailures = 0
    // Frame size of the current detect() call, for the box shape in screen pixels.
    private var frameW = 1
    private var frameH = 1

    // 2.13.0: the two tiles of a frame run on the two ModelRuntime lanes at the same time. Each
    // lane owns its letterbox bitmap, packed pixels and candidate/face scratch, so the pack + run
    // + collect of tile i never touches anything tile 1-i also touches; the tensors and the
    // direct buffers belong to [ModelRuntime.lanes] and are guarded by the per-lane lock.
    private inner class TileLane(val index: Int) {
        val tileRect = Rect()
        val contentRect = Rect()
        var contentBitmap: Bitmap? = null
        var contentCanvas: Canvas? = null
        val contentPixels = IntArray(PLANE)
        val scalePaint = Paint(Paint.FILTER_BITMAP_FLAG)
        val candScore = FloatArray(MAX_CANDIDATES)
        val candL = FloatArray(MAX_CANDIDATES)
        val candT = FloatArray(MAX_CANDIDATES)
        val candR = FloatArray(MAX_CANDIDATES)
        val candB = FloatArray(MAX_CANDIDATES)
        val candCls = IntArray(MAX_CANDIDATES)
        val candSkin = FloatArray(MAX_CANDIDATES)
        val candSpread = FloatArray(MAX_CANDIDATES)
        val candEdge = FloatArray(MAX_CANDIDATES)
        val candPart = IntArray(MAX_CANDIDATES)
        val faceL = FloatArray(MAX_FACES)
        val faceT = FloatArray(MAX_FACES)
        val faceR = FloatArray(MAX_FACES)
        val faceB = FloatArray(MAX_FACES)
        var candCount = 0
        var faceCount = 0
    }

    private val tileLanes = arrayOf(TileLane(0), TileLane(1))

    /** Two daemon workers, one per lane; detect() submits one task per tile and joins them. */
    private val tilePool = java.util.concurrent.Executors.newFixedThreadPool(2) { r ->
        Thread(r).apply { isDaemon = true; name = "sf-tile" }
    }

    /** Set by [prepareGeometry] on a geometry change; each lane then resets its own padding. */
    @Volatile private var paddingDirty = true

    private val normLookup = FloatArray(256) { it * (1.0f / 255.0f) }
    private var geometry: LetterboxGeometry? = null

    private val classThreshold = FloatArray(NUM_CLASSES) { getPerClassThreshold(it) }

    private val temporal = TemporalConfirm()

    /** Tiles used on the last analysed frame (1 or 2). */
    @Volatile var lastTiles = 0
        private set

    // Frame-level candidate / face arrays: the merge target the NMS and the mask rules read.
    // The per-lane scratch (TileLane) feeds them in mergeLanes() (2.13.0).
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
     * Borrows the process-wide model session (see [ModelRuntime]): the first call loads the one
     * model ([ModelRuntime.MODEL_ASSET]) — with the remembered thread count when possible,
     * otherwise measuring 2 vs 1 threads — and later calls (after a MediaProjectionService
     * restart) return at once. Must be called off the main thread.
     */
    @Synchronized
    fun ensureLoaded(): Boolean {
        if (ModelRuntime.isReady()) {
            adoptRuntime()
            return true
        }
        val ok = try {
            ModelRuntime.ensureLoaded(context)
        } catch (t: Throwable) {
            false
        }
        if (!ok) return false
        adoptRuntime()
        geometry = null
        consecutiveFailures = 0
        return true
    }

    /** Mirrors the runtime's state into the public fields the Metrics screen reads. */
    private fun adoptRuntime() {
        if (!borrowed) {
            ModelRuntime.borrow()
            borrowed = true
        }
        activeModelName = ModelRuntime.activeAssetPath
        warmupMs = ModelRuntime.warmupMs
    }

    private fun prepareGeometry(srcW: Int, srcH: Int): LetterboxGeometry {
        geometry?.let { if (it.matches(srcW, srcH)) return it }
        val g = LetterboxGeometry(srcW, srcH, INPUT_SIZE)
        tileLanes.forEach { lane ->
            lane.contentBitmap?.let { if (!it.isRecycled) it.recycle() }
            val bmp = Bitmap.createBitmap(g.drawWidth, g.drawHeight, Bitmap.Config.ARGB_8888)
            lane.contentBitmap = bmp
            lane.contentCanvas = Canvas(bmp)
            lane.contentRect.set(0, 0, g.drawWidth, g.drawHeight)
        }
        // Letterbox gray is written by each lane inside its own lock (2.13.0), not here.
        paddingDirty = true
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
        // mirrors the runtime's state before its first frame.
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
        // 2.12.0: only the remote config may allow one; there is no thermal guard any more.
        // 2.13.0: the two tiles run on the two ModelRuntime lanes at the same time.
        val srcW = srcBitmap.width
        val srcH = srcBitmap.height
        frameW = srcW.coerceAtLeast(1)
        frameH = srcH.coerceAtLeast(1)
        val tiles = min(FrameTiling.tileCount(srcW, srcH), tuning.tiles)
        lastTiles = tiles
        val vertical = srcH >= srcW
        val tileLen = if (tiles == 1) 0 else FrameTiling.tileLength(if (vertical) srcH else srcW)

        var inferenceFailed = false
        var detections: List<DetectedObject> = emptyList()
        tileLanes.forEach { it.candCount = 0; it.faceCount = 0 }
        // Lab mode keeps its own history out of the live one: a photo must never confirm, unconfirm
        // or reset the temporal state of the running screen (GEMINI.md §12).
        if (lab == null) temporal.begin(System.currentTimeMillis())

        // Both tiles have the same dimensions, so one geometry serves the whole frame; on a
        // change each lane resets its own padding inside its lock (paddingDirty).
        val tileW = if (tiles == 1) srcW else tileLen
        val tileH = if (tiles == 1) srcH else if (vertical) tileLen else srcH
        val g = prepareGeometry(tileW, tileH)

        val futures = ArrayList<java.util.concurrent.Future<*>>(tiles)
        try {
            for (tile in 0 until tiles) {
                val lane = tileLanes[tile]
                when {
                    tiles == 1 -> lane.tileRect.set(0, 0, srcW, srcH)
                    vertical -> { val top = if (tile == 0) 0 else srcH - tileLen; lane.tileRect.set(0, top, srcW, top + tileLen) }
                    else -> { val left = if (tile == 0) 0 else srcW - tileLen; lane.tileRect.set(left, 0, left + tileLen, srcH) }
                }
                val offX = lane.tileRect.left.toFloat() / srcW
                val offY = lane.tileRect.top.toFloat() / srcH
                val spanX = lane.tileRect.width().toFloat() / srcW
                val spanY = lane.tileRect.height().toFloat() / srcH
                val admitLow = logging || lab != null
                if (tiles == 1) {
                    // One tile: run inline on the analysis thread, no pool hop.
                    laneTask(lane, srcBitmap, g, offX, offY, spanX, spanY, admitLow)
                } else {
                    futures.add(tilePool.submit { laneTask(lane, srcBitmap, g, offX, offY, spanX, spanY, admitLow) })
                }
            }
            // Join every submitted task even when one failed: a task may still hold its lane
            // lock, and the self-heal below must never close a session that is mid-run.
            var firstError: Throwable? = null
            for (f in futures) {
                try { f.get() } catch (e: Throwable) { if (firstError == null) firstError = e.cause ?: e }
            }
            firstError?.let { throw it }

            val count = mergeLanes(tiles)
            detections = finish(count, logging, tuning, tiles, lab)
            paddingDirty = false
            if (lab == null) temporal.end()
            consecutiveFailures = 0
        } catch (t: Throwable) {
            // Fail-closed: signal the failure instead of returning an empty (safe-looking) result
            inferenceFailed = true
            // Wait out any still-running lane task before the self-heal can touch the sessions.
            for (f in futures) { try { f.get() } catch (_: Throwable) { } }
            if (lab == null) temporal.reset()
            // 2.7.0 self-heal: a session that keeps failing is dropped; the next frame reloads it
            // in the background (the policy keeps the last masks meanwhile). From 2.8.0 the drop
            // also clears the ModelRuntime session and the remembered thread count; from 2.11.0
            // the reload reads the same single model again (re-verified by its SHA-256).
            if (++consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                consecutiveFailures = 0
                ModelRuntime.invalidate(context)
                borrowed = false
                activeModelName = ""
                warmupMs = -1L
                lastLoadAttemptMs = 0L
            }
        }

        val latencyMs = (System.nanoTime() - startTime) / 1_000_000
        if (!inferenceFailed) {
            // 2.12.0: no thermal guard. "Allowed" is only the remote config's tile cap; the
            // display p90 is computed in PerformanceMonitor from its own latency ring.
            PerformanceMonitor.setTiles(tiles, tuning.tiles)
            if (logging) DetectionLog.latency(latencyMs, PerformanceMonitor.metrics.value.batteryTempC, tuning.tiles)
        }
        return SpatialDetectionResult(detections, latencyMs, inferenceFailed)
    }

    /**
     * One tile's full critical section on its lane: padding reset (when the geometry changed),
     * pack, run, collect into the lane's own scratch. Runs on a [tilePool] worker for two-tile
     * frames (both lanes at once) or inline on the analysis thread for single-tile frames. The
     * lane lock is the same object any other detector instance takes, so the live path and a
     * Proof Room photo can never interleave on one lane's tensors (2.13.0).
     */
    private fun laneTask(
        lane: TileLane, srcBitmap: Bitmap, g: LetterboxGeometry,
        offX: Float, offY: Float, spanX: Float, spanY: Float, admitLow: Boolean
    ) {
        synchronized(ModelRuntime.laneLock(lane.index)) {
            if (paddingDirty) ModelRuntime.resetPadding(lane.index)
            packTile(lane, srcBitmap, g)
            // The runtime swallows the native exception and answers false; re-throwing keeps the
            // detect() failure path (fail-closed + self-heal counter) exactly as it was.
            if (!ModelRuntime.runLane(lane.index)) throw IllegalStateException("inference failed")
            collectLane(lane, g, admitLow, offX, offY, spanX, spanY)
        }
    }

    /**
     * Scales [lane.tileRect] of the frame into the lane's letterbox content and packs it as
     * normalized CHW straight into that lane's input buffer. The padding area is written inside
     * [laneTask] once per geometry change, so only the content rect is touched here; absolute
     * puts keep the buffer position untouched and nothing is allocated or copied (GEMINI.md §3B).
     */
    private fun packTile(lane: TileLane, srcBitmap: Bitmap, g: LetterboxGeometry) {
        val bmp = lane.contentBitmap!!
        lane.contentCanvas!!.drawBitmap(srcBitmap, lane.tileRect, lane.contentRect, lane.scalePaint)
        val dw = g.drawWidth
        val dh = g.drawHeight
        val pixels = lane.contentPixels
        bmp.getPixels(pixels, 0, dw, 0, 0, dw, dh)
        val buf = ModelRuntime.lanes[lane.index].inputBuffer
        val lut = normLookup
        var src = 0
        for (y in 0 until dh) {
            var dst = (y + g.padY) * INPUT_SIZE + g.padX
            for (x in 0 until dw) {
                val px = pixels[src++]
                buf.put(dst, lut[(px shr 16) and 0xFF])
                buf.put(PLANE + dst, lut[(px shr 8) and 0xFF])
                buf.put(2 * PLANE + dst, lut[px and 0xFF])
                dst++
            }
        }
    }

    /**
     * Adds this lane's tile's candidates to the lane's own scratch (frame-normalized coordinates:
     * the tile spans [offX, offX + spanX] x [offY, offY + spanY]). The raw output is read straight
     * from the lane's direct output buffer with absolute `get(index)` calls: an absolute get
     * neither moves the position nor copies anything, so the ~600 KB (18 x 2100 floats) heap copy
     * of 2.7.0 is gone (2.8.0). Runs inside the lane lock, on a [tilePool] worker.
     *
     * The portrait false-alarm check is deliberately NOT here: it must see the faces of BOTH
     * tiles, and the lanes run concurrently — it is applied in [mergeLanes] instead. Everything
     * else is the exact per-tile logic the single-lane collect always did.
     */
    private fun collectLane(
        lane: TileLane, g: LetterboxGeometry, admitLow: Boolean,
        offX: Float, offY: Float, spanX: Float, spanY: Float
    ) {
        val out = ModelRuntime.lanes[lane.index].outputBuffer
        val n = NUM_ANCHORS

        // Pass 1: faces (for portrait false-alarm suppression), into the lane's list. The overlap
        // region shows the same face in both tiles; cross-tile duplicates are removed in
        // [mergeLanes], this pass only removes the ones this tile collected twice.
        for (col in 0 until n) {
            val faceScore = max(out.get((4 + 1) * n + col), out.get((4 + 12) * n + col))
            if (faceScore >= FACE_THRESHOLD && lane.faceCount < MAX_FACES) {
                val cx = out.get(col); val cy = out.get(n + col)
                val w = out.get(2 * n + col); val h = out.get(3 * n + col)
                val l = offX + g.toNormX(cx - w / 2f) * spanX
                val t = offY + g.toNormY(cy - h / 2f) * spanY
                val r = offX + g.toNormX(cx + w / 2f) * spanX
                val b = offY + g.toNormY(cy + h / 2f) * spanY
                if (isDuplicateFaceIn(lane, l, t, r, b)) continue
                lane.faceL[lane.faceCount] = l
                lane.faceT[lane.faceCount] = t
                lane.faceR[lane.faceCount] = r
                lane.faceB[lane.faceCount] = b
                lane.faceCount++
            }
        }

        // Pass 2: sensitive candidates, early-rejected by per-class threshold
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

            val count = lane.candCount
            var slot = count
            if (count >= MAX_CANDIDATES) {
                // Full: replace the weakest candidate if this one is stronger
                var minIdx = 0
                for (i in 1 until MAX_CANDIDATES) if (lane.candScore[i] < lane.candScore[minIdx]) minIdx = i
                if (lane.candScore[minIdx] >= best) continue
                slot = minIdx
            } else {
                lane.candCount++
            }
            lane.candScore[slot] = best; lane.candCls[slot] = cls; lane.candPart[slot] = TemporalConfirm.part(cls)
            lane.candL[slot] = l; lane.candT[slot] = t; lane.candR[slot] = r; lane.candB[slot] = b
            // Box measures on this lane's letterbox content (contentPixels holds this tile's
            // pixels): model space minus the padding, stride drawWidth. The three measures share
            // the same clamped box, so skin, flatness and edge density describe the same pixels.
            val dw = g.drawWidth
            val dh = g.drawHeight
            val x0 = (cx - w / 2f - g.padX).toInt().coerceIn(0, dw)
            val y0 = (cy - h / 2f - g.padY).toInt().coerceIn(0, dh)
            val x1 = (cx + w / 2f - g.padX).toInt().coerceIn(0, dw)
            val y1 = (cy + h / 2f - g.padY).toInt().coerceIn(0, dh)
            lane.candSkin[slot] = SkinTone.ratio(lane.contentPixels, dw, x0, y0, x1, y1)
            lane.candSpread[slot] = SkinTone.spread(lane.contentPixels, dw, x0, y0, x1, y1)
            lane.candEdge[slot] = EdgeDensity.ratio(lane.contentPixels, dw, x0, y0, x1, y1)
        }
    }

    /**
     * 2.8.0: true when [l, t, r, b] (normalized) is the same face as one already collected for
     * this frame. The two tiles overlap by 10% (FrameTiling), so the overlap's faces arrive twice;
     * without this they would fill MAX_FACES and change the portrait rule's verdict. Pure
     * arithmetic over at most MAX_FACES boxes, no allocation. Lane-local variant used by
     * [collectLane]; the frame-level one below is used by [mergeLanes].
     */
    private fun isDuplicateFaceIn(lane: TileLane, l: Float, t: Float, r: Float, b: Float): Boolean {
        for (f in 0 until lane.faceCount) {
            if (DetectionMath.iou(lane.faceL[f], lane.faceT[f], lane.faceR[f], lane.faceB[f], l, t, r, b) > FACE_DEDUP_IOU) return true
        }
        return false
    }

    private fun isDuplicateFace(l: Float, t: Float, r: Float, b: Float): Boolean {
        for (f in 0 until faceCount) {
            if (DetectionMath.iou(faceL[f], faceT[f], faceR[f], faceB[f], l, t, r, b) > FACE_DEDUP_IOU) return true
        }
        return false
    }

    /**
     * Merges the per-lane scratch into the frame-level arrays the NMS and the mask rules read
     * (2.13.0). Faces first, in tile order, de-duplicated against the merged list (the 10% tile
     * overlap shows the same face twice); then the candidates with the portrait false-alarm rule,
     * which needs the full merged face list and therefore runs here, on the analysis thread,
     * instead of inside the concurrent lane tasks. Insertion keeps the old replace-the-weakest
     * cap at [MAX_CANDIDATES], so [finish] is unchanged. Returns the merged candidate count.
     */
    private fun mergeLanes(tileCount: Int): Int {
        faceCount = 0
        for (t in 0 until tileCount) {
            val lane = tileLanes[t]
            for (f in 0 until lane.faceCount) {
                if (faceCount >= MAX_FACES) break
                val l = lane.faceL[f]; val tp = lane.faceT[f]; val r = lane.faceR[f]; val b = lane.faceB[f]
                if (t > 0 && isDuplicateFace(l, tp, r, b)) continue
                faceL[faceCount] = l; faceT[faceCount] = tp; faceR[faceCount] = r; faceB[faceCount] = b
                faceCount++
            }
        }
        var count = 0
        for (t in 0 until tileCount) {
            val lane = tileLanes[t]
            for (i in 0 until lane.candCount) {
                val best = lane.candScore[i]
                val cls = lane.candCls[i]
                val l = lane.candL[i]; val tp = lane.candT[i]; val r = lane.candR[i]; val b = lane.candB[i]
                // High-confidence detections are never suppressed as portrait false alarms: a
                // missed explicit region is worse than an extra mask. From 2.7.0 bare
                // genitalia/anus never are: a face in the same picture does not make them a
                // portrait. (Deferred from collectLane: needs both tiles' faces.)
                if (best < 0.55f && !MaskRules.isExplicitExposed(cls) &&
                    isPortraitFalseAlarm(l, tp, r, b, cls, best, faceCount)
                ) continue
                var slot = count
                if (count >= MAX_CANDIDATES) {
                    // Full: replace the weakest candidate if this one is stronger
                    var minIdx = 0
                    for (k in 1 until MAX_CANDIDATES) if (candScore[k] < candScore[minIdx]) minIdx = k
                    if (candScore[minIdx] >= best) continue
                    slot = minIdx
                } else {
                    count++
                }
                candScore[slot] = best; candCls[slot] = cls; candPart[slot] = lane.candPart[i]
                candL[slot] = l; candT[slot] = tp; candR[slot] = r; candB[slot] = b
                candSkin[slot] = lane.candSkin[i]
                candSpread[slot] = lane.candSpread[i]
                candEdge[slot] = lane.candEdge[i]
            }
        }
        return count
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
        consecutiveFailures = 0
        faceCount = 0
        tileLanes.forEach { lane ->
            lane.contentBitmap?.let { if (!it.isRecycled) it.recycle() }
            lane.contentBitmap = null
            lane.contentCanvas = null
        }
        geometry = null
    }
}
