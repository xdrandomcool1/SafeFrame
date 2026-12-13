package com.childsafety.engine.ai

import kotlin.math.min

/**
 * Shape-following mask outline (2.10.0, competition). A mask used to be the detection box drawn as
 * a black rectangle; this object turns the analysed pixels inside that box into a closed polygon
 * that follows the skin, which the overlay fills instead. Nothing here draws: it only computes
 * geometry, from the same buffer and the same clamped box the detector already measures.
 *
 * **Algorithm: a cell grid plus marching squares over the largest connected region.** The box is
 * rasterized into a [cells] x [cells] grid of skin cells ([SkinTone.isSkin] on each cell centre,
 * the exact sampling positions of [SkinTone.ratio], through [SkinTone.cellCentre]), the largest
 * 4-connected region is labelled with an explicit stack (no recursion), and that region's boundary
 * is traced with the 16-case marching-squares table. The two ambiguous cases (diagonally touching
 * cells) are always resolved the same way, which keeps the result deterministic.
 *
 * A convex hull of the skin cells was the allowed simpler alternative and was rejected: a hull
 * covers the whole box as soon as the skin wraps around anything (an arm over a hip, a thigh beside
 * a shadow) and can easily add 30-50% background, far over the ~15% the brief allows. Marching
 * squares traces the actual outline instead of its convex cover.
 *
 * **Geometry.** The cell grid is padded with one ring of "outside" cells, so every contour is a
 * closed loop that lies inside the box. The boundary runs through the midpoints of the lattice
 * edges — halfway between the centre of a skin cell and the centre of the neighbouring background
 * cell — which is the boundary a 12 x 12 sampling can justify, and the reason a shape's corners are
 * cut at 45 degrees instead of staircasing. Points are normalized 0..1 over the box, so the overlay
 * maps them with the box it already has. Inner loops (holes in the region) are dropped: only the
 * loop enclosing the most area is returned, and a single filled polygon covers a hole, which is what
 * a privacy mask wants.
 *
 * **Safety.** The polygon never covers more than the box, and it sits about half a cell (4% of the
 * box at 12 cells) inside the outermost skin cells. That is right for a loose box around a body
 * part, but it also means the outline alone is *not* a safe replacement for the rectangle when the
 * shape is basically the whole box (the box was tight, e.g. around bare genitalia). The renderer
 * must apply the [coverage] rule documented there.
 *
 * **Cost.** At most `cells * cells` pixel reads (144 at the default 12), each one skin test; the
 * flood fill pushes each cell at most once; marching squares visits `(cells + 1)^2` squares and
 * emits at most two segments each; the stitch walks every segment at most twice. That is a few
 * thousand integer operations and one `FloatArray` — microseconds, against one inference at
 * 35-50 ms, so one outline per masked box per frame is affordable.
 * [coverage] is the only quadratic part (cells x cells point-in-polygon tests over the returned
 * points) and is meant to be called once per outline, not per frame per cell.
 *
 * **Allocation.** The returned `FloatArray` is the only allocation (the caller decides whether to
 * keep it). Every scratch array is a field sized for [MAX_CELLS].
 *
 * **Determinism.** No randomness and no hash containers: the grid, the component scan, the square
 * scan and the stitching all run in index order, so the same pixels always give the same points.
 *
 * **Threads.** The scratch arrays are shared, so [outline] is synchronized: the live detector and
 * the Proof Room's detector ([DetectorLab]) can both call it. [coverage] touches no shared state.
 *
 * Pure Kotlin, no Android types: unit-testable on the JVM.
 */
object MaskOutline {

    /** Most cells per side; the scratch arrays are sized for this. */
    const val MAX_CELLS = 32

    /**
     * Fewest cells per side worth tracing. With three cells the "shape" is a corner, and the
     * outline would be coarser than the rectangle it replaces.
     */
    const val MIN_CELLS = 4

    /** A connected skin region of fewer cells than this is a stain, not a body part. */
    const val MIN_REGION_CELLS = 4

    /**
     * A traced shape covering less of the box than this is a sliver (a shadow, the edge of a limb
     * in a loose box): the rectangle is the safer mask, so [outline] answers null.
     */
    const val MIN_COVERAGE = 0.20f

    /**
     * Above this coverage the shape adds nothing over the rectangle, and the polygon's half-cell
     * inset would only shrink the mask: the renderer keeps the rectangle instead. See [coverage].
     */
    const val KEEP_RECTANGLE_COVERAGE = 0.85f

    /**
     * Hard cap on the emitted polygon. It bounds the renderer's per-frame path; a real body part at
     * the default 12-cell grid stays far below it (random 12x12 grids peak around 80 points, since
     * collinear runs are merged). Only a pathological contour trips it, and the caller then keeps
     * the rectangle.
     */
    const val MAX_POINTS = 512

    /** Result of one outline computation. [points] are x,y pairs, normalized 0..1 over the box. */
    class Outline(val points: FloatArray, val cellCount: Int) {
        val size: Int get() = points.size / 2
    }

    // ---- scratch, sized for MAX_CELLS: nothing below allocates ----

    /** Lattice points per side of the padded cell grid (cells + 2). */
    private const val MAX_LATTICE = MAX_CELLS + 2
    /**
     * Segments the lattice can emit: at most two per square, over `(cells + 1)^2` squares at the
     * largest grid. [addSeg] refuses to write past it and the call answers null instead.
     */
    private const val MAX_SEGMENTS = 2 * (MAX_LATTICE - 1) * (MAX_LATTICE - 1)
    /** Crossing points: two per lattice edge (horizontal and vertical). */
    private const val MAX_VERTICES = 2 * MAX_LATTICE * MAX_LATTICE

    /** Skin per cell of the current call, index `j * cells + i`. */
    private val skin = BooleanArray(MAX_CELLS * MAX_CELLS)
    /** 4-connected component id per cell (0 = not skin). */
    private val label = IntArray(MAX_CELLS * MAX_CELLS)
    /** Explicit flood-fill stack: a cell is pushed once, so `cells * cells` entries suffice. */
    private val stack = IntArray(MAX_CELLS * MAX_CELLS)
    /** Values of the padded lattice, index `j * latticeSide + i`. */
    private val lattice = BooleanArray(MAX_LATTICE * MAX_LATTICE)

    private val segFrom = IntArray(MAX_SEGMENTS)
    private val segTo = IntArray(MAX_SEGMENTS)
    /** First and second segment starting at a crossing point (-1 = none). */
    private val vHead1 = IntArray(MAX_VERTICES)
    private val vHead2 = IntArray(MAX_VERTICES)
    private val segUsed = BooleanArray(MAX_SEGMENTS)
    /** One loop of crossing points, in half-lattice units. */
    private val loopX = IntArray(MAX_SEGMENTS)
    private val loopY = IntArray(MAX_SEGMENTS)

    /** Segments emitted by the current call. */
    private var segCount = 0
    /** Lattice points per side of the current call. */
    private var latticeSide = 0
    /** False when the current call overflowed a scratch array (then it answers null). */
    private var segOk = true

    /**
     * Shape-following outline for the box [x0,y0,x1,y1] inside a [stride]-wide ARGB buffer.
     * Returns null when the box has no usable shape — a degenerate or out-of-buffer box, a box
     * smaller than [MIN_CELLS] px a side, too little skin, a largest region too small or too thin
     * to be a body part, or a traced shape that covers less than [MIN_COVERAGE] of the box. The
     * caller then keeps the rectangle.
     *
     * [cells] is the grid resolution per side, default 12 (the same as [SkinTone.GRID]). It is
     * capped at [MAX_CELLS] and at the box's own size in pixels: a box only 8 px wide is traced on
     * an 8-cell grid rather than on cells that hold no distinct pixel. Below [MIN_CELLS] there is
     * nothing worth tracing and the call answers null.
     *
     * [minSkinShare] is the least share of the box the skin must cover *and* the least share the
     * largest connected region must hold, so a scattered skin-coloured texture (a printed shirt)
     * falls back to the rectangle instead of being traced as a handful of dots.
     */
    @Synchronized
    fun outline(
        pixels: IntArray, stride: Int,
        x0: Int, y0: Int, x1: Int, y1: Int,
        cells: Int = 12,
        minSkinShare: Float = 0.20f
    ): Outline? {
        var c = if (cells < MIN_CELLS) return null else min(cells, MAX_CELLS)
        val w = x1 - x0
        val h = y1 - y0
        if (w <= 0 || h <= 0 || x0 < 0 || y0 < 0) return null
        if (stride <= 0 || x1 > stride) return null
        // Fewer pixels than cells along a side: cell centres would sample the same pixel twice and
        // the "shape" would be invented rather than measured, so the grid shrinks to the box.
        if (w < c) c = w
        if (h < c) c = h
        if (c < MIN_CELLS) return null
        // Defensive: the contract says the caller clamps the box, but one bad box must not throw
        // out of the detector's frame.
        if ((y1 - 1).toLong() * stride + (x1 - 1) >= pixels.size) return null

        val total = c * c
        val minShare = if (minSkinShare.isNaN()) 0f else minSkinShare.coerceIn(0f, 1f)

        // 1. Rasterize: one skin test per cell centre, the same positions SkinTone.ratio samples.
        var skinCount = 0
        for (j in 0 until c) {
            val row = SkinTone.cellCentre(y0, h, j, c) * stride
            val base = j * c
            for (i in 0 until c) {
                val s = SkinTone.isSkin(pixels[row + SkinTone.cellCentre(x0, w, i, c)])
                skin[base + i] = s
                if (s) skinCount++
            }
        }
        if (skinCount == 0 || skinCount < minShare * total) return null

        // 2. Label the 4-connected regions and remember the largest.
        java.util.Arrays.fill(label, 0, total, 0)
        var bestId = 0
        var bestSize = 0
        var nextId = 0
        for (start in 0 until total) {
            if (!skin[start] || label[start] != 0) continue
            nextId++
            var sp = 0
            stack[sp++] = start
            label[start] = nextId
            var size = 0
            while (sp > 0) {
                val cur = stack[--sp]
                size++
                val ci = cur % c
                if (ci > 0) {
                    val n = cur - 1
                    if (skin[n] && label[n] == 0) { label[n] = nextId; stack[sp++] = n }
                }
                if (ci < c - 1) {
                    val n = cur + 1
                    if (skin[n] && label[n] == 0) { label[n] = nextId; stack[sp++] = n }
                }
                if (cur >= c) {
                    val n = cur - c
                    if (skin[n] && label[n] == 0) { label[n] = nextId; stack[sp++] = n }
                }
                if (cur < total - c) {
                    val n = cur + c
                    if (skin[n] && label[n] == 0) { label[n] = nextId; stack[sp++] = n }
                }
            }
            if (size > bestSize) { bestSize = size; bestId = nextId }
        }
        if (bestId == 0) return null
        // The region, not just the box, must be mostly skin: a striped or patterned texture has
        // many skin cells and no body part.
        if (bestSize < MIN_REGION_CELLS || bestSize < minShare * total) return null

        // 3. Padded lattice of the chosen region (a ring of "outside" keeps every contour closed).
        val side = c + 2
        latticeSide = side
        val latticeTotal = side * side
        java.util.Arrays.fill(lattice, 0, latticeTotal, false)
        for (j in 1..c) {
            val src = (j - 1) * c
            val dst = j * side + 1
            for (i in 0 until c) {
                lattice[dst + i] = label[src + i] == bestId
            }
        }

        // 4. Marching squares over the lattice: at most two segments per square.
        segCount = 0
        segOk = true
        java.util.Arrays.fill(segUsed, false)
        java.util.Arrays.fill(vHead1, 0, 2 * latticeTotal, -1)
        java.util.Arrays.fill(vHead2, 0, 2 * latticeTotal, -1)
        val limit = side - 1
        for (sj in 0 until limit) {
            val rowTop = sj * side
            val rowBottom = rowTop + side
            for (si in 0 until limit) {
                val a = lattice[rowTop + si]            // top-left
                val b = lattice[rowTop + si + 1]        // top-right
                val d = lattice[rowBottom + si]         // bottom-left
                val e = lattice[rowBottom + si + 1]     // bottom-right
                if (a == b && b == d && d == e) continue
                val idx = (if (a) 8 else 0) or (if (b) 4 else 0) or (if (e) 2 else 0) or (if (d) 1 else 0)
                // Crossing points: the midpoint of the lattice edge that the boundary crosses.
                val kTop = 2 * (rowTop + si)            // between (si, sj) and (si + 1, sj)
                val kRight = 2 * (rowTop + si + 1) + 1  // between (si + 1, sj) and (si + 1, sj + 1)
                val kBottom = 2 * (rowBottom + si)      // between (si, sj + 1) and (si + 1, sj + 1)
                val kLeft = 2 * (rowTop + si) + 1       // between (si, sj) and (si, sj + 1)
                when (idx) {
                    1 -> addSeg(kLeft, kBottom)         // bottom-left inside
                    2 -> addSeg(kRight, kBottom)        // bottom-right inside
                    3 -> addSeg(kLeft, kRight)          // bottom half
                    4 -> addSeg(kTop, kRight)           // top-right inside
                    // Ambiguous: the two inside corners touch only diagonally. The corners are cut
                    // (the two *outside* corners are isolated), which is 4-connectivity: two skin
                    // cells sharing only a corner are two regions, not one. Fixed, not data
                    // dependent, so the same pixels always give the same outline.
                    5 -> { addSeg(kTop, kLeft); addSeg(kRight, kBottom) }
                    6 -> addSeg(kTop, kBottom)          // right half
                    7 -> addSeg(kTop, kLeft)            // all but top-left
                    8 -> addSeg(kTop, kLeft)            // top-left inside
                    9 -> addSeg(kTop, kBottom)          // left half
                    10 -> { addSeg(kTop, kRight); addSeg(kBottom, kLeft) } // TL + BR inside
                    11 -> addSeg(kTop, kRight)          // all but top-right
                    12 -> addSeg(kLeft, kRight)         // top half
                    13 -> addSeg(kRight, kBottom)       // all but bottom-right
                    14 -> addSeg(kLeft, kBottom)        // all but bottom-left
                    else -> {}                          // 0 and 15: no boundary here
                }
            }
        }
        if (!segOk || segCount == 0) return null

        // 5. Stitch the segments into closed loops and keep the one enclosing the most area: that
        // is the outer boundary (a hole always encloses less than the shape around it). Every
        // crossing point is shared by exactly two squares, so every loop closes.
        var bestSeg = -1
        var bestArea = 0L
        for (s0 in 0 until segCount) {
            if (segUsed[s0]) continue
            val start = segFrom[s0]
            var seg = s0
            var at = start
            var guard = 0
            var n = 0
            var firstX = 0
            var firstY = 0
            var prevX = 0
            var prevY = 0
            var area = 0L
            var closed = false
            while (true) {
                segUsed[seg] = true
                val ax = vertexX(at)
                val ay = vertexY(at)
                if (n == 0) {
                    firstX = ax
                    firstY = ay
                } else {
                    area += prevX.toLong() * ay - ax.toLong() * prevY
                }
                prevX = ax
                prevY = ay
                n++
                val other = if (segFrom[seg] == at) segTo[seg] else segFrom[seg]
                at = other
                if (at == start) { closed = true; break }
                val h1 = vHead1[at]
                val h2 = vHead2[at]
                seg = when {
                    h1 == seg -> h2
                    h2 == seg -> h1
                    else -> -1
                }
                if (seg < 0 || ++guard > segCount) break
            }
            if (!closed) continue
            area += prevX.toLong() * firstY - firstX.toLong() * prevY
            val magnitude = if (area < 0) -area else area
            if (magnitude > bestArea) { bestArea = magnitude; bestSeg = s0 }
        }
        if (bestSeg < 0 || bestArea == 0L) return null

        // 6. Walk the winning loop again and collect its crossing points.
        var len = 0
        run {
            val start = segFrom[bestSeg]
            var seg = bestSeg
            var at = start
            var guard = 0
            while (true) {
                // loopX/loopY are sized MAX_SEGMENTS and a closed loop cannot be longer than the
                // segment count, but the write is bounded explicitly: an out-of-bounds write must
                // never be reachable from a bad frame.
                if (len >= MAX_SEGMENTS) return null
                loopX[len] = vertexX(at)
                loopY[len] = vertexY(at)
                len++
                val other = if (segFrom[seg] == at) segTo[seg] else segFrom[seg]
                at = other
                if (at == start) break
                val h1 = vHead1[at]
                val h2 = vHead2[at]
                seg = when {
                    h1 == seg -> h2
                    h2 == seg -> h1
                    else -> -1
                }
                if (seg < 0 || ++guard > segCount) return null
            }
        }

        // 7. Merge collinear runs. Starting at a real corner means the run that wraps around the
        // start is merged too, so the polygon has no redundant vertex on a straight edge.
        var rot = -1
        for (k in 0 until len) {
            val p = if (k == 0) len - 1 else k - 1
            val n = if (k == len - 1) 0 else k + 1
            if (cross(p, k, n) != 0) { rot = k; break }
        }
        if (rot < 0) return null

        var corners = 0
        for (t in 0 until len) {
            val k = (rot + t) % len
            val p = if (k == 0) len - 1 else k - 1
            val n = if (k == len - 1) 0 else k + 1
            if (cross(p, k, n) != 0) corners++
        }
        if (corners < 3 || corners > MAX_POINTS) return null

        // Half-lattice units to 0..1 over the box: lattice point i sits at ((i - 0.5) / cells).
        val scale = 1f / (2f * c)
        val points = FloatArray(2 * corners)
        var o = 0
        for (t in 0 until len) {
            val k = (rot + t) % len
            val p = if (k == 0) len - 1 else k - 1
            val n = if (k == len - 1) 0 else k + 1
            if (cross(p, k, n) == 0) continue
            points[o++] = (loopX[k] - 1) * scale
            points[o++] = (loopY[k] - 1) * scale
        }

        val result = Outline(points, c)
        // A sliver is worse than the rectangle: the box was mostly something else.
        if (coverage(result) < MIN_COVERAGE) return null
        return result
    }

    /**
     * How well the outline covers the box (0..1): the share of grid cells inside the shape.
     *
     * This is the number the renderer needs, not a diagnostic. The polygon sits inside the box, so
     * it is only worth drawing in place of the rectangle when the box was clearly looser than the
     * body part:
     *  - `coverage <= KEEP_RECTANGLE_COVERAGE`: draw the polygon (the shape really follows
     *    something).
     *  - `coverage > KEEP_RECTANGLE_COVERAGE`: the shape is basically the box; keep the rectangle, so
     *    a tight box around bare genitalia is never shrunk by a few percent at its corners.
     *
     * The outline already answers null below [MIN_COVERAGE], so the usable band is
     * [MIN_COVERAGE]..[KEEP_RECTANGLE_COVERAGE].
     */
    fun coverage(outline: Outline): Float {
        val n = outline.size
        val c = outline.cellCount
        if (n < 3 || c <= 0) return 0f
        val pts = outline.points
        var inside = 0
        for (j in 0 until c) {
            val py = (j + 0.5f) / c
            for (i in 0 until c) {
                if (insidePolygon(pts, n, (i + 0.5f) / c, py)) inside++
            }
        }
        return inside.toFloat() / (c * c)
    }

    // ---- internals ----

    /**
     * Registers one boundary segment. Every crossing point is shared by exactly two squares, so a
     * point that already has two segments means the input was not a valid lattice field: the call
     * then answers null instead of drawing a broken path.
     */
    private fun addSeg(from: Int, to: Int) {
        if (segCount >= MAX_SEGMENTS) { segOk = false; return }
        if (vHead1[from] < 0) vHead1[from] = segCount
        else if (vHead2[from] < 0) vHead2[from] = segCount
        else { segOk = false; return }
        if (vHead1[to] < 0) vHead1[to] = segCount
        else if (vHead2[to] < 0) vHead2[to] = segCount
        else { segOk = false; return }
        segFrom[segCount] = from
        segTo[segCount] = to
        segCount++
    }

    /** x of crossing point [key], in half-lattice units (an even key is a horizontal edge). */
    private fun vertexX(key: Int): Int {
        val i = (key shr 1) % latticeSide
        return if ((key and 1) == 0) 2 * i + 1 else 2 * i
    }

    /** y of crossing point [key], in half-lattice units (an odd key is a vertical edge). */
    private fun vertexY(key: Int): Int {
        val j = (key shr 1) / latticeSide
        return if ((key and 1) == 0) 2 * j else 2 * j + 1
    }

    /** Cross product of (loop[p] -> loop[k]) x (loop[k] -> loop[n]); 0 = the three are collinear. */
    private fun cross(p: Int, k: Int, n: Int): Int {
        val bx = loopX[k] - loopX[p]
        val by = loopY[k] - loopY[p]
        val cx = loopX[n] - loopX[k]
        val cy = loopY[n] - loopY[k]
        // Lattice coordinates stay inside +-2 * MAX_CELLS, so this product cannot overflow an Int.
        return bx * cy - by * cx
    }

    /** Ray casting; [pts] holds [n] x,y pairs. Pure, no allocation. */
    private fun insidePolygon(pts: FloatArray, n: Int, px: Float, py: Float): Boolean {
        var inside = false
        var j = n - 1
        for (i in 0 until n) {
            val xi = pts[2 * i]
            val yi = pts[2 * i + 1]
            val xj = pts[2 * j]
            val yj = pts[2 * j + 1]
            // Half-open rule (y > py) on one side only: a point exactly on a shared vertex is
            // counted once, never twice.
            if ((yi > py) != (yj > py)) {
                val xCross = xi + (py - yi) * (xj - xi) / (yj - yi)
                if (px < xCross) inside = !inside
            }
            j = i
        }
        return inside
    }
}
