package com.childsafety.engine.ai

import android.graphics.RectF
import com.childsafety.engine.policy.SafetyCategory
import kotlin.math.abs

/**
 * Plate memory (2.6.0). The screen capture records our own black plates too, so on the frame
 * after a plate appears the model sees black where the content was, finds nothing, and the plate
 * used to come down after the grace windows (about 2–3 s), the content flashed through, the model
 * found it again, and so on.
 *
 * A masked box is remembered. When a later analysis does not find it again, it is still masked
 * as long as (1) the frame is black inside it — our plate is still on it, so the content under it
 * is unseen, not gone —, (2) no scene cut happened (most of the screen changed without a scroll),
 * and (3) the model last confirmed it less than [HOLD_MAX_MS] ago. Boxes follow the content on a
 * scroll ([shift]) together with the plates.
 *
 * Optional confirmation ([confirmFrames] = 2, remote tuning, off by default): a new box of a
 * "covered" or torso class under its threshold + [CONFIRM_MARGIN] is masked only when the next
 * analysis finds it again; bare classes are always masked at once.
 *
 * Pure, so the rules are unit-tested; the caller supplies the black-share sampler.
 */
class PlateMemory {
    companion object {
        const val HOLD_MAX_MS = 30_000L
        const val MIN_BLACK = 0.80f
        const val MATCH_IOU = 0.30f
        const val MAX_ENTRIES = 16
        /** Share of change-detector blocks that changed, without a scroll, that counts as a new scene. */
        const val SCENE_CUT_SHARE = 0.60f
        const val CONFIRM_MARGIN = 0.25f
        const val PENDING_MAX_MS = 1_500L

        /** Classes whose new boxes may wait for a second look (covered parts, male chest, belly). */
        fun confirmable(cls: Int): Boolean = cls == 0 || cls == 15 || cls == 16 || cls == 17 || cls == 5 || cls == 13
    }

    private class Entry(var obj: DetectedObject, var confirmedAt: Long)

    private val entries = ArrayList<Entry>(MAX_ENTRIES)
    private val pending = ArrayList<Entry>(MAX_ENTRIES)

    val size: Int get() = entries.size

    @Synchronized
    fun clear() {
        entries.clear()
        pending.clear()
    }

    /** The content moved by [dy] (share of the frame height, positive = down). */
    @Synchronized
    fun shift(dy: Float) {
        if (dy == 0f) return
        for (list in arrayOf(entries, pending)) {
            val it = list.iterator()
            while (it.hasNext()) {
                val e = it.next()
                val b = e.obj.boundingBox
                val moved = rect(b.left, b.top + dy, b.right, b.bottom + dy)
                if (moved.bottom <= 0f || moved.top >= 1f) { it.remove(); continue }
                e.obj = e.obj.copy(boundingBox = moved)
            }
        }
    }

    /**
     * After one analysis: [detected] is what the model masked on this frame. Returns what to mask:
     * the confirmed new detections plus the remembered boxes that still qualify (see class doc).
     * [blackShare] answers the share of black samples inside a frame-normalized box.
     */
    @Synchronized
    fun merge(
        detected: List<DetectedObject>,
        now: Long,
        sceneCut: Boolean,
        confirmFrames: Int = 1,
        blackShare: (RectF) -> Float
    ): List<DetectedObject> {
        if (sceneCut) {
            entries.clear()
            pending.clear()
        }
        val matched = BooleanArray(entries.size)
        val out = ArrayList<DetectedObject>(detected.size + entries.size)

        for (d in detected) {
            val i = best(entries, d.boundingBox)
            if (i >= 0) {
                matched[i] = true
                entries[i].obj = d
                entries[i].confirmedAt = now
                out.add(d)
                continue
            }
            if (confirmFrames >= 2 && needsConfirmation(d)) {
                val p = best(pending, d.boundingBox)
                if (p < 0 || now - pending[p].confirmedAt > PENDING_MAX_MS) {
                    if (p >= 0) pending.removeAt(p)
                    if (pending.size < MAX_ENTRIES) pending.add(Entry(d, now))
                    continue
                }
                pending.removeAt(p)
            }
            out.add(d)
            if (entries.size < MAX_ENTRIES) entries.add(Entry(d, now))
        }
        pending.removeAll { now - it.confirmedAt > PENDING_MAX_MS }

        // Unmatched remembered boxes: still masked only while our plate visibly covers them.
        var k = 0
        val it = entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            val wasMatched = k < matched.size && matched[k]
            k++
            if (wasMatched || out.any { it === e.obj }) continue
            val keep = now - e.confirmedAt < HOLD_MAX_MS && blackShare(shrink(e.obj.boundingBox)) >= MIN_BLACK
            if (keep) out.add(e.obj) else it.remove()
        }
        return out
    }

    private fun needsConfirmation(d: DetectedObject): Boolean {
        if (!confirmable(d.classId)) return false
        val needed = if (d.threshold >= 0f) d.threshold else 0f
        return d.confidence < needed + CONFIRM_MARGIN
    }

    private fun best(list: List<Entry>, box: RectF): Int {
        var bi = -1
        var bv = MATCH_IOU
        for (i in list.indices) {
            val b = list[i].obj.boundingBox
            val v = DetectionMath.iou(b.left, b.top, b.right, b.bottom, box.left, box.top, box.right, box.bottom)
            if (v > bv) { bv = v; bi = i }
        }
        return bi
    }

    /** The plate is larger than the box; 15% in from every side is surely under it. */
    private fun shrink(b: RectF): RectF {
        val dx = (b.right - b.left) * 0.15f
        val dy = (b.bottom - b.top) * 0.15f
        return rect(b.left + dx, b.top + dy, b.right - dx, b.bottom - dy)
    }
}

/** RectF through its public fields (works on the JVM test stubs too, where the constructor is a no-op). */
internal fun rect(l: Float, t: Float, r: Float, b: Float): RectF =
    RectF().also { it.left = l; it.top = t; it.right = r; it.bottom = b }

/**
 * Vertical scroll between two frames (2.6.0), from a row profile: the mean luma of a few samples
 * per row. Black samples (luma <= [BLACK_LUMA]: our plates, letterbox bars) are left out, so a
 * plate standing still while the content moves under it does not pull the estimate to zero.
 * The shift with the lowest mean absolute difference wins if it is clearly better than no shift
 * and clearly better than any other candidate (repeating lists stay ambiguous: no shift).
 *
 * Pure and allocation-free after construction: runs on every captured frame while plates are up.
 */
class ScrollEstimator(val rows: Int, val maxShift: Int = rows / 4) {
    companion object {
        const val BLACK_LUMA = 6
        /** Profile entry of a row whose samples were all black. */
        const val EMPTY = -1
        const val MIN_TEXTURE = 3f
        const val MIN_MOTION = 1.5f
        const val BEST_RATIO = 0.5f
        const val UNIQUE_RATIO = 1.25f
    }

    private var prev = IntArray(rows)
    private var cur = IntArray(rows)
    private var hasPrev = false
    private val cost = FloatArray(2 * maxShift + 1)

    /** Row profile of the frame being estimated; fill it, then call [estimate]. */
    val profile: IntArray get() = cur

    fun reset() { hasPrev = false }

    /**
     * Compares [profile] with the previous one; returns the content shift in rows (positive = the
     * content moved up, i.e. scrolled down) or 0 when there is no reliable shift.
     */
    fun estimate(): Int {
        val result = if (hasPrev) bestShift() else 0
        val t = prev; prev = cur; cur = t
        hasPrev = true
        return result
    }

    private fun bestShift(): Int {
        if (texture(cur) < MIN_TEXTURE) return 0
        var bestS = 0
        var bestC = Float.MAX_VALUE
        for (s in -maxShift..maxShift) {
            val c = sad(s)
            cost[s + maxShift] = c
            if (c < bestC) { bestC = c; bestS = s }
        }
        val zero = cost[maxShift]
        if (bestS == 0 || zero < MIN_MOTION || bestC > BEST_RATIO * zero) return 0
        // Ambiguity: another clear minimum away from the best (periodic content).
        var second = Float.MAX_VALUE
        for (s in -maxShift..maxShift) {
            if (abs(s - bestS) <= 2) continue
            val c = cost[s + maxShift]
            if (c < second) second = c
        }
        if (second <= UNIQUE_RATIO * bestC) return 0
        return bestS
    }

    /** Mean |cur[y] - prev[y + s]| over rows where both are present; MAX when too few overlap. */
    private fun sad(s: Int): Float {
        var sum = 0L
        var n = 0
        val y0 = maxOf(0, -s)
        val y1 = minOf(rows, rows - s)
        for (y in y0 until y1) {
            val a = cur[y]
            val b = prev[y + s]
            if (a == EMPTY || b == EMPTY) continue
            sum += abs(a - b)
            n++
        }
        return if (n < rows / 3) Float.MAX_VALUE else sum.toFloat() / n
    }

    private fun texture(p: IntArray): Float {
        var n = 0
        var sum = 0L
        for (v in p) if (v != EMPTY) { sum += v; n++ }
        if (n < rows / 3) return 0f
        val mean = sum.toFloat() / n
        var dev = 0f
        for (v in p) if (v != EMPTY) dev += abs(v - mean)
        return dev / n
    }
}
