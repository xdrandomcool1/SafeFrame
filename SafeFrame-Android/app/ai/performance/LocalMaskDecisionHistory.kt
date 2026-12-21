package com.childsafety.engine.telemetry

import com.childsafety.engine.ai.Explanation
import com.childsafety.engine.ai.MaskRules
import java.util.TimeZone

/**
 * 2.10.0 (competition): the Decision Ledger — a local, always-on ring of the live detector's
 * decisions, drawn by the parent as a wall of glyphs (one square per decision).
 *
 * This answers the question the relay can never answer on its own: "the phone said no 4812 times
 * today, and here is the reason for all 4812."
 *
 * **Privacy: this ledger never leaves the phone.** It is the deliberate opposite of
 * [DetectionLog]: always on (no enable flag, no parent switch), in memory only, and it has no
 * upload path at all — no [com.childsafety.engine.sync.FamilySync] call, no HTTP, no
 * `SharedPreferences` entry for a single decision, no file. The per-token counters are plain
 * `IntArray` cells that die with the process, and the entries themselves die on app restart.
 * Nothing here is ever serialised; there is no code in this class that can turn an entry into
 * bytes, JSON or a request. The parent screen states this in one sentence next to the numbers.
 *
 * Storage is a ring of primitive arrays (no allocation in [record] or [frame]), guarded by one
 * private lock like [DetectionLog]. A new local calendar day starts a new wall: the counters and
 * the ring are cleared together, so the headline figure and the glyphs always describe the same
 * day.
 *
 * Every decision code is a [MaskRules] constant and every count is filed under its
 * [Explanation.decisionToken] index, so a glyph in the wall and a bar in the "why" chart are the
 * same number, and the tokens mean the same thing as in the detection log.
 */
object DecisionLedger {

    /** Entries the ring holds: a full wall plus a quiet day of use. */
    private const val CAPACITY = 4096
    private const val DAY_MS = 86_400_000L

    /** Room for every value a decision byte can carry. */
    private const val CODE_SPACE = 256

    /**
     * Decision code -> index in [Explanation.TOKENS], or -1 for a code with no token (never one of
     * the [MaskRules] constants, but a future code must not corrupt the counts). Built once at
     * class init so [record] maps without allocating and without duplicating the mapping that
     * [Explanation] owns.
     */
    private val tokenOf: IntArray = IntArray(CODE_SPACE) { code ->
        val i = Explanation.TOKENS.indexOf(Explanation.decisionToken(code))
        if (i < 0) -1 else i
    }

    /** Index of the "mask" token: every other known decision is a skip. */
    private val maskIndex: Int = Explanation.TOKENS.indexOf(Explanation.decisionToken(MaskRules.MASK))

    private val lock = Any()

    private val time = LongArray(CAPACITY)
    private val cls = ByteArray(CAPACITY)
    private val score = FloatArray(CAPACITY)
    private val area = FloatArray(CAPACITY)
    private val skin = FloatArray(CAPACITY)
    private val why = ByteArray(CAPACITY)
    private var head = 0
    private var size = 0

    /** Today's count per [Explanation.TOKENS] index. */
    private val counts = IntArray(Explanation.TOKENS.size)

    /** Analysed frames today (not boxes). */
    private var frames = 0

    /** Decisions today that carried a known token. */
    private var decisions = 0

    /** 4.0.8: fail-closed watchdog covers today (the independent pipeline-death watchdog). */
    private var failClosedCovers = 0

    /** 4.0.8: when the watchdog last covered the screen; 0 = never. */
    private var lastFailClosedCoverAtMs = 0L

    /** The local calendar day (epoch day) the counters belong to; [Long.MIN_VALUE] before the first. */
    private var day = Long.MIN_VALUE

    /** Local midnight (millis) of [day]: [rolloverLocked] returns early while `now` is inside. */
    private var dayStart = Long.MIN_VALUE

    /** One decision, as the wall and the histogram need it. Allocated only by [recent]. */
    data class Entry(
        val atMillis: Long,
        val classId: Int,
        val score: Float,
        val area: Float,
        val skin: Float,
        val decision: Int
    )

    /** Today's headline figures for the parent screen. */
    data class Totals(val frames: Int, val decisions: Int, val masked: Int, val skipped: Int)

    /**
     * Called from the live detector's `finish()`, once per NMS survivor. Must not allocate.
     *
     * @param classId NudeNet class (0..17).
     * @param score the box's confidence after NMS.
     * @param area the box's share of the screen (0..1).
     * @param skin skin share in the box; negative = the colour could not decide.
     * @param decision a [MaskRules] constant ([MaskRules.MASK] or one of the skip reasons).
     */
    fun record(classId: Int, score: Float, area: Float, skin: Float, decision: Int) {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            rolloverLocked(now)
            val i = (head + size) % CAPACITY
            time[i] = now
            cls[i] = classId.coerceIn(0, 127).toByte()
            this.score[i] = score
            this.area[i] = area
            this.skin[i] = skin
            why[i] = decision.toByte()
            // Full: the oldest entry goes (a ring, never a growing list).
            if (size < CAPACITY) size++ else head = (head + 1) % CAPACITY
            if (decision >= 0 && decision < tokenOf.size) {
                val ti = tokenOf[decision]
                if (ti >= 0) {
                    counts[ti]++
                    decisions++
                }
            }
        }
    }

    /** Called once per analysed frame (not per box). Must not allocate. */
    fun frame() {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            rolloverLocked(now)
            if (frames < Int.MAX_VALUE) frames++
        }
    }

    /**
     * 4.0.8: the independent fail-closed watchdog covered the whole screen (pipeline dead while
     * it should have been capturing). Local only like everything in this ledger; must not allocate.
     */
    fun noteFailClosedCover(now: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            rolloverLocked(now)
            if (failClosedCovers < Int.MAX_VALUE) failClosedCovers++
            lastFailClosedCoverAtMs = now
        }
    }

    /** 4.0.8: watchdog covers since the local day started (parent-facing diagnostics). */
    fun failClosedCoversToday(): Int {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            rolloverLocked(now)
            return failClosedCovers
        }
    }

    /** True when at least one box was recorded today. */
    fun hasData(): Boolean {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            rolloverLocked(now)
            return decisions > 0
        }
    }

    /**
     * Newest last, capped at [limit]. Allocates — call it off the hot path (the UI does, on
     * composition), never from the detector.
     */
    fun recent(limit: Int = 512): List<Entry> {
        if (limit <= 0) return emptyList()
        val now = System.currentTimeMillis()
        synchronized(lock) {
            rolloverLocked(now)
            val n = if (limit < size) limit else size
            if (n == 0) return emptyList()
            val out = ArrayList<Entry>(n)
            val start = (head + size - n) % CAPACITY
            for (k in 0 until n) {
                val i = (start + k) % CAPACITY
                out.add(Entry(time[i], cls[i].toInt(), score[i], area[i], skin[i], why[i].toInt()))
            }
            return out
        }
    }

    /** Count per decision token for today, in [Explanation.TOKENS] order. Allocates. */
    fun histogram(): Map<String, Int> {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            rolloverLocked(now)
            val out = LinkedHashMap<String, Int>(Explanation.TOKENS.size)
            for (k in Explanation.TOKENS.indices) out[Explanation.TOKENS[k]] = counts[k]
            return out
        }
    }

    /** Today's headline figures. Allocates one small object; the UI calls it on a timer. */
    fun totals(): Totals {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            rolloverLocked(now)
            val masked = if (maskIndex >= 0) counts[maskIndex] else 0
            return Totals(frames, decisions, masked, decisions - masked)
        }
    }

    /** Clears everything (the parent can reset the wall between demos). No allocation. */
    fun reset() {
        synchronized(lock) {
            counts.fill(0)
            frames = 0
            decisions = 0
            failClosedCovers = 0
            lastFailClosedCoverAtMs = 0L
            head = 0
            size = 0
            // Force the next call to re-derive the day instead of trusting today's window.
            day = Long.MIN_VALUE
            dayStart = Long.MIN_VALUE
        }
    }

    /**
     * Under [lock]: a new local calendar day starts an empty ledger — counters and ring together,
     * so the headline figure and the wall always describe the same day.
     *
     * The common case (still inside today's window) is two comparisons and no clock-zone lookup,
     * so [record] stays allocation-free. The zone is read only when the window is left, which is
     * at most once per local day (and once more across a daylight-saving shift).
     */
    private fun rolloverLocked(nowMillis: Long) {
        if (nowMillis >= dayStart && nowMillis < dayStart + DAY_MS) return
        val offset = TimeZone.getDefault().getOffset(nowMillis)
        val today = Math.floorDiv(nowMillis + offset, DAY_MS)
        dayStart = today * DAY_MS - offset
        if (today == day) return
        day = today
        counts.fill(0)
        frames = 0
        decisions = 0
        failClosedCovers = 0
        lastFailClosedCoverAtMs = 0L
        head = 0
        size = 0
    }
}
