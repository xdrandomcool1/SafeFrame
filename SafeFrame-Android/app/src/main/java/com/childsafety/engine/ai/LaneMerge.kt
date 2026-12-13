package com.childsafety.engine.ai

/**
 * Pre-allocated candidate + face arrays (frame-normalized coordinates). One per tile lane (the
 * lane's own scratch, written inside its lane lock) and one for the merged frame (what the NMS
 * and the mask rules read). 2.13.1: pulled out of PreciseSpatialDetector so the merge is plain
 * JVM code with tests (LaneMergeTest); the detector aliases the same arrays, nothing is copied.
 */
class CandidateSet(val maxCandidates: Int, val maxFaces: Int) {
    val score = FloatArray(maxCandidates)
    val l = FloatArray(maxCandidates)
    val t = FloatArray(maxCandidates)
    val r = FloatArray(maxCandidates)
    val b = FloatArray(maxCandidates)
    val cls = IntArray(maxCandidates)
    /** Skin share in each candidate's box (SkinTone.ratio, -1 = colour cannot decide). */
    val skin = FloatArray(maxCandidates)
    /** 3.5.5: outside Skin Halo bands (top, bottom, sides) for covered bikini vs clothing gating. */
    val haloTop = FloatArray(maxCandidates)
    val haloBottom = FloatArray(maxCandidates)
    val haloSide = FloatArray(maxCandidates)
    /** 2.8.0: luma spread of the box (SkinTone.spread, -1 = no information): flat fill = clothing. */
    val spread = FloatArray(maxCandidates)
    /** 2.8.0: edge density of the box (EdgeDensity.ratio, -1 = no information): text and icons. */
    val edge = FloatArray(maxCandidates)
    /** Body part of each candidate (TemporalConfirm.part): the NMS groups by it (2.7.0). */
    val part = IntArray(maxCandidates)
    var candCount = 0

    val faceL = FloatArray(maxFaces)
    val faceT = FloatArray(maxFaces)
    val faceR = FloatArray(maxFaces)
    val faceB = FloatArray(maxFaces)
    var faceCount = 0

    fun clear() {
        candCount = 0
        faceCount = 0
    }

    /** True when [l, t, r, b] is the same face as one already in this set (IoU > [iou]). */
    fun hasFace(l: Float, t: Float, r: Float, b: Float, iou: Float): Boolean {
        for (f in 0 until faceCount) {
            if (DetectionMath.iou(faceL[f], faceT[f], faceR[f], faceB[f], l, t, r, b) > iou) return true
        }
        return false
    }
}

/**
 * Merges the per-lane scratch of a frame's tiles into the frame-level set (2.13.0, moved here
 * and made testable in 2.13.1; the logic is unchanged).
 *
 * Faces first, in tile order, de-duplicated against the merged list (the 10% tile overlap shows
 * the same face twice); then the candidates with the portrait false-alarm rule, which needs the
 * full merged face list and therefore runs after both lane tasks joined, on the analysis thread.
 * Insertion keeps the replace-the-weakest cap at the set's capacity, so the NMS and the mask
 * rules downstream see exactly what the single-lane collect produced before 2.13.0.
 * Pure arithmetic over pre-allocated arrays: no allocation.
 */
object LaneMerge {
    /** 2.8.0: the same face found in both overlapping tiles is collected once (IoU, normalized). */
    const val FACE_DEDUP_IOU = 0.5f

    /** Above this score a candidate is never dropped as a portrait false alarm. */
    const val PORTRAIT_MAX_SCORE = 0.55f

    /** Merges `lanes[0 until tileCount]` into [out] (cleared first). Returns the candidate count. */
    fun merge(lanes: Array<CandidateSet>, tileCount: Int, out: CandidateSet): Int {
        out.clear()
        for (tile in 0 until tileCount) {
            val lane = lanes[tile]
            for (f in 0 until lane.faceCount) {
                if (out.faceCount >= out.maxFaces) break
                val l = lane.faceL[f]; val t = lane.faceT[f]; val r = lane.faceR[f]; val b = lane.faceB[f]
                if (tile > 0 && out.hasFace(l, t, r, b, FACE_DEDUP_IOU)) continue
                val n = out.faceCount
                out.faceL[n] = l; out.faceT[n] = t; out.faceR[n] = r; out.faceB[n] = b
                out.faceCount = n + 1
            }
        }
        var count = 0
        val cap = out.maxCandidates
        for (tile in 0 until tileCount) {
            val lane = lanes[tile]
            for (i in 0 until lane.candCount) {
                val best = lane.score[i]
                val cls = lane.cls[i]
                val l = lane.l[i]; val t = lane.t[i]; val r = lane.r[i]; val b = lane.b[i]
                // High-confidence detections are never suppressed as portrait false alarms: a
                // missed explicit region is worse than an extra mask. From 2.7.0 bare
                // genitalia/anus never are: a face in the same picture does not make them a
                // portrait.
                if (best < PORTRAIT_MAX_SCORE && !MaskRules.isExplicitExposed(cls) &&
                    isPortraitFalseAlarm(out, l, t, r, b, cls, best)
                ) continue
                var slot = count
                if (count >= cap) {
                    // Full: replace the weakest candidate if this one is stronger
                    var minIdx = 0
                    for (k in 1 until cap) if (out.score[k] < out.score[minIdx]) minIdx = k
                    if (out.score[minIdx] >= best) continue
                    slot = minIdx
                } else {
                    count++
                }
                out.score[slot] = best; out.cls[slot] = cls; out.part[slot] = lane.part[i]
                out.l[slot] = l; out.t[slot] = t; out.r[slot] = r; out.b[slot] = b
                out.skin[slot] = lane.skin[i]
                out.haloTop[slot] = lane.haloTop[i]
                out.haloBottom[slot] = lane.haloBottom[i]
                out.haloSide[slot] = lane.haloSide[i]
                out.spread[slot] = lane.spread[i]
                out.edge[slot] = lane.edge[i]
            }
        }
        out.candCount = count
        return count
    }

    /**
     * True when the box overlaps one of [faces]' faces (IoU > 0.12), or when a weak male chest /
     * belly (< 0.50) sits in the neck band under a face: a portrait, not nudity.
     */
    fun isPortraitFalseAlarm(
        faces: CandidateSet, l: Float, t: Float, r: Float, b: Float, cls: Int, score: Float
    ): Boolean {
        val cx = (l + r) / 2f
        val cy = (t + b) / 2f
        for (f in 0 until faces.faceCount) {
            val fl = faces.faceL[f]; val ft = faces.faceT[f]; val fr = faces.faceR[f]; val fb = faces.faceB[f]
            if (DetectionMath.iou(fl, ft, fr, fb, l, t, r, b) > 0.12f) return true
            val fw = fr - fl
            val fh = fb - ft
            val neckBottom = fb + fh * 1.25f
            val neckLeft = fl - fw * 0.35f
            val neckRight = fr + fw * 0.35f
            if (cx in neckLeft..neckRight && cy in ft..neckBottom) {
                if ((cls == 5 || cls == 13) && score < 0.50f) return true
            }
        }
        return false
    }
}
