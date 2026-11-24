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

    @Synchronized
    fun setPersistenceMs(ms: Long) {
        this.persistenceMs = ms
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
            val matching = activeEntries.filter { it !in matchedEntries }
                .minByOrNull { existing ->
                    val oldB = existing.region.screenBounds
                    val newB = incoming.screenBounds
                    Math.hypot((oldB.centerX() - newB.centerX()).toDouble(), (oldB.centerY() - newB.centerY()).toDouble())
                }?.takeIf { existing ->
                    val oldB = existing.region.screenBounds
                    val newB = incoming.screenBounds
                    val iou = calculateIoU(oldB, newB)
                    val dist = Math.hypot((oldB.centerX() - newB.centerX()).toDouble(), (oldB.centerY() - newB.centerY()).toDouble())
                    iou > 0.15f || dist < 300.0
                }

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
                val stableBounds = if (dx < 6 && dy < 6 && dw < 6 && dh < 6) {
                    oldB
                } else if (dx > 40 || dy > 40 || dw > 40 || dh > 40) {
                    newB
                } else {
                    Rect(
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

    /** The content scrolled by [dyPx] (positive = down): tracked regions move with it (2.6.0). */
    @Synchronized
    fun shift(dyPx: Int) {
        if (dyPx == 0) return
        for (e in activeEntries) {
            val b = e.region.screenBounds
            e.region = e.region.copy(screenBounds = Rect(b.left, b.top + dyPx, b.right, b.bottom + dyPx))
        }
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
