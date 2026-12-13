package com.childsafety.engine

import com.childsafety.engine.ai.MaskOutline
import com.childsafety.engine.ai.SkinTone
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The mask outline (2.10.0) is drawn over the Proof Room photo: the skin cells of a box traced as
 * a polygon, so the parent sees the shape that was masked, not the detector's loose rectangle.
 *
 * The buffers are built here pixel by pixel; every colour used passes [SkinTone.isSkin] (checked in
 * [fixturesMatchTheSkinPredicate]) so a failing test means the outline, not the fixture.
 */
class MaskOutlineTest {

    private fun argb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    /** A [w]x[h] image, every pixel [color]; the stride is the width. */
    private fun image(w: Int, h: Int, color: Int) = IntArray(w * h) { color }

    // Reference tones from SkinToneTest: light and dark skin, and two colours it must reject.
    private val skin = argb(224, 172, 105)
    private val skinDark = argb(141, 85, 36)
    private val white = argb(255, 255, 255)
    private val gray = argb(128, 128, 128)

    @Test
    fun fixturesMatchTheSkinPredicate() {
        assertTrue(SkinTone.isSkin(skin))
        assertTrue(SkinTone.isSkin(skinDark))
        assertFalse(SkinTone.isSkin(white))
        assertTrue(SkinTone.isGray(128, 128, 128))
        assertFalse(SkinTone.isSkin(gray))
    }

    @Test
    fun solidSkinSquareGivesAFullOutline() {
        for (color in intArrayOf(skin, skinDark)) {
            val w = 64
            val h = 64
            val px = image(w, h, color)
            val found = MaskOutline.outline(px, w, 0, 0, w, h)
            assertNotNull("solid skin box must have an outline", found)
            val outline = found ?: return
            val coverage = MaskOutline.coverage(outline)
            assertTrue("coverage $coverage of a solid skin box", coverage > 0.8f)
            assertTrue("outline must have points", outline.size > 0)
        }
    }

    @Test
    fun aBufferWithoutSkinHasNoOutline() {
        val w = 64
        val h = 64
        assertNull(MaskOutline.outline(image(w, h, white), w, 0, 0, w, h))
        assertNull(MaskOutline.outline(image(w, h, gray), w, 0, 0, w, h))
    }

    @Test
    fun degenerateBoxesHaveNoOutline() {
        val w = 32
        val px = image(w, w, skin)
        // Empty and inverted boxes.
        assertNull(MaskOutline.outline(px, w, 5, 5, 5, 5))
        assertNull(MaskOutline.outline(px, w, 10, 10, 4, 4))
        assertNull(MaskOutline.outline(px, w, 0, 0, 0, w))
    }

    @Test
    fun aOnePixelBoxHasNoOutline() {
        val w = 32
        val px = image(w, w, skin)
        assertNull(MaskOutline.outline(px, w, 5, 5, 6, 6))
    }

    @Test
    fun aBoxSmallerThanTheCellCountIsSafe() {
        val w = 32
        val px = image(w, w, skin)
        // 3x3 pixels against the default 12 cells: fewer pixels than cells, so the cell centres
        // would sample the same pixel twice. Answering null (keep the rectangle) is correct.
        assertNull(MaskOutline.outline(px, w, 4, 4, 7, 7))
        // Exactly cells x cells is the smallest traceable box and must work.
        val exact = MaskOutline.outline(px, w, 4, 4, 16, 16)
        assertNotNull(exact)
        val outline = exact ?: return
        assertTrue("outline must have points", outline.size > 0)
        for (v in outline.points) assertTrue("point $v outside 0..1", v in 0f..1f)
        assertTrue("coverage ${MaskOutline.coverage(outline)}", MaskOutline.coverage(outline) > 0.8f)
    }

    @Test
    fun theOutlineIsDeterministic() {
        val w = 48
        val h = 48
        // A quarter-disc-ish blob so the trace has real corners to follow.
        val px = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            if ((x - 24) * (x - 24) + (y - 24) * (y - 24) < 18 * 18) skin else white
        }
        val a = MaskOutline.outline(px, w, 0, 0, w, h)
        val b = MaskOutline.outline(px, w, 0, 0, w, h)
        assertNotNull(a)
        assertNotNull(b)
        assertArrayEquals("same pixels, same points", a!!.points, b!!.points, 0f)
    }

    @Test
    fun outlinePointsAreNormalized() {
        val w = 40
        val h = 30
        val px = IntArray(w * h) { i -> if (i % w < w / 2) skin else white }
        val found = MaskOutline.outline(px, w, 0, 0, w, h)
        assertNotNull(found)
        val outline = found ?: return
        for (v in outline.points) {
            assertTrue("point $v outside 0..1", v in 0f..1f)
        }
    }

    @Test
    fun theOutlineFollowsTheSkinInsteadOfTheRectangle() {
        val w = 64
        val h = 64
        val full = MaskOutline.outline(image(w, h, skin), w, 0, 0, w, h)
        val halfPx = IntArray(w * h) { i -> if (i % w < w / 2) skin else white }
        val half = MaskOutline.outline(halfPx, w, 0, 0, w, h)
        assertNotNull(full)
        assertNotNull(half)
        if (full == null || half == null) return
        val fullCoverage = MaskOutline.coverage(full)
        val halfCoverage = MaskOutline.coverage(half)
        // Half the box is skin: the outline covers about half, not the whole rectangle.
        assertTrue(
            "half-skin coverage $halfCoverage vs full $fullCoverage",
            halfCoverage < fullCoverage - 0.15f
        )
        assertTrue("half-skin coverage $halfCoverage", halfCoverage < 0.8f)
    }
}
