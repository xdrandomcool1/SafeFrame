package com.childsafety.engine.ai

/**
 * Protection 2.0: same-model uncertain-case recheck — pure decision logic.
 *
 * A box that passed every legacy rule but scored inside a narrow band just above its effective
 * threshold is *boundary-uncertain*: one more look at the same pixels by the same model could
 * flip it either way. The recheck holds such a box on the first look instead of masking it,
 * lets the existing pending-confirmation infrastructure force the same region to be re-analysed
 * on the next slot (same FP32 model, same lane, same 320x320 input — no second model), and
 * resolves it on that second look: confirmed (still over → mask) or cleared (dropped under →
 * skip).
 *
 * State machine (two frames, not three):
 *  - Frame 1, [STATE_NONE]: boundary-uncertain MASK → [MaskRules.P2_RECHECK_PENDING]
 *    (hold; the caller sets pending-confirmation so the region is re-analysed).
 *  - Frame 2, [STATE_PENDING]: the second look. Legacy MASK (still over) →
 *    [MaskRules.P2_RECHECK_CONFIRMED] (mask). Legacy skip (dropped under) →
 *    [MaskRules.P2_RECHECK_CLEARED] (no mask). Either way the box leaves the tracker.
 *
 * All functions here are pure: no allocation, no side effects, no thread state. When the
 * recheck is off ([band] <= 0), every function is the identity on the legacy decision.
 */
object Protection2Recheck {

    /** No recheck in flight for this box. */
    const val STATE_NONE = 0
    /** Held on the previous frame; this frame is the second look. */
    const val STATE_PENDING = 1

    /**
     * Whether a box scoring [score] against an effective threshold [required] is
     * boundary-uncertain: over the line, but by less than [band]. Pure.
     *
     * Boxes under the line are already [MaskRules.BELOW] / [MaskRules.SKIP_SIZE] — the legacy
     * rules decided them, the recheck never revisits a skip on the first look. Boxes far over
     * the line are confident masks; only the narrow band just above the line is uncertain.
     */
    fun isBoundaryUncertain(score: Float, required: Float, band: Float): Boolean {
        if (band <= 0f || required <= 0f || score.isNaN() || required.isNaN()) return false
        val margin = score - required
        return margin >= 0f && margin < band
    }

    /**
     * The Protection2 decision for one candidate, given the legacy decision and the recheck
     * state the caller tracked for this box. Pure, no allocation.
     *
     * @param legacyDecision the [MaskRules.decide] / [MaskRules.decideCovered] result.
     * @param score the candidate's score after NMS.
     * @param required the effective threshold (class floor + app boost + size rule).
     * @param band the uncertainty band; <= 0 disables the recheck (identity function).
     * @param recheckState [STATE_NONE] (first look) or [STATE_PENDING] (second look).
     * @param rechecksUsed how many boxes this frame already held for recheck (cap enforcement).
     * @param recheckMax most boxes per frame that may be held.
     * @return the decision code to use: the legacy code, or a Protection2 code (11..13).
     *         [MaskRules.P2_RECHECK_PENDING] means "hold, do not mask yet"; the caller maps it
     *         to the existing pending-confirmation flag so the region is re-analysed.
     */
    fun decide(
        legacyDecision: Int,
        score: Float,
        required: Float,
        band: Float,
        recheckState: Int,
        rechecksUsed: Int,
        recheckMax: Int
    ): Int {
        // Second look (the box was held last frame): resolve now, one way or the other.
        if (recheckState == STATE_PENDING) {
            // The legacy rules ran on the fresh model output. Still MASK → the second look
            // reproduced the box over the line: confirmed. Any skip → it dropped under: cleared.
            return if (legacyDecision == MaskRules.MASK) {
                MaskRules.P2_RECHECK_CONFIRMED
            } else {
                MaskRules.P2_RECHECK_CLEARED
            }
        }
        // First look: only a legacy MASK can be held; every skip stays a skip, untouched.
        if (legacyDecision != MaskRules.MASK) return legacyDecision
        // Recheck off, or not boundary-uncertain: the legacy decision stands bit-for-bit.
        if (!isBoundaryUncertain(score, required, band)) return legacyDecision
        // Boundary-uncertain on the first look: hold if the cap allows, else fail-safe mask.
        return if (rechecksUsed < recheckMax) MaskRules.P2_RECHECK_PENDING else MaskRules.MASK
    }

    /**
     * Whether a decision code means "mask this box". The legacy path masks only
     * [MaskRules.MASK]; the Protection2 layer adds [MaskRules.P2_RECHECK_CONFIRMED] as a second
     * masking code (a confirmed recheck still masks, it is just logged distinctly).
     * [MaskRules.P2_RECHECK_PENDING] and [MaskRules.P2_RECHECK_CLEARED] do not mask.
     * Pure.
     */
    fun isMasking(decision: Int): Boolean =
        decision == MaskRules.MASK || decision == MaskRules.P2_RECHECK_CONFIRMED

    /**
     * Whether a decision code means "hold this box for a recheck next slot". The caller maps
     * this to the existing pending-confirmation flag so the same region is re-analysed.
     * Pure.
     */
    fun isHoldingForRecheck(decision: Int): Boolean =
        decision == MaskRules.P2_RECHECK_PENDING

    /**
     * The recheck state to carry into the next frame for a box that got [decision] this frame.
     * Only a hold persists; a confirmed or cleared box leaves the tracker. Pure.
     */
    fun nextState(decision: Int): Int =
        if (decision == MaskRules.P2_RECHECK_PENDING) STATE_PENDING else STATE_NONE
}
