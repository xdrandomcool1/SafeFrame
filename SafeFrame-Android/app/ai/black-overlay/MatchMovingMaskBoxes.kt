package com.childsafety.engine.overlay

import android.graphics.Rect
import kotlin.math.hypot
import kotlin.math.min

/**
 * 3.5.6: one tight matcher for [DebounceFilter] and [SafetyOverlayManager].
 *
 * A plate matches an existing plate only when the two boxes genuinely belong to the SAME object
 * (IoU > [IOU_THRESHOLD], or centres closer than both [MAX_DISTANCE_SHARE] of the screen's shorter
 * side and 65 % of the larger box's span). Previously a 35 % (~378 px) radius stole a plate from
 * one body part / thumbnail and teleported it onto a neighbouring one, creating a rapid jump /
 * uncover / jump-back loop. Distinct nearby boxes now stay separate and may stack freely.
 */
object RegionMatcher {

    /** Substantial overlap above which two boxes are the same detection. */
    const val IOU_THRESHOLD = 0.35f

    /** Tight matching radius as a share of the screen's shorter side (~86 px on a 1080-wide phone). */
    const val MAX_DISTANCE_SHARE = 0.08f

    /** Maximum centre-distance match relative to the smaller box's span. */
    private const val MAX_BOX_RATIO = 0.65

    /** Maximum width/height ratio for a centre-distance match (prevents a small box from shrinking a big plate). */
    private const val MAX_SIZE_RATIO = 2.0

    /** Matching radius in pixels for a screen of [screenWidth] x [screenHeight] (0 when unknown). */
    fun maxDistancePx(screenWidth: Int, screenHeight: Int): Int {
        val shortSide = min(screenWidth, screenHeight)
        return if (shortSide > 0) (shortSide * MAX_DISTANCE_SHARE).toInt() else 0
    }

    /**
     * True when the boxes overlap strongly (same object) or have compatible dimensions with
     * centres within both [maxDistancePx] and 65 % of the smaller box's span (never steals a plate
     * for a distinct nearby object or shrinks a big plate onto a smaller stacked box).
     */
    fun matches(a: Rect, b: Rect, maxDistancePx: Int): Boolean =
        !matchDistance(a, b, maxDistancePx, forRanking = false).isNaN()

    /**
     * Distance when the boxes match, NaN otherwise. Public [matches] does not need the distance for
     * an IoU hit and keeps its old no-hypot fast path; [bestMatch] needs it once for ranking and
     * reuses it instead of calling [matches] + [centerDistance] (two hypots) for centre matches.
     */
    @PublishedApi
    internal fun matchDistance(a: Rect, b: Rect, maxDistancePx: Int, forRanking: Boolean): Double {
        if (iou(a, b) > IOU_THRESHOLD) return if (forRanking) centerDistance(a, b) else 0.0
        if (maxDistancePx <= 0) return Double.NaN
        val aw = (a.right - a.left).coerceAtLeast(0)
        val ah = (a.bottom - a.top).coerceAtLeast(0)
        val bw = (b.right - b.left).coerceAtLeast(0)
        val bh = (b.bottom - b.top).coerceAtLeast(0)
        if (aw > 0 && ah > 0 && bw > 0 && bh > 0) {
            if (maxOf(aw, bw) > minOf(aw, bw) * MAX_SIZE_RATIO) return Double.NaN
            if (maxOf(ah, bh) > minOf(ah, bh) * MAX_SIZE_RATIO) return Double.NaN
        }
        val minSpan = minOf(maxOf(aw, ah), maxOf(bw, bh))
        val limit = if (minSpan > 0) minOf(maxDistancePx.toDouble(), minSpan * MAX_BOX_RATIO) else maxDistancePx.toDouble()
        val distance = centerDistance(a, b)
        return if (distance < limit) distance else Double.NaN
    }

    /** Centre distance in pixels (uses raw fields so pure JVM unit tests match Android). */
    fun centerDistance(a: Rect, b: Rect): Double = hypot(
        (a.left + a.right - b.left - b.right) * 0.5,
        (a.top + a.bottom - b.top - b.bottom) * 0.5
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
        skip: (T) -> Boolean = { false },
        /** Optional caller-owned scratch; set to the winning distance, untouched when none matches. */
        distanceOut: DoubleArray? = null
    ): T? {
        var best: T? = null
        var bestDistance = Double.MAX_VALUE
        for (candidate in candidates) {
            if (skip(candidate)) continue
            val candidateBounds = bounds(candidate)
            val distance = matchDistance(target, candidateBounds, maxDistancePx, forRanking = true)
            if (distance.isNaN()) continue
            if (distance < bestDistance) {
                bestDistance = distance
                best = candidate
                if (distanceOut != null) distanceOut[0] = distance
            }
        }
        return best
    }
}
