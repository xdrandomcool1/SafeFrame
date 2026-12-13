package com.childsafety.engine.keyboard.model

/**
 * Where every key is, for one layout and one size. Two rectangles per key, in flat float arrays
 * (no per-touch allocation): the **hit** rectangle tiles the whole keyboard with no gaps (a touch
 * between two keys, on a row's stagger or on the outer edge always lands on the nearest key), the
 * **visual** rectangle is the hit rectangle inset by the key gap.
 */
class KeyGeometry(
    val layout: KeyboardLayout,
    val width: Float,
    val height: Float,
    gapX: Float,
    gapY: Float
) {
    val keyCount = layout.keys.size
    /** left, top, right, bottom per key. */
    val hit = FloatArray(keyCount * 4)
    val visual = FloatArray(keyCount * 4)
    private val rowTop = FloatArray(layout.rows.size + 1)
    private val rowFirst = IntArray(layout.rows.size + 1)
    /** Width of one key unit in pixels. */
    val unit: Float = width / layout.units
    val rowHeight: Float = height / layout.rows.size

    init {
        var index = 0
        layout.rows.forEachIndexed { r, row ->
            val top = r * rowHeight
            val bottom = top + rowHeight
            rowTop[r] = top
            rowFirst[r] = index
            // A row narrower than the layout is centred; its stagger and centring belong to the edge keys.
            val slack = (layout.units - row.units) / 2f
            var x = (slack + row.leftPad) * unit
            row.keys.forEachIndexed { k, key ->
                val w = key.width * unit
                val first = k == 0
                val last = k == row.keys.size - 1
                val i = index * 4
                hit[i] = if (first) 0f else x
                hit[i + 1] = top
                hit[i + 2] = if (last) width else x + w
                hit[i + 3] = bottom
                visual[i] = x + gapX / 2
                visual[i + 1] = top + gapY / 2
                visual[i + 2] = x + w - gapX / 2
                visual[i + 3] = bottom - gapY / 2
                x += w
                index++
            }
        }
        rowTop[layout.rows.size] = height
        rowFirst[layout.rows.size] = index
    }

    /** The key under (x, y); touches outside the keyboard clamp to the nearest key. Never -1 for a non-empty layout. */
    fun keyAt(x: Float, y: Float): Int {
        if (keyCount == 0) return -1
        val r = (y / rowHeight).toInt().coerceIn(0, layout.rows.size - 1)
        val from = rowFirst[r]
        val to = rowFirst[r + 1] - 1
        val cx = x.coerceIn(0f, width - 0.001f)
        for (i in from..to) if (cx < hit[i * 4 + 2]) return i
        return to
    }

    fun key(i: Int): Key = layout.keys[i]
    fun centerX(i: Int) = (visual[i * 4] + visual[i * 4 + 2]) / 2
    fun centerY(i: Int) = (visual[i * 4 + 1] + visual[i * 4 + 3]) / 2

    /** Index of the key that types [c] (case-insensitive), or -1. */
    fun indexOfChar(c: Char): Int {
        val lc = c.lowercaseChar().code
        for (i in 0 until keyCount) if (layout.keys[i].code == lc && layout.keys[i].kind == KeyKind.CHAR) return i
        return -1
    }
}
