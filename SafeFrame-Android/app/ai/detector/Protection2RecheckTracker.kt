package com.childsafety.engine.ai

/**
 * Protection 2.0: cross-frame recheck state tracker.
 *
 * The same-model recheck holds a boundary-uncertain box on frame N and resolves it on frame
 * N+1 when the same region is re-analysed. This tracker matches a box seen now against the
 * boxes held on the previous frame (same body part, IoU >= [MATCH_IOU] — the same matching
 * [TemporalConfirm] uses) and carries each held box's recheck state forward.
 *
 * Preallocated primitive arrays, zero allocation after construction. Not thread-safe: one
 * instance per detector, used on the analysis thread only. When the recheck feature is off
 * ([Protection2Tuning.recheckEnabled] = false, the default) the detector never calls this.
 */
class Protection2RecheckTracker(capacity: Int = 32) {

    /** Recheck state constants, mirrored from [Protection2Recheck] for array indexing. */
    companion object {
        const val MATCH_IOU = 0.30f // same as TemporalConfirm.MATCH_IOU
    }

    // Previous frame's held boxes (the ones that got P2_RECHECK_PENDING).
    // var (not val): beginFrame() swaps the array references, exactly as TemporalConfirm.end()
    // rotates its three history sets — no allocation, just reference rotation.
    private var prevL = FloatArray(capacity)
    private var prevT = FloatArray(capacity)
    private var prevR = FloatArray(capacity)
    private var prevB = FloatArray(capacity)
    private var prevPart = IntArray(capacity)
    private var prevState = IntArray(capacity)
    private var prevCount = 0

    // Current frame's boxes (being collected now).
    private var curL = FloatArray(capacity)
    private var curT = FloatArray(capacity)
    private var curR = FloatArray(capacity)
    private var curB = FloatArray(capacity)
    private var curPart = IntArray(capacity)
    private var curState = IntArray(capacity)
    private var curCount = 0

    /** Forgets every held box (app change, scene cut, path switch, failure). */
    fun reset() {
        prevCount = 0
        curCount = 0
    }

    /** Starts a new frame: the current collection becomes the previous one. */
    fun beginFrame() {
        // Swap prev <-> cur arrays (no allocation).
        var x = prevL; prevL = curL; curL = x
        x = prevT; prevT = curT; curT = x
        x = prevR; prevR = curR; curR = x
        x = prevB; prevB = curB; curB = x
        val p = prevPart; prevPart = curPart; curPart = p
        val s = prevState; prevState = curState; curState = s
        prevCount = curCount
        curCount = 0
    }

    /**
     * The recheck state carried over from the previous frame for a box at [l, t, r, b] of
     * body part [part], or [Protection2Recheck.STATE_NONE] when the box was not held.
     * Pure lookup, no allocation.
     */
    fun stateFor(part: Int, l: Float, t: Float, r: Float, b: Float): Int {
        for (i in 0 until prevCount) {
            if (prevPart[i] != part) continue
            if (DetectionMath.iou(prevL[i], prevT[i], prevR[i], prevB[i], l, t, r, b) >= MATCH_IOU) {
                return prevState[i]
            }
        }
        return Protection2Recheck.STATE_NONE
    }

    /**
     * Records this frame's outcome for a box: its recheck state for the next frame.
     * Only boxes that were held or resolved are recorded; confident masks and skips are not
     * tracked. No allocation.
     */
    fun record(part: Int, l: Float, t: Float, r: Float, b: Float, state: Int) {
        if (state == Protection2Recheck.STATE_NONE || curCount >= curState.size) return
        val i = curCount++
        curL[i] = l; curT[i] = t; curR[i] = r; curB[i] = b
        curPart[i] = part
        curState[i] = state
    }

    /** How many boxes are currently tracked (diagnostics/tests). */
    fun trackedCount(): Int = prevCount
}
