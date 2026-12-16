package com.childsafety.engine.ai

/**
 * 3.6.0: where each of the 3 overlapping [GridRegions] squares lies in the analysed part of a
 * frame, in frame pixels.
 *
 * Delegates straight to [GridRegions.bounds]: portrait screens split top/middle/bottom into three
 * `w x w` squares (320x320 on a 320-wide capture), landscape bands split left/middle/right into
 * three `h x h` squares. All three regions share the same pixel dimensions, so one letterbox
 * geometry serves them all with zero padding and zero stretch. Pure arithmetic, no allocation.
 */
object GridGeometry {

    /**
     * Square [region] (0..2) of the analysed area [x], [y], [w] x [h] into [out] as left, top,
     * right, bottom (frame pixels).
     */
    fun bounds(region: Int, x: Int, y: Int, w: Int, h: Int, out: IntArray) {
        GridRegions.bounds(region, x, y, w, h, out)
    }
}

/**
 * 3.6.0: the masked boxes of each of the 3 overlapping squares, as last analysed. Only one square
 * runs the model per slot, so a frame's boxes are that square's fresh ones plus what the other two
 * squares found on their own last run: a square keeps its boxes until it is analysed again.
 *
 * The latest look at an area wins: when a square is analysed ([begin]), its own old boxes go, and
 * so does any other square's box that lies entirely inside the freshly analysed square (e.g. a box
 * in the overlap between sq1 and sq2 is immediately refreshed or dropped when sq2 runs). A box
 * only partly inside stays with its square. A box hidden by our own black plate is kept by
 * [PlateMemory] in the cascade.
 *
 * Boxes are frame-normalized; [part] is [TemporalConfirm.part] of the class. Fixed arrays, no
 * allocation after construction. Not thread-safe.
 */
class RegionBoard<T : Any>(private val perRegion: Int = 60) {

    private val size = GridRegions.COUNT * perRegion
    private val l = FloatArray(size)
    private val t = FloatArray(size)
    private val r = FloatArray(size)
    private val b = FloatArray(size)
    private val part = IntArray(size)
    private val payload = arrayOfNulls<Any>(size)
    private val count = IntArray(GridRegions.COUNT)

    // collect(): the boxes already handed out (dedupe), primitive scratch.
    private val outL = FloatArray(size)
    private val outT = FloatArray(size)
    private val outR = FloatArray(size)
    private val outB = FloatArray(size)
    private val outPart = IntArray(size)

    /** Boxes currently kept for [region]. */
    fun count(region: Int): Int = count[region]

    /** All boxes kept, over every square. */
    fun total(): Int = count.sum()

    /**
     * [region] is about to be updated with its fresh detections: drops only [region]'s own old
     * boxes. Other overlapping squares keep their own boxes (they revisit quickly on the dual-lane
     * scheduler and [collect] deduplicates shared objects by IoU), so a target near another
     * square's clipped border or covered by a newly placed plate is never erased mid-sweep.
     */
    fun begin(region: Int) {
        clearRegion(region)
    }

    /** Overload kept for source compatibility with callers passing region bounds. */
    fun begin(
        region: Int,
        @Suppress("UNUSED_PARAMETER") rl: Float,
        @Suppress("UNUSED_PARAMETER") rt: Float,
        @Suppress("UNUSED_PARAMETER") rr: Float,
        @Suppress("UNUSED_PARAMETER") rb: Float
    ) {
        clearRegion(region)
    }

    /**
     * 3.6.2: the content scrolled by [dy] (share of the frame height, + = down). Every kept box
     * moves with it; a box pushed fully off the frame is dropped, and so is every box of a region
     * the model has not looked at for [maxAgeMs] ([analysedAt] is that region's last [begin]).
     * [move] makes the moved payload (null drops the box). No allocation besides [move]'s.
     */
    fun shift(dy: Float, nowMs: Long, analysedAt: LongArray, maxAgeMs: Long, move: (T, Float) -> T?) {
        if (dy == 0f) return
        for (region in 0 until GridRegions.COUNT) {
            val n = count[region]
            if (n == 0) continue
            if (nowMs - analysedAt[region] > maxAgeMs) {
                clearRegion(region)
                continue
            }
            val base = region * perRegion
            var w = 0
            for (i in 0 until n) {
                val k = base + i
                val nt = t[k] + dy
                val nb = b[k] + dy
                @Suppress("UNCHECKED_CAST")
                val moved = if (nb <= 0f || nt >= 1f) null else move(payload[k] as T, dy)
                if (moved == null) continue
                val d = base + w
                l[d] = l[k]; r[d] = r[k]
                t[d] = nt; b[d] = nb
                part[d] = part[k]
                payload[d] = moved
                w++
            }
            for (i in w until n) payload[base + i] = null
            count[region] = w
        }
    }

    /**
     * 3.6.2: drops the boxes of every region last analysed before [cutAtMs] (a scene cut) and more
     * than [maxAgeMs] before [nowMs]. Regions analysed after the cut keep theirs.
     */
    fun dropStale(analysedAt: LongArray, cutAtMs: Long, nowMs: Long, maxAgeMs: Long) {
        for (region in 0 until GridRegions.COUNT) {
            if (count[region] == 0) continue
            val at = analysedAt[region]
            if (at < cutAtMs && nowMs - at > maxAgeMs) clearRegion(region)
        }
    }

    /** Adds one of [region]'s fresh boxes; false when the region is full (the box is not kept). */
    fun add(region: Int, bl: Float, bt: Float, br: Float, bb: Float, bodyPart: Int, item: T): Boolean {
        val n = count[region]
        if (n >= perRegion) return false
        val k = region * perRegion + n
        l[k] = bl; t[k] = bt; r[k] = br; b[k] = bb
        part[k] = bodyPart
        payload[k] = item
        count[region] = n + 1
        return true
    }

    /**
     * Appends the frame's boxes to [out]: every box of [fresh] (the square analysed now) first,
     * then the other squares' boxes in region order, minus those that duplicate a box already
     * handed out (same body part, IoU >= [dedupeIou]: one object seen in two overlapping squares).
     * [fresh] = -1 treats every square alike. Returns the number appended.
     */
    @Suppress("UNCHECKED_CAST")
    fun collect(fresh: Int, out: MutableList<T>, dedupeIou: Float = DEDUPE_IOU): Int =
        collect(fresh, -1, out, dedupeIou)

    /**
     * Dual-lane overload: appends boxes of [fresh0] and [fresh1] (the two squares run in parallel
     * in this slot) first, then the remaining squares, deduplicating overlaps across big and small
     * squares (same body part, IoU >= [dedupeIou]).
     */
    @Suppress("UNCHECKED_CAST")
    fun collect(fresh0: Int, fresh1: Int, out: MutableList<T>, dedupeIou: Float = DEDUPE_IOU): Int {
        var n = 0
        if (fresh0 in 0 until GridRegions.COUNT) {
            val base = fresh0 * perRegion
            for (i in 0 until count[fresh0]) {
                n = emit(base + i, n)
                out.add(payload[base + i] as T)
            }
        }
        if (fresh1 in 0 until GridRegions.COUNT && fresh1 != fresh0) {
            val base = fresh1 * perRegion
            for (i in 0 until count[fresh1]) {
                val k = base + i
                if (duplicate(k, n, dedupeIou)) continue
                n = emit(k, n)
                out.add(payload[k] as T)
            }
        }
        for (region in 0 until GridRegions.COUNT) {
            if (region == fresh0 || region == fresh1) continue
            val base = region * perRegion
            for (i in 0 until count[region]) {
                val k = base + i
                if (duplicate(k, n, dedupeIou)) continue
                n = emit(k, n)
                out.add(payload[k] as T)
            }
        }
        return n
    }

    fun clear() {
        for (region in 0 until GridRegions.COUNT) clearRegion(region)
    }

    /**
     * 3.5.5: whether any region currently holds a confirmed bare BELLY box (body part 7) directly
     * adjacent to `[cl, ct, cr, cb]` (below for `BREAST_COVERED`, above for bikini bottom). Zero alloc.
     */
    fun hasAdjacentBelly(cl: Float, ct: Float, cr: Float, cb: Float, expectBellyBelow: Boolean): Boolean {
        for (region in 0 until GridRegions.COUNT) {
            val base = region * perRegion
            for (i in 0 until count[region]) {
                val k = base + i
                if (part[k] != BELLY_PART) continue
                if (MaskRules.isAdjacentBelly(cl, ct, cr, cb, l[k], t[k], r[k], b[k], expectBellyBelow)) {
                    return true
                }
            }
        }
        return false
    }

    /** Drops every kept box belonging to [region] without touching the other squares. */
    fun clearRegion(region: Int) {
        if (region !in 0 until GridRegions.COUNT) return
        val base = region * perRegion
        for (i in 0 until count[region]) payload[base + i] = null
        count[region] = 0
    }

    private fun emit(k: Int, n: Int): Int {
        outL[n] = l[k]; outT[n] = t[k]; outR[n] = r[k]; outB[n] = b[k]
        outPart[n] = part[k]
        return n + 1
    }

    private fun duplicate(k: Int, n: Int, iou: Float): Boolean {
        for (j in 0 until n) {
            if (outPart[j] != part[k]) continue
            if (DetectionMath.iou(outL[j], outT[j], outR[j], outB[j], l[k], t[k], r[k], b[k]) >= iou) return true
        }
        return false
    }

    companion object {
        /** The detector's NMS overlap: two boxes of one part this close are one object. */
        const val DEDUPE_IOU = 0.45f

        /** Rounding slack for "entirely inside" (frame-normalized, about 1 px of a 720 px frame). */
        const val EDGE = 0.0015f

        /** [TemporalConfirm.part] for exposed BELLY (class 13), used as bikini anchor. */
        private const val BELLY_PART = 7
    }
}

/**
 * 3.6.0: the temporal check ([TemporalConfirm], "2 of the last 3") kept per square, plus fast
 * cross-square confirmation in the overlap zones.
 *
 * Each square has its own history so other squares never evict it. Its `prev2` window is twice the
 * revisit window (`maxGapMs * 2`), so "2 of the last 3" stays intact even on slow scan rates, and
 * [gapFor] enforces a floor of [MIN_SLOT_MS] so a sudden FPS drop (15 -> 4 FPS) never shortens the
 * confirm window below the slow revisit time (fixing the 3.5.0 open issue).
 *
 * Because adjacent squares overlap by ~39 %, [mustWait] also accepts confirmation from another
 * square's most recent run within [CROSS_REGION_GAP_MS]: a weak detection seen in two overlapping
 * squares confirms on the very next slot instead of waiting for a full revisit.
 *
 * Fixed instances and arrays, no allocation after construction. Not thread-safe.
 */
class RegionTemporal(capacity: Int = 64) {
    private val regions = Array(GridRegions.COUNT) { TemporalConfirm(capacity) }
    private val maxGapMs = LongArray(GridRegions.COUNT) { TemporalConfirm.MAX_GAP_MS }

    /** The history of [region]; add/mustWait/end on it as on the frame history. */
    fun of(region: Int): TemporalConfirm = regions[region]

    /** Starts a run of [region] at [now] with the confirm window [expect] set after its last run. */
    fun begin(region: Int, now: Long): TemporalConfirm {
        val gap = maxGapMs[region]
        return regions[region].also { it.begin(now, gap, gap * 2L) }
    }

    /** The confirm window [region]'s next run will use, ms. */
    fun maxGapMs(region: Int): Long = maxGapMs[region]

    /**
     * Whether a weak detection in [region] at [now] must wait for another look: confirmed either by
     * [region]'s own history ("2 of the last 3") or by an adjacent overlapping square that saw the
     * same body part at the same screen location within [CROSS_REGION_GAP_MS].
     */
    fun mustWait(
        region: Int, cls: Int, score: Float, threshold: Float, margin: Float,
        l: Float, t: Float, r: Float, b: Float, window: Int, now: Long
    ): Boolean {
        if (!regions[region].mustWait(cls, score, threshold, margin, l, t, r, b, window)) return false
        for (other in 0 until GridRegions.COUNT) {
            if (other == region) continue
            if (regions[other].seenInLast(cls, l, t, r, b, now, CROSS_REGION_GAP_MS)) return false
        }
        return true
    }

    /**
     * [region] has just run; the scheduler brings it back within [revisitSlots] slots of about
     * [slotMs] each (one slot more is allowed for the jitter of the frame clock). The slot is
     * floored at [MIN_SLOT_MS] and (3.6.1) at [slowSlotMs], the slowest pace the live path can
     * fall to right now (still-screen rate or the parent's scan frequency, whichever is slower),
     * so a measured fast slot never yields a window the slow revisit cannot meet.
     * The live path passes [GridScheduler.MAX_HOT_REVISIT_SLOTS] (3.6.1), not the current mode's
     * bound, because the hot set can grow before the next visit.
     */
    fun expect(region: Int, revisitSlots: Int, slotMs: Long, slowSlotMs: Long = MIN_SLOT_MS) {
        maxGapMs[region] = gapFor(revisitSlots, slotMs, slowSlotMs)
    }

    /** Forgets every square's history (app change, failed run, path switch). */
    fun reset() {
        for (t in regions) t.reset()
        maxGapMs.fill(TemporalConfirm.MAX_GAP_MS)
    }

    companion object {
        /** Floor on the slot interval: the still-screen pace (4 FPS = 250 ms) for FPS-drop safety. */
        const val MIN_SLOT_MS = 1_000L / SafetyCascadeEngine.FPS_STILL

        /** Longest slot interval taken into account: ScanFrequency.LOW (2 s). */
        const val MAX_SLOT_MS = 2_000L

        /** Window in which an overlapping neighbour square's last run confirms a weak box. */
        const val CROSS_REGION_GAP_MS = 1_500L

        /**
         * The confirm window for a revisit within [revisitSlots] slots of [slotMs], the slot
         * floored at [MIN_SLOT_MS] and [slowSlotMs] and capped at [MAX_SLOT_MS], never under
         * [TemporalConfirm.MAX_GAP_MS]. The frame before last ([TemporalConfirm.begin]'s
         * `maxGap2Ms`) gets twice this: two revisits at the slow pace. Pure.
         */
        fun gapFor(revisitSlots: Int, slotMs: Long, slowSlotMs: Long = MIN_SLOT_MS): Long {
            val slot = maxOf(slotMs, slowSlotMs, MIN_SLOT_MS).coerceAtMost(MAX_SLOT_MS)
            return ((revisitSlots.coerceAtLeast(0) + 1L) * slot).coerceAtLeast(TemporalConfirm.MAX_GAP_MS)
        }

        /**
         * 3.6.1: the slowest slot pace the live grid path can fall to while the parent's scan
         * frequency floor is [scanFloorMs]: the still-screen rate, or the floor if it is slower.
         */
        fun slowSlotMs(scanFloorMs: Long): Long = maxOf(MIN_SLOT_MS, scanFloorMs).coerceAtMost(MAX_SLOT_MS)
    }
}

/**
 * The score a square reports to [GridScheduler.onResult]. Only a candidate the mask rules would
 * mask ([MaskRules.MASK] from [MaskRules.decide]: class threshold with the 0.45 floor, size rule,
 * shape, skin filter) counts, before the temporal check, so a weak box waiting for its second look
 * still makes its square hot and brings it back in 2 slots. Primitive field only.
 */
class RegionHotScore {
    /** Best counted score since [reset]; 0 when none. */
    var best = 0f
        private set

    fun reset() {
        best = 0f
    }

    /** One NMS survivor with its [MaskRules.decide] result. */
    fun offer(decision: Int, score: Float) {
        if (decision == MaskRules.MASK && score > best) best = score
    }
}

/**
 * 3.6.0: which of the 3 squares still need a look after a screen change, and how long a full
 * 3-square sweep takes.
 *
 * A strong screen change ([markChanged]) sets all 3 bits; analysing a square ([analysed]) or
 * verifying its pixels are unchanged since a recent run ([clearRegion]) clears its bit. While any
 * bit is set ([pending]) the cascade does not reuse the whole-screen still cache and
 * `ScreenFrameProcessor` finishes the remaining squares even if the screen stops emitting frames.
 *
 * Primitive fields only. Not thread-safe.
 */
class GridSweep {
    /** Squares (bit 0..2) not analysed since the last strong change. */
    var dirtyRegions: Int = GridRegions.ALL_MASK
        private set

    /** Duration of the last completed 3-square sweep, ms; -1 before the first. */
    var lastSweepMs: Long = -1L
        private set

    private var seen = 0
    private var sweepStart = -1L

    val pending: Boolean get() = dirtyRegions != 0

    /** 3.5.8: true while any of the 3 big squares (`b1..b3`) still needs a look during scrolling. */
    val bigPending: Boolean get() = (dirtyRegions and GridRegions.BIG_MASK) != 0

    fun isDirty(region: Int): Boolean = region in 0 until GridRegions.COUNT && (dirtyRegions and (1 shl region)) != 0

    fun markChanged() {
        dirtyRegions = GridRegions.ALL_MASK
    }

    /** 3.6.3: marks the 3 big squares (`b1..b3`) dirty for immediate big-shield video coverage. */
    fun markBigDirty() {
        dirtyRegions = dirtyRegions or GridRegions.BIG_MASK
    }

    /** 3.5.8: marks the 8 small high-res squares (`s1..s8`) dirty for post-scroll precision refinement. */
    fun markSmallDirty() {
        dirtyRegions = dirtyRegions or GridRegions.SMALL_MASK
    }

    /** Marks [region] clean because its pixels did not change since its cached run. */
    fun clearRegion(region: Int) {
        if (region !in 0 until GridRegions.COUNT) return
        dirtyRegions = dirtyRegions and (1 shl region).inv()
    }

    /** [region] was analysed at [nowMs]. */
    fun analysed(region: Int, nowMs: Long) {
        if (region !in 0 until GridRegions.COUNT) return
        dirtyRegions = dirtyRegions and (1 shl region).inv()
        if (sweepStart < 0L) sweepStart = nowMs
        seen = seen or (1 shl region)
        if (seen == GridRegions.ALL_MASK) {
            lastSweepMs = nowMs - sweepStart
            seen = 0
            sweepStart = nowMs
        }
    }

    /** A flat frame (nothing to find anywhere) counts as looked at everywhere. */
    fun clearDirty() {
        dirtyRegions = 0
    }

    /** Back to the initial state: all 3 squares need a look, no sweep under way. */
    fun reset() {
        dirtyRegions = GridRegions.ALL_MASK
        seen = 0
        sweepStart = -1L
    }
}
