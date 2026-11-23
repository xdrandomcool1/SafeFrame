package com.childsafety.engine.telemetry

import android.content.Context
import com.childsafety.engine.BuildConfig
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
 * how many frames were analysed per app. Never pixels, screenshots or text.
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
            synchronized(lock) { size = 0; frames.clear() }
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

    /** One analysed frame's latency, the battery temperature and the tiles the thermal guard allows. */
    fun latency(ms: Long, batteryTempC: Float, tilesAllowed: Int) {
        if (!enabled) return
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
        val taken: Int
        synchronized(lock) {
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
                )
            }
            frames.forEach { (pkg, n) -> if (n[0] > 0) frameCounts.put(pkg, n[0]) }
        }
        if (taken == 0 && frameCounts.length() == 0) return
        val body = JSONObject()
            .put("appVersion", BuildConfig.VERSION_NAME)
            .put("model", model)
            .put("frames", frameCounts)
            .put("events", events)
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
            frameCounts.keys().forEach { pkg -> frames[pkg]?.let { it[0] = maxOf(0, it[0] - frameCounts.getInt(pkg)) } }
            _status.value = Status(_status.value.sent + taken, System.currentTimeMillis(), size, failing = false)
        }
    }
}
