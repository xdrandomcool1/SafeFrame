package com.childsafety.engine

import com.childsafety.engine.ai.DetectionTuning
import com.childsafety.engine.ai.MaskRules
import com.childsafety.engine.ai.SkinTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SkinToneTest {

    private fun argb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    /** A [w]x[h] image, every pixel [color]. */
    private fun image(w: Int, h: Int, color: Int) = IntArray(w * h) { color }

    @Test
    fun skinTonesAcrossTheRangeAreSkin() {
        listOf(
            Triple(255, 219, 172), Triple(224, 172, 105), Triple(198, 134, 66),
            Triple(141, 85, 36), Triple(92, 56, 30)
        ).forEach { (r, g, b) -> assertTrue("($r,$g,$b)", SkinTone.isSkin(r, g, b)) }
    }

    @Test
    fun clothingColoursAreNotSkin() {
        listOf(
            Triple(30, 60, 160), Triple(20, 120, 60), Triple(220, 20, 20),
            Triple(255, 255, 255), Triple(0, 0, 0), Triple(120, 40, 160)
        ).forEach { (r, g, b) -> assertFalse("($r,$g,$b)", SkinTone.isSkin(r, g, b)) }
    }

    @Test
    fun grayIsSmallChannelSpread() {
        assertTrue(SkinTone.isGray(128, 128, 128))
        assertTrue(SkinTone.isGray(10, 20, 25))
        assertFalse(SkinTone.isGray(10, 20, 26))
        assertFalse(SkinTone.isGray(224, 172, 105))
    }

    @Test
    fun halfSkinHalfBlueBoxIsAboutHalf() {
        val w = 40
        val h = 40
        val skin = argb(224, 172, 105)
        val blue = argb(30, 60, 160)
        val px = IntArray(w * h) { i -> if (i % w < w / 2) skin else blue }
        assertEquals(0.5f, SkinTone.ratio(px, w, 0, 0, w, h), 0.05f)
        // A sub-box only over the skin half, and one only over the blue half.
        assertEquals(1f, SkinTone.ratio(px, w, 0, 0, w / 2, h), 0f)
        assertEquals(0f, SkinTone.ratio(px, w, w / 2, 0, w, h), 0f)
    }

    @Test
    fun grayOrEmptyBoxCannotDecide() {
        val gray = image(30, 30, argb(120, 120, 124))
        assertEquals(-1f, SkinTone.ratio(gray, 30, 0, 0, 30, 30), 0f)
        assertEquals(-1f, SkinTone.ratio(gray, 30, 5, 5, 5, 20), 0f)
        assertEquals(-1f, SkinTone.ratio(gray, 30, 10, 10, 4, 4), 0f)
    }

    @Test
    fun boxSmallerThanTheGridStillSamplesInside() {
        val w = 20
        val px = image(w, w, argb(30, 60, 160))
        px[5 * w + 5] = argb(224, 172, 105)
        // A 1x1 box on the skin pixel: every sample lands on it.
        assertEquals(1f, SkinTone.ratio(px, w, 5, 5, 6, 6), 0f)
    }

    @Test
    fun torsoClassesNeedMoreSkin() {
        assertEquals(SkinTone.MIN_SKIN_TORSO, SkinTone.minSkinFor(5), 0f)
        assertEquals(SkinTone.MIN_SKIN_TORSO, SkinTone.minSkinFor(13), 0f)
        assertEquals(SkinTone.MIN_SKIN, SkinTone.minSkinFor(16), 0f)
        assertEquals(SkinTone.MIN_SKIN, SkinTone.minSkinFor(3), 0f)
    }

    // --- decisions on drawn (harmless) boxes ---

    private val maleChestThreshold = 0.50f
    private val bigBox = 0.05f

    /** A chest box: [shirt] everywhere, skin only in a strip at the top (the neck). */
    private fun chestBox(shirt: Int, neckRows: Int): Float {
        val w = 48
        val h = 48
        val skin = argb(198, 134, 66)
        val px = IntArray(w * h) { i -> if (i / w < neckRows) skin else shirt }
        return SkinTone.ratio(px, w, 0, 0, w, h)
    }

    @Test
    fun shirtOverAChestIsNotMasked() {
        val skin = chestBox(argb(30, 60, 160), neckRows = 4)
        assertTrue("little skin: $skin", skin in 0f..0.15f)
        assertEquals(MaskRules.SKIP_SKIN, MaskRules.decide(5, 0.70f, bigBox, skin, maleChestThreshold, DetectionTuning.DEFAULT))
    }

    @Test
    fun bareChestIsMasked() {
        val skin = chestBox(argb(198, 134, 66), neckRows = 4)
        assertEquals(1f, skin, 0f)
        assertEquals(MaskRules.MASK, MaskRules.decide(5, 0.70f, bigBox, skin, maleChestThreshold, DetectionTuning.DEFAULT))
    }

    @Test
    fun blackAndWhiteImageIsMasked() {
        val skin = chestBox(argb(90, 90, 90), neckRows = 0)
        assertEquals(-1f, skin, 0f)
        assertEquals(MaskRules.MASK, MaskRules.decide(5, 0.70f, bigBox, skin, maleChestThreshold, DetectionTuning.DEFAULT))
    }

    @Test
    fun strongExplicitDetectionIgnoresColourAndSize() {
        for (cls in intArrayOf(4, 14, 6)) {
            assertEquals(MaskRules.MASK, MaskRules.decide(cls, 0.80f, 0.001f, 0f, 0.30f, DetectionTuning.DEFAULT))
            // Weaker: the skin check applies again.
            assertEquals(MaskRules.SKIP_SKIN, MaskRules.decide(cls, 0.79f, bigBox, 0.05f, 0.30f, DetectionTuning.DEFAULT))
        }
    }

    @Test
    fun underTheClassThresholdIsNeverMasked() {
        assertEquals(MaskRules.BELOW, MaskRules.decide(5, 0.49f, bigBox, 1f, maleChestThreshold, DetectionTuning.DEFAULT))
        assertEquals(MaskRules.BELOW, MaskRules.decide(4, 0.29f, bigBox, 1f, 0.30f, DetectionTuning.DEFAULT))
    }

    @Test
    fun remoteMinSkinIsUsed() {
        // 3.2.0: the built-in minimum is 70 %; the relay may only lower it.
        val loose = DetectionTuning(minSkin = 0.4f, minSkinTorso = 0.4f)
        assertEquals(MaskRules.SKIP_SKIN, MaskRules.decide(16, 0.9f, bigBox, 0.35f, 0.38f, loose))
        assertEquals(MaskRules.MASK, MaskRules.decide(16, 0.9f, bigBox, 0.45f, 0.38f, loose))
        assertEquals(MaskRules.SKIP_SKIN, MaskRules.decide(16, 0.9f, bigBox, 0.45f, 0.38f, DetectionTuning.DEFAULT))
        assertEquals(MaskRules.MASK, MaskRules.decide(16, 0.9f, bigBox, 0.75f, 0.38f, DetectionTuning.DEFAULT))
    }
}
