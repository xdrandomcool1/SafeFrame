package com.childsafety.engine.telemetry

import android.content.Context
import com.childsafety.engine.BuildConfig
import com.childsafety.engine.ai.MaskRules
import com.childsafety.engine.sync.FamilySync
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Detection log for tuning the threshold (docs/RUNBOOK.md "Detection log"). Off by default; the
 * parent switches it on in the parent view on the child's phone, and the child sees it in
 * "Mit lát?". While on, every detection the model scores at [LOG_MIN_SCORE] or more is recorded
 * (also the ones below the masking threshold) and sent every 30 seconds to our relay
 * (`POST /debug/detections`, signed like every relay call).
 *
 * Only numbers leave the phone: class, score, box area, masked or not, the app in front, and
 * how many frames were analysed per app. From 2.5.0 also the phone type (manufacturer + model),
 * per detection the skin share in the box, the tiles and why it was not masked (skin filter or
 * size rule), and per minute the analysis latency p50/p90, the battery temperature and the tiles
 * the thermal guard allowed. Never pixels, screenshots or text.
 *
 * Recording is primitive arrays in a ring (no allocation per detection); the upload runs on its
 * own thread.
 */
object DetectionLog {
    const val LOG_MIN_SCORE = 0.25f
    private const val CAPACITY = 4096
    private const val BATCH = 1000
    private const val FLUSH_SECONDS = 30L
    // A static screen is re-scanned every 2 s: the same box with the same score is logged once.
    private const val REPEAT_MS = 3_000L
    private const val PREFS = "sf_overlay_debug"
    private const val KEY = "send_detections"

    @Volatile
    var enabled = false
        private set

    /** The app in front, set by ScreenFrameProcessor before each analysed frame. */
    @Volatile
    var currentApp: String = ""

    /** The model in use (INT8 or FP32), set by the detector. */
    @Volatile
    var model: String = ""

    private val lock = Any()
    private val time = LongArray(CAPACITY)
    private val app = arrayOfNulls<String>(CAPACITY)
    private val cls = ByteArray(CAPACITY)
    private val score = FloatArray(CAPACITY)
    private val area = FloatArray(CAPACITY)
    private val masked = BooleanArray(CAPACITY)
    private val skin = FloatArray(CAPACITY)
    private val tiles = ByteArray(CAPACITY)
    private val why = ByteArray(CAPACITY)
    private var head = 0
    private var size = 0
    private val frames = HashMap<String, IntArray>()

    // Per-minute performance: latencies of the running minute, finished minutes in a small ring.
    private const val MINUTE_MS = 60_000L
    private const val MAX_SAMPLES = 1024
    private const val PERF_CAPACITY = 120
    private val minuteSamples = LongArray(MAX_SAMPLES)
    private var minuteCount = 0
    private var minuteStart = 0L
    private var minuteTemp = 0f
    private var minuteTiles = 2
    private val perfT = LongArray(PERF_CAPACITY)
    private val perfP50 = IntArray(PERF_CAPACITY)
    private val perfP90 = IntArray(PERF_CAPACITY)
    private val perfTemp = FloatArray(PERF_CAPACITY)
    private val perfTiles = ByteArray(PERF_CAPACITY)
    private var perfHead = 0
    private var perfSize = 0

    private val deviceType: String by lazy {
        "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}".trim().take(64)
    }

    // Plates the child marked as a mistake (2.6.0): a small ring of their own.
    private const val REPORT_CAPACITY = 100
    private const val KEY_REPORTS = "fp_reports"
    private val repT = LongArray(REPORT_CAPACITY)
    private val repApp = arrayOfNulls<String>(REPORT_CAPACITY)
    private val repCls = ByteArray(REPORT_CAPACITY)
    private val repS = FloatArray(REPORT_CAPACITY)
    private val repA = FloatArray(REPORT_CAPACITY)
    private val repK = FloatArray(REPORT_CAPACITY)
    private var repHead = 0
    private var repSize = 0
    @Volatile private var appContext: Context? = null

    private val lastT = LongArray(18)
    private val lastS = FloatArray(18)
    private val lastA = FloatArray(18)

    /** For the settings row: is it working? */
    data class Status(val sent: Int = 0, val lastSentAt: Long = 0L, val pending: Int = 0, val failing: Boolean = false)

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status

    private var flusher: ScheduledExecutorService? = null
    private var initialized = false

    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        initialized = true
        appContext = context.applicationContext
        enabled = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)
        if (enabled) startFlusher()
    }

    fun isEnabled(context: Context): Boolean {
        init(context)
        return enabled
    }

    @Synchronized
    fun setEnabled(context: Context, on: Boolean) {
        init(context)
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()
        enabled = on
        if (on) {
            startFlusher()
        } else {
            flusher?.shutdownNow()
            flusher = null
            synchronized(lock) { size = 0; frames.clear(); perfSize = 0; minuteCount = 0 }
        }
    }

    /** One analysed frame in [currentApp]. */
    fun frame() {
        if (!enabled) return
        synchronized(lock) { frames.getOrPut(currentApp) { IntArray(1) }[0]++ }
    }

    /**
     * One detection after NMS. [skinRatio] is the skin share in the box (-1 = colour could not
     * decide), [tilesUsed] the tiles of that frame, [decision] a MaskRules value (why it was
     * skipped: below threshold, skin or size).
     */
    fun record(
        classId: Int, confidence: Float, boxArea: Float, wasMasked: Boolean,
        skinRatio: Float = -1f, tilesUsed: Int = 0, decision: Int = if (wasMasked) 0 else 1
    ) {
        if (!enabled) return
        val now = System.currentTimeMillis()
        synchronized(lock) {
            if (classId in 0 until 18) {
                if (now - lastT[classId] < REPEAT_MS &&
                    kotlin.math.abs(lastS[classId] - confidence) < 0.002f && kotlin.math.abs(lastA[classId] - boxArea) < 0.0005f
                ) return
                lastT[classId] = now; lastS[classId] = confidence; lastA[classId] = boxArea
            }
            val i = (head + size) % CAPACITY
            time[i] = now
            app[i] = currentApp
            cls[i] = classId.toByte()
            score[i] = confidence
            area[i] = boxArea
            masked[i] = wasMasked
            skin[i] = skinRatio
            tiles[i] = tilesUsed.toByte()
            why[i] = decision.toByte()
            // Full: the oldest entry goes.
            if (size < CAPACITY) size++ else head = (head + 1) % CAPACITY
        }
    }

    /**
     * The child long-pressed a plate: "this was a mistake" (2.6.0). Counted on this phone always
     * (the parent view shows the count); sent with the next batch only while the log is on. The
     * plate stays: a child cannot uncover anything this way.
     */
    fun report(classId: Int, confidence: Float, boxArea: Float, skinRatio: Float) {
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.let { p ->
            p.edit().putInt(KEY_REPORTS, p.getInt(KEY_REPORTS, 0) + 1).apply()
        }
        if (!enabled) return
        synchronized(lock) {
            val i = (repHead + repSize) % REPORT_CAPACITY
            repT[i] = System.currentTimeMillis()
            repApp[i] = currentApp
            repCls[i] = classId.coerceIn(-1, 17).toByte()
            repS[i] = confidence.coerceIn(0f, 1f)
            repA[i] = boxArea.coerceIn(0f, 1f)
            repK[i] = skinRatio.coerceIn(-1f, 1f)
            if (repSize < REPORT_CAPACITY) repSize++ else repHead = (repHead + 1) % REPORT_CAPACITY
        }
    }

    /** How many plates the child marked as a mistake on this phone. */
    fun reportCount(context: Context): Int =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_REPORTS, 0)

    /** One analysed frame's latency, the battery temperature and the tiles the thermal guard allows. */
    fun latency(ms: Long, batteryTempC: Float, tilesAllowed: Int) {
        if (!enabled) return
        val now = System.currentTimeMillis()
        synchronized(lock) {
            if (minuteCount > 0 && now - minuteStart >= MINUTE_MS) closeMinute()
            if (minuteCount == 0) minuteStart = now
            if (minuteCount < MAX_SAMPLES) minuteSamples[minuteCount++] = ms
            minuteTemp = batteryTempC
            minuteTiles = tilesAllowed
        }
    }

    /** Under [lock]: p50/p90 of the running minute into the perf ring (sorts in place, no allocation). */
    private fun closeMinute() {
        val n = minuteCount
        if (n == 0) return
        java.util.Arrays.sort(minuteSamples, 0, n)
        val i = (perfHead + perfSize) % PERF_CAPACITY
        perfT[i] = minuteStart
        perfP50[i] = minuteSamples[(n - 1) / 2].coerceAtMost(60_000L).toInt()
        perfP90[i] = minuteSamples[((n - 1) * 9) / 10].coerceAtMost(60_000L).toInt()
        perfTemp[i] = minuteTemp
        perfTiles[i] = minuteTiles.coerceIn(1, 2).toByte()
        if (perfSize < PERF_CAPACITY) perfSize++ else perfHead = (perfHead + 1) % PERF_CAPACITY
        minuteCount = 0
    }

    @Synchronized
    private fun startFlusher() {
        if (flusher != null) return
        flusher = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "SafeFrame-DetectionLog").apply { isDaemon = true } }
            .also { it.scheduleWithFixedDelay({ runCatching { flush() } }, FLUSH_SECONDS, FLUSH_SECONDS, TimeUnit.SECONDS) }
    }

    /** Sends up to [BATCH] entries; they leave the ring only after the relay accepted them. */
    private fun flush() {
        val api = FamilySync.api ?: return
        val events = JSONArray()
        val frameCounts = JSONObject()
        val perf = JSONArray()
        val reports = JSONArray()
        val taken: Int
        val perfTaken: Int
        val repTaken: Int
        synchronized(lock) {
            repTaken = repSize
            for (k in 0 until repTaken) {
                val i = (repHead + k) % REPORT_CAPACITY
                reports.put(
                    JSONObject().put("t", repT[i]).put("app", repApp[i].orEmpty()).put("cls", repCls[i].toInt())
                        .put("s", repS[i].toDouble()).put("a", repA[i].toDouble())
                        .apply { if (repK[i] >= 0f) put("k", Math.round(repK[i] * 1000) / 1000.0) }
                )
            }
            if (minuteCount > 0 && System.currentTimeMillis() - minuteStart >= MINUTE_MS) closeMinute()
            perfTaken = perfSize
            for (k in 0 until perfTaken) {
                val i = (perfHead + k) % PERF_CAPACITY
                perf.put(
                    JSONObject()
                        .put("t", perfT[i])
                        .put("p50", perfP50[i])
                        .put("p90", perfP90[i])
                        .put("temp", (Math.round(perfTemp[i].coerceIn(-40f, 120f) * 10) / 10.0))
                        .put("tl", perfTiles[i].toInt())
                )
            }
            taken = minOf(size, BATCH)
            for (k in 0 until taken) {
                val i = (head + k) % CAPACITY
                events.put(
                    JSONObject()
                        .put("t", time[i])
                        .put("app", app[i].orEmpty())
                        .put("cls", cls[i].toInt())
                        .put("s", score[i].toDouble())
                        .put("a", area[i].coerceIn(0f, 1f).toDouble())
                        .put("m", masked[i])
                        .put("k", Math.round(skin[i].coerceIn(-1f, 1f) * 1000) / 1000.0)
                        .apply {
                            if (tiles[i] in 1..2) put("tl", tiles[i].toInt())
                            when (why[i].toInt()) {
                                MaskRules.SKIP_SKIN -> put("why", "skin")
                                MaskRules.SKIP_SIZE -> put("why", "size")
                            }
                        }
                )
            }
            frames.forEach { (pkg, n) -> if (n[0] > 0) frameCounts.put(pkg, n[0]) }
        }
        if (taken == 0 && frameCounts.length() == 0 && perfTaken == 0 && repTaken == 0) return
        val body = JSONObject()
            .put("appVersion", BuildConfig.VERSION_NAME)
            .put("model", model)
            .put("device", deviceType)
            .put("frames", frameCounts)
            .put("events", events)
            .apply { if (perfTaken > 0) put("perf", perf) }
            .apply { if (repTaken > 0) put("reports", reports) }
        try {
            api.call("POST", "/debug/detections", body)
        } catch (e: Exception) {
            _status.value = _status.value.copy(pending = size, failing = true)
            throw e
        }
        synchronized(lock) {
            // Entries recorded meanwhile stay (if the ring overflowed during the upload, a few
            // unsent ones go too: fine for statistics).
            val drop = minOf(taken, size)
            head = (head + drop) % CAPACITY
            size -= drop
            val perfDrop = minOf(perfTaken, perfSize)
            perfHead = (perfHead + perfDrop) % PERF_CAPACITY
            perfSize -= perfDrop
            val repDrop = minOf(repTaken, repSize)
            repHead = (repHead + repDrop) % REPORT_CAPACITY
            repSize -= repDrop
            frameCounts.keys().forEach { pkg -> frames[pkg]?.let { it[0] = maxOf(0, it[0] - frameCounts.getInt(pkg)) } }
            _status.value = Status(_status.value.sent + taken, System.currentTimeMillis(), size, failing = false)
        }
    }
}
