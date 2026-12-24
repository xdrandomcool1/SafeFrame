package com.childsafety.engine.ai

/**
 * 3.5.4: multi-scale overlapping square grid (**11 true squares**: 3 big + 8 small):
 *
 * - **3 big squares** (`b1`, `b2`, `b3`, indices `0..2`): full short-side squares (`640x640` on a
 *   `640x1424` capture, ~39 % overlap) — catch large and medium objects with full context in the
 *   first 2 parallel slots (~60 ms).
 * - **8 small overlapping squares** (`s1..s8`, indices `3..10`): 2 columns x 4 rows in portrait
 *   (4 x 2 in landscape), each `60 %` of the short side (`384x384` on `640x1424`, 33 % horizontal
 *   overlap and ~10 % vertical overlap) — give 1.67x higher pixel resolution (2.78x pixels) so
 *   even 1/8- and 1/12-screen thumbnails on multi-image grids are detected reliably.
 *
 * Every one of the 11 regions is a true square (`w == h`), so one zero-padding `320x320` model
 * geometry serves all 11 regions on both parallel ONNX lanes with zero aspect distortion.
 *
 * Plain arithmetic on Ints and Floats: nothing here allocates.
 */
object GridRegions {
    const val BIG_COUNT = 3
    const val SMALL_COUNT = 8
    const val COUNT = BIG_COUNT + SMALL_COUNT

    /** One bit per region (bits 0..10). */
    const val ALL_MASK = (1 shl COUNT) - 1
    /** Bits 0..2: the 3 big full-width squares. */
    const val BIG_MASK = (1 shl BIG_COUNT) - 1
    /** Bits 3..10: the 8 small 2x4 overlapping squares. */
    const val SMALL_MASK = ALL_MASK and BIG_MASK.inv()

    fun isBig(region: Int): Boolean = region in 0 until BIG_COUNT

    /**
     * Pixel rectangle of square [region] (0..10) inside the analysed area [x], [y], [w] x [h],
     * written into [out] as `[left, top, right, bottom]`.
     */
    fun bounds(region: Int, x: Int, y: Int, w: Int, h: Int, out: IntArray) {
        val r = region.coerceIn(0, COUNT - 1)
        if (r < BIG_COUNT) {
            if (h >= w) {
                val side = maxOf(w, (h + BIG_COUNT - 1) / BIG_COUNT).coerceAtMost(h).coerceAtLeast(1)
                val top = when (r) {
                    0 -> y
                    1 -> y + (h - side) / 2
                    else -> y + h - side
                }
                out[0] = x
                out[1] = top
                out[2] = (x + w).coerceAtLeast(x + 1)
                out[3] = (top + side).coerceAtLeast(top + 1)
            } else {
                val side = maxOf(h, (w + BIG_COUNT - 1) / BIG_COUNT).coerceAtMost(w).coerceAtLeast(1)
                val left = when (r) {
                    0 -> x
                    1 -> x + (w - side) / 2
                    else -> x + w - side
                }
                out[0] = left
                out[1] = y
                out[2] = (left + side).coerceAtLeast(left + 1)
                out[3] = (y + h).coerceAtLeast(y + 1)
            }
            return
        }

        // Small overlapping squares (indices 3..10): 2 cols x 4 rows (portrait) or 4 x 2 (landscape).
        // 60 % of the short side gives 33 % overlap across the split axis so no centred thumbnail is cut.
        val s = r - BIG_COUNT
        if (h >= w) {
            val side = maxOf((w * 3 + 4) / 5, (h + 3) / 4).coerceAtMost(w).coerceAtMost(h).coerceAtLeast(1)
            val col = s and 1
            val row = s ushr 1
            val left = if (col == 0) x else x + w - side
            val top = y + (row * (h - side)) / 3
            out[0] = left
            out[1] = top
            out[2] = (left + side).coerceAtLeast(left + 1)
            out[3] = (top + side).coerceAtLeast(top + 1)
        } else {
            val side = maxOf((h * 3 + 4) / 5, (w + 3) / 4).coerceAtMost(h).coerceAtMost(w).coerceAtLeast(1)
            val col = s and 3
            val row = s ushr 2
            val left = x + (col * (w - side)) / 3
            val top = if (row == 0) y else y + h - side
            out[0] = left
            out[1] = top
            out[2] = (left + side).coerceAtLeast(left + 1)
            out[3] = (top + side).coerceAtLeast(top + 1)
        }
    }

    private val NAMES = arrayOf(
        "b1", "b2", "b3",
        "s1", "s2", "s3", "s4", "s5", "s6", "s7", "s8"
    )

    /** "b1".."b3" (big) or "s1".."s8" (small): for logs and tests. */
    fun name(region: Int): String = NAMES[region]
}

/**
 * 3.5.4: dual-lane parallel scheduler over the 11 [GridRegions] squares (3 big + 8 small).
 *
 * Every slot runs **two distinct squares in parallel** (`[nextPair]` on the two ONNX lanes):
 * - **Search mode (`MODE_SEARCH`):** cycles `b1+b2`, `b3+s1`, `s2+s3`, `s4+s5`, `s6+s7`, `s8+...`
 *   so all 3 big squares finish in 2 slots (~60 ms) and all 11 squares finish in 6 slots (~200 ms).
 * - **Tracking mode (`MODE_TRACK`),** entered by any square scoring >= [HOT_SCORE] after the mask
 *   rules: Lane 0 continuously cycles hot squares while Lane 1 continuously sweeps cool squares in
 *   parallel, so hot zones update at full FPS without ever starving the rest of the screen.
 * - [eligibleMask] lets static unchanged regions be skipped (when only 1 region moved, `out[1] = -1`
 *   so Lane 1 stays idle).
 * - A hot square with [COOL_DOWN_ROUNDS] results under [HOT_SCORE] in a row cools down;
 *   [IDLE_TO_SEARCH_MS] without any result >= [HOT_SCORE] anywhere returns to search mode at `b1`.
 *
 * Pure and deterministic: no thread, no coroutine, no wall time (the caller injects [clock]).
 * Neither [next], [nextPair] nor [onResult] allocates: all state is primitive fields and fixed arrays.
 */
class GridScheduler(private val clock: Clock) {

    /** Monotonic milliseconds. A fun interface (not `() -> Long`) so the time is never boxed. */
    fun interface Clock {
        fun nowMs(): Long
    }

    var mode: Int = MODE_SEARCH
        private set

    /** Bit mask of the hot squares (tracking mode only, else 0). */
    var hotMask: Int = 0
        private set

    private var searchCursor = 0
    private var hotCursor = 0
    private var coolCursor = 0
    private var slot = 0
    private var lastHitAt = 0L

    /** 4.3.5, skin-first order: squares already picked in this round, and whether it may not restart. */
    private var roundSeen = 0
    private var roundMustFinish = false

    /** Results under [HOT_SCORE] in a row, per square. */
    private val missStreak = IntArray(GridRegions.COUNT)

    fun isHot(region: Int): Boolean = region in 0 until GridRegions.COUNT && (hotMask and (1 shl region)) != 0

    /**
     * Picks up to 2 distinct regions to run in parallel in this slot and writes them into [out] as
     * `[r0, r1]` (`out[1] = -1` when only one region is eligible). [eligibleMask] is an 11-bit mask
     * of regions that need analysis; when 0 (forced still-screen rescan), all 11 are eligible.
     *
     * 4.3.5: with [priority] (one value per square, higher first) a sweep starts where the content
     * is: search mode pairs the best big square with the best small one, tracking mode sweeps the
     * cool squares in that order. Every square still runs once per round. Null = the fixed order.
     */
    fun nextPair(eligibleMask: Int = GridRegions.ALL_MASK, out: IntArray, priority: IntArray? = null) {
        if (mode != MODE_SEARCH && clock.nowMs() - lastHitAt >= IDLE_TO_SEARCH_MS) enterSearch()
        val eligible = (eligibleMask and GridRegions.ALL_MASK).let { if (it == 0) GridRegions.ALL_MASK else it }
        if (Integer.bitCount(eligible) == 1) {
            val only = Integer.numberOfTrailingZeros(eligible)
            advanceCursorsPast(only)
            roundSeen = roundSeen or (1 shl only)
            out[0] = only
            out[1] = -1
            return
        }
        if (mode == MODE_SEARCH && priority != null) {
            val r0 = nextByPriority(eligible, GridRegions.BIG_MASK, priority)
            out[0] = r0
            out[1] = nextByPriority(eligible and (1 shl r0).inv(), GridRegions.SMALL_MASK, priority)
            return
        }
        if (mode == MODE_SEARCH) {
            val r0 = nextFrom(eligible, isSearch = true)
            val r1 = nextFrom(eligible and (1 shl r0).inv(), isSearch = true)
            out[0] = r0
            out[1] = r1
            return
        }
        val hotEligible = hotMask and eligible
        val coolEligible = GridRegions.ALL_MASK and hotMask.inv() and eligible
        when {
            hotEligible != 0 && coolEligible != 0 -> {
                // Parallel dual-lane magic: Lane 0 tracks hot regions, Lane 1 sweeps cool regions.
                out[0] = nextHot(hotEligible)
                out[1] = if (priority != null) {
                    nextByPriority(coolEligible, GridRegions.BIG_MASK, priority)
                } else {
                    nextCool(coolEligible)
                }
            }
            hotEligible != 0 -> {
                val r0 = nextHot(hotEligible)
                val rem = hotEligible and (1 shl r0).inv()
                out[0] = r0
                out[1] = if (rem != 0) nextHot(rem) else -1
            }
            else -> {
                val r0 = nextCool(coolEligible)
                val rem = coolEligible and (1 shl r0).inv()
                out[0] = r0
                out[1] = if (rem != 0) nextCool(rem) else -1
            }
        }
    }

    /** Single-region convenience wrapper (tests / single-lane fallback). */
    fun next(eligibleMask: Int = GridRegions.ALL_MASK): Int {
        if (mode != MODE_SEARCH && clock.nowMs() - lastHitAt >= IDLE_TO_SEARCH_MS) enterSearch()
        val eligible = (eligibleMask and GridRegions.ALL_MASK).let { if (it == 0) GridRegions.ALL_MASK else it }
        if (mode == MODE_SEARCH) return nextFrom(eligible, isSearch = true)
        val hotEligible = hotMask and eligible
        val coolEligible = GridRegions.ALL_MASK and hotMask.inv() and eligible
        if (hotEligible == 0) return nextCool(coolEligible)
        if (coolEligible == 0) return nextHot(hotEligible)
        val hotSlot = slot == 0
        slot = (slot + 1) % HOT_EVERY_SLOTS
        return if (hotSlot) nextHot(hotEligible) else nextCool(coolEligible)
    }

    /**
     * 4.3.5: the screen changed, so the skin-first round starts again at the best square. A round
     * cut short is always followed by a complete one: on a constantly changing picture every
     * square is still reached.
     */
    fun contentChanged() {
        if (roundSeen == 0 || roundMustFinish) return
        roundSeen = 0
        roundMustFinish = true
    }

    /** The best square of [mask] not seen in this round, from [first] while it has any; marks it seen. */
    private fun nextByPriority(mask: Int, first: Int, priority: IntArray): Int {
        var due = mask and roundSeen.inv()
        if (due == 0) {
            roundSeen = 0
            roundMustFinish = false
            due = mask
        }
        val from = if ((due and first) != 0) due and first else due
        var best = -1
        for (r in 0 until GridRegions.COUNT) {
            if ((from and (1 shl r)) != 0 && (best < 0 || priority[r] > priority[best])) best = r
        }
        roundSeen = roundSeen or (1 shl best)
        return best
    }

    /**
     * The best score in [region] among the candidates the mask rules would mask (0 when there is
     * none). An unknown region number or a NaN score changes nothing.
     */
    fun onResult(region: Int, bestScore: Float) {
        if (region !in 0 until GridRegions.COUNT) return
        val hit = bestScore >= HOT_SCORE
        if (hit) lastHitAt = clock.nowMs()
        val bit = 1 shl region
        if (hit) {
            missStreak[region] = 0
            if (mode == MODE_SEARCH) {
                mode = MODE_TRACK
                slot = 0
            }
            hotMask = hotMask or bit
        } else if (mode == MODE_TRACK && (hotMask and bit) != 0) {
            if (++missStreak[region] >= COOL_DOWN_ROUNDS) {
                hotMask = hotMask and bit.inv()
                missStreak[region] = 0
            }
        }
    }

    /**
     * At most how many dual-lane slots from now until [region] runs again (with all regions
     * eligible and the current mode/hot set held; 0 for an unknown region). No allocation.
     */
    fun revisitSlots(region: Int): Int {
        if (region !in 0 until GridRegions.COUNT) return 0
        val searchSlots = (GridRegions.COUNT + 1) / 2
        if (mode == MODE_SEARCH) return searchSlots
        val hot = Integer.bitCount(hotMask)
        if (hot == 0 || hot == GridRegions.COUNT) return searchSlots
        val cool = GridRegions.COUNT - hot
        return if (isHot(region)) hot else cool
    }

    /** Back to the initial state: search mode at b1. */
    fun reset() {
        enterSearch()
        lastHitAt = 0L
    }

    private fun enterSearch() {
        mode = MODE_SEARCH
        searchCursor = 0
        hotMask = 0
        missStreak.fill(0)
        hotCursor = 0
        coolCursor = 0
        slot = 0
        roundSeen = 0
        roundMustFinish = false
    }

    private fun advanceCursorsPast(region: Int) {
        val next = (region + 1) % GridRegions.COUNT
        if (mode == MODE_SEARCH) {
            searchCursor = next
        } else if (isHot(region)) {
            hotCursor = next
        } else {
            coolCursor = next
        }
    }

    private fun nextFrom(mask: Int, isSearch: Boolean): Int {
        var r = if (isSearch) searchCursor else coolCursor
        while ((mask and (1 shl r)) == 0) r = (r + 1) % GridRegions.COUNT
        val nextCursor = (r + 1) % GridRegions.COUNT
        if (isSearch) searchCursor = nextCursor else coolCursor = nextCursor
        return r
    }

    private fun nextHot(mask: Int): Int {
        var r = hotCursor
        while ((mask and (1 shl r)) == 0) r = (r + 1) % GridRegions.COUNT
        hotCursor = (r + 1) % GridRegions.COUNT
        return r
    }

    private fun nextCool(mask: Int): Int {
        var r = coolCursor
        while ((mask and (1 shl r)) == 0) r = (r + 1) % GridRegions.COUNT
        coolCursor = (r + 1) % GridRegions.COUNT
        return r
    }

    companion object {
        const val MODE_SEARCH = 0
        const val MODE_TRACK = 1

        /** Post-filter score at or above this makes a square hot (matches MaskRules.MIN_MASK_SCORE). */
        const val HOT_SCORE = 0.45f

        /** Single-lane fallback alternation between hot and cool squares. */
        const val HOT_EVERY_SLOTS = 2

        /** A hot square with this many results under [HOT_SCORE] in a row cools down. */
        const val COOL_DOWN_ROUNDS = 10

        /** Without any result >= [HOT_SCORE] for this long, back to search mode at b1. */
        const val IDLE_TO_SEARCH_MS = 60_000L

        /**
         * 3.6.1: at most how many slots pass before a **hot** square that stays eligible runs
         * again, whatever happens to the other squares' heat meanwhile. Every slot in tracking
         * mode picks at least one hot square at the hot cursor and moves the cursor past it, so
         * the cursor sweeps over every square index within [GridRegions.COUNT] picks. A square
         * holding a weak box is always hot (a box the mask rules would mask scores at least
         * `MaskRules.MIN_MASK_SCORE` = [HOT_SCORE]), so this bounds its confirm revisit; the
         * current-mode bound ([revisitSlots]) can grow before the next visit (more squares turn
         * hot), which left weak boxes unconfirmed at slow scan frequencies.
         */
        const val MAX_HOT_REVISIT_SLOTS = GridRegions.COUNT

        init {
            check(HOT_EVERY_SLOTS >= 2) { "HOT_EVERY_SLOTS must leave slots for the other squares" }
        }
    }
}
