package com.childsafety.engine.ai

import com.childsafety.engine.config.Protection2Tuning

/**
 * Protection 2.0: structured numeric decision features for one analysed frame.
 *
 * The legacy path reduces every candidate to a single decision byte ([MaskRules] code) and
 * throws the numbers that produced it away. This buffer keeps them — score, area, skin share,
 * aspect, spread, edge density, the effective threshold, the size-rule requirement and the
 * margin over it — in preallocated primitive arrays, so a decision layer (or a lab tool) can
 * inspect exactly why a box was masked or skipped without re-deriving anything.
 *
 * **Zero allocation after construction.** All storage is primitive arrays sized at construction;
 * [record] writes into them and never allocates. The buffer is filled only when a Protection2
 * feature is on ([Protection2Tuning.anyEnabled]); when every flag is off the detector never
 * touches it and the hot path is bit-for-bit the legacy one.
 *
 * Not thread-safe: one instance per detector, written on the analysis thread only.
 */
class Protection2FeatureBuffer(capacity: Int) {
    /** NudeNet class of each recorded candidate. */
    val cls = IntArray(capacity)
    /** Model score after NMS. */
    val score = FloatArray(capacity)
    /** Box area as a share of the analysed screen region (0..1). */
    val area = FloatArray(capacity)
    /** Skin share in the box ([SkinTone.ratioFor]); negative = colour could not decide. */
    val skin = FloatArray(capacity)
    /** Long side / short side in screen pixels ([MaskRules.aspect]). */
    val aspect = FloatArray(capacity)
    /** Mean absolute luma deviation ([SkinTone.spread]); -1 = not measured. */
    val spread = FloatArray(capacity)
    /** Share of high-gradient cells ([EdgeDensity.ratio]); -1 = not measured. */
    val edge = FloatArray(capacity)
    /** Effective class threshold after the [MaskRules.MIN_MASK_SCORE] floor and app boost. */
    val threshold = FloatArray(capacity)
    /** Score the box actually had to beat ([SizeRule.threshold] of [threshold]). */
    val required = FloatArray(capacity)
    /** score - required; negative = under the line, 0..band = boundary-uncertain. */
    val margin = FloatArray(capacity)
    /** The legacy [MaskRules] decision code before any Protection2 feature ran. */
    val legacyDecision = IntArray(capacity)
    /** The final decision code after the Protection2 layer (may be a P2 code, 11..15). */
    val finalDecision = IntArray(capacity)
    /** Bitmask of Protection2 features that touched this candidate (see [FLAG_*]). */
    val flags = IntArray(capacity)

    /** Number of candidates recorded since [clear]. */
    var count = 0
        private set

    /** Capacity of the buffer. */
    val capacity: Int = capacity

    companion object {
        /** [flags] bit: the recheck feature held or resolved this candidate. */
        const val FLAG_RECHECK = 1
        /** [flags] bit: the multi-view feature touched this candidate. */
        const val FLAG_MULTIVIEW = 2
        /** [flags] bit: the context feature touched this candidate. */
        const val FLAG_CONTEXT = 4
    }

    fun clear() {
        count = 0
    }

    /**
     * Records one candidate's decision features. Returns the slot index, or -1 when the buffer
     * is full (the candidate is not recorded; the decision still stands). No allocation.
     */
    fun record(
        cls: Int, score: Float, area: Float, skin: Float, aspect: Float,
        spread: Float, edge: Float, threshold: Float, required: Float,
        legacyDecision: Int, finalDecision: Int, flags: Int
    ): Int {
        if (count >= capacity) return -1
        val i = count++
        this.cls[i] = cls
        this.score[i] = score
        this.area[i] = area
        this.skin[i] = skin
        this.aspect[i] = aspect
        this.spread[i] = spread
        this.edge[i] = edge
        this.threshold[i] = threshold
        this.required[i] = required
        this.margin[i] = score - required
        this.legacyDecision[i] = legacyDecision
        this.finalDecision[i] = finalDecision
        this.flags[i] = flags
        return i
    }

    /** True when any recorded candidate was touched by a Protection2 feature. */
    fun anyFlagged(): Boolean {
        for (i in 0 until count) if (flags[i] != 0) return true
        return false
    }

    /** How many recorded candidates carry [flag]. */
    fun countFlagged(flag: Int): Int {
        var n = 0
        for (i in 0 until count) if (flags[i] and flag != 0) n++
        return n
    }
}
