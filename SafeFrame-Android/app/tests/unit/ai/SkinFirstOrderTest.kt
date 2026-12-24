package com.childsafety.engine.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.3.5: the squares are ranked by skin-coloured picture, for every skin tone, not by flat colour. */
class SkinFirstOrderTest {
    private val w = 640
    private val h = 1424
    private val order = SkinFirstOrder()

    /** A screen of [background] with a shaded patch of [colour] in `[l, t, r, b]`. */
    private fun counts(background: Int, colour: Int? = null, l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0): IntArray =
        order.measure({ x, y, width, out ->
            for (i in 0 until width) {
                val px = x + i
                out[i] = if (colour != null && px in l until r && y in t until b) shade(colour, (px + y) / 8 % 12) else background
            }
        }, 0, 0, w, h).copyOf()

    private fun shade(c: Int, d: Int): Int {
        fun ch(s: Int) = (((c shr s) and 0xFF) - d).coerceAtLeast(0)
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    @Test
    fun aPictureInTheBottomRightCornerPutsItsSquaresFirst() {
        // s8 = the small square at the bottom right, b3 = the big one at the bottom.
        val n = counts(WHITE, 0xFFC68642.toInt(), 420, 1200, 620, 1400)
        val small = (GridRegions.BIG_COUNT until GridRegions.COUNT).maxByOrNull { n[it] }!!
        val big = (0 until GridRegions.BIG_COUNT).maxByOrNull { n[it] }!!
        assertEquals("s8", GridRegions.name(small))
        assertEquals("b3", GridRegions.name(big))
        assertEquals(0, n[0])
    }

    @Test
    fun everyMonkSkinToneCounts() {
        val monk = intArrayOf(
            0xF6EDE4, 0xF3E7DB, 0xF7EAD0, 0xEADABA, 0xD7BD96, 0xA07E56, 0x825C43, 0x604134, 0x3A312A, 0x292420
        )
        for ((i, tone) in monk.withIndex()) {
            val n = counts(WHITE, (0xFF shl 24) or tone, 100, 500, 500, 900)
            assertTrue("MST ${i + 1}: ${n[1]} samples", n[1] > 200)
        }
    }

    @Test
    fun aFlatSkinColouredBackgroundDoesNotCount() {
        assertTrue(counts(0xFFF7EAD0.toInt()).all { it == 0 })
        assertTrue(counts(0xFFA07E56.toInt()).all { it == 0 })
    }

    @Test
    fun otherSizesReuseTheScratch() {
        counts(WHITE, 0xFFC68642.toInt(), 0, 0, 640, 1424)
        val n = order.measure({ _, _, width, out -> out.fill(WHITE, 0, width) }, 0, 0, 320, 712)
        assertTrue(n.all { it == 0 })
    }

    private companion object {
        const val WHITE = -1
    }
}
