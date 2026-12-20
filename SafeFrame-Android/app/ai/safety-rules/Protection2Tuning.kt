package com.childsafety.engine.config

/**
 * Protection 2.0 decision-layer feature flags. **Local / lab / test only — never remote.**
 *
 * Every flag defaults to OFF ([DEFAULT]). When all flags are off, the Protection2 decision
 * layer is a pass-through: every decision is bit-for-bit identical to the legacy
 * [MaskRules.decide] / [MaskRules.decideCovered] output, no extra allocation happens on the
 * hot path, and none of the append-only Protection2 reason codes (11..15) is ever produced.
 *
 * This type is deliberately NOT parsed from the relay config ([RemoteConfig]): the task
 * constraints for this slice forbid remote-config schema changes and remote threshold
 * lowering. A future slice that wants remote tuning must mirror the schema in
 * SafeFrameParentKit and docs/test-vectors/remote-control.json first.
 *
 * No second model, no threshold lowering: the recheck re-runs the same FP32 NudeNet model on
 * the same region through the existing lane infrastructure.
 *
 * **Precise fail-safe/hold semantics (read before enabling any flag):**
 *  - The recheck NEVER masks a box the legacy rules would not mask. Only [MaskRules.MASK] and
 *    [MaskRules.P2_RECHECK_CONFIRMED] produce a mask; every legacy skip code passes through
 *    untouched on the first look.
 *  - The recheck CAN delay a mask by one frame: a boundary-uncertain legacy MASK is held
 *    ([MaskRules.P2_RECHECK_PENDING], not masked) on the first look, and the existing
 *    pending-confirmation flag forces the same region to be re-analysed next slot.
 *  - The hold resolves on the second look: legacy MASK still over → confirmed and masked;
 *    legacy skip (score dropped under) → cleared and not masked. The second look defers to
 *    whatever the legacy rules decide on the fresh model output.
 *  - The per-frame cap ([recheckMaxPerFrame]) bounds the delay: when the cap is reached,
 *    additional boundary-uncertain boxes are masked immediately as legacy would (fail-safe
 *    direction — extra masks, never missing ones).
 *  - **When every flag is OFF (the default), none of this code runs**: the detector hook is
 *    one volatile read + one branch, and every decision is bit-for-bit the legacy one.
 *    The hold/delay behavior described above is only reachable by explicitly enabling a flag
 *    in local/test tuning — it is not reachable from the relay or from any default path.
 */
data class Protection2Tuning(
    /**
     * Same-model uncertain-case recheck. When on, a box that passed every legacy rule but
     * scored inside [recheckBand] just above its effective threshold is held
     * ([MaskRules.P2_RECHECK_PENDING] — NOT masked this frame) instead of masked immediately.
     * The existing pending-confirmation flag forces the same region to be re-analysed next
     * slot; the second look then confirms ([MaskRules.P2_RECHECK_CONFIRMED] = mask, when the
     * legacy rules still say MASK on the fresh output) or clears
     * ([MaskRules.P2_RECHECK_CLEARED] = no mask, when the legacy rules say skip).
     * The hold delays a mask by at most one frame and never masks what legacy would not.
     * Default OFF; when off, this entire path is unreachable.
     */
    val recheckEnabled: Boolean = false,
    /**
     * Width of the uncertainty band above the effective threshold, in score units.
     * A box scoring in [required, required + recheckBand) is "boundary uncertain".
     * 0 disables the band even when [recheckEnabled] is on. Clamped to 0..[MAX_RECHECK_BAND].
     */
    val recheckBand: Float = DEFAULT_RECHECK_BAND,
    /**
     * Most boxes per frame that may be held for recheck on the FIRST look. Bounds the extra
     * latency a frame can add. When the cap is reached, additional boundary-uncertain boxes
     * are masked immediately as legacy would — the fail-safe direction (extra masks, never
     * missing ones). The cap does not block the second-look resolution of an already-held box.
     */
    val recheckMaxPerFrame: Int = DEFAULT_RECHECK_MAX_PER_FRAME,
    /**
     * Multi-view consistency: a second view of the same region (the overlapping grid square
     * or the other tile) must reproduce the box or it is skipped
     * ([MaskRules.P2_MULTIVIEW_SKIP]). Default OFF.
     */
    val multiViewEnabled: Boolean = false,
    /**
     * Surrounding-context feature: boxes whose surrounding region context vetoes them are
     * skipped ([MaskRules.P2_CONTEXT_SKIP]). Default OFF.
     */
    val contextEnabled: Boolean = false
) {
    /** True when any Protection2 feature is on; the detector's hot-path guard reads this. */
    val anyEnabled: Boolean
        get() = recheckEnabled || multiViewEnabled || contextEnabled

    /** The recheck band after clamping; 0 when the recheck is off. */
    val effectiveRecheckBand: Float
        get() = if (!recheckEnabled) 0f else recheckBand.coerceIn(0f, MAX_RECHECK_BAND)

    /** The per-frame recheck cap after clamping; 0 when the recheck is off. */
    val effectiveRecheckMax: Int
        get() = if (!recheckEnabled) 0 else recheckMaxPerFrame.coerceIn(0, MAX_RECHECK_PER_FRAME)

    companion object {
        /** Every feature off: the legacy behaviour, bit-for-bit. */
        val DEFAULT = Protection2Tuning()

        /** Lab/test preset: only the recheck on, everything else off. */
        val RECHECK_ONLY = Protection2Tuning(recheckEnabled = true)

        /** Lab/test preset: every feature on (never used on the live path by default). */
        val ALL_ON = Protection2Tuning(
            recheckEnabled = true,
            multiViewEnabled = true,
            contextEnabled = true
        )

        const val DEFAULT_RECHECK_BAND = 0.05f
        /** Widest band a local/test tuning may set; keeps the recheck a narrow boundary probe. */
        const val MAX_RECHECK_BAND = 0.15f
        const val DEFAULT_RECHECK_MAX_PER_FRAME = 4
        const val MAX_RECHECK_PER_FRAME = 16

        /**
         * The tuning in use; replaced as a whole, read once per frame. Local/test only —
         * nothing in the app sets this from the network.
         */
        @Volatile
        var current: Protection2Tuning = DEFAULT
    }
}
