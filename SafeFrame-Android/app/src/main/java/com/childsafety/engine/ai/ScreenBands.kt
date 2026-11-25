package com.childsafety.engine.ai

import kotlin.math.min

/**
 * Screen chrome bands (2.8.0, idea 70): the status bar at the top and the navigation / tab bar at
 * the bottom. Both are full of text and icons, and NudeNet occasionally scores a word or an icon
 * there as a body part. Such a box lies entirely inside the band, is small, and no real body part
 * ever does: the smallest plausible one is larger than 3% of the screen
 * ([MaskRules.CHROME_MAX_AREA]), while a status bar is 6% of the screen height and a navigation
 * bar or a tab bar about 8%.
 *
 * A landscape screen is roughly half as tall in dp while the bars keep their dp height, so the
 * same bar covers a larger share of it: the bands are scaled by the aspect (capped at
 * [MAX_LANDSCAPE_SCALE]). They never shrink below the portrait values, and anything that is not a
 * sane landscape ratio (portrait, 0, NaN) uses them as they are.
 *
 * Pure arithmetic, no allocation, no framework types: the caller passes source-normalized
 * coordinates (the same 0..1 space as the detection boxes) and the capture's width/height ratio.
 */
object ScreenBands {
    /** Top band: status bar. Share of the screen height in portrait. */
    const val TOP = 0.06f
    /** Bottom band: navigation bar / tab bar. Share of the screen height in portrait. */
    const val BOTTOM = 0.08f
    /** Widest scaling applied to both bands (a 2:1 landscape screen). */
    const val MAX_LANDSCAPE_SCALE = 2f

    /**
     * Whether the box [normTop, normBottom] lies entirely inside the top or the bottom band.
     * [screenAspect] is the capture's width / height (> 1 in landscape; anything else, including
     * 0 and NaN, means "portrait, no scaling").
     */
    fun isInChrome(normTop: Float, normBottom: Float, screenAspect: Float): Boolean {
        if (normBottom <= normTop) return false
        val scale = scaleFor(screenAspect)
        val inTop = normTop >= 0f && normBottom <= TOP * scale
        val inBottom = normTop >= 1f - BOTTOM * scale && normBottom <= 1f
        return inTop || inBottom
    }

    /** 1 for portrait, up to [MAX_LANDSCAPE_SCALE] for a wide capture; NaN and 0 are portrait. */
    private fun scaleFor(screenAspect: Float): Float =
        if (screenAspect > 1f && screenAspect < 100f) min(screenAspect, MAX_LANDSCAPE_SCALE) else 1f
}
