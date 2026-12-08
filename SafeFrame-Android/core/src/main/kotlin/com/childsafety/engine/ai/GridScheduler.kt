package com.childsafety.engine.ai

/**
 * 3.5.0: the screen as a grid of 2 columns x 4 rows. A region is one cell or one "big tile" (a
 * full-width band of two rows). Every region is resized to the model's 320x320 input by the
 * caller; this object only says where a region lies, in fractions of the screen (0..1).
 *
 * Region numbers (rows and columns are 0-based here, 1-based in the tickets):
 *  - cells 0..7: `col * 4 + row`, so 0..3 are column 1 rows 1-4 and 4..7 are column 2 rows 1-4;
 *  - big tiles 8, 9, 10: rows 1-2, rows 2-3, rows 3-4.
 *
 * Plain arithmetic on Ints and Floats: nothing here allocates.
 */
object GridRegions {
    const val COLS = 2
    const val ROWS = 4
    const val CELLS = COLS * ROWS
    const val BIG_FIRST = CELLS
    const val BIG_TILES = ROWS - 1
    const val COUNT = CELLS + BIG_TILES

    /** One bit per region. */
    const val ALL_MASK = (1 shl COUNT) - 1
    const val BIG_MASK = ALL_MASK and ((1 shl CELLS) - 1).inv()

    fun cell(col: Int, row: Int): Int = col * ROWS + row

    /** The big tile whose band starts at [firstRow] (0, 1 or 2). */
    fun big(firstRow: Int): Int = BIG_FIRST + firstRow

    fun isCell(region: Int): Boolean = region in 0 until CELLS
    fun isBig(region: Int): Boolean = region in BIG_FIRST until COUNT
    fun col(cell: Int): Int = cell / ROWS
    fun row(cell: Int): Int = cell % ROWS

    fun left(region: Int): Float = if (isBig(region)) 0f else col(region).toFloat() / COLS
    fun right(region: Int): Float = if (isBig(region)) 1f else (col(region) + 1).toFloat() / COLS
    fun top(region: Int): Float =
        (if (isBig(region)) region - BIG_FIRST else row(region)).toFloat() / ROWS
    fun bottom(region: Int): Float =
        (if (isBig(region)) region - BIG_FIRST + 2 else row(region) + 1).toFloat() / ROWS

    /** Direct (4-neighbourhood) neighbours of each cell, as a region bit mask. */
    private val NEIGHBOURS = IntArray(CELLS) { c ->
        val col = col(c)
        val row = row(c)
        var m = 0
        if (row > 0) m = m or (1 shl cell(col, row - 1))
        if (row < ROWS - 1) m = m or (1 shl cell(col, row + 1))
        if (col > 0) m = m or (1 shl cell(col - 1, row))
        if (col < COLS - 1) m = m or (1 shl cell(col + 1, row))
        m
    }

    fun neighbourMask(cell: Int): Int = NEIGHBOURS[cell]

    private val NAMES = Array(COUNT) { r ->
        if (isCell(r)) "c${col(r) + 1}r${row(r) + 1}" else "big${r - BIG_FIRST + 1}-${r - BIG_FIRST + 2}"
    }

    /** "c1r1" .. "c2r4", "big1-2" .. "big3-4": for logs and tests. */
    fun name(region: Int): String = NAMES[region]
}

/**
 * 3.5.0: decides, for every analysis slot, which [GridRegions] region the model runs on.
 *
 * Search mode: the fixed order c1r1..c1r4, c2r1..c2r4, big 1-2, big 2-3, big 3-4, repeated (11
 * slots a sweep).
 *
 * Tracking mode, entered by a cell result >= [HOT_SCORE] in search mode: that cell is hot (any
 * number of cells can be hot at once). Every [HOT_EVERY_SLOTS]th slot is a hot slot, in which the
 * hot cells take turns. The other slots work through background rounds: each round holds its share
 * of the hot cells' direct neighbours (each neighbour once every [NEIGHBOUR_EVERY_ROUNDS] rounds)
 * and its share of everything else, the big tiles included (each once every [OTHER_EVERY_ROUNDS]
 * rounds). The shares are spread over the rounds by rotating cursors, so no region starves. A hot
 * cell whose own results stay under [HOT_SCORE] for [COOL_DOWN_ROUNDS] visits in a row is dropped.
 * With no hot cell left the schedule stays in tracking mode and every slot is a background slot. A
 * big-tile hit during tracking does not change the mode (owner's decision, 2026-12-08).
 *
 * Big-tile mode, entered by a big-tile result >= [HOT_SCORE] in search mode: the three big tiles
 * run in turn, starting after the one that hit (owner's rule). Every [BIG_CELL_EVERY_SLOTS]th slot
 * is a cell slot instead, the cells in turn (3.5.0 ticket E), so a cell-only region waits at most
 * [GridRegions.CELLS] x [BIG_CELL_EVERY_SLOTS] slots instead of until the mode ends; each big tile
 * still runs once every [BIG_CELL_EVERY_SLOTS] slots. A cell result in big-tile mode keeps the mode.
 *
 * The score the caller reports ([onResult]) is the region's best candidate that the mask rules
 * would mask (class threshold with the 0.60 floor, size rule, skin filter, shape), weak ones waiting
 * for their temporal confirmation included: a raw model score that the filters drop does not make
 * a region hot (3.5.0 ticket E, measured with tools/eval/benign_eval.py --grid).
 *
 * [IDLE_TO_SEARCH_MS] without any result >= [HOT_SCORE] for any region is the only way out of
 * tracking or big-tile mode: back to search mode, which restarts at c1r1.
 *
 * Pure and deterministic: no thread, no coroutine, no wall time (the caller injects [clock]).
 * Neither [next] nor [onResult] allocates: all state is primitive fields and fixed arrays.
 * Not thread-safe; the caller drives it from one thread or under its own lock.
 */
class GridScheduler(private val clock: Clock) {

    /** Monotonic milliseconds. A fun interface (not `() -> Long`) so the time is never boxed. */
    fun interface Clock {
        fun nowMs(): Long
    }

    var mode: Int = MODE_SEARCH
        private set

    /** Bit mask of the hot cells (tracking mode only, else 0). */
    var hotMask: Int = 0
        private set

    /** Background rounds built since tracking began (for tests and diagnostics). */
    internal var roundsBuilt = 0
        private set

    private var searchCursor = 0
    private var bigCursor = 0
    private var bigSlot = 0
    private var bigCellCursor = 0
    private var hotCursor = 0
    private var slot = 0
    private var neighbourCursor = 0
    private var otherCursor = 0
    private var lastHitAt = 0L

    /** The current background round, consumed from [planPos] to [planLen]. */
    private val plan = IntArray(GridRegions.COUNT)
    private var planLen = 0
    private var planPos = 0
    private var round = 0

    /** Results under [HOT_SCORE] in a row, per hot cell. */
    private val missStreak = IntArray(GridRegions.CELLS)

    fun isHot(cell: Int): Boolean = GridRegions.isCell(cell) && (hotMask and (1 shl cell)) != 0

    /** The region to analyse in this slot. */
    fun next(): Int {
        if (mode != MODE_SEARCH && clock.nowMs() - lastHitAt >= IDLE_TO_SEARCH_MS) enterSearch()
        return when (mode) {
            MODE_BIG -> {
                val cellSlot = bigSlot == BIG_CELL_EVERY_SLOTS - 1
                bigSlot = (bigSlot + 1) % BIG_CELL_EVERY_SLOTS
                if (cellSlot) {
                    val c = bigCellCursor
                    bigCellCursor = (c + 1) % GridRegions.CELLS
                    c
                } else {
                    val r = GridRegions.BIG_FIRST + bigCursor
                    bigCursor = (bigCursor + 1) % GridRegions.BIG_TILES
                    r
                }
            }
            MODE_TRACK -> {
                val hotSlot = slot == 0 && hotMask != 0
                slot = (slot + 1) % HOT_EVERY_SLOTS
                if (hotSlot) nextHot() else nextBackground()
            }
            else -> {
                val r = searchCursor
                searchCursor = (searchCursor + 1) % GridRegions.COUNT
                r
            }
        }
    }

    /**
     * The best score in [region] among the candidates the mask rules would mask (0 when there is
     * none; see the class comment). A result for a region this scheduler did not hand out is still
     * taken; an unknown region number or a NaN score changes nothing.
     */
    fun onResult(region: Int, bestScore: Float) {
        if (region !in 0 until GridRegions.COUNT) return
        val hit = bestScore >= HOT_SCORE
        // Any hit anywhere keeps the current mode alive for another minute.
        if (hit) lastHitAt = clock.nowMs()
        if (GridRegions.isBig(region)) {
            if (hit && mode == MODE_SEARCH) enterBig(region)
            return
        }
        if (mode == MODE_BIG) return
        val bit = 1 shl region
        if (hit) {
            missStreak[region] = 0
            if (mode == MODE_SEARCH) {
                mode = MODE_TRACK
                planLen = 0
                planPos = 0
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
     * At most how many slots from now until [region] runs again, with the current mode and hot
     * cells held (0 for an unknown region). Search: one sweep. Big-tile mode: a big tile every
     * [BIG_CELL_EVERY_SLOTS] slots, a cell every [GridRegions.CELLS] x [BIG_CELL_EVERY_SLOTS].
     * Tracking: a hot cell once per turn of the hot cells; any other region once every
     * [NEIGHBOUR_EVERY_ROUNDS] or [OTHER_EVERY_ROUNDS] background rounds, so at most that many
     * rounds plus one of the longest round, each background slot followed by a hot slot while a
     * cell is hot. The detector sizes the region's temporal confirm window with it. No allocation.
     */
    fun revisitSlots(region: Int): Int {
        if (region !in 0 until GridRegions.COUNT) return 0
        return when (mode) {
            MODE_BIG ->
                if (GridRegions.isBig(region)) BIG_CELL_EVERY_SLOTS else GridRegions.CELLS * BIG_CELL_EVERY_SLOTS
            MODE_TRACK -> {
                val hot = Integer.bitCount(hotMask)
                if (isHot(region)) return hot * HOT_EVERY_SLOTS
                var neighbours = 0
                for (c in 0 until GridRegions.CELLS) {
                    if ((hotMask and (1 shl c)) != 0) neighbours = neighbours or GridRegions.neighbourMask(c)
                }
                neighbours = neighbours and hotMask.inv()
                val others = GridRegions.COUNT - hot - Integer.bitCount(neighbours)
                val longestRound = ceilDiv(Integer.bitCount(neighbours), NEIGHBOUR_EVERY_ROUNDS) +
                    ceilDiv(others, OTHER_EVERY_ROUNDS)
                val every = if ((neighbours and (1 shl region)) != 0) NEIGHBOUR_EVERY_ROUNDS else OTHER_EVERY_ROUNDS
                (every + 1) * longestRound * (if (hot > 0) HOT_EVERY_SLOTS else 1)
            }
            else -> GridRegions.COUNT
        }
    }

    /** Back to the initial state: search mode at c1r1. */
    fun reset() {
        enterSearch()
        lastHitAt = 0L
    }

    private fun enterSearch() {
        mode = MODE_SEARCH
        searchCursor = 0
        clearTracking()
    }

    private fun enterBig(region: Int) {
        mode = MODE_BIG
        bigCursor = (region - GridRegions.BIG_FIRST + 1) % GridRegions.BIG_TILES
        bigSlot = 0
        bigCellCursor = 0
        clearTracking()
    }

    private fun clearTracking() {
        hotMask = 0
        missStreak.fill(0)
        planLen = 0
        planPos = 0
        round = 0
        roundsBuilt = 0
        hotCursor = 0
        slot = 0
        neighbourCursor = 0
        otherCursor = 0
    }

    /** The next hot cell after the previous one, in region order. [hotMask] is not 0. */
    private fun nextHot(): Int {
        var c = hotCursor
        while ((hotMask and (1 shl c)) == 0) c = (c + 1) % GridRegions.CELLS
        hotCursor = (c + 1) % GridRegions.CELLS
        return c
    }

    private fun nextBackground(): Int {
        // The big tiles are never hot, so a round holds something at least every
        // OTHER_EVERY_ROUNDS rounds: this loop ends.
        while (planPos >= planLen) buildRound()
        return plan[planPos++]
    }

    private fun buildRound() {
        planLen = 0
        planPos = 0
        var neighbours = 0
        for (c in 0 until GridRegions.CELLS) {
            if ((hotMask and (1 shl c)) != 0) neighbours = neighbours or GridRegions.neighbourMask(c)
        }
        neighbours = neighbours and hotMask.inv()
        val others = GridRegions.ALL_MASK and hotMask.inv() and neighbours.inv()
        neighbourCursor = takeShare(neighbours, NEIGHBOUR_EVERY_ROUNDS, neighbourCursor)
        otherCursor = takeShare(others, OTHER_EVERY_ROUNDS, otherCursor)
        // Both periods divide this, so wrapping keeps the shares exact and never overflows.
        round = (round + 1) % (NEIGHBOUR_EVERY_ROUNDS * OTHER_EVERY_ROUNDS)
        roundsBuilt++
    }

    /**
     * Appends this round's share of the n members of [mask] to the plan, in region order starting
     * at [cursor] and wrapping. The shares of any [every] rounds in a row add up to exactly n, so
     * while the mask holds each member runs exactly once every [every] rounds: never less often,
     * and never more (a tier smaller than [every] skips some rounds). Returns the next cursor.
     */
    private fun takeShare(mask: Int, every: Int, cursor: Int): Int {
        val n = Integer.bitCount(mask)
        val k = round % every
        var take = (k + 1) * n / every - k * n / every
        var r = cursor
        while (take > 0) {
            if ((mask and (1 shl r)) != 0) {
                plan[planLen++] = r
                take--
            }
            r = (r + 1) % GridRegions.COUNT
        }
        return r
    }

    private fun ceilDiv(a: Int, b: Int): Int = (a + b - 1) / b

    companion object {
        const val MODE_SEARCH = 0
        const val MODE_TRACK = 1
        const val MODE_BIG = 2

        /**
         * A region result at or above this makes the region hot (the 3.2.0 mask floor). The result
         * is the post-filter score (see the class comment), so this is "the region holds a box the
         * mask rules would mask".
         */
        const val HOT_SCORE = 0.60f

        /**
         * While a cell is hot, one slot in this many is a hot slot (the hot cells take turns in
         * them); the rest serve the background rounds. Must be at least 2, or the neighbours and
         * the rest of the screen would never run.
         */
        const val HOT_EVERY_SLOTS = 2

        /** A direct neighbour of a hot cell runs once every this many background rounds. */
        const val NEIGHBOUR_EVERY_ROUNDS = 2

        /** Any other region (cells and big tiles) runs once every this many background rounds. */
        const val OTHER_EVERY_ROUNDS = 4

        /** A hot cell with this many results under [HOT_SCORE] in a row is no longer hot. */
        const val COOL_DOWN_ROUNDS = 10

        /**
         * 3.5.0 ticket E: in big-tile mode one slot in this many is a cell slot (the cells in turn),
         * the other slots alternate the big tiles. Bounds a cell-only region's wait to 8 x 4 = 32
         * slots (6.4 s at 5 FPS); each big tile still runs every 4th slot. At least 2.
         */
        const val BIG_CELL_EVERY_SLOTS = 4

        /** Without any result >= [HOT_SCORE] for this long, back to search mode at c1r1. */
        const val IDLE_TO_SEARCH_MS = 60_000L

        init {
            check(HOT_EVERY_SLOTS >= 2) { "HOT_EVERY_SLOTS must leave slots for the background" }
            check(BIG_CELL_EVERY_SLOTS >= 2) { "BIG_CELL_EVERY_SLOTS must leave slots for the big tiles" }
        }
    }
}
