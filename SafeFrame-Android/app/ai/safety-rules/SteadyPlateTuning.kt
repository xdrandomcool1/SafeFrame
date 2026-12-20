package com.childsafety.engine.config

/**
 * Steady/friendly-plate feature flags (the 4.0.1 "plates that stay put" work).
 * **Local / test only — never remote, no production setter.**
 *
 * Every flag defaults to OFF ([DEFAULT]). When every flag is off, all plate behavior is
 * the legacy 8d0900d (4.0.0) behavior, with one exception: since 4.0.3 a confirmed ("live") plate has
 * no expiry timer in either mode ([PlateSettle.timerExpires]), because that timer made plates blink on
 * a still screen. With the flags off:
 *  - scroll-shifted boxes expire strictly at [PlateMemory.MOTION_HOLD_MS] (1.5 s) and need a
 *    black plate under them (no [PlateMemory.PLATE_LAG_MS] grace, no [PlateMemory.SCROLL_SETTLE_MS]
 *    return to the still hold, no [PlateMemory.SCROLL_TAIL_MS] slow-scroll tail);
 *  - the video hold is [PlateMemory.VIDEO_HOLD_MS] (6 s), gated on videoOk, with no relapse
 *    doubling and no hold on a changed ring;
 *  - the ring counts as changed at the old mean-distance tolerance (no 34 % share threshold, no
 *    baseline absorption), and a scene cut forgets every remembered box (no [PlateMemory.survivesCut]);
 *  - a re-detection replaces the remembered box (no grow-only [PlateMemory.steadyBox]);
 *  - plates render as the legacy solid black rectangle with the gray "SafeFrame" mark
 *    ([MaskPlateView], no [PlateArt]).
 *
 * This type is deliberately NOT parsed from the relay config ([RemoteConfig]): like
 * [Protection2Tuning], remote tuning would need a SafeFrameParentKit mirror and
 * docs/test-vectors/remote-control.json first. Nothing in production code assigns [current];
 * tests inject a tuning explicitly (parameter or [current] with a mandatory reset afterwards).
 * A grep for `SteadyPlateTuning.current =` outside test sources must stay empty.
 */
data class SteadyPlateTuning(
    /**
     * All 4.0.1 steady-plate timing/geometry behavior (PlateMemory holds,
     * ring 34 % rule, scene-cut survival, grow-only plates, scroll tail/settle/lag).
     * Default OFF: the exact legacy 8d0900d behavior.
     */
    val steadyEnabled: Boolean = false,
    /**
     * The friendly night-sky plate artwork ([PlateArt]) instead of the legacy solid black plate
     * with the gray "SafeFrame" mark. Default OFF. Independent of [steadyEnabled]: the artwork
     * keeps the near-black invariant (>= 55 % of samples at luma <= PLATE_LUMA) either way.
     */
    val friendlyArtEnabled: Boolean = false
) {
    /** True when any steady/friendly feature is on. */
    val anyEnabled: Boolean
        get() = steadyEnabled || friendlyArtEnabled

    companion object {
        /** Every feature off: the legacy 8d0900d behavior. Production default. */
        val DEFAULT = SteadyPlateTuning()

        /** Test preset: steady behavior on, legacy black rendering. */
        val STEADY_ONLY = SteadyPlateTuning(steadyEnabled = true)

        /** Test preset: everything on (steady behavior + friendly artwork). */
        val ALL_ON = SteadyPlateTuning(steadyEnabled = true, friendlyArtEnabled = true)

        /**
         * The tuning in use; read once per frame/call by the plate code paths that take it as a
         * default parameter. Local/test only — nothing in the app sets this from the network or
         * from any production code path.
         */
        @Volatile
        var current: SteadyPlateTuning = DEFAULT
    }
}
