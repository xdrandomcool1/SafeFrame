package com.childsafety.engine.ai

import kotlin.math.abs

/**
 * Temporal box smoothing (2.10.0, competition): the detector re-finds the same body part every
 * frame with a box that wobbles a few pixels, and a mask that snaps to each wobble flickers. This
 * glides each class's box toward the new measurement instead, so the plate and its shape-following
 * outline move smoothly.
 *
 * Same style as [TemporalConfirm]: per-class primitive arrays, no allocation per call, and one
 * instance per detector (not thread-safe — it is called from the analysis thread).
 *
 * Two rules keep it safe rather than merely pretty:
 *  - **A cut resets.** When a coordinate moves by more than [MAX_JUMP] of the screen, the box is not
 *    the same object any more (an app switch, a scene change, a scroll): the new box is taken as it
 *    is instead of gliding across the screen, which would leave the mask half off the body part for
 *    several frames.
 *  - **Nothing glides for the first time.** A class seen for the first time (or after [reset]) takes
 *    its box directly.
 *
 * The smoothing is exponential: `out = prev + alpha * (new - prev)`, with the smoothed value stored
 * back as the state, so a box that stops moving still converges onto the measurement instead of
 * lagging by a fixed offset.
 *
 * **One box per class.** The state is indexed by class only, as specified, so when a frame holds two
 * boxes of the same class (two breasts, two feet) the second one wins the slot and the first glides
 * toward it for one frame. If that ever shows up on the phone, the fix is a per-(class, occurrence)
 * slot, which is a small change here and none in the caller's signature.
 */
class BoxSmoothing(
    /** Share of the distance to the new box covered per frame; 1 = no smoothing. */
    private val alpha: Float = 0.35f
) {
    companion object {
        /** NudeNet's class count ([AppRules.NUM_CLASSES]); state is kept per class. */
        const val NUM_CLASSES = AppRules.NUM_CLASSES

        /**
         * A coordinate that moves more than this share of the screen in one frame is a cut, not
         * motion: at 5 FPS a body part crossing 40% of the screen between two frames is a different
         * scene (or a scroll), and the mask must land on the new box at once.
         */
        const val MAX_JUMP = 0.40f

        /** Least weight of the new box; below this the mask would never catch up. */
        const val MIN_ALPHA = 0.05f
    }

    private val step = if (alpha.isNaN()) 0.35f else alpha.coerceIn(MIN_ALPHA, 1f)

    private val has = BooleanArray(NUM_CLASSES)
    private val prevL = FloatArray(NUM_CLASSES)
    private val prevT = FloatArray(NUM_CLASSES)
    private val prevR = FloatArray(NUM_CLASSES)
    private val prevB = FloatArray(NUM_CLASSES)

    /**
     * Smooths one box against the previous frame's value for the same class. Writes the result into
     * [out]'s four slots (l, t, r, b) and allocates nothing.
     *
     * A class outside 0 until [NUM_CLASSES] (or a degenerate box) is written through unsmoothed and
     * keeps no state: an unknown class must never be able to reuse another class's box. An [out]
     * shorter than four slots is left alone rather than throwing out of the detector's frame.
     */
    fun smooth(cls: Int, l: Float, t: Float, r: Float, b: Float, out: FloatArray) {
        if (out.size < 4) return
        if (cls < 0 || cls >= NUM_CLASSES || r <= l || b <= t || !isFinite(l) || !isFinite(t) ||
            !isFinite(r) || !isFinite(b)
        ) {
            out[0] = l; out[1] = t; out[2] = r; out[3] = b
            return
        }
        if (!has[cls]) {
            store(cls, l, t, r, b)
            write(out, l, t, r, b)
            return
        }
        // A cut, not motion: take the new box and drop the history.
        if (abs(l - prevL[cls]) > MAX_JUMP || abs(t - prevT[cls]) > MAX_JUMP ||
            abs(r - prevR[cls]) > MAX_JUMP || abs(b - prevB[cls]) > MAX_JUMP
        ) {
            store(cls, l, t, r, b)
            write(out, l, t, r, b)
            return
        }
        val nl = prevL[cls] + step * (l - prevL[cls])
        val nt = prevT[cls] + step * (t - prevT[cls])
        val nr = prevR[cls] + step * (r - prevR[cls])
        val nb = prevB[cls] + step * (b - prevB[cls])
        store(cls, nl, nt, nr, nb)
        write(out, nl, nt, nr, nb)
    }

    /** Forgets every class's box, e.g. when another app comes to the front ([TemporalConfirm.reset]). */
    fun reset() {
        java.util.Arrays.fill(has, false)
    }

    private fun store(cls: Int, l: Float, t: Float, r: Float, b: Float) {
        has[cls] = true
        prevL[cls] = l; prevT[cls] = t; prevR[cls] = r; prevB[cls] = b
    }

    private fun write(out: FloatArray, l: Float, t: Float, r: Float, b: Float) {
        out[0] = l; out[1] = t; out[2] = r; out[3] = b
    }

    /** `Float.isFinite` without an Android dependency (min/max would swallow NaN). */
    private fun isFinite(v: Float): Boolean = !v.isNaN() && !v.isInfinite()
}
