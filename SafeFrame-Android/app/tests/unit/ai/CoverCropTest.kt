package com.childsafety.engine

import com.childsafety.engine.ui.components.coverOffset
import com.childsafety.engine.ui.components.coverSourceLength
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 2.16.1: the welcome preview's photo crop. In 2.16.0 the crop was `rect.width / (rect.width / iw)`,
 * which float rounding can make one step larger than the image, and `coerceIn(0f, iw - sw)` then
 * threw while drawing. The tile size follows the screen, so it hit some phones and not others.
 */
class CoverCropTest {

    /** The 2.16.0 expression, kept here to show the failure it had. */
    private fun oldOffset(iw: Float, ih: Float, rw: Float, rh: Float): Float {
        val k = maxOf(rw / iw, rh / ih)
        val sh = rh / k
        return ((ih - sh) * 0.5f).coerceIn(0f, ih - sh)
    }

    @Test
    fun oldCropThrewForSomeTileSizes() {
        try {
            oldOffset(450f, 251f, 20f, 33.3f)
            fail("expected the 2.16.0 crop to throw for this tile size")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("empty range"))
        }
    }

    @Test
    fun newCropNeverLeavesTheImage() {
        val images = listOf(450f to 251f, 451f to 251f, 450f to 252f, 900f to 502f)
        for ((iw, ih) in images) {
            var rw = 1f
            while (rw < 600f) {
                for (ratio in floatArrayOf(0.70f, 0.72f, 0.74f, 1.12f, 1.18f, 1.665f)) {
                    val rh = rw * ratio
                    val sw = coverSourceLength(iw, ih, rw, rh, horizontal = true)
                    val sh = coverSourceLength(iw, ih, rw, rh, horizontal = false)
                    assertTrue(sw in 0f..iw && sh in 0f..ih)
                    for (pos in floatArrayOf(0f, 0.22f, 0.6f, 0.95f, 1f)) {
                        val sx = coverOffset(iw, sw, pos)
                        val sy = coverOffset(ih, sh, pos)
                        assertTrue(sx >= 0f && sx + sw <= iw + 0.001f)
                        assertTrue(sy >= 0f && sy + sh <= ih + 0.001f)
                    }
                }
                rw += 0.37f
            }
        }
    }

    @Test
    fun emptyOrInvalidSizesDrawNothing() {
        assertEquals(0f, coverSourceLength(450f, 251f, 0f, 30f, horizontal = true), 0f)
        assertEquals(0f, coverSourceLength(0f, 251f, 20f, 30f, horizontal = true), 0f)
        assertEquals(0f, coverSourceLength(450f, 251f, Float.NaN, 30f, horizontal = false), 0f)
        assertEquals(0f, coverOffset(10f, 20f, 0.5f), 0f)
    }
}
