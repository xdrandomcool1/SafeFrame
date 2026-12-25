package com.childsafety.engine.ai

import kotlin.math.max
import kotlin.math.min

/**
 * 4.3.5: a hit in a small square needs the big square to see something there too.
 *
 * A small square (384 px of a 640 px capture) magnifies its content and cuts its surroundings off,
 * so a smooth skin-coloured blob scores like a body part there, while the big square looks at the
 * same blob, large enough to recognise, and finds nothing. On harmless screens that was most of the
 * false masks (docs/changelogs/android/v4.3.5.md). A real body part is seen at both scales.
 *
 * The check can only take a mask away, so everything uncertain keeps it: bare genitalia/anus and
 * covered classes are never checked, nor a score of [STRONG_SCORE] or more, a box too small for the
 * big square ([MIN_BIG_PX]), or one touching a plate of ours (the big square saw black there).
 * Scores far under every threshold count as seen: [SAME_PART_SCORE] for the same body part,
 * [SUPPORT_SCORE] for any other. A box cut off by the small square's edge matches the whole one in
 * the big square ([MIN_INSIDE]).
 *
 * Kill switch: `"scaleCheck": 0` in the relay's config.json.
 *
 * Primitive arrays only, no allocation after construction. Not thread-safe (the detector's lock).
 */
class CrossScaleCheck {
    companion object {
        /** At this score the small square is believed alone. */
        const val STRONG_SCORE = 0.80f
        /** What the big square must have found there: any detected body part at this score, */
        const val SUPPORT_SCORE = 0.25f
        /** or the same body part ([TemporalConfirm.part]) at this one. */
        const val SAME_PART_SCORE = 0.10f
        /** Shortest box side, in the big square's 320 px input, that it can be expected to see. */
        const val MIN_BIG_PX = 32f
        const val MIN_IOU = 0.30f
        const val MIN_INSIDE = 0.60f
        /** Share of the box a big square must contain to have a say. */
        const val MIN_VISIBLE = 0.80f
        /** A plate over more than this share of the box hides it from the big square. */
        const val MAX_PLATE_SHARE = 0.05f
        /** A place seen at both scales is not asked about again for this long (moving pictures). */
        const val REMEMBER_MS = 2_000L

        /** Seen at both scales. */
        const val SUPPORTED = 0
        /** A current look of a big square at the whole box found nothing there. */
        const val REFUTED = 1
        /** No current look, but one would tell: ask for it. */
        const val STALE = 2
        /** A big square cannot tell (plate, no square holds the box): the mask stays. */
        const val NO_VIEW = 3

        /** Boxes kept per big square; one with more is not used against anything. */
        const val PER_SQUARE = 128
        private const val REMEMBERED = 16

        /** Whether [cls] at [score] is checked at all; exposed non-explicit classes only. */
        fun applies(cls: Int, score: Float): Boolean =
            score < STRONG_SCORE && !MaskRules.isCovered(cls) && !MaskRules.isExplicitExposed(cls)

        /** Share of the box `[l, t, r, b]` under any of [plates] (l, t, r, b quadruples), at most 1. */
        fun plateShare(plates: FloatArray?, l: Float, t: Float, r: Float, b: Float): Float {
            val area = (r - l) * (b - t)
            if (plates == null || area <= 0f) return 0f
            var sum = 0f
            var k = 0
            while (k + 3 < plates.size) {
                sum += overlap(l, t, r, b, plates[k], plates[k + 1], plates[k + 2], plates[k + 3])
                k += 4
            }
            return min(1f, sum / area)
        }

        private fun overlap(
            l1: Float, t1: Float, r1: Float, b1: Float, l2: Float, t2: Float, r2: Float, b2: Float
        ): Float = max(0f, min(r1, r2) - max(l1, l2)) * max(0f, min(b1, b2) - max(t1, t2))
    }

    // What each big square found on its last analysis.
    private val squares = GridRegions.BIG_COUNT
    private val seen = BooleanArray(squares)
    private val seenSlot = LongArray(squares)
    private val plates = arrayOfNulls<FloatArray>(squares)
    private val sl = FloatArray(squares); private val st = FloatArray(squares)
    private val sr = FloatArray(squares); private val sb = FloatArray(squares)
    private val count = IntArray(squares)
    private val bl = FloatArray(squares * PER_SQUARE); private val bt = FloatArray(squares * PER_SQUARE)
    private val br = FloatArray(squares * PER_SQUARE); private val bb = FloatArray(squares * PER_SQUARE)
    private val bScore = FloatArray(squares * PER_SQUARE)
    private val bPart = IntArray(squares * PER_SQUARE)
    private val full = BooleanArray(squares)

    // Places recently seen at both scales.
    private val rl = FloatArray(REMEMBERED); private val rt = FloatArray(REMEMBERED)
    private val rr = FloatArray(REMEMBERED); private val rb = FloatArray(REMEMBERED)
    private val rAt = LongArray(REMEMBERED) { Long.MIN_VALUE / 2 }
    private var rNext = 0

    /** Another scene, app or position: nothing known holds any more. */
    fun clear() {
        seen.fill(false)
        plates.fill(null)
        rAt.fill(Long.MIN_VALUE / 2)
    }

    /**
     * Big square [square] was analysed in slot [slot]; it covers `[l, t, r, b]` of the frame and
     * [platesNow] were on the screen. Its candidates follow through [add].
     */
    fun begin(square: Int, slot: Long, l: Float, t: Float, r: Float, b: Float, platesNow: FloatArray?) {
        if (square !in 0 until squares) return
        seen[square] = true
        seenSlot[square] = slot
        plates[square] = platesNow
        sl[square] = l; st[square] = t; sr[square] = r; sb[square] = b
        count[square] = 0
        full[square] = false
    }

    /** One box the model gave for [square]: its best detected class' body part and score. */
    fun add(square: Int, part: Int, score: Float, l: Float, t: Float, r: Float, b: Float) {
        if (square !in 0 until squares || score < SAME_PART_SCORE) return
        if (count[square] >= PER_SQUARE) {
            full[square] = true
            return
        }
        val k = square * PER_SQUARE + count[square]++
        bl[k] = l; bt[k] = t; br[k] = r; bb[k] = b
        bScore[k] = score
        bPart[k] = part
    }

    /** A box here was masked with support from a big square. */
    fun remember(l: Float, t: Float, r: Float, b: Float, nowMs: Long) {
        rl[rNext] = l; rt[rNext] = t; rr[rNext] = r; rb[rNext] = b
        rAt[rNext] = nowMs
        rNext = (rNext + 1) % REMEMBERED
    }

    /**
     * What the big squares say about a small square's box `[l, t, r, b]` of [part] in slot [slot].
     * [changes] tells whether the picture under the box moved since a big square's last look; null
     * = unknown, then only a look in this very slot counts.
     */
    fun verdict(
        part: Int, l: Float, t: Float, r: Float, b: Float,
        slot: Long, nowMs: Long, changes: TileChangeSource?, platesNow: FloatArray?
    ): Int {
        for (i in 0 until REMEMBERED) {
            if (nowMs - rAt[i] in 0..REMEMBER_MS && matches(l, t, r, b, rl[i], rt[i], rr[i], rb[i])) return SUPPORTED
        }
        val area = (r - l) * (b - t)
        if (area <= 0f || plateShare(platesNow, l, t, r, b) > MAX_PLATE_SHARE) return NO_VIEW
        var refuted = false
        var stale = false
        for (q in 0 until squares) {
            if (!seen[q]) {
                stale = true
                continue
            }
            if (overlap(l, t, r, b, sl[q], st[q], sr[q], sb[q]) < MIN_VISIBLE * area) continue
            // Something found there counts even if the look is not the latest: it keeps the mask.
            for (i in 0 until count[q]) {
                val k = q * PER_SQUARE + i
                if ((bScore[k] >= SUPPORT_SCORE || bPart[k] == part) &&
                    matches(l, t, r, b, bl[k], bt[k], br[k], bb[k])
                ) return SUPPORTED
            }
            if (full[q] || plateShare(plates[q], l, t, r, b) > MAX_PLATE_SHARE) return NO_VIEW
            if (seenSlot[q] == slot || (changes != null && !changes.changedSince(q, l, t, r, b))) refuted = true else stale = true
        }
        return if (refuted) REFUTED else if (stale) STALE else NO_VIEW
    }

    /** The big square that shows most of the box `[l, t, r, b]`, given the squares' [bounds] (quadruples). */
    fun bestSquare(l: Float, t: Float, r: Float, b: Float, bounds: FloatArray): Int {
        var best = 0
        var most = -1f
        for (q in 0 until squares) {
            val o = overlap(l, t, r, b, bounds[4 * q], bounds[4 * q + 1], bounds[4 * q + 2], bounds[4 * q + 3])
            if (o > most) {
                most = o
                best = q
            }
        }
        return best
    }

    /** One object at two scales: the boxes overlap well, or the small square's box lies in the other. */
    private fun matches(
        l: Float, t: Float, r: Float, b: Float, l2: Float, t2: Float, r2: Float, b2: Float
    ): Boolean {
        val inter = overlap(l, t, r, b, l2, t2, r2, b2)
        if (inter <= 0f) return false
        val area = (r - l) * (b - t)
        return inter >= MIN_INSIDE * area || inter >= MIN_IOU * (area + (r2 - l2) * (b2 - t2) - inter)
    }
}
