package com.childsafety.engine.ai

import android.graphics.RectF
import com.childsafety.engine.policy.SafetyCategory
import kotlin.math.abs

/**
 * Plate memory (2.6.0, wired in 2.18.3). The screen capture records our own black plates too, so
 * on the frame after a plate appears the model sees black where the content was, finds nothing,
 * and the plate used to come down after the grace windows (about 2 s), the content flashed
 * through, the model found it again, and so on — about 28 times a minute on a still screen.
 *
 * A masked box is remembered. When a later analysis does not find it again, it is still masked
 * as long as (1) the frame is black inside it — our plate is still on it, so the content under it
 * is unseen, not gone —, (2) no scene cut happened (most of the screen changed), (3) the model
 * last confirmed it less than the hold time ago ([HOLD_MAX_MS] by default, remote tuning
 * `holdMaxMs`), and (4, 2.18.3) the ring of content just outside its plate still looks the same
 * as when the hold began ([RingSampler]). (1) alone is nearly always true — our plate *is*
 * black — so (4) is what lets a swapped carousel image or a small scroll release the plate at
 * once; the ordinary detection then decides again. Boxes can follow the content on a scroll
 * ([shift]) together with the plates.
 *
 * Optional confirmation ([confirmFrames] = 2, off by default): a new box of a "covered" or torso
 * class under its threshold + [CONFIRM_MARGIN] is masked only when the next analysis finds it
 * again; bare classes are always masked at once.
 *
 * Pure, so the rules are unit-tested; the caller supplies the black-share and ring samplers.
 * After construction an analysis with nothing detected and nothing remembered allocates nothing.
 */
class PlateMemory {
    companion object {
        const val HOLD_MAX_MS = 30_000L
        /** Share of near-black pixels inside the box: allows the "SafeFrame" mark and debug label. */
        const val MIN_BLACK = 0.55f
        /** 3.5.6: only genuine same-object detections refresh an entry; overlapping neighbours stack. */
        const val MATCH_IOU = 0.50f
        const val MAX_ENTRIES = 48
        /** Share of change-detector blocks that changed, without a scroll, that counts as a new scene. */
        const val SCENE_CUT_SHARE = 0.60f

        /**
         * 3.6.2: a box moved with a measured scroll ([shift]) is held under its plate for at most
         * this long after the model last saw it, however the ring reads (the scroll changes it).
         */
        const val MOTION_HOLD_MS = 1_500L
        /**
         * 3.6.4 (owner's request 2026-12-17): video hold. When the ring just outside a held plate
         * keeps moving from one analysis to the next while nothing scrolls (a video playing
         * around the covered spot), the plate stays this long after the model last saw the box,
         * instead of coming down at the first ring change and flashing the video through.
         */
        const val VIDEO_HOLD_MS = 6_000L
        /** Two ring readings further apart than this are not one continuous motion. */
        const val VIDEO_GAP_MS = 1_000L
        /**
         * 3.6.3: brief grace before a brand-new, unmoved plate has been seen black in VirtualDisplay
         * (WindowManager.addView + SurfaceFlinger take 1–3 vsyncs). Prevents evicting a newly placed
         * small plate before it renders, which otherwise caused a one-time flash when grace drained.
         */
        const val APPEAR_GRACE_MS = 220L
        /**
         * 3.6.3: normalized edge movement above which the plate holding a box counts as resized or
         * settled (big shield -> small plate, PlateSettle shrink, EMA step), so its ring baseline is
         * re-anchored instead of comparing two different screen edges and flashing the plate off.
         */
        const val RING_PLATE_EPS = 0.006f
        const val CONFIRM_MARGIN = 0.25f
        const val PENDING_MAX_MS = 1_500L
        /** Luma samples in a ring signature (see [RingSampler]). */
        const val RING_SAMPLES = 24
        /** Fewer comparable ring samples than this: the ring decides nothing, the hold stays. */
        const val MIN_RING_SAMPLES = 6
        /** Default mean luma difference (0..255) over which the ring counts as changed. */
        const val RING_TOLERANCE = 14

        private const val RING_VERIFIED_STILL = 0
        private const val RING_INCONCLUSIVE = 1
        private const val RING_CHANGED = 2
        /** 3.6.4: changed against the baseline and still moving frame to frame (a playing video). */
        private const val RING_MOVING = 3

        /** Classes whose new boxes may wait for a second look (covered parts, male chest, belly). */
        fun confirmable(cls: Int): Boolean = cls == 0 || cls == 15 || cls == 16 || cls == 17 || cls == 5 || cls == 13

        /**
         * Mean absolute difference over the samples both signatures have (>= 0), or -1 when fewer
         * than [MIN_RING_SAMPLES] are comparable. Pure.
         */
        fun ringDistance(a: IntArray, b: IntArray): Float {
            var sum = 0
            var n = 0
            for (i in 0 until minOf(a.size, b.size)) {
                if (a[i] < 0 || b[i] < 0) continue
                sum += kotlin.math.abs(a[i] - b[i])
                n++
            }
            return if (n < MIN_RING_SAMPLES) -1f else sum.toFloat() / n
        }
    }

    /**
     * Fills [out] ([RING_SAMPLES] values) with the luma of the content just outside the plate that
     * covers [box] (frame-normalized), -1 for a sample that cannot be used (off the frame, or
     * black: another plate, a black bar). Returns false when there is no plate over the box.
     */
    fun interface RingSampler {
        fun sample(box: RectF, out: IntArray): Boolean
    }

    /**
     * 3.6.3: writes the frame-normalized `[l, t, r, b]` of the plate currently covering [box] into
     * [out] (at least 4 floats), or returns false when none covers it. Lets [PlateMemory] tell
     * apart our own plate shrinking/settling from the underlying content changing.
     */
    fun interface PlateLookup {
        fun rectOf(box: RectF, out: FloatArray): Boolean
    }

    private class Entry(var obj: DetectedObject, var confirmedAt: Long) {
        val ring = IntArray(RING_SAMPLES)
        /** The ring signature was taken (the first analysis that held the box under its plate). */
        var ringValid = false
        /** 3.6.3: the overlay plate's normalized bounds when [ring] was captured. */
        var hasRingPlate = false
        var ringPlateL = 0f
        var ringPlateT = 0f
        var ringPlateR = 0f
        var ringPlateB = 0f
        /** 3.6.3: true once our black plate was actually observed over this box in capture. */
        var seenBlack = false
        /** 3.6.2: moved with a scroll since the model last saw it ([MOTION_HOLD_MS] applies). */
        var shifted = false
        /** 3.6.4: the previous ring reading (frame-to-frame motion, see [VIDEO_HOLD_MS]). */
        val prevRing = IntArray(RING_SAMPLES)
        var prevRingValid = false
        var prevRingAt = 0L

        fun resetMotion() {
            prevRingValid = false
        }
    }

    private val entries = ArrayList<Entry>(MAX_ENTRIES)
    private val pending = ArrayList<Entry>(MAX_ENTRIES)
    private val matched = BooleanArray(MAX_ENTRIES)
    private val ringNow = IntArray(RING_SAMPLES)
    private val curPlate = FloatArray(4)
    private val probe = RectF()

    val size: Int get() = entries.size

    @Synchronized
    fun clear() {
        entries.clear()
        pending.clear()
    }

    /**
     * 3.6.3: drops stored ring baselines without changing [Entry.confirmedAt]. Called when an
     * expired/superseded plate lifts off the screen so surviving small plates cleanly re-anchor
     * their rings instead of mistaking the lifted neighbor plate for changed content.
     */
    @Synchronized
    fun invalidateRings() {
        for (e in entries) {
            e.ringValid = false
            e.hasRingPlate = false
            e.resetMotion()
        }
    }

    /**
     * 3.6.2: the content under the plates changed as part of continuous motion (a busy video: a
     * scene cut on frame after frame). Instead of being forgotten, every box is held like a
     * scrolled one: while its plate is black over it, at most [MOTION_HOLD_MS] after the model
     * last saw it (the ring cannot prove anything while everything moves).
     */
    @Synchronized
    fun markMoved() {
        for (e in entries) { e.shifted = true; e.ringValid = false; e.hasRingPlate = false; e.resetMotion() }
        for (e in pending) { e.shifted = true; e.ringValid = false; e.hasRingPlate = false; e.resetMotion() }
    }

    /** The content moved by [dy] (share of the frame height, positive = down). */
    @Synchronized
    fun shift(dy: Float) {
        if (dy == 0f || (entries.isEmpty() && pending.isEmpty())) return
        // No arrayOf(entries, pending) on every measured scroll: this runs on the capture lane.
        var listIndex = 0
        while (listIndex < 2) {
            val list = if (listIndex == 0) entries else pending
            val it = list.iterator()
            while (it.hasNext()) {
                val e = it.next()
                val b = e.obj.boundingBox
                val moved = rect(b.left, b.top + dy, b.right, b.bottom + dy)
                if (moved.bottom <= 0f || moved.top >= 1f) { it.remove(); continue }
                e.obj = e.obj.copy(boundingBox = moved)
                e.ringValid = false
                e.hasRingPlate = false
                e.shifted = true
                e.resetMotion()
            }
            listIndex++
        }
    }

    /**
     * After one analysis: [detected] is what the model masked on this frame. Returns what to mask:
     * the confirmed new detections plus the remembered boxes that still qualify (see class doc).
     * [blackShare] answers the share of black samples inside a frame-normalized box; [ring] (null
     * = no ring rule, as in 2.6.0) samples the content around the box's plate. [videoOk] (3.6.4)
     * says this frame can be a video playing in place: no scroll was measured, the change is not
     * screen-wide and no scene cut happened. Only then may a ring that keeps moving hold its
     * plate for [VIDEO_HOLD_MS]; on any other frame a changed ring releases it as before.
     */
    @Synchronized
    fun merge(
        detected: List<DetectedObject>,
        now: Long,
        sceneCut: Boolean,
        confirmFrames: Int = 1,
        holdMaxMs: Long = HOLD_MAX_MS,
        ringTolerance: Int = RING_TOLERANCE,
        ring: RingSampler? = null,
        plateLookup: PlateLookup? = null,
        videoOk: Boolean = false,
        blackShare: (RectF) -> Float
    ): List<DetectedObject> {
        if (sceneCut) {
            entries.clear()
            pending.clear()
        }
        // The common case on a clean screen: nothing to remember, nothing to hold.
        if (detected.isEmpty() && entries.isEmpty() && pending.isEmpty()) return detected

        java.util.Arrays.fill(matched, false)
        val out = ArrayList<DetectedObject>(detected.size + entries.size)

        for (d in detected) {
            val i = best(entries, d.boundingBox)
            if (i >= 0) {
                matched[i] = true
                entries[i].obj = d
                entries[i].confirmedAt = now
                // Seen by the model, so not (yet) under a plate: the ring is taken again on the
                // first analysis that has to hold it.
                entries[i].ringValid = false
                entries[i].hasRingPlate = false
                entries[i].seenBlack = false
                entries[i].shifted = false
                entries[i].resetMotion()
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
            if (entries.size < MAX_ENTRIES) {
                entries.add(Entry(d, now))
                matched[entries.size - 1] = true
            }
        }
        var p = pending.size - 1
        while (p >= 0) {
            if (now - pending[p].confirmedAt > PENDING_MAX_MS) pending.removeAt(p)
            p--
        }

        // Unmatched remembered boxes: still masked while our plate visibly covers them and
        // the content around the plate has not changed. When the ring around the plate is
        // actively readable and unchanged, refresh confirmedAt so a still screen never drops
        // its plate after holdMaxMs; when the ring is absent or unreadable, holdMaxMs still caps it.
        var k = entries.size - 1
        while (k >= 0) {
            val e = entries[k]
            if (!matched[k]) {
                if (e.shifted) {
                    // 3.6.2 / 3.6.3: moved boxes (scroll or continuous video motion) ignore the
                    // changing ring around the plate, never extend confirmedAt, and hold only while
                    // covered by our black plate up to MOTION_HOLD_MS.
                    if (now - e.confirmedAt < MOTION_HOLD_MS && blackShare(shrink(e.obj.boundingBox)) >= MIN_BLACK) {
                        e.seenBlack = true
                        out.add(e.obj)
                    } else {
                        entries.removeAt(k)
                    }
                } else {
                    val blackOk = blackShare(shrink(e.obj.boundingBox)) >= MIN_BLACK
                    if (blackOk) {
                        e.seenBlack = true
                        val ringState = checkRing(e, ring, plateLookup, ringTolerance, now, videoOk)
                        if (ringState == RING_VERIFIED_STILL) {
                            e.confirmedAt = now
                            out.add(e.obj)
                        } else if (ringState == RING_INCONCLUSIVE && now - e.confirmedAt < holdMaxMs) {
                            out.add(e.obj)
                        } else if (ringState == RING_MOVING && now - e.confirmedAt < minOf(VIDEO_HOLD_MS, holdMaxMs)) {
                            // 3.6.4: the content around the plate keeps moving in place (a video):
                            // hold instead of flashing it through; never extends confirmedAt.
                            out.add(e.obj)
                        } else {
                            entries.removeAt(k)
                        }
                    } else if (!e.seenBlack && now - e.confirmedAt in 1 until APPEAR_GRACE_MS) {
                        out.add(e.obj)
                    } else {
                        entries.removeAt(k)
                    }
                }
            }
            k--
        }
        return out
    }

    /**
     * Checks the ring around [e]'s plate:
     * - [RING_VERIFIED_STILL]: the ring was sampled and matches the stored signature within [tolerance]
     *   (direct proof the surrounding content has not moved).
     * - [RING_INCONCLUSIVE]: no ring sampler, first capture, plate resized/settled, no plate, or too
     *   few readable samples (fall back to the black check bounded by `holdMaxMs`).
     * - [RING_MOVING] (3.6.4, only when [videoOk]): changed against the baseline, but also against
     *   the previous reading, so it is still moving (or this is the first reading after a long gap):
     *   a video playing in place -> hold up to [VIDEO_HOLD_MS]. A ring that changed and then stopped
     *   in a new state (carousel swap, page change) is [RING_CHANGED] one analysis later.
     * - [RING_CHANGED]: surrounding content changed -> release the plate at once.
     */
    private fun checkRing(
        e: Entry,
        ring: RingSampler?,
        plateLookup: PlateLookup?,
        tolerance: Int,
        now: Long,
        videoOk: Boolean
    ): Int {
        if (ring == null) return RING_INCONCLUSIVE
        val hasCurPlate = plateLookup != null && plateLookup.rectOf(e.obj.boundingBox, curPlate)
        if (!e.ringValid) {
            e.ringValid = ring.sample(e.obj.boundingBox, e.ring)
            if (e.ringValid && hasCurPlate) {
                saveRingPlate(e, curPlate)
            } else {
                e.hasRingPlate = false
            }
            rememberReading(e, e.ring, now, e.ringValid)
            return RING_INCONCLUSIVE
        }
        if (hasCurPlate && e.hasRingPlate && plateResizedOrMoved(e, curPlate)) {
            // Our own overlay plate resized or settled (e.g. big shield -> small plate, PlateSettle,
            // or EMA step): re-anchor the ring baseline to the new plate border instead of comparing
            // two different screen edges and flashing the plate off.
            e.ringValid = ring.sample(e.obj.boundingBox, e.ring)
            if (e.ringValid) saveRingPlate(e, curPlate) else e.hasRingPlate = false
            rememberReading(e, e.ring, now, e.ringValid)
            return RING_INCONCLUSIVE
        }
        if (!ring.sample(e.obj.boundingBox, ringNow)) return RING_INCONCLUSIVE
        val d = ringDistance(e.ring, ringNow)
        // 3.6.4: frame-to-frame motion of the ring (against the previous reading, not the baseline).
        val step = if (e.prevRingValid && now - e.prevRingAt <= VIDEO_GAP_MS) ringDistance(e.prevRing, ringNow) else -1f
        val state = when {
            d < 0f -> RING_INCONCLUSIVE
            d <= tolerance -> RING_VERIFIED_STILL
            !videoOk -> RING_CHANGED
            // Still moving, or the first reading after a gap: one more look decides.
            step > tolerance || step < 0f -> RING_MOVING
            // Changed and then stopped in a new state: the content was replaced, not playing.
            else -> RING_CHANGED
        }
        rememberReading(e, ringNow, now, true)
        return state
    }

    private fun rememberReading(e: Entry, reading: IntArray, now: Long, valid: Boolean) {
        if (!valid) { e.prevRingValid = false; return }
        System.arraycopy(reading, 0, e.prevRing, 0, RING_SAMPLES)
        e.prevRingValid = true
        e.prevRingAt = now
    }

    private fun saveRingPlate(e: Entry, rect: FloatArray) {
        e.hasRingPlate = true
        e.ringPlateL = rect[0]
        e.ringPlateT = rect[1]
        e.ringPlateR = rect[2]
        e.ringPlateB = rect[3]
    }

    private fun plateResizedOrMoved(e: Entry, rect: FloatArray): Boolean =
        abs(rect[0] - e.ringPlateL) > RING_PLATE_EPS ||
            abs(rect[1] - e.ringPlateT) > RING_PLATE_EPS ||
            abs(rect[2] - e.ringPlateR) > RING_PLATE_EPS ||
            abs(rect[3] - e.ringPlateB) > RING_PLATE_EPS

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
        probe.left = b.left + dx; probe.top = b.top + dy; probe.right = b.right - dx; probe.bottom = b.bottom - dy
        return probe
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

    /**
     * 3.6.2: the last [estimate] result refined to a fraction of a row (parabola through the cost
     * around the best shift); 0 when [estimate] returned 0.
     */
    var lastFine: Float = 0f
        private set

    fun reset() { hasPrev = false }

    /**
     * Compares [profile] with the previous one; returns the content shift in rows (positive = the
     * content moved up, i.e. scrolled down) or 0 when there is no reliable shift.
     */
    fun estimate(): Int {
        lastFine = 0f
        val result = if (hasPrev) bestShift() else 0
        if (result != 0) lastFine = refine(result)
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

    /** Sub-row position of the cost minimum at [best] (still inside best +- 0.5). */
    private fun refine(best: Int): Float {
        val i = best + maxShift
        if (i <= 0 || i >= cost.size - 1) return best.toFloat()
        val a = cost[i - 1]
        val b = cost[i]
        val c = cost[i + 1]
        if (a == Float.MAX_VALUE || c == Float.MAX_VALUE) return best.toFloat()
        val den = a - 2f * b + c
        if (den <= 1e-6f) return best.toFloat()
        return best + (0.5f * (a - c) / den).coerceIn(-0.5f, 0.5f)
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
