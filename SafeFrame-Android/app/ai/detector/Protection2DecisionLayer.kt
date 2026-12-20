package com.childsafety.engine.ai

import com.childsafety.engine.config.Protection2Tuning

/**
 * Protection 2.0 decision layer — the vertical-slice orchestrator.
 *
 * Sits between the legacy [MaskRules.decide] / [MaskRules.decideCovered] output and the
 * detector's use of it. When every [Protection2Tuning] flag is off ([DEFAULT]), [apply] returns
 * the legacy decision unchanged and records nothing: the live path is bit-for-bit identical to
 * before this layer existed.
 *
 * When a flag is on, the layer:
 *  1. records the candidate's structured numeric features into [features] (preallocated, zero
 *     allocation),
 *  2. applies the enabled features additively — the recheck may hold a boundary-uncertain mask
 *     ([MaskRules.P2_RECHECK_PENDING]) or resolve it ([P2_RECHECK_CONFIRMED] / [P2_RECHECK_CLEARED]),
 *  3. returns the final decision code.
 *
 * Pure with respect to its inputs: the only state it reads is the per-box recheck state the
 * caller passes in, and the only state it writes is the [features] buffer the caller owns.
 * No allocation on the hot path. Not thread-safe: one instance per detector.
 *
 * **This slice adds no remote-config schema, no second model and no threshold lowering.** The
 * recheck re-uses the existing pending-confirmation / grid / lane infrastructure to re-run the
 * same model on the same region.
 */
class Protection2DecisionLayer {

    /**
     * Result of [apply]: the final decision code plus what the caller must do with it.
     * Allocated only when a Protection2 feature is on; the off path returns the legacy code
     * directly without allocating this holder.
     */
    class Result {
        /** The decision code to log and act on (legacy code or a Protection2 code, 11..15). */
        var decision: Int = MaskRules.MASK
        /** True when the box must be masked ([Protection2Recheck.isMasking]). */
        var mask: Boolean = false
        /** True when the box is held for a same-model recheck next slot. */
        var holdForRecheck: Boolean = false
        /** Bitmask of Protection2 features that touched this candidate ([Protection2FeatureBuffer.FLAG_*]). */
        var flags: Int = 0
        /** The recheck state to carry into the next frame for this box. */
        var nextRecheckState: Int = Protection2Recheck.STATE_NONE
    }

    /** Reused result holder; [apply] into it allocates nothing. Not thread-safe. */
    val reusableResult = Result()

    /**
     * Applies the Protection2 layer to one candidate. When [tuning] has every flag off, returns
     * [legacyDecision] immediately — no feature recording, no allocation, bit-for-bit identical.
     *
     * @param tuning the Protection2 feature flags (local/test only, default all OFF).
     * @param legacyDecision the [MaskRules] decision code from the legacy rules.
     * @param cls NudeNet class.
     * @param score the candidate's score after NMS.
     * @param area box area as a share of the analysed region.
     * @param skin skin share in the box; negative = colour could not decide.
     * @param aspect long/short side in screen pixels.
     * @param spread luma spread; -1 = not measured.
     * @param edge edge density; -1 = not measured.
     * @param threshold effective class threshold (after floor + app boost).
     * @param required effective score requirement (after the size rule).
     * @param recheckState the recheck state carried for this box from the previous frame.
     * @param rechecksUsed how many boxes this frame already held for recheck.
     * @param features the buffer to record into; may be null (nothing is recorded then).
     * @param out the reused [Result] holder to write into.
     * @return [out], with [Result.decision] set to the final decision code.
     */
    fun apply(
        tuning: Protection2Tuning,
        legacyDecision: Int,
        cls: Int,
        score: Float,
        area: Float,
        skin: Float,
        aspect: Float,
        spread: Float,
        edge: Float,
        threshold: Float,
        required: Float,
        recheckState: Int,
        rechecksUsed: Int,
        features: Protection2FeatureBuffer?,
        out: Result
    ): Result {
        // Fast path: every feature off. The legacy decision stands, nothing is recorded.
        if (!tuning.anyEnabled) {
            out.decision = legacyDecision
            out.mask = legacyDecision == MaskRules.MASK
            out.holdForRecheck = false
            out.flags = 0
            out.nextRecheckState = Protection2Recheck.STATE_NONE
            return out
        }

        var decision = legacyDecision
        var flags = 0
        var nextState = Protection2Recheck.STATE_NONE
        var hold = false

        // --- Recheck feature ---
        if (tuning.recheckEnabled) {
            val band = tuning.effectiveRecheckBand
            val max = tuning.effectiveRecheckMax
            decision = Protection2Recheck.decide(
                legacyDecision, score, required, band, recheckState, rechecksUsed, max
            )
            if (decision != legacyDecision) flags = flags or Protection2FeatureBuffer.FLAG_RECHECK
            hold = Protection2Recheck.isHoldingForRecheck(decision)
            nextState = Protection2Recheck.nextState(decision)
        }

        // --- Multi-view feature (slice: flag + reason code only; the cross-view match itself
        // is wired by the caller through the existing RegionBoard dedup infrastructure) ---
        if (tuning.multiViewEnabled && decision == MaskRules.MASK) {
            // Not yet wired to a veto source in this slice; the flag and code exist so the
            // integration point and tests are in place. A future slice passes the cross-view
            // reproduction result here and may return MaskRules.P2_MULTIVIEW_SKIP.
            flags = flags or Protection2FeatureBuffer.FLAG_MULTIVIEW
        }

        // --- Context feature (same status as multi-view: flag + code, veto source future) ---
        if (tuning.contextEnabled && decision == MaskRules.MASK) {
            flags = flags or Protection2FeatureBuffer.FLAG_CONTEXT
        }

        // Record the structured features when a buffer is attached.
        features?.record(
            cls, score, area, skin, aspect, spread, edge, threshold, required,
            legacyDecision, decision, flags
        )

        out.decision = decision
        out.mask = Protection2Recheck.isMasking(decision)
        out.holdForRecheck = hold
        out.flags = flags
        out.nextRecheckState = nextState
        return out
    }
}
