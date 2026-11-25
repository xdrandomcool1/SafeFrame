package com.childsafety.engine.overlay

import android.graphics.Rect
import com.childsafety.engine.policy.ResolvedMaskRegion

/**
 * Filter to smooth out temporal jitter and maintain continuous protection
 * without flickering or premature mask disappearance when the screen is static.
 */
class DebounceFilter(
    private var persistenceMs: Long = 1000L // 1000ms temporal persistence prevents flickering while avoiding stale plates
) {
    data class ActiveMaskEntry(
        var region: ResolvedMaskRegion,
        var lastSeenTimestamp: Long
    )

    private val activeEntries = mutableListOf<ActiveMaskEntry>()

    // 2.8.0 (idea 80): the matching radius follows the screen, not a fixed 300 px. Until the
    // manager reports the screen size the old absolute value keeps the filter working.
    private var maxMatchDistancePx = DEFAULT_MATCH_DISTANCE_PX

    @Synchronized
    fun setPersistenceMs(ms: Long) {
        this.persistenceMs = ms
    }

    /** Screen size in pixels; the matching radius is 0.35 of its shorter side. */
    @Synchronized
    fun setScreenSize(width: Int, height: Int) {
        val distance = RegionMatcher.maxDistancePx(width, height)
        if (distance > 0) maxMatchDistancePx = distance
    }

    /**
     * Updates tracked regions with new detections.
     * Retains active regions across frames without flickering when screen is static.
     */
    @Synchronized
    fun filter(incomingRegions: List<ResolvedMaskRegion>, currentTimeMs: Long = System.currentTimeMillis()): List<ResolvedMaskRegion> {
        if (incomingRegions.isEmpty()) {
            // Keep recent active entries until they expire through persistenceMs
            activeEntries.removeAll { entry ->
                (currentTimeMs - entry.lastSeenTimestamp) > persistenceMs
            }
            return activeEntries.map { it.region }
        }

        val sortedIncoming = incomingRegions.sortedBy { it.screenBounds.top }
        val matchedEntries = mutableSetOf<ActiveMaskEntry>()

        for (incoming in sortedIncoming) {
            // 2.8.0 (idea 79): the same matcher the overlay manager uses, one threshold table.
            val matching = RegionMatcher.bestMatch(
                target = incoming.screenBounds,
                candidates = activeEntries,
                bounds = { it.region.screenBounds },
                maxDistancePx = maxMatchDistancePx,
                skip = { it in matchedEntries }
            )

            if (matching != null) {
                matchedEntries.add(matching)
                val oldB = matching.region.screenBounds
                val newB = incoming.screenBounds
                val dx = Math.abs(newB.centerX() - oldB.centerX())
                val dy = Math.abs(newB.centerY() - oldB.centerY())
                val dw = Math.abs(newB.width() - oldB.width())
                val dh = Math.abs(newB.height() - oldB.height())

                // Deadband + EMA Smoothing:
                // - Micro-drift (< 6px): completely freeze old bounds to eliminate all vibrating / shiver
                // - Fast movement (> 40px): snap immediately to prevent exposing sensitive content
                // - Continuous motion (6..40px): interpolate smoothly (EMA 0.4 old / 0.6 new) to glide without jumping
                // - Scrolled (> half the box height): snap, so the plate follows the content instead of
                //   lagging a frame behind it (2.8.0, idea 81)
                val stableBounds = when {
                    dx < 6 && dy < 6 && dw < 6 && dh < 6 -> oldB
                    dx > 40 || dy > 40 || dw > 40 || dh > 40 -> newB
                    dy > oldB.height() / 2 -> newB
                    else -> Rect(
                        (oldB.left * 0.40f + newB.left * 0.60f).toInt(),
                        (oldB.top * 0.40f + newB.top * 0.60f).toInt(),
                        (oldB.right * 0.40f + newB.right * 0.60f).toInt(),
                        (oldB.bottom * 0.40f + newB.bottom * 0.60f).toInt()
                    )
                }

                matching.region = incoming.copy(
                    screenBounds = stableBounds,
                    confidence = maxOf(matching.region.confidence, incoming.confidence)
                )
                matching.lastSeenTimestamp = currentTimeMs
            } else {
                val newEntry = ActiveMaskEntry(incoming, currentTimeMs)
                activeEntries.add(newEntry)
                matchedEntries.add(newEntry)
            }
        }

        // Expire entries older than persistenceMs
        // If there are incoming regions and an old entry was NOT matched, keep for 800ms
        // so brief model dropouts or fast scrolls do not cause flickering
        activeEntries.removeAll { entry ->
            val maxAge = if (entry in matchedEntries) persistenceMs else 800L
            (currentTimeMs - entry.lastSeenTimestamp) > maxAge
        }

        return activeEntries.map { it.region }
    }

    @Synchronized
    fun clear() {
        activeEntries.clear()
    }

    private companion object {
        const val DEFAULT_MATCH_DISTANCE_PX = 300
    }
}
