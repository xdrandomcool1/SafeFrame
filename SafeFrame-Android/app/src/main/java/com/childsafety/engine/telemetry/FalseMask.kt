package com.childsafety.engine.telemetry

import android.content.Context
import android.content.SharedPreferences
import com.childsafety.engine.ai.MaskRules
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.LocalDate
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * 2.8.0: "this mask was wrong" feedback from the child (overlay "Ez téves" button) and the count
 * the parent's health card shows.
 *
 * The owner's tuning loop has one missing number today: how often the phone masks something the
 * child says is harmless. The detection log (GEMINI.md §10) shows what the model scored, but only
 * the child can say that a mask was unnecessary, and that is the rate the thresholds (§4, §11) are
 * tuned against. A tap is a number, never a picture: per day a total and a per-class count, plus
 * the day they belong to. No box, no score history, no text, nothing that identifies content.
 *
 * Storage is one SharedPreferences file ("sf_false_mask") holding at most 7 day totals so the
 * parent card can draw a week strip. [report] runs on a user tap, so a couple of small strings and
 * an `apply()` are fine; it must never throw, because a lost tap is better than a crash over an
 * overlay button.
 */
object FalseMask {

    private const val PREFS = "sf_false_mask"

    /** The epoch day the today fields belong to (a new day starts at local midnight). */
    private const val KEY_DAY = "day"

    /** Today's total, duplicated out of [KEY_DAYS] so a single int read is enough at startup. */
    private const val KEY_COUNT = "count"

    /** "epochDay=count;epochDay=count;..." — the week strip, at most [MAX_DAYS] entries. */
    private const val KEY_DAYS = "days"

    /** "classId=count;classId=count;..." — today's split by body part, for the threshold tuning. */
    private const val KEY_CLASSES = "classes"

    /** The parent card shows a week; older days would only grow the file. */
    private const val MAX_DAYS = 7

    /** A count is a small number; anything past this is a corrupted file, not a busy day. */
    private const val MAX_COUNT = 10_000

    private val lock = Any()
    private var prefs: SharedPreferences? = null

    /** Volatile: read outside the lock by the early return of [init] and by [rolloverLocked]. */
    @Volatile
    private var initialized = false

    /** The day the in-memory counters belong to (epoch day, local time). */
    private var day = Long.MIN_VALUE

    /** Day totals, at most [MAX_DAYS] entries. */
    private val days = HashMap<Long, Int>(MAX_DAYS)

    /** Today's per-class counts: which body part the child called a false mask. */
    private val classes = HashMap<Int, Int>(8)

    private val _today = MutableStateFlow(0)

    /** Today's count; 0 right after midnight, before the first report of the new day. */
    val today: StateFlow<Int> = _today.asStateFlow()

    /** Wakes once a minute so the overlay and the parent card see 0 after midnight without a tap. */
    private var rolloverTicker: ScheduledExecutorService? = null

    /**
     * Loads the persisted counters. Safe to call more than once (Application.onCreate and every
     * [report] call it); only the first call reads the file.
     */
    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        val p = try {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        } catch (_: Exception) {
            // No storage: the counter still works in memory for this session.
            synchronized(lock) {
                day = todayEpochDay()
                days[day] = 0
                initialized = true
            }
            return
        }
        runCatching {
            synchronized(lock) {
                prefs = p
                parseDays(p.getString(KEY_DAYS, null)).forEach { (d, c) -> days[d] = c }
                val savedDay = p.getLong(KEY_DAY, Long.MIN_VALUE)
                val today = todayEpochDay()
                day = today
                if (savedDay == today) {
                    // Same day: keep today's total and its per-class split.
                    _today.value = (days[today] ?: p.getInt(KEY_COUNT, 0)).coerceIn(0, MAX_COUNT)
                    days[today] = _today.value
                    parseClasses(p.getString(KEY_CLASSES, null)).forEach { (cls, c) -> classes[cls] = c }
                } else {
                    // A new day (or a first start): yesterday's total stays in the strip, today is 0.
                    days[today] = 0
                    _today.value = 0
                }
                // Set last: a concurrent [report] that got here first must not roll over an
                // unloaded counter (rolloverLocked no-ops until this flag is set).
                initialized = true
                pruneLocked()
                persistLocked()
            }
            // Only a counter with a value needs the midnight reset; a device that never used the
            // button (or never had a tap today) does not get a timer.
            if (_today.value > 0) startTicker()
        }
    }

    /**
     * One "this mask was wrong" tap: increments today's counter and persists it. [score] is the
     * confidence of the mask that was shown (kept only for the detection log). Numbers only.
     *
     * The caller decides the thread (`apply()` is asynchronous, but the small string build is not
     * worth a main-thread stall on a busy device: call it off the main thread if convenient).
     */
    fun report(context: Context, classId: Int, score: Float) {
        // Never throw: the button lives over the protected app and must not be able to crash it.
        runCatching {
            init(context)
            // -1 is ResolvedMaskRegion's "unknown class": the tap still counts as a false mask,
            // it just cannot be attributed to a body part.
            val cls = classId.coerceIn(-1, 255)
            synchronized(lock) {
                rolloverLocked()
                val next = (_today.value + 1).coerceAtMost(MAX_COUNT)
                _today.value = next
                days[day] = next
                classes[cls] = ((classes[cls] ?: 0) + 1).coerceAtMost(MAX_COUNT)
                pruneLocked()
                persistLocked()
            }
            // From the first tap on, the ticker keeps `today` honest across midnight even when the
            // overlay or the parent card is only looking at the flow.
            startTicker()
            // The detection log is the tuning channel (GEMINI.md §10): while the parent has it on,
            // the same tap becomes one event, so the relay summary can show false masks per class.
            // DetectionLog.record is a no-op when it is off, and it drops an unknown class itself.
            if (cls >= 0) {
                DetectionLog.record(
                    classId = cls,
                    confidence = score.coerceIn(0f, 1f),
                    boxArea = 0f,       // no box is kept for a tap
                    wasMasked = true,   // it was masked, and the child says wrongly
                    decision = MaskRules.MASK
                )
            }
        }
    }

    /** The count of [dateEpochDay] (epoch day, local time); 0 for a day that is not kept. */
    fun countFor(dateEpochDay: Long): Int {
        synchronized(lock) {
            rolloverLocked()
            return days[dateEpochDay] ?: 0
        }
    }

    /** Today's per-class counts (body part -> taps); empty after midnight. For the parent card. */
    fun classCountsToday(): Map<Int, Int> {
        synchronized(lock) {
            rolloverLocked()
            return HashMap(classes)
        }
    }

    private fun todayEpochDay(): Long = LocalDate.now().toEpochDay()

    /** Under [lock]: a new local day clears today's counters but keeps the week strip. */
    private fun rolloverLocked() {
        // Before init there is nothing persisted to roll over: a rollover here would write an
        // empty day over the stored count as soon as init loads the file.
        if (!initialized) return
        val now = todayEpochDay()
        if (day == now) return
        day = now
        if (!days.containsKey(now)) days[now] = 0
        _today.value = days[now] ?: 0
        classes.clear()
        pruneLocked()
        persistLocked()
    }

    /** Under [lock]: at most [MAX_DAYS] days, oldest first out. */
    private fun pruneLocked() {
        if (days.size <= MAX_DAYS) return
        val keep = days.keys.sortedDescending().take(MAX_DAYS).toHashSet()
        days.keys.retainAll(keep)
    }

    /** Under [lock]: one `apply()`, a handful of numbers. */
    private fun persistLocked() {
        val p = prefs ?: return
        val daysText = days.entries.sortedBy { it.key }.joinToString(";") { "${it.key}=${it.value}" }
        val classesText = classes.entries.sortedBy { it.key }.joinToString(";") { "${it.key}=${it.value}" }
        p.edit()
            .putLong(KEY_DAY, day)
            .putInt(KEY_COUNT, _today.value)
            .putString(KEY_DAYS, daysText)
            .putString(KEY_CLASSES, classesText)
            .apply()
    }

    private fun parseDays(text: String?): Map<Long, Int> = parsePairs(text) { it.toLongOrNull() }

    private fun parseClasses(text: String?): Map<Int, Int> = parsePairs(text) { it.toIntOrNull() }

    /** "k=v;k=v" into a map; a malformed pair is skipped, a corrupt file must not crash the app. */
    private fun <K> parsePairs(text: String?, key: (String) -> K?): Map<K, Int> {
        if (text.isNullOrEmpty()) return emptyMap()
        val out = HashMap<K, Int>(8)
        for (part in text.split(';')) {
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            val k = key(part.substring(0, eq)) ?: continue
            val v = part.substring(eq + 1).toIntOrNull() ?: continue
            out[k] = v.coerceIn(0, MAX_COUNT)
        }
        return out
    }

    private fun startTicker() {
        if (rolloverTicker != null) return
        rolloverTicker = try {
            Executors.newSingleThreadScheduledExecutor { r ->
                Thread(r, "SafeFrame-FalseMask").apply { isDaemon = true }
            }.also { ex ->
                ex.scheduleWithFixedDelay({
                    runCatching { synchronized(lock) { rolloverLocked() } }
                }, 60L, 60L, TimeUnit.SECONDS)
            }
        } catch (_: Exception) {
            null // No ticker: the count still rolls over on the next report/countFor.
        }
    }
}
