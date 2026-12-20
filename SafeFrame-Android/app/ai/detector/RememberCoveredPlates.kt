package com.childsafety.engine.ai

import android.graphics.RectF
import com.childsafety.engine.config.SteadyPlateTuning
import com.childsafety.engine.policy.SafetyCategory
import kotlin.math.abs

/**
 * Plate memory (2.6.0, wired in 2.18.3). The screen capture records our own black plates too, so
 * on the frame after a plate appears the model sees black where the content was, finds nothing,
 * and the plate used to come down after the grace windows (about 2 s), the content flashed
 * through, the model found it again, and so on — about 28 times a minute on a still screen.
 *
 * A masked box is remembered. When a later analysis does not find it again, it is still masked
 * as long as (1) the frame is black inside it — our plate is still on it, so the content under it
 * is unseen, not gone —, (2) no scene cut happened (most of the screen changed), (3) the model
 * last confirmed it less than the hold time ago ([HOLD_MAX_MS] by default, remote tuning
 * `holdMaxMs`), and (4, 2.18.3) the ring of content just outside its plate still looks the same
 * as when the hold began ([RingSampler]). (1) alone is nearly always true — our plate *is*
 * black — so (4) is what lets a swapped carousel image or a small scroll release the plate at
 * once; the ordinary detection then decides again. Boxes can follow the content on a scroll
 * ([shift]) together with the plates.
 *
 * All 4.0.1 behavior below is gated by [SteadyPlateTuning.steadyEnabled] (default OFF, local/test
 * only): when the flag is off, every path is bit-for-bit the legacy 8d0900d behavior — shifted
 * boxes expire strictly at [MOTION_HOLD_MS] and need a black plate, the video hold is
 * [VIDEO_HOLD_MS] (6 s) gated on videoOk, a scene cut clears every entry, a re-detection replaces
 * the remembered box, and the ring counts as changed at the mean-distance tolerance.
 *
 * 4.0.1 (steady flag ON; claimed owner's request 2026-12-20, not confirmed): a plate that was put
 * down stays there. The model can never look under
 * our own plate, so every release is a guess, and a wrong one shows the content until the model
 * finds it again. Releases therefore need better evidence than a timer:
 *  - a box that followed a *measured* scroll goes back to the ordinary still hold once the scroll
 *    has ended, instead of being dropped [MOTION_HOLD_MS] after the model last saw it;
 *  - the ring counts as changed only when at least [RING_CHANGE_SHARE] of it changed (a button or a
 *    progress bar on one side is not a new picture);
 *  - a plate whose textured surroundings survive a scene cut unchanged (keyboard, bottom sheet)
 *    survives it too;
 *  - a release that turns out wrong (the same spot is found again within [RELAPSE_MS]) doubles the
 *    next hold there, up to `holdMaxMs`, so the same spot never blinks at a steady rate;
 *  - a re-detection never shrinks or nudges a plate in place ([steadyBox]).
 *
 * Optional confirmation ([confirmFrames] = 2, off by default): a new box of a "covered" or torso
 * class under its threshold + [CONFIRM_MARGIN] is masked only when the next analysis finds it
 * again; bare classes are always masked at once.
 *
 * Pure, so the rules are unit-tested; the caller supplies the black-share and ring samplers.
 * After construction an analysis with nothing detected and nothing remembered allocates nothing.
 */
class PlateMemory {
    companion object {
        const val HOLD_MAX_MS = 30_000L
        /** Share of near-black pixels inside the box: allows the "SafeFrame" mark and debug label. */
        const val MIN_BLACK = 0.55f
        /** 3.5.6: only genuine same-object detections refresh an entry; overlapping neighbours stack. */
        const val MATCH_IOU = 0.50f
        const val MAX_ENTRIES = 48
        /** Share of change-detector blocks that changed, without a scroll, that counts as a new scene. */
        const val SCENE_CUT_SHARE = 0.60f

        /**
         * 3.6.2: a box moved with a measured scroll ([shift]) is held under its plate for at most
         * this long after the model last saw it, however the ring reads (the scroll changes it).
         */
        const val MOTION_HOLD_MS = 1_500L
        /**
         * 3.6.4 (owner's request 2026-12-17): video hold. When the ring just outside a held plate
         * keeps moving from one analysis to the next while nothing scrolls (a video playing
         * around the covered spot), the plate stays this long after the model last saw the box,
         * instead of coming down at the first ring change and flashing the video through.
         */
        const val VIDEO_HOLD_MS = 6_000L
        /** 4.0.1 (steady flag ON only): the longer video hold; [VIDEO_HOLD_MS] stays the legacy 6 s. */
        const val STEADY_VIDEO_HOLD_MS = 15_000L
        /** 4.0.1: no measured shift for this long = the scroll is over, the still hold applies again. */
        const val SCROLL_SETTLE_MS = 300L
        /**
         * 4.0.1: while scrolling, the capture shows our plate a frame or two behind its box. That
         * long a box is kept although it is not (yet) black under its new place.
         */
        const val PLATE_LAG_MS = 250L
        /**
         * 4.0.1: share of the comparable ring samples that must differ before the surroundings count
         * as changed. One whole side is 7 of 24 (29 %), so a change next to one side never counts.
         */
        const val RING_CHANGE_SHARE = 0.34f
        /** 4.0.1: a ring this uniform (max - min luma) proves nothing across a scene cut. */
        const val RING_MIN_TEXTURE = 24
        /** 4.0.1: the same spot found again this soon after a release: the release was wrong. */
        const val RELAPSE_MS = 5_000L
        /** 4.0.1: first hold against a changed ring after one wrong release; doubles per relapse. */
        const val RELAPSE_HOLD_MS = 4_000L
        const val RELAPSE_IOU = 0.30f
        const val MAX_STRIKES = 5
        private const val MAX_RELEASED = 16
        /** 4.0.1: [steadyBox] may cover at most this many times the newly detected box. */
        const val STEADY_MAX_GROWTH = 1.5f
        private const val STEADY_EPS = 0.004f
        /** Two ring readings further apart than this are not one continuous motion. */
        const val VIDEO_GAP_MS = 1_000L
        /**
         * 3.6.3: brief grace before a brand-new, unmoved plate has been seen black in VirtualDisplay
         * (WindowManager.addView + SurfaceFlinger take 1–3 vsyncs). Prevents evicting a newly placed
         * small plate before it renders, which otherwise caused a one-time flash when grace drained.
         */
        const val APPEAR_GRACE_MS = 220L
        /**
         * 3.6.3: normalized edge movement above which the plate holding a box counts as resized or
         * settled (big shield -> small plate, PlateSettle shrink, EMA step), so its ring baseline is
         * re-anchored instead of comparing two different screen edges and flashing the plate off.
         */
        const val RING_PLATE_EPS = 0.006f
        const val CONFIRM_MARGIN = 0.25f
        const val PENDING_MAX_MS = 1_500L
        /** Luma samples in a ring signature (see [RingSampler]). */
        const val RING_SAMPLES = 24
        /** Fewer comparable ring samples than this: the ring decides nothing, the hold stays. */
        const val MIN_RING_SAMPLES = 6
        /** Default mean luma difference (0..255) over which the ring counts as changed. */
        const val RING_TOLERANCE = 14

        private const val RING_VERIFIED_STILL = 0
        private const val RING_INCONCLUSIVE = 1
        private const val RING_CHANGED = 2
        /** 3.6.4: changed against the baseline and still moving frame to frame (a playing video). */
        private const val RING_MOVING = 3

        /** Classes whose new boxes may wait for a second look (covered parts, male chest, belly). */
        fun confirmable(cls: Int): Boolean = cls == 0 || cls == 15 || cls == 16 || cls == 17 || cls == 5 || cls == 13

        /**
         * Mean absolute difference over the samples both signatures have (>= 0), or -1 when fewer
         * than [MIN_RING_SAMPLES] are comparable. Pure.
         */
        fun ringDistance(a: IntArray, b: IntArray): Float {
            var sum = 0
            var n = 0
            for (i in 0 until minOf(a.size, b.size)) {
                if (a[i] < 0 || b[i] < 0) continue
                sum += kotlin.math.abs(a[i] - b[i])
                n++
            }
            return if (n < MIN_RING_SAMPLES) -1f else sum.toFloat() / n
        }

        /** 4.0.1: share of the comparable samples that differ by more than [tolerance]; -1 if too few. */
        fun ringChangedShare(a: IntArray, b: IntArray, tolerance: Int): Float {
            var changed = 0
            var n = 0
            for (i in 0 until minOf(a.size, b.size)) {
                if (a[i] < 0 || b[i] < 0) continue
                if (kotlin.math.abs(a[i] - b[i]) > tolerance) changed++
                n++
            }
            return if (n < MIN_RING_SAMPLES) -1f else changed.toFloat() / n
        }

        /** 4.0.1: whether a ring has enough structure to be recognised again after a scene cut. */
        fun ringTextured(a: IntArray): Boolean {
            var lo = Int.MAX_VALUE
            var hi = Int.MIN_VALUE
            var n = 0
            for (v in a) {
                if (v < 0) continue
                if (v < lo) lo = v
                if (v > hi) hi = v
                n++
            }
            return n >= RING_SAMPLES / 2 && hi - lo >= RING_MIN_TEXTURE
        }

        /** 4.0.1: [base] doubled once per wrong release, never over [capMs]. */
        fun grownHold(base: Long, strikes: Int, capMs: Long): Long =
            minOf(base shl strikes.coerceIn(0, MAX_STRIKES), capMs)

        /**
         * 4.0.1: where a plate that covers [old] belongs after the model reports [new] for the same
         * object. Inside the old box: it does not move. Sticking out: both are covered, as long as
         * that is at most [STEADY_MAX_GROWTH] times the new box; otherwise the object has moved on
         * and the new box is taken as it is. Never uncovers a part of [new].
         */
        fun steadyBox(old: RectF, new: RectF): RectF {
            if (new.left >= old.left - STEADY_EPS && new.top >= old.top - STEADY_EPS &&
                new.right <= old.right + STEADY_EPS && new.bottom <= old.bottom + STEADY_EPS
            ) return old
            val l = minOf(old.left, new.left)
            val t = minOf(old.top, new.top)
            val r = maxOf(old.right, new.right)
            val b = maxOf(old.bottom, new.bottom)
            val newArea = (new.right - new.left) * (new.bottom - new.top)
            return if ((r - l) * (b - t) <= STEADY_MAX_GROWTH * newArea) rect(l, t, r, b) else new
        }
    }

    /**
     * Fills [out] ([RING_SAMPLES] values) with the luma of the content just outside the plate that
     * covers [box] (frame-normalized), -1 for a sample that cannot be used (off the frame, or
     * black: another plate, a black bar). Returns false when there is no plate over the box.
     */
    fun interface RingSampler {
        fun sample(box: RectF, out: IntArray): Boolean
    }

    /**
     * 3.6.3: writes the frame-normalized `[l, t, r, b]` of the plate currently covering [box] into
     * [out] (at least 4 floats), or returns false when none covers it. Lets [PlateMemory] tell
     * apart our own plate shrinking/settling from the underlying content changing.
     */
    fun interface PlateLookup {
        fun rectOf(box: RectF, out: FloatArray): Boolean
    }

    private class Entry(var obj: DetectedObject, var confirmedAt: Long) {
        val ring = IntArray(RING_SAMPLES)
        /** The ring signature was taken (the first analysis that held the box under its plate). */
        var ringValid = false
        /** 3.6.3: the overlay plate's normalized bounds when [ring] was captured. */
        var hasRingPlate = false
        var ringPlateL = 0f
        var ringPlateT = 0f
        var ringPlateR = 0f
        var ringPlateB = 0f
        /** 3.6.3: true once our black plate was actually observed over this box in capture. */
        var seenBlack = false
        /** 3.6.2: moved with a scroll since the model last saw it ([MOTION_HOLD_MS] applies). */
        var shifted = false
        /** 4.0.1: moved, but how far is not known (continuous video, lost scroll): short hold only. */
        var unsure = false
        /** 4.0.1: moved by a measured scroll since the last merge; merge stamps [shiftedAt]. */
        var justShifted = false
        var shiftedAt = 0L
        /** 4.0.1: how often the plate here was released wrongly (see [RELAPSE_MS]). */
        var strikes = 0
        /** 3.6.4: the previous ring reading (frame-to-frame motion, see [VIDEO_HOLD_MS]). */
        val prevRing = IntArray(RING_SAMPLES)
        var prevRingValid = false
        var prevRingAt = 0L

        fun resetMotion() {
            prevRingValid = false
        }

        fun loseTrack() {
            shifted = true
            unsure = true
            ringValid = false
            hasRingPlate = false
            resetMotion()
        }
    }

    /** 4.0.1: a spot whose plate was released; the primitives are reused, nothing is allocated. */
    private class Released {
        var used = false
        var at = 0L
        var strikes = 0
        var l = 0f
        var t = 0f
        var r = 0f
        var b = 0f
    }

    private val released = Array(MAX_RELEASED) { Released() }

    private val entries = ArrayList<Entry>(MAX_ENTRIES)
    private val pending = ArrayList<Entry>(MAX_ENTRIES)
    private val matched = BooleanArray(MAX_ENTRIES)
    private val ringNow = IntArray(RING_SAMPLES)
    private val curPlate = FloatArray(4)
    private val probe = RectF()

    val size: Int get() = entries.size

    @Synchronized
    fun clear() {
        entries.clear()
        pending.clear()
        forgetReleased()
    }

    private fun forgetReleased() {
        for (s in released) s.used = false
    }

    /** Our plate leaves [e]'s spot on a guess; if the model finds it there again, it was wrong. */
    private fun rememberRelease(e: Entry, now: Long) {
        var slot = released[0]
        for (s in released) {
            if (!s.used) { slot = s; break }
            if (s.at < slot.at) slot = s
        }
        val b = e.obj.boundingBox
        slot.used = true
        slot.at = now
        slot.strikes = e.strikes
        slot.l = b.left; slot.t = b.top; slot.r = b.right; slot.b = b.bottom
    }

    /** Strikes for a new box at [box]: one more than the plate released there a moment ago had. */
    private fun strikesFor(box: RectF, now: Long): Int {
        for (s in released) {
            if (!s.used) continue
            if (now - s.at > RELAPSE_MS) { s.used = false; continue }
            if (DetectionMath.iou(s.l, s.t, s.r, s.b, box.left, box.top, box.right, box.bottom) >= RELAPSE_IOU) {
                s.used = false
                return (s.strikes + 1).coerceAtMost(MAX_STRIKES)
            }
        }
        return 0
    }

    /**
     * 3.6.3: drops stored ring baselines without changing [Entry.confirmedAt]. Called when an
     * expired/superseded plate lifts off the screen so surviving small plates cleanly re-anchor
     * their rings instead of mistaking the lifted neighbor plate for changed content.
     */
    @Synchronized
    fun invalidateRings() {
        for (e in entries) {
            e.ringValid = false
            e.hasRingPlate = false
            e.resetMotion()
        }
    }

    /**
     * 3.6.2: the content under the plates changed as part of continuous motion (a busy video: a
     * scene cut on frame after frame). Instead of being forgotten, every box is held like a
     * scrolled one: while its plate is black over it, at most [MOTION_HOLD_MS] after the model
     * last saw it (the ring cannot prove anything while everything moves).
     */
    @Synchronized
    fun markMoved() {
        for (e in entries) e.loseTrack()
        for (e in pending) e.loseTrack()
    }

    /**
     * 4.0.1: a screen-wide change in the middle of a scroll that could not be measured. Boxes that
     * were following the scroll no longer know where they are, so they fall back to the short
     * [MOTION_HOLD_MS]; a box that never moved is still judged by its own ring.
     */
    @Synchronized
    fun scrollLost() {
        for (e in entries) if (e.shifted) e.loseTrack()
        for (e in pending) if (e.shifted) e.loseTrack()
    }

    /** The content moved by [dy] (share of the frame height, positive = down). */
    @Synchronized
    fun shift(dy: Float, steadyTuning: SteadyPlateTuning = SteadyPlateTuning.current) {
        if (dy == 0f || (entries.isEmpty() && pending.isEmpty())) return
        val steadyOn = steadyTuning.steadyEnabled
        // No arrayOf(entries, pending) on every measured scroll: this runs on the capture lane.
        var listIndex = 0
        while (listIndex < 2) {
            val list = if (listIndex == 0) entries else pending
            val it = list.iterator()
            while (it.hasNext()) {
                val e = it.next()
                val b = e.obj.boundingBox
                val moved = rect(b.left, b.top + dy, b.right, b.bottom + dy)
                if (moved.bottom <= 0f || moved.top >= 1f) { it.remove(); continue }
                e.obj = e.obj.copy(boundingBox = moved)
                e.ringValid = false
                e.hasRingPlate = false
                e.shifted = true
                if (steadyOn) e.justShifted = true
                e.resetMotion()
            }
            listIndex++
        }
        if (steadyOn) for (s in released) if (s.used) { s.t += dy; s.b += dy }
    }

    /**
     * After one analysis: [detected] is what the model masked on this frame. Returns what to mask:
     * the confirmed new detections plus the remembered boxes that still qualify (see class doc).
     * [blackShare] answers the share of black samples inside a frame-normalized box; [ring] (null
     * = no ring rule, as in 2.6.0) samples the content around the box's plate. [videoOk] (3.6.4)
     * says this frame can be a video playing in place: no scroll was measured, the change is not
     * screen-wide and no scene cut happened. Only then may a ring that keeps moving hold its
     * plate for [VIDEO_HOLD_MS] (legacy) or [STEADY_VIDEO_HOLD_MS] (steady flag ON); on any other
     * frame a changed ring releases it as before. [steadyTuning] is local/test-only: the default
     * reads [SteadyPlateTuning.current] (OFF in production = legacy 8d0900d behavior); tests inject
     * it explicitly.
     */
    @Synchronized
    fun merge(
        detected: List<DetectedObject>,
        now: Long,
        sceneCut: Boolean,
        confirmFrames: Int = 1,
        holdMaxMs: Long = HOLD_MAX_MS,
        ringTolerance: Int = RING_TOLERANCE,
        ring: RingSampler? = null,
        plateLookup: PlateLookup? = null,
        videoOk: Boolean = false,
        steadyTuning: SteadyPlateTuning = SteadyPlateTuning.current,
        blackShare: (RectF) -> Float
    ): List<DetectedObject> {
        val steadyOn = steadyTuning.steadyEnabled
        if (sceneCut) {
            if (steadyOn) {
                // 4.0.1 (steady ON): what is provably the same spot in the new scene stays under its plate.
                var c = entries.size - 1
                while (c >= 0) {
                    if (!survivesCut(entries[c], ring, plateLookup, ringTolerance, blackShare)) entries.removeAt(c)
                    c--
                }
                pending.clear()
                forgetReleased()
            } else {
                // Legacy (8d0900d, steady OFF): a scene cut forgets every remembered box.
                entries.clear()
                pending.clear()
            }
        }
        // The common case on a clean screen: nothing to remember, nothing to hold.
        if (detected.isEmpty() && entries.isEmpty() && pending.isEmpty()) return detected

        java.util.Arrays.fill(matched, false)
        val out = ArrayList<DetectedObject>(detected.size + entries.size)

        for (d in detected) {
            val i = best(entries, d.boundingBox)
            if (i >= 0) {
                matched[i] = true
                // 4.0.1 (steady ON): in place the plate only grows ([steadyBox]); after a scroll the
                // fresh box is the better position. OFF: legacy — the fresh detection replaces it.
                val kept = if (steadyOn && !entries[i].shifted) steady(entries[i].obj, d) else d
                entries[i].obj = kept
                entries[i].confirmedAt = now
                // Seen by the model, so not (yet) under a plate: the ring is taken again on the
                // first analysis that has to hold it.
                entries[i].ringValid = false
                entries[i].hasRingPlate = false
                entries[i].seenBlack = false
                entries[i].shifted = false
                entries[i].unsure = false
                entries[i].justShifted = false
                entries[i].resetMotion()
                out.add(kept)
                continue
            }
            if (confirmFrames >= 2 && needsConfirmation(d)) {
                val p = best(pending, d.boundingBox)
                if (p < 0 || now - pending[p].confirmedAt > PENDING_MAX_MS) {
                    if (p >= 0) pending.removeAt(p)
                    if (pending.size < MAX_ENTRIES) pending.add(Entry(d, now))
                    continue
                }
                pending.removeAt(p)
            }
            out.add(d)
            if (entries.size < MAX_ENTRIES) {
                entries.add(Entry(d, now).also { if (steadyOn) it.strikes = strikesFor(d.boundingBox, now) })
                matched[entries.size - 1] = true
            }
        }
        var p = pending.size - 1
        while (p >= 0) {
            if (now - pending[p].confirmedAt > PENDING_MAX_MS) pending.removeAt(p)
            p--
        }

        // Unmatched remembered boxes: still masked while our plate visibly covers them and
        // the content around the plate has not changed. When the ring around the plate is
        // actively readable and unchanged, refresh confirmedAt so a still screen never drops
        // its plate after holdMaxMs; when the ring is absent or unreadable, holdMaxMs still caps it.
        var k = entries.size - 1
        while (k >= 0) {
            val e = entries[k]
            if (!matched[k]) {
                if (steadyOn && e.justShifted) {
                    e.justShifted = false
                    e.shiftedAt = now
                }
                // 4.0.1 (steady ON): the measured scroll is over: an ordinary box at its new place
                // again, with a fresh ring baseline.
                if (steadyOn && e.shifted && !e.unsure && now - e.shiftedAt >= SCROLL_SETTLE_MS) e.shifted = false
                if (e.shifted) {
                    if (steadyOn) {
                        // 4.0.1: moved boxes ignore the changing ring around the plate and never
                        // extend confirmedAt. Where the box is not known for sure the hold is short;
                        // after a measured scroll it is holdMaxMs, with a short plate-lag grace.
                        val limit = if (e.unsure) grownHold(MOTION_HOLD_MS, e.strikes, holdMaxMs) else holdMaxMs
                        val black = blackShare(shrink(e.obj.boundingBox)) >= MIN_BLACK
                        if (black) e.seenBlack = true
                        val plateLags = !e.unsure && now - e.shiftedAt < PLATE_LAG_MS
                        if (now - e.confirmedAt < limit && (black || plateLags)) {
                            out.add(e.obj)
                        } else {
                            if (black) rememberRelease(e, now)
                            entries.removeAt(k)
                        }
                    } else {
                        // Legacy (8d0900d, steady OFF): strict MOTION_HOLD_MS, black plate required,
                        // no plate-lag grace, no return to the still hold.
                        if (now - e.confirmedAt < MOTION_HOLD_MS && blackShare(shrink(e.obj.boundingBox)) >= MIN_BLACK) {
                            e.seenBlack = true
                            out.add(e.obj)
                        } else {
                            entries.removeAt(k)
                        }
                    }
                } else {
                    val blackOk = blackShare(shrink(e.obj.boundingBox)) >= MIN_BLACK
                    if (blackOk) {
                        e.seenBlack = true
                        val ringState = checkRing(e, ring, plateLookup, ringTolerance, now, videoOk, steadyOn)
                        if (ringState == RING_VERIFIED_STILL) {
                            e.confirmedAt = now
                            out.add(e.obj)
                        } else if (ringState == RING_INCONCLUSIVE && now - e.confirmedAt < holdMaxMs) {
                            out.add(e.obj)
                        } else if (steadyOn && ringState == RING_MOVING &&
                            now - e.confirmedAt < grownHold(STEADY_VIDEO_HOLD_MS, e.strikes, holdMaxMs)
                        ) {
                            // 4.0.1 (steady ON): 15 s video hold, doubled per wrong release, capped by
                            // holdMaxMs; never extends confirmedAt.
                            out.add(e.obj)
                        } else if (!steadyOn && ringState == RING_MOVING &&
                            now - e.confirmedAt < minOf(VIDEO_HOLD_MS, holdMaxMs)
                        ) {
                            // Legacy (8d0900d, steady OFF): 3.6.4 video hold, 6 s, videoOk-gated.
                            out.add(e.obj)
                        } else if (steadyOn && ringState == RING_CHANGED && e.strikes > 0 &&
                            now - e.confirmedAt < grownHold(RELAPSE_HOLD_MS, e.strikes - 1, holdMaxMs)
                        ) {
                            // 4.0.1 (steady ON): letting go here was wrong a moment ago; not at once again.
                            out.add(e.obj)
                        } else {
                            if (steadyOn) rememberRelease(e, now)
                            entries.removeAt(k)
                        }
                    } else if (!e.seenBlack && now - e.confirmedAt in 1 until APPEAR_GRACE_MS) {
                        out.add(e.obj)
                    } else {
                        entries.removeAt(k)
                    }
                }
            }
            k--
        }
        return out
    }

    /** [d] at the steady position of [old]; no copy when nothing would change. */
    private fun steady(old: DetectedObject, d: DetectedObject): DetectedObject {
        val box = steadyBox(old.boundingBox, d.boundingBox)
        if (box === d.boundingBox) return d
        if (box === old.boundingBox && old.confidence >= d.confidence) return old
        return d.copy(boundingBox = box)
    }

    /**
     * 4.0.1: whether [e] is the same covered spot after a scene cut: our plate is still over it, has
     * not moved, and the ring around it has enough structure to be recognised and is unchanged.
     */
    private fun survivesCut(
        e: Entry, ring: RingSampler?, plateLookup: PlateLookup?, tolerance: Int, blackShare: (RectF) -> Float
    ): Boolean {
        if (ring == null || !e.ringValid || e.shifted || !ringTextured(e.ring)) return false
        if (blackShare(shrink(e.obj.boundingBox)) < MIN_BLACK) return false
        if (plateLookup != null && e.hasRingPlate &&
            (!plateLookup.rectOf(e.obj.boundingBox, curPlate) || plateResizedOrMoved(e, curPlate))
        ) return false
        if (!ring.sample(e.obj.boundingBox, ringNow)) return false
        return ringDistance(e.ring, ringNow) in 0f..tolerance.toFloat() &&
            ringChangedShare(e.ring, ringNow, tolerance) in 0f..RING_CHANGE_SHARE
    }

    /**
     * Checks the ring around [e]'s plate:
     * - [RING_VERIFIED_STILL]: the ring was sampled and matches the stored signature within [tolerance]
     *   (direct proof the surrounding content has not moved).
     * - [RING_INCONCLUSIVE]: no ring sampler, first capture, plate resized/settled, no plate, only a
     *   small part of the ring changed (4.0.1), or too few readable samples (fall back to the black check bounded by `holdMaxMs`).
     * - [RING_MOVING] (3.6.4, only when [videoOk]): changed against the baseline, but also against
     *   the previous reading, so it is still moving (or this is the first reading after a long gap):
     *   a video playing in place -> hold up to [VIDEO_HOLD_MS]. A ring that changed and then stopped
     *   in a new state (carousel swap, page change) is [RING_CHANGED] one analysis later.
     * - [RING_CHANGED]: surrounding content changed -> release the plate at once.
     */
    private fun checkRing(
        e: Entry,
        ring: RingSampler?,
        plateLookup: PlateLookup?,
        tolerance: Int,
        now: Long,
        videoOk: Boolean,
        steadyOn: Boolean
    ): Int {
        if (ring == null) return RING_INCONCLUSIVE
        val hasCurPlate = plateLookup != null && plateLookup.rectOf(e.obj.boundingBox, curPlate)
        if (!e.ringValid) {
            e.ringValid = ring.sample(e.obj.boundingBox, e.ring)
            if (e.ringValid && hasCurPlate) {
                saveRingPlate(e, curPlate)
            } else {
                e.hasRingPlate = false
            }
            rememberReading(e, e.ring, now, e.ringValid)
            return RING_INCONCLUSIVE
        }
        if (hasCurPlate && e.hasRingPlate && plateResizedOrMoved(e, curPlate)) {
            // Our own overlay plate resized or settled (e.g. big shield -> small plate, PlateSettle,
            // or EMA step): re-anchor the ring baseline to the new plate border instead of comparing
            // two different screen edges and flashing the plate off.
            e.ringValid = ring.sample(e.obj.boundingBox, e.ring)
            if (e.ringValid) saveRingPlate(e, curPlate) else e.hasRingPlate = false
            rememberReading(e, e.ring, now, e.ringValid)
            return RING_INCONCLUSIVE
        }
        if (!ring.sample(e.obj.boundingBox, ringNow)) return RING_INCONCLUSIVE
        val d = ringDistance(e.ring, ringNow)
        // 3.6.4: frame-to-frame motion of the ring (against the previous reading, not the baseline).
        val step = if (e.prevRingValid && now - e.prevRingAt <= VIDEO_GAP_MS) ringDistance(e.prevRing, ringNow) else -1f
        val state = when {
            d < 0f -> RING_INCONCLUSIVE
            d <= tolerance -> RING_VERIFIED_STILL
            // 4.0.1 (steady ON): most of the ring is untouched, so the covered picture is the same
            // one. Once the changed part stands still it becomes part of the baseline.
            steadyOn && ringChangedShare(e.ring, ringNow, tolerance) < RING_CHANGE_SHARE -> {
                if (step in 0f..tolerance.toFloat()) System.arraycopy(ringNow, 0, e.ring, 0, RING_SAMPLES)
                RING_INCONCLUSIVE
            }
            !videoOk -> RING_CHANGED
            // Still moving, or the first reading after a gap: one more look decides.
            step > tolerance || step < 0f -> RING_MOVING
            // Changed and then stopped in a new state: the content was replaced, not playing.
            else -> RING_CHANGED
        }
        rememberReading(e, ringNow, now, true)
        return state
    }

    private fun rememberReading(e: Entry, reading: IntArray, now: Long, valid: Boolean) {
        if (!valid) { e.prevRingValid = false; return }
        System.arraycopy(reading, 0, e.prevRing, 0, RING_SAMPLES)
        e.prevRingValid = true
        e.prevRingAt = now
    }

    private fun saveRingPlate(e: Entry, rect: FloatArray) {
        e.hasRingPlate = true
        e.ringPlateL = rect[0]
        e.ringPlateT = rect[1]
        e.ringPlateR = rect[2]
        e.ringPlateB = rect[3]
    }

    private fun plateResizedOrMoved(e: Entry, rect: FloatArray): Boolean =
        abs(rect[0] - e.ringPlateL) > RING_PLATE_EPS ||
            abs(rect[1] - e.ringPlateT) > RING_PLATE_EPS ||
            abs(rect[2] - e.ringPlateR) > RING_PLATE_EPS ||
            abs(rect[3] - e.ringPlateB) > RING_PLATE_EPS

    private fun needsConfirmation(d: DetectedObject): Boolean {
        if (!confirmable(d.classId)) return false
        val needed = if (d.threshold >= 0f) d.threshold else 0f
        return d.confidence < needed + CONFIRM_MARGIN
    }

    private fun best(list: List<Entry>, box: RectF): Int {
        var bi = -1
        var bv = MATCH_IOU
        for (i in list.indices) {
            val b = list[i].obj.boundingBox
            val v = DetectionMath.iou(b.left, b.top, b.right, b.bottom, box.left, box.top, box.right, box.bottom)
            if (v > bv) { bv = v; bi = i }
        }
        return bi
    }

    /** The plate is larger than the box; 15% in from every side is surely under it. */
    private fun shrink(b: RectF): RectF {
        val dx = (b.right - b.left) * 0.15f
        val dy = (b.bottom - b.top) * 0.15f
        probe.left = b.left + dx; probe.top = b.top + dy; probe.right = b.right - dx; probe.bottom = b.bottom - dy
        return probe
    }
}

/** RectF through its public fields (works on the JVM test stubs too, where the constructor is a no-op). */
internal fun rect(l: Float, t: Float, r: Float, b: Float): RectF =
    RectF().also { it.left = l; it.top = t; it.right = r; it.bottom = b }

/**
 * Vertical scroll between two frames (2.6.0), from a row profile: the mean luma of a few samples
 * per row. Black samples (luma <= [BLACK_LUMA]: our plates, letterbox bars) are left out, so a
 * plate standing still while the content moves under it does not pull the estimate to zero.
 * The shift with the lowest mean absolute difference wins if it is clearly better than no shift
 * and clearly better than any other candidate (repeating lists stay ambiguous: no shift).
 *
 * Pure and allocation-free after construction: runs on every captured frame while plates are up.
 */
class ScrollEstimator(val rows: Int, val maxShift: Int = rows / 4) {
    companion object {
        const val BLACK_LUMA = 6
        /** Profile entry of a row whose samples were all black. */
        const val EMPTY = -1
        const val MIN_TEXTURE = 3f
        const val MIN_MOTION = 1.5f
        const val BEST_RATIO = 0.5f
        const val UNIQUE_RATIO = 1.25f
    }

    private var prev = IntArray(rows)
    private var cur = IntArray(rows)
    private var hasPrev = false
    private val cost = FloatArray(2 * maxShift + 1)

    /** Row profile of the frame being estimated; fill it, then call [estimate]. */
    val profile: IntArray get() = cur

    /**
     * 3.6.2: the last [estimate] result refined to a fraction of a row (parabola through the cost
     * around the best shift); 0 when [estimate] returned 0.
     */
    var lastFine: Float = 0f
        private set

    fun reset() { hasPrev = false }

    /**
     * Compares [profile] with the previous one; returns the content shift in rows (positive = the
     * content moved up, i.e. scrolled down) or 0 when there is no reliable shift.
     */
    fun estimate(): Int {
        lastFine = 0f
        val result = if (hasPrev) bestShift() else 0
        if (result != 0) lastFine = refine(result)
        val t = prev; prev = cur; cur = t
        hasPrev = true
        return result
    }

    private fun bestShift(): Int {
        if (texture(cur) < MIN_TEXTURE) return 0
        var bestS = 0
        var bestC = Float.MAX_VALUE
        for (s in -maxShift..maxShift) {
            val c = sad(s)
            cost[s + maxShift] = c
            if (c < bestC) { bestC = c; bestS = s }
        }
        val zero = cost[maxShift]
        if (bestS == 0 || zero < MIN_MOTION || bestC > BEST_RATIO * zero) return 0
        // Ambiguity: another clear minimum away from the best (periodic content).
        var second = Float.MAX_VALUE
        for (s in -maxShift..maxShift) {
            if (abs(s - bestS) <= 2) continue
            val c = cost[s + maxShift]
            if (c < second) second = c
        }
        if (second <= UNIQUE_RATIO * bestC) return 0
        return bestS
    }

    /** Sub-row position of the cost minimum at [best] (still inside best +- 0.5). */
    private fun refine(best: Int): Float {
        val i = best + maxShift
        if (i <= 0 || i >= cost.size - 1) return best.toFloat()
        val a = cost[i - 1]
        val b = cost[i]
        val c = cost[i + 1]
        if (a == Float.MAX_VALUE || c == Float.MAX_VALUE) return best.toFloat()
        val den = a - 2f * b + c
        if (den <= 1e-6f) return best.toFloat()
        return best + (0.5f * (a - c) / den).coerceIn(-0.5f, 0.5f)
    }

    /** Mean |cur[y] - prev[y + s]| over rows where both are present; MAX when too few overlap. */
    private fun sad(s: Int): Float {
        var sum = 0L
        var n = 0
        val y0 = maxOf(0, -s)
        val y1 = minOf(rows, rows - s)
        for (y in y0 until y1) {
            val a = cur[y]
            val b = prev[y + s]
            if (a == EMPTY || b == EMPTY) continue
            sum += abs(a - b)
            n++
        }
        return if (n < rows / 3) Float.MAX_VALUE else sum.toFloat() / n
    }

    private fun texture(p: IntArray): Float {
        var n = 0
        var sum = 0L
        for (v in p) if (v != EMPTY) { sum += v; n++ }
        if (n < rows / 3) return 0f
        val mean = sum.toFloat() / n
        var dev = 0f
        for (v in p) if (v != EMPTY) dev += abs(v - mean)
        return dev / n
    }
}
