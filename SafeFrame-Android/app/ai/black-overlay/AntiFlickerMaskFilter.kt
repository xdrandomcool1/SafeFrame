package com.childsafety.engine.overlay

import android.graphics.Rect
import com.childsafety.engine.config.SteadyPlateTuning
import com.childsafety.engine.policy.ResolvedMaskRegion

/**
 * Filter to smooth out temporal jitter and maintain continuous protection
 * without flickering or premature mask disappearance when the screen is static.
 */
class DebounceFilter(
    private var persistenceMs: Long = 400L // 3.5.7: bridges dropouts without sticking stale plates after scroll
) {
    /**
     * Identity, not value, equality (4.0.1): entries sit in a hash set while their region is
     * rewritten. As a data class a matched entry changed its hash, was no longer found in the set,
     * and a second detection could take the same entry, so one of the two plates vanished.
     */
    class ActiveMaskEntry(
        var region: ResolvedMaskRegion,
        var lastSeenTimestamp: Long
    )

    private val activeEntries = mutableListOf<ActiveMaskEntry>()
    private val matchDistanceScratch = DoubleArray(1)

    // 2.8.0 (idea 80): the matching radius follows the screen, not a fixed 300 px. Until the
    // manager reports the screen size the old absolute value keeps the filter working.
    private var maxMatchDistancePx = DEFAULT_MATCH_DISTANCE_PX

    @Synchronized
    fun setPersistenceMs(ms: Long) {
        this.persistenceMs = ms
    }

    /** Screen size in pixels; the matching radius follows [RegionMatcher.MAX_DISTANCE_SHARE]. */
    @Synchronized
    fun setScreenSize(width: Int, height: Int) {
        val distance = RegionMatcher.maxDistancePx(width, height)
        if (distance > 0) maxMatchDistancePx = distance
    }

    /**
     * Updates tracked regions with new detections using global-best pairing so closely stacked
     * plates never swap identities or jump between neighbouring body parts.
     */
    @Synchronized
    fun filter(incomingRegions: List<ResolvedMaskRegion>, currentTimeMs: Long = System.currentTimeMillis()): List<ResolvedMaskRegion> {
        if (incomingRegions.isEmpty()) {
            // The clean-screen path is the most frequent one: no removeAll lambda or map result.
            if (activeEntries.isEmpty()) return emptyList()
            // Keep recent active entries until they expire through persistenceMs
            activeEntries.removeAll { entry ->
                (currentTimeMs - entry.lastSeenTimestamp) > persistenceMs
            }
            if (activeEntries.isEmpty()) return emptyList()
            return activeEntries.map { heldCopy(it.region) }
        }

        val unmatchedIncoming = incomingRegions.toMutableList()
        val matchedEntries = mutableSetOf<ActiveMaskEntry>()

        // Global-best pairing (closest pair first, identical to SafetyOverlayManager) so two
        // adjacent or stacked detections always stay glued to their own plates.
        while (unmatchedIncoming.isNotEmpty()) {
            var bestDist = Double.MAX_VALUE
            var bestIdx = -1
            var bestEntry: ActiveMaskEntry? = null

            for (i in unmatchedIncoming.indices) {
                val bounds = unmatchedIncoming[i].screenBounds
                val candidate = RegionMatcher.bestMatch(
                    target = bounds,
                    candidates = activeEntries,
                    bounds = { it.region.screenBounds },
                    maxDistancePx = maxMatchDistancePx,
                    skip = { it in matchedEntries },
                    distanceOut = matchDistanceScratch
                ) ?: continue
                val dist = matchDistanceScratch[0]
                if (dist < bestDist) {
                    bestDist = dist
                    bestIdx = i
                    bestEntry = candidate
                }
            }

            if (bestEntry == null || bestIdx < 0) break

            val incoming = unmatchedIncoming.removeAt(bestIdx)
            matchedEntries.add(bestEntry)
            val oldB = bestEntry.region.screenBounds
            val newB = incoming.screenBounds
            val oldW = (oldB.right - oldB.left).coerceAtLeast(0)
            val oldH = (oldB.bottom - oldB.top).coerceAtLeast(0)
            val newW = (newB.right - newB.left).coerceAtLeast(0)
            val newH = (newB.bottom - newB.top).coerceAtLeast(0)
            val dx = Math.abs((newB.left + newB.right) - (oldB.left + oldB.right)) / 2
            val dy = Math.abs((newB.top + newB.bottom) - (oldB.top + oldB.bottom)) / 2
            val dw = Math.abs(newW - oldW)
            val dh = Math.abs(newH - oldH)

            // Deadband + EMA Smoothing:
            // - Micro-drift (< 6px): completely freeze old bounds to eliminate all vibrating / shiver
            // - Fast movement (> 24px) or scroll (> half box height): snap immediately
            // - Continuous motion (6..24px): interpolate smoothly (EMA 0.4 old / 0.6 new)
            val stableBounds = when {
                dx < 6 && dy < 6 && dw < 6 && dh < 6 -> oldB
                dx > 24 || dy > 24 || dw > 24 || dh > 24 -> newB
                oldH > 0 && dy > oldH / 2 -> newB
                else -> Rect().apply {
                    left = (oldB.left * 0.40f + newB.left * 0.60f).toInt()
                    top = (oldB.top * 0.40f + newB.top * 0.60f).toInt()
                    right = (oldB.right * 0.40f + newB.right * 0.60f).toInt()
                    bottom = (oldB.bottom * 0.40f + newB.bottom * 0.60f).toInt()
                }
            }

            bestEntry.region = incoming.copy(
                screenBounds = stableBounds,
                confidence = maxOf(bestEntry.region.confidence, incoming.confidence)
            )
            bestEntry.lastSeenTimestamp = currentTimeMs
        }

        // Unmatched detections spawn their own independent stacked entries instead of stealing.
        for (incoming in unmatchedIncoming) {
            val newEntry = ActiveMaskEntry(incoming, currentTimeMs)
            activeEntries.add(newEntry)
            matchedEntries.add(newEntry)
        }

        // Expire entries that have not been seen for > persistenceMs.
        activeEntries.removeAll { entry ->
            (currentTimeMs - entry.lastSeenTimestamp) > persistenceMs
        }

        return activeEntries.map { if (it in matchedEntries) it.region else heldCopy(it.region) }
    }

    /**
     * 4.0.1 (steady flag ON only): a region this filter only bridges is marked, so the overlay knows
     * it was not seen. OFF: legacy — regions pass through unmarked (held stays false).
     * The data-class → class fix above is unconditional (a real hash-set bug) in both modes.
     */
    private fun heldCopy(region: ResolvedMaskRegion): ResolvedMaskRegion =
        if (!SteadyPlateTuning.current.steadyEnabled || region.held) region else region.copy(held = true)

    @Synchronized
    fun clear() {
        activeEntries.clear()
    }

    private companion object {
        const val DEFAULT_MATCH_DISTANCE_PX = 86
    }
}
