package com.childsafety.engine.policy

import android.graphics.Rect
import com.childsafety.engine.nativebridge.SafeFrameNative

/**
 * 2.8.0 (idea 77): a frame can carry up to 60 detections and every plate is its own WindowManager
 * window. Neighbouring regions are merged here — on the worker thread, before any window exists —
 * so one frame never ends up with more than [MAX_REGIONS] plates.
 *
 * The geometry runs on plain floats ([groupIndices]), so it is unit-testable in a JVM test without
 * Android stubs; [merge] only maps the groups back onto [ResolvedMaskRegion] metadata.
 */
object MaskMerge {

    /** At most this many simultaneous stacked plates per frame (3.5.6: allows 20+ independent plates). */
    const val MAX_REGIONS = 28

    /**
     * Regions closer than this in both axes belong to the same object (12 dp). The policy has no
     * Context, so it passes the same distance as [PolicyEngine.MERGE_GAP_SHARE] of the screen.
     */
    const val MERGE_GAP_DP = 12f

    /** Overlap that also means "same object" (a head and a torso of one person). */
    const val MERGE_IOU = 0.05f

    /** Above this share of the screen one calm plate is preferred (PolicyEngine.isDense covers it). */
    const val DENSE_SHARE = 0.50f

    /** A region this large is already a full-screen cover: it is never merged with anything. */
    const val BLOCK_SHARE = 0.95f

    /**
     * Merges [regions] whose screen rects are adjacent (gap <= [gapPx] in both axes) or overlap
     * ([MERGE_IOU]), repeating until stable, then caps the result at [maxRegions] by merging the
     * smallest neighbours first. The merged region keeps the category, action, class and score of
     * its strongest member. [screenArea] (pixels) guards the full-screen rules; pass 0 when unknown.
     */
    fun merge(
        regions: List<ResolvedMaskRegion>,
        maxRegions: Int,
        gapPx: Int,
        screenArea: Int
    ): List<ResolvedMaskRegion> {
        if (regions.size <= 1) return regions

        val quads = FloatArray(regions.size * 4)
        for (i in regions.indices) {
            val b = regions[i].screenBounds
            val o = i * 4
            quads[o] = b.left.toFloat()
            quads[o + 1] = b.top.toFloat()
            quads[o + 2] = b.right.toFloat()
            quads[o + 3] = b.bottom.toFloat()
        }

        val groups = groupIndices(quads, regions.size, maxRegions, gapPx, screenArea)
        if (groups.size == regions.size) return regions // nothing merged: no new objects

        val merged = ArrayList<ResolvedMaskRegion>(groups.size)
        for (group in groups) {
            if (group.size == 1) {
                merged.add(regions[group[0]]) // untouched: keep the object, no new Rect
                continue
            }
            var strongest = group[0]
            var left = Float.MAX_VALUE
            var top = Float.MAX_VALUE
            var right = -Float.MAX_VALUE
            var bottom = -Float.MAX_VALUE
            for (index in group) {
                val o = index * 4
                if (quads[o] < left) left = quads[o]
                if (quads[o + 1] < top) top = quads[o + 1]
                if (quads[o + 2] > right) right = quads[o + 2]
                if (quads[o + 3] > bottom) bottom = quads[o + 3]
                if (regions[index].confidence > regions[strongest].confidence) strongest = index
            }
            merged.add(
                regions[strongest].copy(
                    screenBounds = Rect().apply {
                        this.left = left.toInt()
                        this.top = top.toInt()
                        this.right = right.toInt()
                        this.bottom = bottom.toInt()
                    }
                )
            )
        }

        merged.sortWith(compareBy({ it.screenBounds.top }, { it.screenBounds.left }))
        return merged
    }

    /**
     * Pure core of [merge]: [quads] holds left, top, right, bottom per region (four floats each),
     * [count] regions. Returns the groups as input indices, members and groups in ascending order.
     * A region that covers [BLOCK_SHARE] of [screenArea] is returned alone: a full-screen cover is
     * PolicyEngine's decision, merging never fabricates one. So is a degenerate (zero-area) box.
     */
    fun groupIndices(
        quads: FloatArray,
        count: Int,
        maxRegions: Int,
        gapPx: Int,
        screenArea: Int
    ): List<IntArray> {
        if (count <= 0) return emptyList()
        if (SafeFrameNative.enabled) {
            val flat = SafeFrameNative.nativeMaskMergeGroups(quads, count, maxRegions, gapPx, screenArea)
            if (flat != null && flat.isNotEmpty()) {
                val numGroups = flat[0]
                val out = ArrayList<IntArray>(numGroups)
                var pos = 1
                for (g in 0 until numGroups) {
                    if (pos >= flat.size) break
                    val len = flat[pos++]
                    if (pos + len > flat.size) break
                    val arr = IntArray(len)
                    System.arraycopy(flat, pos, arr, 0, len)
                    pos += len
                    out.add(arr)
                }
                if (out.size == numGroups) return out
            }
        }

        val screen = if (screenArea > 0) screenArea.toFloat() else 0f
        val blockArea = if (screen > 0f) screen * BLOCK_SHARE else Float.MAX_VALUE
        val gap = gapPx.coerceAtLeast(0).toFloat()

        val groups = ArrayList<ArrayList<Int>>(count)
        val bounds = ArrayList<FloatArray>(count)
        // Regions that take part in no merge: a full-screen cover (PolicyEngine's own decision) and
        // degenerate boxes (zero area, e.g. a stub Rect in a JVM test) that cannot be a neighbour.
        val isolated = ArrayList<Int>(0)

        for (i in 0 until count) {
            val o = i * 4
            val area = quadArea(quads, o)
            if (area <= 0f || area >= blockArea) {
                isolated.add(i)
                continue
            }
            groups.add(arrayListOf(i))
            bounds.add(floatArrayOf(quads[o], quads[o + 1], quads[o + 2], quads[o + 3]))
        }

        // Union until stable: a merged box can become the neighbour of a box it did not touch before.
        var changed = true
        while (changed) {
            changed = false
            var a = 0
            while (a < groups.size) {
                var b = a + 1
                while (b < groups.size) {
                    if (shouldMerge(bounds[a], bounds[b], gap)) {
                        unionInto(bounds[a], bounds[b])
                        groups[a].addAll(groups[b])
                        groups.removeAt(b)
                        bounds.removeAt(b)
                        changed = true
                    } else {
                        b++
                    }
                }
                a++
            }
        }

        // Cap: merge the smallest neighbours first (smallest union wins, neighbours preferred).
        val cap = if (maxRegions <= 0) MAX_REGIONS else maxRegions
        while (groups.size + isolated.size > cap && groups.size > 1) {
            var bestA = 0
            var bestB = 1
            var bestArea = Float.MAX_VALUE
            var bestAdjacent = false
            for (a in 0 until groups.size - 1) {
                for (b in a + 1 until groups.size) {
                    val adjacent = isAdjacent(bounds[a], bounds[b], gap)
                    if (bestAdjacent && !adjacent) continue
                    val area = unionArea(bounds[a], bounds[b])
                    if ((adjacent && !bestAdjacent) || area < bestArea) {
                        bestA = a
                        bestB = b
                        bestArea = area
                        bestAdjacent = adjacent
                    }
                }
            }
            unionInto(bounds[bestA], bounds[bestB])
            groups[bestA].addAll(groups[bestB])
            groups.removeAt(bestB)
            bounds.removeAt(bestB)
        }

        // Most of the screen covered anyway: one calm plate instead of a patchwork. PolicyEngine's
        // dense check turns that into the full-screen cover; a fabricated full cover is not made here.
        if (groups.size > 1 && screen > 0f) {
            var total = 0f
            for (b in bounds) total += areaOf(b)
            if (total > screen * DENSE_SHARE) {
                val union = bounds[0].copyOf()
                for (i in 1 until bounds.size) unionInto(union, bounds[i])
                // Unless the one plate would itself be a full-screen cover: then the regions stay.
                if (areaOf(union) < blockArea) {
                    for (i in 1 until groups.size) groups[0].addAll(groups[i])
                    while (groups.size > 1) {
                        groups.removeAt(groups.size - 1)
                        bounds.removeAt(bounds.size - 1)
                    }
                }
            }
        }

        val out = ArrayList<IntArray>(groups.size + isolated.size)
        for (group in groups) {
            val members = group.toIntArray()
            members.sort()
            out.add(members)
        }
        for (index in isolated) out.add(intArrayOf(index))
        out.sortWith(compareBy({ it[0] }))
        return out
    }

    private fun shouldMerge(a: FloatArray, b: FloatArray, gap: Float): Boolean =
        isAdjacent(a, b, gap) || iou(a, b) > MERGE_IOU

    /** Gap between the rects is at most [gap] in both axes (overlapping rects have gap 0). */
    private fun isAdjacent(a: FloatArray, b: FloatArray, gap: Float): Boolean =
        gapX(a, b) <= gap && gapY(a, b) <= gap

    private fun gapX(a: FloatArray, b: FloatArray): Float =
        maxOf(0f, maxOf(a[0], b[0]) - minOf(a[2], b[2]))

    private fun gapY(a: FloatArray, b: FloatArray): Float =
        maxOf(0f, maxOf(a[1], b[1]) - minOf(a[3], b[3]))

    private fun areaOf(q: FloatArray): Float {
        val w = q[2] - q[0]
        val h = q[3] - q[1]
        return if (w > 0f && h > 0f) w * h else 0f
    }

    private fun quadArea(quads: FloatArray, offset: Int): Float {
        val w = quads[offset + 2] - quads[offset]
        val h = quads[offset + 3] - quads[offset + 1]
        return if (w > 0f && h > 0f) w * h else 0f
    }

    private fun iou(a: FloatArray, b: FloatArray): Float {
        val inter = intersectionArea(a, b)
        if (inter <= 0f) return 0f
        val union = areaOf(a) + areaOf(b) - inter
        return if (union > 0f) inter / union else 0f
    }

    private fun intersectionArea(a: FloatArray, b: FloatArray): Float {
        val left = maxOf(a[0], b[0])
        val top = maxOf(a[1], b[1])
        val right = minOf(a[2], b[2])
        val bottom = minOf(a[3], b[3])
        return if (right > left && bottom > top) (right - left) * (bottom - top) else 0f
    }

    private fun unionArea(a: FloatArray, b: FloatArray): Float {
        val w = maxOf(a[2], b[2]) - minOf(a[0], b[0])
        val h = maxOf(a[3], b[3]) - minOf(a[1], b[1])
        return if (w > 0f && h > 0f) w * h else 0f
    }

    private fun unionInto(target: FloatArray, other: FloatArray) {
        if (other[0] < target[0]) target[0] = other[0]
        if (other[1] < target[1]) target[1] = other[1]
        if (other[2] > target[2]) target[2] = other[2]
        if (other[3] > target[3]) target[3] = other[3]
    }
}
