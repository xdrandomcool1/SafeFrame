package com.childsafety.engine.overlay

import android.graphics.Rect
import com.childsafety.engine.policy.ResolvedMaskRegion

/**
 * Filter to smooth out temporal jitter and maintain continuous protection
 * without flickering or premature mask disappearance when the screen is static.
 */
class DebounceFilter(
    private var persistenceMs: Long = 300L // Fast coordinate smoothing
) {
    data class ActiveMaskEntry(
        var region: ResolvedMaskRegion,
        var lastSeenTimestamp: Long
    )

    private val activeEntries = mutableListOf<ActiveMaskEntry>()

    fun setPersistenceMs(ms: Long) {
        this.persistenceMs = ms
    }

    /**
     * Updates tracked regions with new detections.
     * Retains active regions across frames while policy engine requests masking,
     * but immediately clears all entries when policy engine resolves an empty mask list (safe navigation).
     */
    @Synchronized
    fun filter(incomingRegions: List<ResolvedMaskRegion>, currentTimeMs: Long = System.currentTimeMillis()): List<ResolvedMaskRegion> {
        if (incomingRegions.isEmpty()) {
            activeEntries.clear()
            return emptyList()
        }

        for (incoming in incomingRegions) {
            val matching = activeEntries.firstOrNull { existing ->
                existing.region.category == incoming.category &&
                        calculateIoU(existing.region.screenBounds, incoming.screenBounds) > 0.15f
            }

            if (matching != null) {
                // Update bounds smoothly to current detection
                matching.region = incoming
                matching.lastSeenTimestamp = currentTimeMs
            } else {
                activeEntries.add(ActiveMaskEntry(incoming, currentTimeMs))
            }
        }

        // Expire entries older than persistenceMs
        activeEntries.removeAll { entry ->
            (currentTimeMs - entry.lastSeenTimestamp) > persistenceMs
        }

        return activeEntries.map { it.region }
    }

    fun clear() {
        activeEntries.clear()
    }

    private fun calculateIoU(a: Rect, b: Rect): Float {
        val intersectLeft = maxOf(a.left, b.left)
        val intersectTop = maxOf(a.top, b.top)
        val intersectRight = minOf(a.right, b.right)
        val intersectBottom = minOf(a.bottom, b.bottom)

        if (intersectRight <= intersectLeft || intersectBottom <= intersectTop) {
            return 0.0f
        }

        val intersectArea = (intersectRight - intersectLeft).toFloat() * (intersectBottom - intersectTop).toFloat()
        val areaA = (a.right - a.left).toFloat() * (a.bottom - a.top).toFloat()
        val areaB = (b.right - b.left).toFloat() * (b.bottom - b.top).toFloat()
        val unionArea = areaA + areaB - intersectArea

        return if (unionArea > 0f) intersectArea / unionArea else 0f
    }
}
