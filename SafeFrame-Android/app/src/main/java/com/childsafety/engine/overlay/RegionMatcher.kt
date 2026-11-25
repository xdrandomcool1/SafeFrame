package com.childsafety.engine.overlay

import android.graphics.Rect
import kotlin.math.hypot
import kotlin.math.min

/**
 * 2.8.0 (ideas 79/80): one matcher for [DebounceFilter] and [SafetyOverlayManager]. Both used to
 * carry their own "IoU > 0.15 or closer than 300 px" test and could disagree about which plate
 * belongs to which detection; the thresholds now live here once.
 *
 * The search radius is screen-relative: 0.35 of the screen's shorter side is ~378 px on a
 * 1080-wide phone, so the same gesture matches on a tablet or a small phone alike.
 */
object RegionMatcher {

    /** Overlap above which two boxes are the same object. */
    const val IOU_THRESHOLD = 0.15f

    /** Matching radius as a share of the screen's shorter side. */
    const val MAX_DISTANCE_SHARE = 0.35f

    /** Matching radius in pixels for a screen of [screenWidth] x [screenHeight] (0 when unknown). */
    fun maxDistancePx(screenWidth: Int, screenHeight: Int): Int {
        val shortSide = min(screenWidth, screenHeight)
        return if (shortSide > 0) (shortSide * MAX_DISTANCE_SHARE).toInt() else 0
    }

    /** True when the boxes overlap enough or their centres are within [maxDistancePx]. */
    fun matches(a: Rect, b: Rect, maxDistancePx: Int): Boolean =
        iou(a, b) > IOU_THRESHOLD || centerDistance(a, b) < maxDistancePx

    /** Centre distance in pixels. */
    fun centerDistance(a: Rect, b: Rect): Double = hypot(
        (a.centerX() - b.centerX()).toDouble(),
        (a.centerY() - b.centerY()).toDouble()
    )

    /** Intersection over union of two screen rects (0 when they do not overlap). */
    fun iou(a: Rect, b: Rect): Float {
        val left = maxOf(a.left, b.left)
        val top = maxOf(a.top, b.top)
        val right = minOf(a.right, b.right)
        val bottom = minOf(a.bottom, b.bottom)
        if (right <= left || bottom <= top) return 0f
        val intersection = (right - left).toLong() * (bottom - top)
        val union = (a.right - a.left).toLong() * (a.bottom - a.top) +
            (b.right - b.left).toLong() * (b.bottom - b.top) - intersection
        return if (union > 0) intersection.toFloat() / union.toFloat() else 0f
    }

    /**
     * Nearest candidate that [matches] [target] (by centre distance), or null. [skip] lets a caller
     * exclude candidates it has already paired with another detection. Inline: the per-frame caller
     * passes lambdas, and inlining keeps those off the heap.
     */
    inline fun <T> bestMatch(
        target: Rect,
        candidates: List<T>,
        bounds: (T) -> Rect,
        maxDistancePx: Int,
        skip: (T) -> Boolean = { false }
    ): T? {
        var best: T? = null
        var bestDistance = Double.MAX_VALUE
        for (candidate in candidates) {
            if (skip(candidate)) continue
            val candidateBounds = bounds(candidate)
            if (!matches(target, candidateBounds, maxDistancePx)) continue
            val distance = centerDistance(target, candidateBounds)
            if (distance < bestDistance) {
                bestDistance = distance
                best = candidate
            }
        }
        return best
    }
}
