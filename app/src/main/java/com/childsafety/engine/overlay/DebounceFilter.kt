package com.childsafety.engine.overlay

import android.graphics.Rect
import com.childsafety.engine.policy.ResolvedMaskRegion

/**
 * Filter to smooth out temporal jitter and maintain continuous protection
 * without flickering or premature mask disappearance when the screen is static.
 */
class DebounceFilter(
    private var persistenceMs: Long = 1200L // 1200ms temporal persistence prevents flickering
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

        // 1-to-1 index reservation: track claimed existing indices in this frame
        val claimedExistingIndices = mutableSetOf<Int>()
        // Only existing entries present prior to processing incoming regions are eligible for matching
        val eligibleExistingCount = activeEntries.size

        for (incoming in incomingRegions) {
            var bestMatchIndex = -1
            var bestIou = 0f
            var bestDist = Double.MAX_VALUE

            val inBounds = incoming.screenBounds
            val inCenterX = (inBounds.left + inBounds.right) / 2.0
            val inCenterY = (inBounds.top + inBounds.bottom) / 2.0

            for (i in 0 until eligibleExistingCount) {
                if (i in claimedExistingIndices) continue
                val existing = activeEntries[i]
                val exBounds = existing.region.screenBounds
                val iou = calculateIoU(exBounds, inBounds)
                val exCenterX = (exBounds.left + exBounds.right) / 2.0
                val exCenterY = (exBounds.top + exBounds.bottom) / 2.0
                val dist = Math.hypot(exCenterX - inCenterX, exCenterY - inCenterY)

                if (iou > 0.15f || dist < 140.0) {
                    val isBetter = when {
                        bestMatchIndex == -1 -> true
                        iou > bestIou -> true
                        iou == bestIou && dist < bestDist -> true
                        else -> false
                    }
                    if (isBetter) {
                        bestMatchIndex = i
                        bestIou = iou
                        bestDist = dist
                    }
                }
            }

            if (bestMatchIndex != -1) {
                claimedExistingIndices.add(bestMatchIndex)
                val matching = activeEntries[bestMatchIndex]

                // Stabilize bounding box with a 14px deadband to eliminate micro-jitter
                val oldB = matching.region.screenBounds
                val newB = incoming.screenBounds
                val left = if (Math.abs(newB.left - oldB.left) > 14) newB.left else oldB.left
                val top = if (Math.abs(newB.top - oldB.top) > 14) newB.top else oldB.top
                val right = if (Math.abs(newB.right - oldB.right) > 14) newB.right else oldB.right
                val bottom = if (Math.abs(newB.bottom - oldB.bottom) > 14) newB.bottom else oldB.bottom

                val stabilizedRect = Rect(left, top, right, bottom).apply {
                    this.left = left
                    this.top = top
                    this.right = right
                    this.bottom = bottom
                }
                matching.region = incoming.copy(
                    screenBounds = stabilizedRect,
                    confidence = maxOf(matching.region.confidence, incoming.confidence)
                )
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
