package com.childsafety.engine.ai

import kotlin.math.roundToInt

/**
 * 3.5.0: where a [GridRegions] region lies in the analysed part of a frame, in frame pixels.
 *
 * The grid is defined for a portrait screen (2 columns x 4 rows). A landscape screen (the region is
 * wider than tall: a rotated screen's band, CaptureMapping.cropForDetection) is the same grid
 * turned: the "rows" run left to right and the "columns" top to bottom, so a cell stays roughly
 * square (a 2400 x 1080 screen: 600 x 540 cells instead of 1200 x 270 slivers). Neighbours and the
 * scheduler's order are unchanged. Pure arithmetic, no allocation.
 */
object GridGeometry {

    /**
     * Region [region] of the analysed area [x], [y], [w] x [h] into [out] as left, top, right,
     * bottom (frame pixels). Every region of one layout has the same aspect ratio (a cell is w/2 x
     * h/4, a big tile w x h/2), so one letterbox geometry fits them all.
     */
    fun bounds(region: Int, x: Int, y: Int, w: Int, h: Int, out: IntArray) {
        val portrait = h >= w
        val fx0 = if (portrait) GridRegions.left(region) else GridRegions.top(region)
        val fx1 = if (portrait) GridRegions.right(region) else GridRegions.bottom(region)
        val fy0 = if (portrait) GridRegions.top(region) else GridRegions.left(region)
        val fy1 = if (portrait) GridRegions.bottom(region) else GridRegions.right(region)
        out[0] = x + (fx0 * w).roundToInt()
        out[1] = y + (fy0 * h).roundToInt()
        out[2] = (x + (fx1 * w).roundToInt()).coerceAtLeast(out[0] + 1)
        out[3] = (y + (fy1 * h).roundToInt()).coerceAtLeast(out[1] + 1)
    }
}

/**
 * 3.5.0: the masked boxes of every grid region, as last analysed. Only one region runs the model
 * per slot, so a frame's boxes are that region's fresh ones plus what the other regions found on
 * their own last run: a region keeps its boxes until it is analysed again (state per region, not
 * per frame).
 *
 * The latest look at an area wins: when a region is analysed ([begin]), its own old boxes go, and
 * so does every other region's box that lies entirely inside the analysed rectangle (a cell run
 * replaces the boxes a big tile found inside that cell, a big-tile run those of its four cells),
 * because that area has just been looked at again. A box only partly inside stays with its region.
 * A box the new look does not find because our own black plate hides it is kept by [PlateMemory]
 * in the cascade, exactly as on the 3.4.0 path (the capture records our plates).
 *
 * Boxes are frame-normalized; [part] is [TemporalConfirm.part] of the class. [T] is the caller's
 * payload (the detector stores its [DetectedObject]s, so a replayed box is the same object and
 * nothing is allocated). Fixed arrays, no allocation after construction. Not thread-safe.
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

    /** All boxes kept, over every region. */
    fun total(): Int = count.sum()

    /**
     * [region] has just been analysed over the frame-normalized rectangle [rl]..[rr] x [rt]..[rb]:
     * its own boxes are dropped, and every other region's box that lies entirely inside it.
     */
    fun begin(region: Int, rl: Float, rt: Float, rr: Float, rb: Float) {
        clearRegion(region)
        for (other in 0 until GridRegions.COUNT) {
            if (other == region || count[other] == 0) continue
            val base = other * perRegion
            var i = 0
            while (i < count[other]) {
                val k = base + i
                if (l[k] >= rl - EDGE && t[k] >= rt - EDGE && r[k] <= rr + EDGE && b[k] <= rb + EDGE) {
                    removeAt(other, i)
                } else {
                    i++
                }
            }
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
     * Appends the frame's boxes to [out]: every box of [fresh] (the region analysed now) first,
     * then the other regions' boxes in region order, minus those that duplicate a box already
     * handed out (same body part, IoU >= [dedupeIou]: one object seen by a cell and by a big tile).
     * [fresh] = -1 treats every region alike. Returns the number appended.
     */
    @Suppress("UNCHECKED_CAST")
    fun collect(fresh: Int, out: MutableList<T>, dedupeIou: Float = DEDUPE_IOU): Int {
        var n = 0
        if (fresh in 0 until GridRegions.COUNT) {
            val base = fresh * perRegion
            for (i in 0 until count[fresh]) {
                n = emit(base + i, n)
                out.add(payload[base + i] as T)
            }
        }
        for (region in 0 until GridRegions.COUNT) {
            if (region == fresh) continue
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

    private fun clearRegion(region: Int) {
        val base = region * perRegion
        for (i in 0 until count[region]) payload[base + i] = null
        count[region] = 0
    }

    /** Removes entry [i] of [region], keeping the order of the rest. */
    private fun removeAt(region: Int, i: Int) {
        val base = region * perRegion
        val last = count[region] - 1
        for (j in i until last) {
            val d = base + j
            val s = d + 1
            l[d] = l[s]; t[d] = t[s]; r[d] = r[s]; b[d] = b[s]
            part[d] = part[s]; payload[d] = payload[s]
        }
        payload[base + last] = null
        count[region] = last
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
    }
}

/**
 * 3.5.0: the temporal check ([TemporalConfirm], "2 of the last 3") kept per grid region. A region's
 * history moves only when that region is analysed, so a weak box is confirmed by an earlier run of
 * the same region (its last one or the one before), never by a slot that looked somewhere else, and
 * never by a replayed box of the [RegionBoard] (a replay is not a second look). A weak box passes the
 * mask rules at [GridScheduler.HOT_SCORE] or more (the 0.60 floor), so its cell turns hot (a big
 * tile: big-tile mode) and is analysed again soon.
 *
 * How far apart two runs of a region may be and still confirm each other (ticket E): the 3.4.0
 * frame gap [TemporalConfirm.MAX_GAP_MS] (4.5 s) is shorter than the scheduler's revisit of a quiet
 * region (up to 26 slots while tracking: 5.2 s at 5 FPS, 13 s at 2 FPS), so a weak box there could
 * never confirm. After each run of a region, [expect] records the scheduler's revisit bound for it
 * in slots ([GridScheduler.revisitSlots]) times the slot interval; the region's next run accepts
 * its earlier runs within that time, never less than MAX_GAP_MS. The slot interval counts at most
 * [MAX_SLOT_MS], so the window is bounded by the scheduler's longest revisit at the slowest scan
 * pace (a cell in big-tile mode at ScanFrequency.LOW: 33 x 2 s).
 *
 * Fixed instances and arrays, no allocation after construction. Not thread-safe.
 */
class RegionTemporal(capacity: Int = 64) {
    private val regions = Array(GridRegions.COUNT) { TemporalConfirm(capacity) }
    private val maxGapMs = LongArray(GridRegions.COUNT) { TemporalConfirm.MAX_GAP_MS }

    /** The history of [region]; add/mustWait/end on it as on the 3.4.0 frame history. */
    fun of(region: Int): TemporalConfirm = regions[region]

    /** Starts a run of [region] at [now] with the confirm window [expect] set after its last run. */
    fun begin(region: Int, now: Long): TemporalConfirm =
        regions[region].also { it.begin(now, maxGapMs[region]) }

    /** The confirm window [region]'s next run will use, ms. */
    fun maxGapMs(region: Int): Long = maxGapMs[region]

    /**
     * [region] has just run; the scheduler brings it back within [revisitSlots] slots of about
     * [slotMs] each (one slot more is allowed for the jitter of the frame clock).
     */
    fun expect(region: Int, revisitSlots: Int, slotMs: Long) {
        maxGapMs[region] = gapFor(revisitSlots, slotMs)
    }

    /** Forgets every region's history (app change, failed run, path switch). */
    fun reset() {
        for (t in regions) t.reset()
        maxGapMs.fill(TemporalConfirm.MAX_GAP_MS)
    }

    companion object {
        /**
         * The longest slot interval taken into account: the slowest scan frequency (one frame every
         * 2 s, ScanFrequency.LOW). A longer pause (a still screen's 4 s rescan) is not a revisit
         * pace, so it does not stretch the window further.
         */
        const val MAX_SLOT_MS = 2_000L

        /** The confirm window for a revisit within [revisitSlots] slots of [slotMs]. Pure. */
        fun gapFor(revisitSlots: Int, slotMs: Long): Long {
            val slot = slotMs.coerceIn(0L, MAX_SLOT_MS)
            return ((revisitSlots.coerceAtLeast(0) + 1L) * slot).coerceAtLeast(TemporalConfirm.MAX_GAP_MS)
        }
    }
}

/**
 * 3.5.0 ticket E: the score a grid region reports to [GridScheduler.onResult]. Only a candidate the
 * mask rules would mask ([MaskRules.MASK] from [MaskRules.decide]: class threshold with the 0.60
 * floor, size rule, shape, skin filter) counts, before the temporal check, so a weak box waiting for
 * its second look still makes its region hot and brings it back soon. Until then the raw model
 * score was used, and harmless screens whose boxes the filters drop entered tracking or big-tile
 * mode (tools/eval/benign_eval.py --grid). Primitive field only.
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
 * 3.5.0: which regions still need a look, and how long a full sweep takes.
 *
 * Coverage: a bit per region, the 8 cells and the 3 big tiles. A strong change of the screen
 * ([markChanged]) sets all of them; an analysed region clears its own bit only. While any bit is set
 * ([pending]) the cascade does not reuse its cached result on a still screen, so after a change
 * every region is analysed once before the 4 s rescan applies (without this a still screen would be
 * analysed only every 4 s, one region at a time). Ticket E: until then a big tile cleared its four
 * cells, so a box across a cell seam (whole only in a big tile) or a box whole only in a cell could
 * wait for the rescans, up to 16.9 s and 32.4 s after a cut.
 *
 * Sweep time: the milliseconds between the start of a sweep and the moment every one of the 11
 * regions has been analysed at least once since, for `[PerfMetrics]`. -1 until a sweep completes.
 *
 * Primitive fields only. Not thread-safe.
 */
class GridSweep {
    /** Regions (bit per [GridRegions] region) not analysed since the last strong change. */
    var dirtyRegions: Int = GridRegions.ALL_MASK
        private set

    /** Duration of the last completed sweep, ms; -1 before the first. */
    var lastSweepMs: Long = -1L
        private set

    private var seen = 0
    private var sweepStart = -1L

    val pending: Boolean get() = dirtyRegions != 0

    fun markChanged() {
        dirtyRegions = GridRegions.ALL_MASK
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

    /** Back to the initial state: everything needs a look, no sweep under way. */
    fun reset() {
        dirtyRegions = GridRegions.ALL_MASK
        seen = 0
        sweepStart = -1L
    }
}
