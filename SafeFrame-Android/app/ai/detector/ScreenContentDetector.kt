package com.childsafety.engine.ai

import com.childsafety.engine.metrics.PerformanceMonitor
import com.childsafety.engine.metrics.StageTimes
import com.childsafety.engine.telemetry.DecisionLedger
import com.childsafety.engine.telemetry.DetectionLog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.childsafety.engine.nativebridge.SafeFrameNative
import com.childsafety.engine.policy.SafetyCategory
import com.childsafety.engine.config.Protection2Tuning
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
        /**
         * 3.6.2: how long a square's boxes may outlive a scene cut without the square being
         * analysed again: two slots at 10 FPS plus margin (scroll mode visits every big square at
         * least every second slot).
         */
        const val CUT_KEEP_MS = 250L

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
        /**
         * 3.6.1: the parent's scan-frequency floor, ms (`ScanFrequency.minIntervalMs`, set by the
         * frame processor): the slowest slot pace the grid path's confirm window must cover.
         */
        @Volatile
        var scanFloorMs: Long = 0L

        private const val IOU_THRESHOLD = 0.45f
        private const val FACE_THRESHOLD = 0.25f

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

        /** One more than [CrossScaleCheck] keeps, so that it notices an overflow. */
        private const val MAX_LOW = CrossScaleCheck.PER_SQUARE + 1

        private const val MODEL_RETRY_INTERVAL_MS = 30_000L
        /** 2.7.0: this many failed runs in a row and the session is rebuilt (self-heal). */
        private const val MAX_CONSECUTIVE_FAILURES = 5

        /**
         * 2.13.1: longest wait for the two tile tasks of a frame (B3). The same 2 s ceiling the
         * service's stop path uses (ScreenFrameProcessor.RELEASE_QUIESCE_TIMEOUT_MS): a native run
         * that hangs makes the frame fail closed instead of hanging detect() forever.
         */
        internal const val TILE_JOIN_TIMEOUT_MS = 2_000L

        /** Bounded wait in [close] for the lane tasks still running before the workers stop. */
        private const val CLOSE_JOIN_TIMEOUT_MS = 2_000L

        /** Self-heal: how long to wait for another detector's lane before giving up for now. */
        private const val HEAL_LOCK_TIMEOUT_MS = 500L

        /** Second region beside an incoming scroll edge, alternating between the other eligible ones. */
        internal fun incomingEdgePartner(eligibleMask: Int, edge: Int, alternate: Boolean): Int {
            val others = eligibleMask and (1 shl edge).inv()
            return when (Integer.bitCount(others)) {
                0 -> -1
                1 -> Integer.numberOfTrailingZeros(others)
                else -> if (alternate) Integer.numberOfTrailingZeros(others)
                else 31 - Integer.numberOfLeadingZeros(others)
            }
        }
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
    // The part of the frame that is the screen (CaptureMapping, after 3.2.0): the whole frame, or the
    // band a rotated screen occupies in the portrait capture. Frame-normalized; set per detect().
    private var regionT = 0f
    private var regionW = 1f
    private var regionH = 1f
    /** Scratch for [FrameTiling.tileBounds] (left, top, right, bottom). */
    private val tileBox = IntArray(4)

    // 2.13.0: the two tiles of a frame run on the two ModelRuntime lanes at the same time. Each
    // lane owns its letterbox bitmap, packed pixels and candidate/face scratch, so the pack + run
    // + collect of tile i never touches anything tile 1-i also touches; the tensors and the
    // direct buffers belong to [ModelRuntime.lanes] and are guarded by the per-lane lock.
    //
    // 2.13.1: the per-frame task parameters are plain fields of the lane (offX..admitLow), set by
    // detect() before the lane workers start, so a two-tile frame allocates nothing (B4).
    private inner class TileLane(val index: Int) {
        val tileRect = Rect()
        val contentRect = Rect()
        var contentBitmap: Bitmap? = null
        var contentCanvas: Canvas? = null
        val contentPixels = IntArray(PLANE)
        val scalePaint = Paint(Paint.FILTER_BITMAP_FLAG)
        // 3.4.0 (#6): one row per channel for the row-bulk pack ([TilePack]).
        val rowR = FloatArray(INPUT_SIZE)
        val rowG = FloatArray(INPUT_SIZE)
        val rowB = FloatArray(INPUT_SIZE)
        /** Bulk score-row reads in the Kotlin fallback ([OutputScan]); reused for faces and classes. */
        val scanRow = FloatArray(NUM_ANCHORS)
        val scanBest = FloatArray(NUM_ANCHORS)
        val scanClass = IntArray(NUM_ANCHORS)
        /** 3.5.5: pre-allocated `[top, bottom, side]` scratch for [SkinTone.haloFor]. */
        val haloScratch = FloatArray(3)
        /** Scratch `[candCount, faceCount]` for `SafeFrameNative.nativeCollectLane`. */
        val countsScratch = IntArray(2)
        /** True when Rust packed this tile directly from Bitmap pixels into its native lane cache. */
        var nativePixelsReady = false

        /** Creates the scaling bitmap only on the Kotlin path that actually needs to resample. */
        fun scalableBitmap(width: Int, height: Int): Bitmap {
            val current = contentBitmap
            if (current != null && !current.isRecycled && current.width == width &&
                current.height == height && contentCanvas != null
            ) return current
            return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                contentBitmap = it
                contentCanvas = Canvas(it)
                contentRect.set(0, 0, width, height)
            }
        }

        /** The lane's candidates and faces (LaneMerge reads them after both tasks joined). */
        val set = CandidateSet(MAX_CANDIDATES, MAX_FACES)
        var offX = 0f
        var offY = 0f
        var spanX = 1f
        var spanY = 1f
        var admitLow = false
        /** 3.1.0: the frame's skin rule ([DetectionTuning.skinRule]), read by [collectLane]. */
        var skinRule = SkinTone.RULE_SKIN

        // Tile reuse (TileReuse): what [set] was computed for on this lane's last successful run.
        var cached = false
        var cachedAt = 0L
        val cachedRect = Rect()
        var cachedGeometry: LetterboxGeometry? = null
        var cachedSkinRule = 0
        var cachedAdmitLow = false

        /** 4.3.5: a big square's boxes far under every threshold, for [CrossScaleCheck]. */
        var wantLow = false
        var lowCount = 0
        val lowScore = FloatArray(MAX_LOW)
        val lowPart = IntArray(MAX_LOW)
        val lowBox = FloatArray(4 * MAX_LOW)

        // 3.4.0 (#2): this lane's pack and ORT run of the current frame (nanoseconds), written by
        // the lane's worker and read after the join (the handoff is a monitor). -1 = not run.
        var packNanos = -1L
        var runNanos = -1L
    }

    private val tileLanes = arrayOf(TileLane(0), TileLane(1))

    /**
     * Tile reuse (after 3.2.0): the live cascade's change detector, which tells whether a tile's
     * pixels moved since its lane last ran the model. Null = every tile always runs (as before).
     */
    var tileChanges: TileChangeSource? = null

    /** Lane whose candidates were kept on the last analysed frame (-1 = both ran). */
    @Volatile var lastReusedLane = -1
        private set
    private val laneSets = arrayOf(tileLanes[0].set, tileLanes[1].set)
    private val laneSet0 = arrayOf(tileLanes[0].set)
    private val laneSet1 = arrayOf(tileLanes[1].set)
    private val pairBox = IntArray(2)

    // Per-frame inputs every lane task reads (set before the workers start; the worker handoff
    // is a monitor, so the writes are visible to them).
    private var taskBitmap: Bitmap? = null
    private var taskGeometry: LetterboxGeometry? = null

    /**
     * 2.13.1: one reusable worker thread per lane (replaces 2.13.0's never-shut-down fixed pool,
     * B1). Each runs exactly [laneTask] for its lane; [close] stops them after the running tasks.
     */
    private val workers = LaneWorkers(ModelRuntime.LANE_COUNT, "sf-tile", LaneBody { i ->
        val lane = tileLanes[i]
        laneTask(lane, taskBitmap!!, taskGeometry!!)
    })

    /** True while a detect() call runs on this instance (close() then leaves the bitmaps alone). */
    @Volatile private var detecting = false

    private val normLookup = FloatArray(256) { it * (1.0f / 255.0f) }
    private var geometry: LetterboxGeometry? = null

    private val classThreshold = FloatArray(NUM_CLASSES) { getPerClassThreshold(it) }

    private val temporal = TemporalConfirm()

    // 3.5.4: multi-scale 11-square dual-lane path (3 big full-width squares + 8 small 2x4
    // overlapping squares). Two distinct squares run in parallel every slot on lanes 0 & 1; static
    // squares are reused via ChangeDetector so moving zones get up to 100 % of both lanes.
    private val scheduler = GridScheduler { System.nanoTime() / 1_000_000L }
    private val board = RegionBoard<DetectedObject>(32)
    /** 3.6.2: wall time of each square's last analysis (RegionBoard.shift drops what is too old). */
    private val regionAnalysedAt = LongArray(GridRegions.COUNT)
    /** 3.6.2: moves a kept box with a scroll; allocates only for boxes that are kept. */
    private val moveBox: (DetectedObject, Float) -> DetectedObject? = { d, dy ->
        val b = d.boundingBox
        d.copy(boundingBox = rect(b.left, b.top + dy, b.right, b.bottom + dy))
    }

    /**
     * 3.6.2: the big square (0 = top, 2 = bottom) where new content enters during a measured
     * scroll, or -1. While it is set (scroll mode only) that square runs on lane 0 in every slot
     * and the other two big squares take turns on lane 1. Written by the cascade.
     */
    @Volatile var incomingEdge = -1
    private var edgeTurn = false

    /** 4.3.5: our plates on screen (normalized l, t, r, b), or null; written by the cascade per frame. */
    @Volatile var plateRegions: FloatArray? = null
    private val scaleCheck = CrossScaleCheck()
    private val skinOrder = SkinFirstOrder()
    /** Small squares whose last run asked for a big square's look (bit per square), and the pair to run next. */
    private var scaleAsked = 0
    private var askedSquare = -1
    private var askedBig = -1
    /** The big squares' bounds in this frame, normalized quadruples ([CrossScaleCheck.bestSquare]). */
    private val bigBounds = FloatArray(4 * GridRegions.BIG_COUNT)
    /** 4.0.3: when the kept boxes were last moved by a measured scroll ([onTranslation]). */
    private var lastTranslatedAtMs = 0L
    /** 3.6.2: wall time of the last scene cut whose old boxes may still be kept (0 = none). */
    private var lastCutAtMs = 0L
    private val regionTemporal = RegionTemporal()
    private val sweep = GridSweep()
    /** The square's best candidate that passes the mask rules: what the scheduler is told. */
    private val hotScore = RegionHotScore()
    /** Wall time of the last 3-square slot (-1 = none since the last reset), for the slot interval. */
    private var lastSlotAtMs = -1L
    /** Squares whose last run held back a weak box ([MaskRules.SKIP_UNCONFIRMED]), bit per square. */
    private var pendingRegions = 0
    /** Per-square cache timestamps (ms; 0 = invalid) and shared cache key for unchanged-square skip. */
    private val regionCachedAt = LongArray(GridRegions.COUNT)
    private var regionCachedGeometry: LetterboxGeometry? = null
    private var regionCachedSkinRule = 0
    private var regionCachedAdmitLow = false
    private var regionCachedRx = -1
    private var regionCachedRy = -1
    private var regionCachedRw = -1
    private var regionCachedRh = -1
    /** Which path the last live frame took (a switch resets the other path's state). */
    private var gridActive = false

    /**
     * 3.5.0: part of the screen has not been analysed since its last strong change (grid path,
     * [GridSweep]). The cascade then analyses the next frame instead of reusing this result.
     */
    @Volatile var sweepPending = false
        private set

    /** 3.5.8: at least one of the 3 big squares (`b1..b3`) still needs a look during scrolling. */
    @Volatile var bigSweepPending = false
        private set

    /**
     * 3.4.0 (#2): lane merge + NMS + mask rules + temporal confirm of the last live frame
     * (nanoseconds); the cascade adds the plate memory and records the post stage. -1 = none.
     */
    @Volatile var lastPostNanos = -1L
        private set

    /** Tiles used on the last analysed frame (1 or 2). */
    @Volatile var lastTiles = 0
        private set

    /**
     * 2.18.3: the last analysed screen frame held back a weak box that waits for a second look
     * ([MaskRules.SKIP_UNCONFIRMED]). The cascade then analyses the next frame instead of reusing
     * this one's result, so on a still screen the second look comes one frame later, not after
     * the 4 s forced rescan.
     */
    @Volatile var pendingConfirmation = false
        private set

    // Frame-level candidate / face arrays: the merge target the NMS and the mask rules read.
    // The per-lane scratch (TileLane.set) feeds them in LaneMerge.merge (2.13.0; 2.13.1 moved
    // the merge to LaneMerge.kt). The fields below alias the merged set's arrays (no copy).
    private val merged = CandidateSet(MAX_CANDIDATES, MAX_FACES)
    private val candScore = merged.score
    private val candL = merged.l
    private val candT = merged.t
    private val candR = merged.r
    private val candB = merged.b
    private val candCls = merged.cls
    private val candSkin = merged.skin
    private val candHaloTop = merged.haloTop
    private val candHaloBottom = merged.haloBottom
    private val candHaloSide = merged.haloSide
    private val candSpread = merged.spread
    private val candEdge = merged.edge
    private val candPart = merged.part
    private val nmsOrder = IntArray(MAX_CANDIDATES)
    private val nmsKeep = IntArray(MAX_DETECTIONS)
    // 3.5.5: confirmed bare BELLY boxes of the current frame, for adjacent bikini-top/bottom anchoring.
    private val bellyL = FloatArray(8)
    private val bellyT = FloatArray(8)
    private val bellyR = FloatArray(8)
    private val bellyB = FloatArray(8)

    // --- Protection 2.0 decision layer (default OFF: zero hot-path cost when disabled) ---
    // All features are local/test-only flags (Protection2Tuning.current, never remote). When
    // every flag is off — the default — the hook in finish() is one volatile read + one branch
    // and the decisions are bit-for-bit the legacy ones. No second model, no threshold change.
    private val p2Layer = Protection2DecisionLayer()
    private val p2Features = Protection2FeatureBuffer(MAX_DETECTIONS)
    private val p2Tracker = Protection2RecheckTracker(32)
    private var p2RechecksUsed = 0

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
            // Grid squares and the native packer often never scale through a Canvas. Keep the two
            // ARGB scratch bitmaps lazy so those phones do not pay their memory/start-up cost.
            lane.contentBitmap = null
            lane.contentCanvas = null
        }
        // Letterbox gray is written by each lane inside its own lock (ModelRuntime.preparePadding,
        // keyed by this geometry object), not here.
        geometry = g
        return g
    }

    /**
     * Detects objects in the source bitmap.
     * Fail-closed: when inference or the model itself is unavailable, [SpatialDetectionResult.inferenceFailed]
     * is set so downstream policy can keep existing masks instead of treating the frame as safe.
     * Every public overload is @Synchronized (2.14.1): close() can otherwise free the lane
     * bitmaps while a caller is mid-frame.
     */
    @Synchronized
    fun detect(srcBitmap: Bitmap): SpatialDetectionResult = detectInternal(srcBitmap)

    /**
     * Live screen frame with its [mapping] (where the screen sits in the frame). When the screen
     * fills only a band of the frame ([CaptureMapping.cropForDetection]: a rotated screen in the
     * portrait capture) only that band is tiled and analysed, and box sizes are measured against
     * the screen, not the frame. Boxes stay frame-normalized. A null mapping, or one for another
     * frame size, analyses the whole frame exactly as [detect] without it.
     */
    @Synchronized
    fun detect(
        srcBitmap: Bitmap,
        mapping: CaptureMapping?,
        scrollMode: Boolean = false
    ): SpatialDetectionResult = detectInternal(srcBitmap, mapping, scrollMode)

    private fun detectInternal(
        srcBitmap: Bitmap, mapping: CaptureMapping? = null,
        scrollMode: Boolean = false
    ): SpatialDetectionResult {
        detecting = true
        try {
            return detectFrame(srcBitmap, mapping, scrollMode)
        } finally {
            detecting = false
        }
    }

    private fun detectFrame(
        srcBitmap: Bitmap, mapping: CaptureMapping?,
        scrollMode: Boolean = false
    ): SpatialDetectionResult {
        val startTime = System.nanoTime()

        if (!ModelRuntime.isReady()) {
            // Model unavailable: do not report a silent "safe" frame. Retry loading in the
            // background so a transient load failure cannot leave the engine blind forever.
            val now = System.currentTimeMillis()
            if (!loadInProgress && now - lastLoadAttemptMs > MODEL_RETRY_INTERVAL_MS) {
                lastLoadAttemptMs = now
                loadInProgress = true
                // 3.3.0: nothing thrown on the loader thread may kill the process.
                try {
                    Thread { try { ensureLoaded() } catch (_: Throwable) { } finally { loadInProgress = false } }.start()
                } catch (_: Throwable) {
                    loadInProgress = false
                }
            }
            return SpatialDetectionResult(emptyList(), (System.nanoTime() - startTime) / 1_000_000, true)
        }
        // 2.13.1: a lane task of an earlier frame that timed out is still running (stuck native
        // run). Its lane scratch, bitmap and tensors are in use: fail closed without touching them.
        if (!workers.isIdle()) {
            return SpatialDetectionResult(emptyList(), (System.nanoTime() - startTime) / 1_000_000, true)
        }
        // A detector built after the process-wide session was already loaded (service restart)
        // mirrors the runtime's state before its first frame.
        if (!borrowed || activeModelName.isEmpty()) adoptRuntime()

        val logging = DetectionLog.enabled
        // The local ledger counts every analysed live screen frame, whether or not tuning is on.
        DecisionLedger.frame()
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
        // The analysed region: the whole frame, or only the screen's band when the screen fills a
        // small part of it (landscape in the portrait capture, CaptureMapping.cropForDetection).
        val crop = mapping != null && mapping.cropForDetection &&
            mapping.frameWidth == srcW && mapping.frameHeight == srcH
        val rx = if (crop) mapping!!.contentLeft else 0
        val ry = if (crop) mapping!!.contentTop else 0
        val rw = if (crop) mapping!!.contentWidth else srcW
        val rh = if (crop) mapping!!.contentHeight else srcH
        regionT = ry.toFloat() / frameH
        regionW = if (crop) rw.toFloat() / frameW else 1f
        regionH = if (crop) rh.toFloat() / frameH else 1f

        // 3.5.0: the grid scheduler on live frames when the remote config switches it on
        // ("scheduler": 1, canary phones); by default the 3.4.0 tile path below, unchanged. A
        // switch either way starts the new path from a clean state.
        val useGrid = tuning.usesGrid()
        if (useGrid != gridActive) switchPath(useGrid)
        if (useGrid) return detectGridFrame(srcBitmap, tuning, logging, rx, ry, rw, rh, startTime, scrollMode)

        val tiles = min(FrameTiling.tileCount(rw, rh), tuning.tiles)
        lastTiles = tiles

        var inferenceFailed = false
        var detections: List<DetectedObject> = emptyList()
        // A weak box of the previous frame waits for a real second look: no tile is reused then.
        val pendingBefore = pendingConfirmation
        temporal.begin(System.currentTimeMillis())
        pendingConfirmation = false
        lastPostNanos = -1L

        // Both tiles have the same dimensions, so one geometry serves the whole frame; each lane
        // re-pads inside its lock when it was last padded for another layout (preparePadding).
        // Tall two-tile frames keep the 2.13.0 square geometry (FrameTiling.STRETCH_TALL_TILES, an
        // owner decision is pending); every other tile is letterboxed with its own aspect.
        FrameTiling.tileBounds(rx, ry, rw, rh, tiles, 0, tileBox)
        val tileW = tileBox[2] - tileBox[0]
        val tileH = tileBox[3] - tileBox[1]
        val g = if (FrameTiling.stretchesTiles(tiles, rw, rh)) prepareGeometry(tileH, tileH) else prepareGeometry(tileW, tileH)

        var lanesStuck = false
        try {
            val admitLow = logging
            for (tile in 0 until tiles) {
                val lane = tileLanes[tile]
                FrameTiling.tileBounds(rx, ry, rw, rh, tiles, tile, tileBox)
                lane.tileRect.set(tileBox[0], tileBox[1], tileBox[2], tileBox[3])
                lane.offX = lane.tileRect.left.toFloat() / srcW
                lane.offY = lane.tileRect.top.toFloat() / srcH
                lane.spanX = lane.tileRect.width().toFloat() / srcW
                lane.spanY = lane.tileRect.height().toFloat() / srcH
                lane.admitLow = admitLow
                lane.skinRule = tuning.skinRule
                lane.packNanos = -1L
                lane.runNanos = -1L
            }
            // Tile reuse: on a two-tile live frame where one tile did not move since its lane's last
            // run, that lane keeps its candidates and only the other tile runs (one hop less).
            val changes = tileChanges
            val now = System.currentTimeMillis()
            var reuse = -1
            if (changes != null && tiles == 2 && !pendingBefore) {
                val ok0 = laneCacheValid(tileLanes[0], g, now)
                val ok1 = laneCacheValid(tileLanes[1], g, now)
                reuse = TileReuse.pick(
                    tiles, pendingBefore,
                    ok0, ok0 && laneChanged(changes, tileLanes[0], srcW, srcH),
                    ok1, ok1 && laneChanged(changes, tileLanes[1], srcW, srcH)
                )
            }
            for (lane in tileLanes) if (lane.index != reuse) lane.cached = false
            lastReusedLane = reuse
            run {
                taskBitmap = srcBitmap
                taskGeometry = g
                // 2.13.1: both lanes at once on the reusable workers, bounded join (B3/B4).
                // 3.3.0: one tile to run (a one-tile frame or tile reuse) goes to its lane's
                // worker too, with the same bounded join: inline it had no time limit, so a native
                // run that never returned stopped the analysis for good instead of failing closed.
                val outcome = try {
                    if (tiles == 1 || reuse >= 0) {
                        workers.runOne(if (tiles == 1) 0 else 1 - reuse, TILE_JOIN_TIMEOUT_MS)
                    } else {
                        workers.runAll(tiles, TILE_JOIN_TIMEOUT_MS)
                    }
                } finally {
                    taskBitmap = null
                    taskGeometry = null
                }
                when (outcome) {
                    LaneWorkers.OK -> Unit
                    LaneWorkers.FAILED -> throw workers.lastError ?: IllegalStateException("tile task failed")
                    else -> {
                        // TIMED_OUT / BUSY: a lane task is still running; fail closed now and
                        // leave its lane alone (the next frames fail closed until it returns).
                        lanesStuck = true
                        throw IllegalStateException("tile tasks did not finish")
                    }
                }
            }

            val postStart = System.nanoTime()
            val count = LaneMerge.merge(laneSets, tiles, merged)
            // Protection 2.0: per-frame tracker rotation (tile path: one finish() per frame).
            // Proof Room/lab was removed in 3.7.13; every remaining detector path is live.
            if (Protection2Tuning.current.anyEnabled) {
                p2Features.clear()
                p2RechecksUsed = 0
                p2Tracker.beginFrame()
            }
            detections = finish(count, logging, tuning, tiles)
            temporal.end()
            lastPostNanos = System.nanoTime() - postStart
            // 3.4.0 (#2): the lanes that ran on this live frame (a reused lane did not).
            val timing = StageTimes.live
            for (i in 0 until tiles) {
                val lane = tileLanes[i]
                if (lane.packNanos >= 0L) timing.record(StageTimes.PACK0 + i, lane.packNanos)
                if (lane.runNanos >= 0L) timing.record(StageTimes.RUN0 + i, lane.runNanos)
            }
            consecutiveFailures = 0
            if (changes != null) {
                for (i in 0 until tiles) {
                    if (i == reuse) continue
                    val lane = tileLanes[i]
                    lane.cached = true
                    lane.cachedAt = now
                    lane.cachedRect.set(lane.tileRect)
                    lane.cachedGeometry = g
                    lane.cachedSkinRule = lane.skinRule
                    lane.cachedAdmitLow = lane.admitLow
                    changes.markAnalysed(i)
                }
            }
        } catch (t: Throwable) {
            // Fail-closed: signal the failure instead of returning an empty (safe-looking) result
            inferenceFailed = true
            for (lane in tileLanes) lane.cached = false
            lastReusedLane = -1
            temporal.reset()
            selfHeal(lanesStuck)
        }

        val latencyMs = (System.nanoTime() - startTime) / 1_000_000
        if (!inferenceFailed) {
            // 2.12.0: no thermal guard. "Allowed" is only the remote config's tile cap; the
            // display p90 is computed in PerformanceMonitor from its own latency ring.
            PerformanceMonitor.setTiles(tiles, tuning.tiles, if (lastReusedLane >= 0) 1 else 0)
            if (logging) DetectionLog.latency(latencyMs, PerformanceMonitor.metrics.value.batteryTempC, tuning.tiles)
        }
        return SpatialDetectionResult(detections, latencyMs, inferenceFailed)
    }

    /**
     * 2.7.0 self-heal after a failed frame: a session that keeps failing is dropped; the next frame
     * reloads it in the background (the policy keeps the last masks meanwhile). From 2.8.0 the drop
     * also clears the ModelRuntime session and the remembered thread count; from 2.11.0 the reload
     * reads the same single model again (re-verified by its SHA-256).
     * 2.13.1: never while one of this detector's lane tasks is still running, and
     * ModelRuntime.invalidate takes both lane locks (bounded) before it closes anything; when it
     * cannot, the counter stays at the limit and the next failure tries again.
     */
    private fun selfHeal(lanesStuck: Boolean) {
        if (++consecutiveFailures >= MAX_CONSECUTIVE_FAILURES && !lanesStuck && workers.isIdle()) {
            if (ModelRuntime.invalidate(context, HEAL_LOCK_TIMEOUT_MS)) {
                consecutiveFailures = 0
                borrowed = false
                activeModelName = ""
                warmupMs = -1L
                lastLoadAttemptMs = 0L
            }
        }
    }

    /**
     * 3.5.4: one live slot of the 11-square dual-lane path (3 big full-width squares `b1..b3` +
     * 8 small overlapping squares `s1..s8` at 1.67x higher resolution). Picks up to 2 distinct
     * eligible squares and runs them in parallel on lanes 0 & 1 (`workers.runAll(2)`) with the 2 s
     * bounded join (fail closed on timeout). Static unchanged squares (< 4 s old, no pending weak
     * box) are skipped so active zones receive full dual-lane FPS.
     */
    private fun detectGridFrame(
        srcBitmap: Bitmap, tuning: DetectionTuning, logging: Boolean,
        rx: Int, ry: Int, rw: Int, rh: Int, startTime: Long, scrollMode: Boolean = false
    ): SpatialDetectionResult {
        val srcW = srcBitmap.width
        val srcH = srcBitmap.height
        lastReusedLane = -1
        lastPostNanos = -1L
        val slotAtMs = System.currentTimeMillis()
        // The pace of the slots, for each region's confirm window below (0 = not known yet).
        val slotMs = if (lastSlotAtMs < 0L) 0L else (slotAtMs - lastSlotAtMs).coerceAtLeast(0L)
        lastSlotAtMs = slotAtMs

        // All 11 regions (3 big + 8 small) are true squares (w == h), so one zero-padding 320x320
        // geometry serves both lanes simultaneously with zero aspect-ratio distortion.
        val g = prepareGeometry(INPUT_SIZE, INPUT_SIZE)

        // Per-region change reuse: skip regions whose pixels have not moved since their last run
        // (< 4 s) and that have no pending weak box, unless all 11 are unchanged (forced rescan).
        val changes = tileChanges
        val cacheLayoutOk = regionCachedGeometry === g &&
            regionCachedSkinRule == tuning.skinRule &&
            regionCachedAdmitLow == logging &&
            regionCachedRx == rx && regionCachedRy == ry &&
            regionCachedRw == rw && regionCachedRh == rh
        if (!cacheLayoutOk) {
            regionCachedAt.fill(0L)
            regionCachedGeometry = g
            regionCachedSkinRule = tuning.skinRule
            regionCachedAdmitLow = logging
            regionCachedRx = rx; regionCachedRy = ry; regionCachedRw = rw; regionCachedRh = rh
        }
        var eligibleMask = GridRegions.ALL_MASK
        var reusedCount = 0
        if (changes != null) {
            var mask = 0
            for (r in 0 until GridRegions.COUNT) {
                val fresh = regionCachedAt[r] > 0L &&
                    slotAtMs - regionCachedAt[r] in 0 until TileReuse.MAX_AGE_MS &&
                    (pendingRegions and (1 shl r)) == 0
                if (fresh) {
                    GridGeometry.bounds(r, rx, ry, rw, rh, tileBox)
                    val changed = changes.changedSince(
                        r,
                        tileBox[0].toFloat() / srcW, tileBox[1].toFloat() / srcH,
                        tileBox[2].toFloat() / srcW, tileBox[3].toFloat() / srcH
                    )
                    if (!changed) {
                        sweep.clearRegion(r)
                        continue
                    }
                }
                mask = mask or (1 shl r)
            }
            if (mask != 0) {
                eligibleMask = mask
                reusedCount = GridRegions.COUNT - Integer.bitCount(mask)
            }
        }

        // While scrolling both lanes look only at the 3 big squares (4.0.3, as in 3.5.8 - 3.7.12),
        // so the whole screen is seen in ~1.5 slots instead of 6 and new content is covered sooner.
        // When the scroll settles, markSmallSquaresDirty() sweeps the 8 small squares again.
        val effectiveEligible = if (scrollMode) {
            val big = eligibleMask and GridRegions.BIG_MASK
            if (big != 0) big else GridRegions.BIG_MASK
        } else {
            eligibleMask
        }
        for (q in 0 until GridRegions.BIG_COUNT) {
            GridGeometry.bounds(q, rx, ry, rw, rh, tileBox)
            bigBounds[4 * q] = tileBox[0].toFloat() / srcW
            bigBounds[4 * q + 1] = tileBox[1].toFloat() / srcH
            bigBounds[4 * q + 2] = tileBox[2].toFloat() / srcW
            bigBounds[4 * q + 3] = tileBox[3].toFloat() / srcH
        }
        val asked = askedSquare
        askedSquare = -1
        if (asked >= 0 && !scrollMode) {
            // 4.3.5: a small square's hit waits for the big square: both look at this very frame.
            pairBox[0] = askedBig
            pairBox[1] = asked
        } else {
            val order = if (tuning.skinFirstOn && !scrollMode && Integer.bitCount(effectiveEligible) > 2) {
                skinOrder.measure(srcBitmap, rx, ry, rw, rh)
            } else {
                null
            }
            scheduler.nextPair(effectiveEligible, pairBox, order)
        }
        // The incoming scroll edge is analysed in every slot; the second lane alternates between the
        // other big squares, so none waits longer than 2 slots.
        val edge = incomingEdge
        if (scrollMode && edge in 0 until GridRegions.BIG_COUNT && (effectiveEligible and (1 shl edge)) != 0) {
            pairBox[0] = edge
            edgeTurn = !edgeTurn
            pairBox[1] = incomingEdgePartner(effectiveEligible, edge, edgeTurn)
        }
        val r0 = pairBox[0]
        val r1 = pairBox[1]
        val activeCount = if (r1 >= 0) 2 else 1
        lastTiles = activeCount

        prepareGridLane(tileLanes[0], r0, rx, ry, rw, rh, srcW, srcH, logging, tuning.skinRule)
        if (r1 >= 0) {
            prepareGridLane(tileLanes[1], r1, rx, ry, rw, rh, srcW, srcH, logging, tuning.skinRule)
        }

        var inferenceFailed = false
        // Allocated after the board commit only when at least one box is actually returned.
        var detections: ArrayList<DetectedObject>? = null
        var lanesStuck = false
        try {
            taskBitmap = srcBitmap
            taskGeometry = g
            val outcome = try {
                if (activeCount == 2) {
                    workers.runAll(2, TILE_JOIN_TIMEOUT_MS)
                } else {
                    workers.runOne(0, TILE_JOIN_TIMEOUT_MS)
                }
            } finally {
                taskBitmap = null
                taskGeometry = null
            }
            when (outcome) {
                LaneWorkers.OK -> Unit
                LaneWorkers.FAILED -> throw workers.lastError ?: IllegalStateException("tile task failed")
                else -> {
                    lanesStuck = true
                    throw IllegalStateException("tile tasks did not finish")
                }
            }

            val postStart = System.nanoTime()
            val sweepNowMs = postStart / 1_000_000L
            // Protection 2.0: per-slot tracker rotation (grid path: finish() runs once per
            // region inside commitGridLane, so the rotation happens here, once per slot).
            // Proof Room/lab was removed in 3.7.13, so this is always a live detector path.
            if (Protection2Tuning.current.anyEnabled) {
                p2Features.clear()
                p2RechecksUsed = 0
                p2Tracker.beginFrame()
            }
            // A big square first: what it saw decides about the small square of the same slot (4.3.5).
            val bigSecond = r1 in 0 until GridRegions.BIG_COUNT && r0 >= GridRegions.BIG_COUNT
            if (bigSecond) {
                commitGridLane(r1, tileLanes[1], laneSet1, tuning, logging, activeCount, slotAtMs, slotMs, sweepNowMs, changes, scrollMode)
            }
            commitGridLane(r0, tileLanes[0], laneSet0, tuning, logging, activeCount, slotAtMs, slotMs, sweepNowMs, changes, scrollMode)
            if (r1 >= 0 && !bigSecond) {
                commitGridLane(r1, tileLanes[1], laneSet1, tuning, logging, activeCount, slotAtMs, slotMs, sweepNowMs, changes, scrollMode)
            }
            pendingConfirmation = pendingRegions != 0
            sweepPending = sweep.pending
            bigSweepPending = sweep.bigPending
            // 3.6.2: boxes that outlived a scene cut cover their square for at most CUT_KEEP_MS
            // after its own last analysis; then they go unless the square was analysed again.
            if (lastCutAtMs != 0L) {
                val now = System.currentTimeMillis()
                board.dropStale(regionAnalysedAt, lastCutAtMs, now, CUT_KEEP_MS)
                if (now - lastCutAtMs > CUT_KEEP_MS) lastCutAtMs = 0L
            }
            // The small squares are not analysed during a scroll. What they found keeps covering
            // while it demonstrably moves with the content (board.shift drops it after
            // MOTION_HOLD_MS); without a fresh measured shift its position is unknown, so it goes.
            if (scrollMode && slotAtMs - lastTranslatedAtMs > CUT_KEEP_MS) {
                for (r in GridRegions.BIG_COUNT until GridRegions.COUNT) {
                    if (board.count(r) > 0 &&
                        ((eligibleMask and (1 shl r)) != 0 || slotAtMs - regionAnalysedAt[r] > CUT_KEEP_MS)
                    ) {
                        board.clearRegion(r)
                    }
                }
            }
            val kept = board.total()
            if (kept > 0) {
                val out = ArrayList<DetectedObject>(kept)
                detections = out
                board.collect(r0, r1, out)
            }

            lastPostNanos = System.nanoTime() - postStart
            val timing = StageTimes.live
            for (i in 0 until activeCount) {
                val lane = tileLanes[i]
                if (lane.packNanos >= 0L) timing.record(StageTimes.PACK0 + i, lane.packNanos)
                if (lane.runNanos >= 0L) timing.record(StageTimes.RUN0 + i, lane.runNanos)
            }
            consecutiveFailures = 0
        } catch (t: Throwable) {
            inferenceFailed = true
            detections?.clear()
            regionTemporal.reset()
            regionCachedAt.fill(0L)
            changes?.invalidateLanes()
            pendingRegions = 0
            pendingConfirmation = false
            selfHeal(lanesStuck)
        }

        val latencyMs = (System.nanoTime() - startTime) / 1_000_000
        if (!inferenceFailed) {
            PerformanceMonitor.setTiles(activeCount, GridRegions.COUNT, reusedCount, considered = activeCount + reusedCount)
            PerformanceMonitor.setScheduler(scheduler.mode, Integer.bitCount(scheduler.hotMask), sweep.lastSweepMs)
            if (logging) DetectionLog.latency(latencyMs, PerformanceMonitor.metrics.value.batteryTempC, GridRegions.COUNT)
        }
        return SpatialDetectionResult(detections ?: emptyList(), latencyMs, inferenceFailed)
    }

    private fun prepareGridLane(
        lane: TileLane, region: Int, rx: Int, ry: Int, rw: Int, rh: Int,
        srcW: Int, srcH: Int, admitLow: Boolean, skinRule: Int
    ) {
        GridGeometry.bounds(region, rx, ry, rw, rh, tileBox)
        lane.tileRect.set(tileBox[0], tileBox[1], tileBox[2], tileBox[3])
        lane.offX = lane.tileRect.left.toFloat() / srcW
        lane.offY = lane.tileRect.top.toFloat() / srcH
        lane.spanX = lane.tileRect.width().toFloat() / srcW
        lane.spanY = lane.tileRect.height().toFloat() / srcH
        lane.admitLow = admitLow
        lane.skinRule = skinRule
        lane.wantLow = region < GridRegions.BIG_COUNT
        lane.packNanos = -1L
        lane.runNanos = -1L
    }

    private fun commitGridLane(
        region: Int, lane: TileLane, laneSet: Array<CandidateSet>, tuning: DetectionTuning, logging: Boolean,
        activeCount: Int, slotAtMs: Long, slotMs: Long, sweepNowMs: Long, changes: TileChangeSource?,
        scrollMode: Boolean = false
    ) {
        val history = regionTemporal.begin(region, slotAtMs)
        pendingConfirmation = false
        val count = LaneMerge.merge(laneSet, 1, merged)
        if (region < GridRegions.BIG_COUNT) {
            val q = 4 * region
            scaleCheck.begin(
                region, slotAtMs, bigBounds[q], bigBounds[q + 1], bigBounds[q + 2], bigBounds[q + 3], plateRegions
            )
            val low = lane.lowBox
            for (k in 0 until lane.lowCount) {
                scaleCheck.add(
                    region, lane.lowPart[k], lane.lowScore[k], low[4 * k], low[4 * k + 1], low[4 * k + 2], low[4 * k + 3]
                )
            }
        }
        val askedBefore = askedSquare
        hotScore.reset()
        val fresh = finish(count, logging, tuning, activeCount, history, hotScore, region, slotAtMs, scrollMode)
        history.end()
        scaleAsked = if (askedSquare != askedBefore) scaleAsked or (1 shl region) else scaleAsked and (1 shl region).inv()
        pendingRegions = if (pendingConfirmation) {
            pendingRegions or (1 shl region)
        } else {
            pendingRegions and (1 shl region).inv()
        }
        board.begin(region)
        regionAnalysedAt[region] = System.currentTimeMillis()
        for (d in fresh) {
            val box = d.boundingBox
            board.add(region, box.left, box.top, box.right, box.bottom, TemporalConfirm.part(d.classId), d)
        }
        scheduler.onResult(region, hotScore.best)
        // 3.6.1: the worst-case hot revisit (the hot set can grow before the next visit) at the
        // slowest pace the path can fall to, so a weak box can confirm at every frame rate.
        regionTemporal.expect(
            region,
            maxOf(scheduler.revisitSlots(region), GridScheduler.MAX_HOT_REVISIT_SLOTS),
            slotMs,
            RegionTemporal.slowSlotMs(scanFloorMs)
        )
        sweep.analysed(region, sweepNowMs)
        if (changes != null) {
            changes.markAnalysed(region)
            regionCachedAt[region] = slotAtMs
        }
    }

    /** 3.5.0: the live path changed (remote `scheduler`): both paths start from a clean state. */
    private fun switchPath(grid: Boolean) {
        gridActive = grid
        temporal.reset()
        pendingConfirmation = false
        for (lane in tileLanes) lane.cached = false
        lastReusedLane = -1
        tileChanges?.invalidateLanes()
        resetGrid()
        if (!grid) PerformanceMonitor.setScheduler(PerformanceMonitor.SCHEDULER_OFF, 0, -1L)
    }

    /** 3.6.0: the 3-square path back to its initial state (search mode at sq1, nothing kept). */
    private fun resetGrid() {
        scheduler.reset()
        board.clear()
        regionTemporal.reset()
        sweep.reset()
        regionCachedAt.fill(0L)
        pendingRegions = 0
        lastSlotAtMs = -1L
        lastTranslatedAtMs = 0L
        clearScaleCheck()
        p2Tracker.reset()
        sweepPending = gridActive && sweep.pending
        bigSweepPending = gridActive && sweep.bigPending
    }

    /**
     * 3.5.0: the screen changed strongly (cascade, before the frame is analysed): on the grid path
     * every part of it needs a look again before a still screen may reuse the cached result.
     */
    @Synchronized
    fun markScreenChanged() {
        sweep.markChanged()
        scheduler.contentChanged()
        sweepPending = gridActive
        bigSweepPending = gridActive
    }

    /**
     * 3.6.3: small video motion arrived below ChangeDetector.skipThreshold — mark the 3 big squares
     * (`b1..b3`) dirty and invalidate their caches so fast big shields cover the video immediately.
     */
    @Synchronized
    fun markBigSquaresDirty() {
        sweep.markBigDirty()
        for (r in 0 until GridRegions.BIG_COUNT) {
            regionCachedAt[r] = 0L
        }
        sweepPending = gridActive && sweep.pending
        bigSweepPending = gridActive && sweep.bigPending
    }

    /**
     * 3.5.8: scroll just settled into still/precision mode — mark all 8 small high-res squares
     * (`s1..s8`) dirty and invalidate their caches so the precise small-box pass always runs.
     */
    @Synchronized
    fun markSmallSquaresDirty() {
        sweep.markSmallDirty()
        for (r in GridRegions.BIG_COUNT until GridRegions.COUNT) {
            regionCachedAt[r] = 0L
        }
        sweepPending = gridActive && sweep.pending
        bigSweepPending = gridActive && sweep.bigPending
    }

    /**
     * 3.6.2: the content scrolled by [dy] (share of the frame height, + = down) as one piece. Like
     * [onSceneCut] every square is due again, but the boxes already found move with the content
     * instead of being dropped: a square not analysed in the next slot keeps covering what it saw.
     * A square not analysed for [PlateMemory.MOTION_HOLD_MS] loses its boxes.
     */
    @Synchronized
    fun onTranslation(dy: Float, nowMs: Long) {
        lastTranslatedAtMs = nowMs
        board.shift(dy, nowMs, regionAnalysedAt, PlateMemory.MOTION_HOLD_MS, moveBox)
        clearScaleCheck()
        regionCachedAt.fill(0L)
        tileChanges?.invalidateLanes()
        sweep.markChanged()
        sweepPending = gridActive
        bigSweepPending = gridActive
    }

    /**
     * 3.6.0 / 3.6.3: full scene cut. On a first hard cut (new photo/page, [keepBriefly] = false),
     * drop previous scene's board boxes immediately so stale boxes are never re-inserted into
     * PlateMemory at the wrong place. On continuous back-to-back video cuts ([keepBriefly] = true),
     * keep existing boxes for at most [CUT_KEEP_MS] until their square is analysed again.
     */
    @Synchronized
    fun onSceneCut(keepBriefly: Boolean = false) {
        if (keepBriefly && DetectionTuning.current.motionOn) {
            lastCutAtMs = System.currentTimeMillis()
        } else {
            lastCutAtMs = 0L
            board.clear()
            p2Tracker.reset()
        }
        clearScaleCheck()
        scheduler.contentChanged()
        regionCachedAt.fill(0L)
        tileChanges?.invalidateLanes()
        sweep.markChanged()
        sweepPending = gridActive
        bigSweepPending = gridActive
    }

    /**
     * 3.5.0: the cascade found a flat frame (nothing to find anywhere, no model run): the grid
     * forgets every region's boxes, cached keyframes and pending confirmations, and counts the
     * whole screen as looked at.
     */
    @Synchronized
    fun onBlankFrame() {
        board.clear()
        clearScaleCheck()
        sweep.clearDirty()
        regionCachedAt.fill(0L)
        tileChanges?.invalidateLanes()
        pendingRegions = 0
        pendingConfirmation = false
        p2Tracker.reset()
        sweepPending = false
        bigSweepPending = false
    }

    private fun clearScaleCheck() {
        scaleCheck.clear()
        scaleAsked = 0
        askedSquare = -1
    }

    /** Tile reuse: whether [lane]'s candidates still describe this frame's tile (see [TileReuse]). */
    private fun laneCacheValid(lane: TileLane, g: LetterboxGeometry, now: Long): Boolean =
        lane.cached && lane.cachedGeometry === g && lane.cachedRect == lane.tileRect &&
            lane.cachedSkinRule == lane.skinRule && lane.cachedAdmitLow == lane.admitLow &&
            now - lane.cachedAt in 0 until TileReuse.MAX_AGE_MS

    /** Whether [lane]'s tile moved since the lane's keyframe (frame-normalized tile rect). */
    private fun laneChanged(changes: TileChangeSource, lane: TileLane, srcW: Int, srcH: Int): Boolean =
        changes.changedSince(
            lane.index,
            lane.tileRect.left.toFloat() / srcW, lane.tileRect.top.toFloat() / srcH,
            lane.tileRect.right.toFloat() / srcW, lane.tileRect.bottom.toFloat() / srcH
        )

    /**
     * One tile's full critical section on its lane: padding (when the lane was last padded for
     * another layout), pack, run, collect into the lane's own scratch. Runs on the lane's worker
     * ([workers]) for two-tile frames (both lanes at once) or inline on the analysis thread for
     * single-tile frames. The lane lock is shared by every detector instance, so two live paths
     * can never interleave on one lane's tensors (2.13.0).
     * The per-frame parameters come from the lane's fields (2.13.1: no capturing lambda).
     */
    private fun laneTask(lane: TileLane, srcBitmap: Bitmap, g: LetterboxGeometry) {
        val lock = ModelRuntime.laneLock(lane.index)
        lock.lock()
        try {
            lane.set.clear()
            ModelRuntime.preparePadding(lane.index, g)
            val packStart = System.nanoTime()
            packTile(lane, srcBitmap, g)
            val runStart = System.nanoTime()
            // The runtime swallows the native exception and answers false; re-throwing keeps the
            // detect() failure path (fail-closed + self-heal counter) exactly as it was.
            if (!ModelRuntime.runLane(lane.index)) throw IllegalStateException("inference failed")
            lane.runNanos = System.nanoTime() - runStart
            lane.packNanos = runStart - packStart
            collectLane(lane, g, lane.admitLow, lane.offX, lane.offY, lane.spanX, lane.spanY)
            lane.lowCount = 0
            if (lane.wantLow) collectLow(lane, g)
        } finally {
            lock.unlock()
        }
    }

    /**
     * Scales [lane.tileRect] of the frame into the lane's letterbox content and packs it as
     * normalized CHW straight into that lane's input buffer.
     *
     * 3.6.0 fast path: when [lane.tileRect] already matches the target draw size (320x320 squares
     * on a 320-wide capture), pixels are read directly from [srcBitmap] via `getPixels` with zero
     * `Canvas.drawBitmap` scaling and zero double-resampling blur.
     */
    private fun packTile(lane: TileLane, srcBitmap: Bitmap, g: LetterboxGeometry) {
        val dw = g.drawWidth
        val dh = g.drawHeight
        val r = lane.tileRect
        if (SafeFrameNative.enabled &&
            SafeFrameNative.nativePackBitmapTile(
                lane.index, srcBitmap,
                r.left, r.top, r.width(), r.height(),
                dw, dh, g.padX, g.padY, INPUT_SIZE,
                ModelRuntime.lanes[lane.index].inputBuffer
            )
        ) {
            lane.nativePixelsReady = true
            return
        }
        lane.nativePixelsReady = false
        val pixels = lane.contentPixels
        if (r.width() == dw && r.height() == dh &&
            r.left >= 0 && r.top >= 0 && r.right <= srcBitmap.width && r.bottom <= srcBitmap.height
        ) {
            srcBitmap.getPixels(pixels, 0, dw, r.left, r.top, dw, dh)
        } else {
            val bmp = lane.scalableBitmap(dw, dh)
            lane.contentCanvas!!.drawBitmap(srcBitmap, r, lane.contentRect, lane.scalePaint)
            bmp.getPixels(pixels, 0, dw, 0, 0, dw, dh)
        }
        TilePack.pack(
            pixels, dw, dh, g.padX, g.padY, INPUT_SIZE,
            ModelRuntime.lanes[lane.index].inputBuffer, normLookup, lane.rowR, lane.rowG, lane.rowB
        )
    }

    /**
     * Adds this lane's tile's candidates to the lane's own scratch (frame-normalized coordinates:
     * the tile spans [offX, offX + spanX] x [offY, offY + spanY]). The raw output stays in the
     * lane's direct buffer: score rows are reduced through [OutputScan]'s reusable scratch and box
     * rows use absolute `get(index)` calls only for hits. There is no ~600 KB (18 x 2100 floats)
     * per-frame heap copy and no per-anchor direct-buffer read for every class score.
     *
     * The portrait false-alarm check is deliberately NOT here: it must see the faces of BOTH
     * tiles, and the lanes run concurrently — it is applied in [LaneMerge.merge] instead. Everything
     * else is the exact per-tile logic the single-lane collect always did. Runs inside the lane
     * lock, on that lane's worker (or inline for a single tile).
     */
    private fun collectLane(
        lane: TileLane, g: LetterboxGeometry, admitLow: Boolean,
        offX: Float, offY: Float, spanX: Float, spanY: Float
    ) {
        val out = ModelRuntime.lanes[lane.index].outputBuffer
        val set = lane.set
        if (SafeFrameNative.enabled &&
            SafeFrameNative.nativeCollectLane(
                lane.index,
                out,
                if (lane.nativePixelsReady) null else lane.contentPixels,
                g.drawWidth, g.drawHeight, g.padX, g.padY,
                offX, offY, spanX, spanY,
                regionW, regionH,
                admitLow, lane.skinRule,
                set.score, set.l, set.t, set.r, set.b, set.cls, set.part,
                set.skin, set.haloTop, set.haloBottom, set.haloSide, set.spread, set.edge,
                set.faceL, set.faceT, set.faceR, set.faceB,
                lane.countsScratch
            )
        ) {
            set.candCount = lane.countsScratch[0]
            set.faceCount = lane.countsScratch[1]
            return
        }
        val n = NUM_ANCHORS
        OutputScan.scanFaces(out, n, 1, 12, lane.scanRow, lane.scanBest)

        // Pass 1: faces (for portrait false-alarm suppression), into the lane's list. The overlap
        // region shows the same face in both tiles; cross-tile duplicates are removed in
        // [LaneMerge.merge], this pass only removes the ones this tile collected twice.
        for (col in 0 until n) {
            val faceScore = lane.scanBest[col]
            if (faceScore >= FACE_THRESHOLD && set.faceCount < MAX_FACES) {
                val cx = out.get(col); val cy = out.get(n + col)
                val w = out.get(2 * n + col); val h = out.get(3 * n + col)
                val l = offX + g.toNormX(cx - w / 2f) * spanX
                val t = offY + g.toNormY(cy - h / 2f) * spanY
                val r = offX + g.toNormX(cx + w / 2f) * spanX
                val b = offY + g.toNormY(cy + h / 2f) * spanY
                if (set.hasFace(l, t, r, b, LaneMerge.FACE_DEDUP_IOU)) continue
                set.faceL[set.faceCount] = l
                set.faceT[set.faceCount] = t
                set.faceR[set.faceCount] = r
                set.faceB[set.faceCount] = b
                set.faceCount++
            }
        }

        // Pass 2 reuses the same scratch: pass 1 has finished with the face scores.
        OutputScan.scanClasses(
            out, n, MaskRules.DETECTED_CLASSES, lane.scanRow, lane.scanBest, lane.scanClass
        )

        // Pass 2: sensitive candidates (exposed + Skin-Halo-gated covered), early-rejected by per-class threshold
        for (col in 0 until n) {
            val best = lane.scanBest[col]
            val cls = lane.scanClass[col]
            // With the always-on detection log, weaker candidates are kept too (logged, never masked).
            if (cls == -1 || best < (if (admitLow) min(DetectionLog.LOG_MIN_SCORE, classThreshold[cls]) else classThreshold[cls])) continue

            val cx = out.get(col); val cy = out.get(n + col)
            val w = out.get(2 * n + col); val h = out.get(3 * n + col)
            val l = offX + g.toNormX(cx - w / 2f) * spanX
            val t = offY + g.toNormY(cy - h / 2f) * spanY
            val r = offX + g.toNormX(cx + w / 2f) * spanX
            val b = offY + g.toNormY(cy + h / 2f) * spanY
            val bw = r - l
            val bh = b - t
            // Measured against the screen (the analysed region), which is the whole frame unless
            // a rotated screen is cropped out of the portrait capture.
            val sw = bw / regionW
            val sh = bh / regionH
            if (sw * sh < 0.00010f || sw < 0.009f || sh < 0.009f) continue

            val count = set.candCount
            var slot = count
            if (count >= MAX_CANDIDATES) {
                // Full: replace the weakest candidate if this one is stronger
                var minIdx = 0
                for (i in 1 until MAX_CANDIDATES) if (set.score[i] < set.score[minIdx]) minIdx = i
                if (set.score[minIdx] >= best) continue
                slot = minIdx
            } else {
                set.candCount++
            }
            set.score[slot] = best; set.cls[slot] = cls; set.part[slot] = TemporalConfirm.part(cls)
            set.l[slot] = l; set.t[slot] = t; set.r[slot] = r; set.b[slot] = b
            // Box measures on this lane's letterbox content (contentPixels holds this tile's
            // pixels): model space minus the padding, stride drawWidth. The measures share the
            // same clamped box, so skin, halo, flatness and edge density describe the same pixels.
            val dw = g.drawWidth
            val dh = g.drawHeight
            val x0 = (cx - w / 2f - g.padX).toInt().coerceIn(0, dw)
            val y0 = (cy - h / 2f - g.padY).toInt().coerceIn(0, dh)
            val x1 = (cx + w / 2f - g.padX).toInt().coerceIn(0, dw)
            val y1 = (cy + h / 2f - g.padY).toInt().coerceIn(0, dh)
            // 3.2.0: the skin-coloured share by default ([SkinTone.ratioSkin]); "skinRule": 2 = 3.1.0, 1 = 3.0.0.
            set.skin[slot] = SkinTone.ratioFor(lane.skinRule, lane.contentPixels, dw, x0, y0, x1, y1)
            set.spread[slot] = SkinTone.spread(lane.contentPixels, dw, x0, y0, x1, y1)
            set.edge[slot] = EdgeDensity.ratio(lane.contentPixels, dw, x0, y0, x1, y1)
            if (MaskRules.isCovered(cls)) {
                SkinTone.haloFor(lane.skinRule, lane.contentPixels, dw, dh, x0, y0, x1, y1, lane.haloScratch)
                set.haloTop[slot] = lane.haloScratch[0]
                set.haloBottom[slot] = lane.haloScratch[1]
                set.haloSide[slot] = lane.haloScratch[2]
            } else {
                set.haloTop[slot] = -1f
                set.haloBottom[slot] = -1f
                set.haloSide[slot] = -1f
            }
        }
    }

    /**
     * 4.3.5: every box of the lane's square whose best detected class reaches
     * [CrossScaleCheck.SAME_PART_SCORE]. Runs inside the lane lock, after [collectLane] is done with
     * the scan scratch.
     */
    private fun collectLow(lane: TileLane, g: LetterboxGeometry) {
        val out = ModelRuntime.lanes[lane.index].outputBuffer
        val n = NUM_ANCHORS
        OutputScan.scanClasses(out, n, MaskRules.DETECTED_CLASSES, lane.scanRow, lane.scanBest, lane.scanClass)
        var k = 0
        for (col in 0 until n) {
            val score = lane.scanBest[col]
            if (lane.scanClass[col] < 0 || !(score >= CrossScaleCheck.SAME_PART_SCORE)) continue
            if (k == MAX_LOW) break
            val cx = out.get(col)
            val cy = out.get(n + col)
            val hw = out.get(2 * n + col) / 2f
            val hh = out.get(3 * n + col) / 2f
            lane.lowScore[k] = score
            lane.lowPart[k] = TemporalConfirm.part(lane.scanClass[col])
            lane.lowBox[4 * k] = lane.offX + g.toNormX(cx - hw) * lane.spanX
            lane.lowBox[4 * k + 1] = lane.offY + g.toNormY(cy - hh) * lane.spanY
            lane.lowBox[4 * k + 2] = lane.offX + g.toNormX(cx + hw) * lane.spanX
            lane.lowBox[4 * k + 3] = lane.offY + g.toNormY(cy + hh) * lane.spanY
            k++
        }
        lane.lowCount = k
    }

    /**
     * One NMS over every tile's candidates (overlap duplicates collapse), then per survivor the
     * class threshold, the size rule and the skin/halo check (MaskRules), and the log.
     */
    private fun finish(
        count: Int, logging: Boolean, tuning: DetectionTuning, tiles: Int,
        history: TemporalConfirm = temporal,
        hot: RegionHotScore? = null, regionIndex: Int = -1, slotAtMs: Long = 0L,
        scrollMode: Boolean = false
    ): List<DetectedObject> {
        if (count == 0) return emptyList()
        val app = foregroundApp

        // Protection 2.0: one volatile read per finish() call. When every flag is off (the
        // default), p2On is false and the hook in the candidate loop below is a single
        // branch — the decisions are bit-for-bit the legacy ones. The per-frame tracker
        // rotation (beginFrame) is done by the caller (detectFrame / detectGridFrame), not
        // here, because the grid path calls finish() once per region.
        val p2Tuning = Protection2Tuning.current
        // 3.7.13 removed Proof Room/lab; every remaining finish() call is a live detector path.
        val p2On = p2Tuning.anyEnabled

        val kept = DetectionMath.greedyNms(
            candScore, candL, candT, candR, candB, count, IOU_THRESHOLD, nmsOrder, nmsKeep, MAX_DETECTIONS, candPart
        )
        // 3.5.5 pre-pass: collect confirmed bare BELLY (13) boxes in this tile so adjacent bikini
        // tops (16) and bottoms (0, 15, 17) can use them as an anatomical anchor.
        var bellyCount = 0
        for (k in 0 until kept) {
            val i = nmsKeep[k]
            if (candCls[i] != 13 || bellyCount >= bellyL.size) continue
            val area = (candR[i] - candL[i]) * (candB[i] - candT[i]) / (regionW * regionH)
            val th = MaskRules.floorThreshold(AppRules.threshold(classThreshold[13], tuning.boost(app, 13)))
            val aspect = MaskRules.aspect((candR[i] - candL[i]) * frameW, (candB[i] - candT[i]) * frameH)
            val chrome = ScreenBands.isInChrome(
                (candT[i] - regionT) / regionH, (candB[i] - regionT) / regionH,
                regionW * frameW / (regionH * frameH)
            )
            val d = MaskRules.decide(
                13, candScore[i], area, candSkin[i], th, tuning, aspect,
                spread = candSpread[i], edgeDensity = candEdge[i], chrome = chrome
            )
            if (d == MaskRules.MASK) {
                bellyL[bellyCount] = candL[i]
                bellyT[bellyCount] = candT[i]
                bellyR[bellyCount] = candR[i]
                bellyB[bellyCount] = candB[i]
                bellyCount++
            }
        }

        // Most NMS survivors do not pass every mask rule. Allocate the result list only for the
        // first box that is actually masked; clean frames keep the shared emptyList().
        var result: ArrayList<DetectedObject>? = null
        for (k in 0 until kept) {
            val i = nmsKeep[k]
            val cls = candCls[i]
            val score = candScore[i]
            // Share of the screen (the analysed region; the whole frame unless cropped).
            val area = (candR[i] - candL[i]) * (candB[i] - candT[i]) / (regionW * regionH)
            val appTh = AppRules.threshold(classThreshold[cls], tuning.boost(app, cls))
            val aspect = MaskRules.aspect((candR[i] - candL[i]) * frameW, (candB[i] - candT[i]) * frameH)
            val chrome = ScreenBands.isInChrome(
                (candT[i] - regionT) / regionH, (candB[i] - regionT) / regionH,
                regionW * frameW / (regionH * frameH)
            )
            val covered = MaskRules.isCovered(cls)
            val th: Float
            var decision: Int
            if (covered) {
                val expectBellyBelow = cls == 16
                var bellyAdj = false
                for (b in 0 until bellyCount) {
                    if (MaskRules.isAdjacentBelly(
                            candL[i], candT[i], candR[i], candB[i],
                            bellyL[b], bellyT[b], bellyR[b], bellyB[b], expectBellyBelow
                        )
                    ) {
                        bellyAdj = true
                        break
                    }
                }
                if (!bellyAdj && regionIndex >= 0) {
                    bellyAdj = board.hasAdjacentBelly(candL[i], candT[i], candR[i], candB[i], expectBellyBelow)
                }
                th = max(appTh, if (bellyAdj) MaskRules.MIN_MASK_SCORE else MaskRules.BIKINI_MIN_SCORE)
                decision = MaskRules.decideCovered(
                    cls, score, area, candHaloTop[i], candHaloBottom[i], candHaloSide[i],
                    appTh, tuning, aspect, chrome, bellyAdj
                )
            } else {
                // Never under MaskRules.MIN_MASK_SCORE (0.45).
                th = MaskRules.floorThreshold(appTh)
                decision = MaskRules.decide(
                    cls, score, area, candSkin[i], th, tuning, aspect,
                    spread = candSpread[i], edgeDensity = candEdge[i], chrome = chrome
                )
            }
            // 4.3.5: a small square's hit needs the big square to see something there as well.
            if (decision == MaskRules.MASK && regionIndex >= GridRegions.BIG_COUNT && tuning.scaleCheckOn) {
                decision = checkScale(i, cls, score, regionIndex, slotAtMs)
            }
            // Post-filter score, before the temporal check.
            hot?.offer(decision, score)
            // Only remember covered boxes that actually passed the bikini Skin Halo (never plain shirts).
            if (decision != MaskRules.BELOW && (!covered || decision == MaskRules.MASK)) {
                history.add(cls, candL[i], candT[i], candR[i], candB[i])
            }
            val effectiveThreshold = SizeRule.threshold(th, area, tuning)
            // 3.5.8: during fast scrolling, shield exposed detections on the VERY FIRST frame
            // (never wait for a second look after content has already scrolled past), while
            // keeping temporal confirmation on covered classes so clothing stays false-alarm free.
            val waits = if (decision != MaskRules.MASK || (scrollMode && !covered)) {
                false
            } else if (regionIndex >= 0) {
                regionTemporal.mustWait(
                    regionIndex, cls, score, effectiveThreshold, tuning.confirmMargin,
                    candL[i], candT[i], candR[i], candB[i], tuning.confirmWindow, slotAtMs
                )
            } else {
                history.mustWait(
                    cls, score, effectiveThreshold, tuning.confirmMargin,
                    candL[i], candT[i], candR[i], candB[i], tuning.confirmWindow
                )
            }
            if (waits) {
                decision = MaskRules.SKIP_UNCONFIRMED
                pendingConfirmation = true
            }
            // 3.7.13: diagnostic logging is always on and intentionally precedes the P2 hook.
            // Until P2 logging is integrated, these records contain the legacy decision.
            if (logging) DetectionLog.record(cls, score, area, decision == MaskRules.MASK, candSkin[i], tiles, decision)
            // The local Decision Ledger is always on, never uploaded and never persisted.
            DecisionLedger.record(cls, score, area, candSkin[i], decision)
            // --- Protection 2.0 decision layer (default OFF: this branch is not taken) ---
            // When p2On is false (every Protection2Tuning flag off, the default), nothing below
            // runs and the legacy decision flows to the mask check unchanged, bit-for-bit.
            if (p2On) {
                val required = SizeRule.threshold(th, area, tuning)
                val part = TemporalConfirm.part(cls)
                val priorState = p2Tracker.stateFor(part, candL[i], candT[i], candR[i], candB[i])
                val r = p2Layer.apply(
                    p2Tuning, decision, cls, score, area, candSkin[i], aspect,
                    candSpread[i], candEdge[i], th, required,
                    priorState, p2RechecksUsed, p2Features, p2Layer.reusableResult
                )
                if (r.holdForRecheck) {
                    // Held for a same-model recheck: force the next frame to be analysed (the
                    // existing pending-confirmation infrastructure re-runs the same region).
                    p2RechecksUsed++
                    pendingConfirmation = true
                    p2Tracker.record(part, candL[i], candT[i], candR[i], candB[i], r.nextRecheckState)
                    continue // not masked this frame
                }
                p2Tracker.record(part, candL[i], candT[i], candR[i], candB[i], r.nextRecheckState)
                if (!r.mask) continue // recheck cleared or a P2 skip: not masked
                if (r.decision != decision) {
                    // Confirmed recheck: mask now. The legacy log above is deliberately not
                    // rewritten; P2 final-decision logging remains a separate integration task.
                    decision = r.decision
                }
            }
            if (decision != MaskRules.MASK && decision != MaskRules.P2_RECHECK_CONFIRMED) continue
            val category = mapNudeNetClassToCategory(cls) ?: continue
            val out = result ?: ArrayList<DetectedObject>(kept).also { result = it }
            out.add(
                DetectedObject(
                    category, score, RectF(candL[i], candT[i], candR[i], candB[i]), cls,
                    skin = candSkin[i], threshold = SizeRule.threshold(th, area, tuning)
                )
            )
        }
        return result ?: emptyList()
    }

    /**
     * 4.3.5: [CrossScaleCheck] for merged candidate [i], which the mask rules would mask. MASK keeps
     * it; SKIP_SCALE = the big square looked at the same picture and found nothing; SKIP_UNCONFIRMED
     * = no big square has looked yet, both run in the next slot. It waits once, then it is masked.
     */
    private fun checkScale(i: Int, cls: Int, score: Float, region: Int, slotAtMs: Long): Int {
        if (!CrossScaleCheck.applies(cls, score)) return MaskRules.MASK
        val l = candL[i]
        val t = candT[i]
        val r = candR[i]
        val b = candB[i]
        // The shorter side of the box in the big square's 320 px input.
        val bigSide = (bigBounds[2] - bigBounds[0]) * frameW
        if (min((r - l) * frameW, (b - t) * frameH) * INPUT_SIZE < CrossScaleCheck.MIN_BIG_PX * bigSide) return MaskRules.MASK
        return when (scaleCheck.verdict(candPart[i], l, t, r, b, slotAtMs, slotAtMs, tileChanges, plateRegions)) {
            CrossScaleCheck.SUPPORTED -> {
                scaleCheck.remember(l, t, r, b, slotAtMs)
                MaskRules.MASK
            }
            CrossScaleCheck.REFUTED -> MaskRules.SKIP_SCALE
            CrossScaleCheck.STALE -> if ((scaleAsked and (1 shl region)) != 0) {
                MaskRules.MASK
            } else {
                askedSquare = region
                askedBig = scaleCheck.bestSquare(l, t, r, b, bigBounds)
                pendingConfirmation = true
                MaskRules.SKIP_UNCONFIRMED
            }
            else -> MaskRules.MASK
        }
    }

    /**
     * 2.7.0: forgets the previous frame's boxes, e.g. when another app comes to the front, so a
     * box in the old app can never "confirm" a weak one in the new app.
     */
    @Synchronized
    fun resetTemporal() {
        temporal.reset()
        pendingConfirmation = false
        p2Tracker.reset()
        for (lane in tileLanes) lane.cached = false
        tileChanges?.invalidateLanes()
        // 3.5.0: the previous app's boxes, hot zones and region histories go with it.
        resetGrid()
    }

    /**
     * Releases this detector's per-instance resources (letterbox bitmap, geometry).
     *
     * From 2.8.0 it deliberately does NOT close the OrtSession: the session, the OrtEnvironment
     * and the tensors belong to [ModelRuntime] and outlive MediaProjectionService restarts, which
     * is the whole point (a restart would otherwise re-read the model asset and re-run graph
     * optimization). Only a process teardown or a model-integrity failure frees them.
     *
     * 2.13.1 (B1): also stops this detector's two lane workers — after waiting (bounded) for a
     * lane task that is still running, so no task is cut off mid-run. 2.13.0 never shut its pool
     * down: every capture restart leaked two threads. The letterbox
     * bitmaps are only recycled when nothing can still be drawing into them (a stuck task, or a
     * live detect() still running after the service's 2 s stop wait); otherwise the GC takes them.
     * A closed detector stays usable: its next two-tile frame starts fresh workers.
     */
    @Synchronized
    fun close() {
        val stopped = workers.close(CLOSE_JOIN_TIMEOUT_MS)
        if (borrowed) {
            ModelRuntime.releaseBorrow()
            borrowed = false
        }
        activeModelName = ""
        warmupMs = -1L
        consecutiveFailures = 0
        merged.clear()
        resetGrid()
        val idle = stopped && !detecting
        tileLanes.forEach { lane ->
            if (idle) lane.contentBitmap?.let { if (!it.isRecycled) it.recycle() }
            lane.contentBitmap = null
            lane.contentCanvas = null
        }
        geometry = null
    }

    /** Live lane worker threads of this detector (tests/diagnostics; 0 after [close]). */
    internal fun liveWorkerThreads(): Int = workers.liveThreads()
}
