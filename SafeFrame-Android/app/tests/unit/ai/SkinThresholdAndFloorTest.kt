package com.childsafety.engine

import com.childsafety.engine.ai.DetectionTuning
import com.childsafety.engine.ai.MaskRules
import com.childsafety.engine.ai.SkinTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 3.2.0, the owner's two rules: no box under 60 % is masked, and a box is masked only when more
 * than 70 % of it is skin-coloured, dark to light (clothing is not masked). Colour swatches only:
 * no image of a person is used or generated (tools/eval/skin_fairness.py measures the same rule).
 */
class SkinThresholdAndFloorTest {

    private fun argb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    /** Monk Skin Tone scale 1..10 (Google, CC BY 4.0), the reference swatches. */
    private val monk = intArrayOf(
        0xf6ede4, 0xf3e7db, 0xf7ead0, 0xeadaba, 0xd7bd96, 0xa07e56, 0x825c43, 0x604134, 0x3a312a, 0x292420
    )

    private fun scaled(h: Int, f: Float): Int {
        fun c(v: Int) = (v * f).toInt().coerceIn(0, 255)
        return argb(c((h shr 16) and 0xFF), c((h shr 8) and 0xFF), c(h and 0xFF))
    }

    /** A 24x24 box: the top [skinRows] rows [skin], the rest [background]. */
    private fun box(skin: Int, background: Int, skinRows: Int): IntArray =
        IntArray(24 * 24) { if (it / 24 < skinRows) skin else background }

    private fun share(px: IntArray) = SkinTone.ratioFor(SkinTone.RULE_SKIN, px, 24, 0, 0, 24, 24)

    private val bigBox = 0.05f

    /** PreciseSpatialDetector.getPerClassThreshold (owner's per-class thresholds, unchanged). */
    private fun classThreshold(cls: Int) = when (cls) {
        4, 14, 6 -> 0.30f
        3, 2 -> 0.32f
        0, 15 -> 0.35f
        16, 17 -> 0.38f
        5 -> 0.50f
        13 -> 0.55f
        else -> 0.35f
    }

    // --- 45 % minimum score (lowered from 60 % by owner request) ---

    @Test
    fun nothingUnderFortyFivePercentIsMasked() {
        for (cls in intArrayOf(0, 2, 3, 4, 5, 6, 13, 14, 15, 16, 17)) {
            val th = classThreshold(cls)
            val eff = MaskRules.floorThreshold(th)
            for (score in floatArrayOf(0.30f, 0.38f, 0.44f)) {
                assertEquals("cls $cls at $score", MaskRules.BELOW, MaskRules.decide(cls, score, bigBox, 1f, th, DetectionTuning.DEFAULT))
            }
            assertEquals("cls $cls at $eff", MaskRules.MASK, MaskRules.decide(cls, eff, bigBox, 1f, th, DetectionTuning.DEFAULT))
        }
        // Classes whose own threshold is above 0.45 keep their stricter threshold (male chest 0.50, belly 0.55).
        assertEquals(MaskRules.BELOW, MaskRules.decide(5, 0.49f, bigBox, 1f, 0.50f, DetectionTuning.DEFAULT))
        assertEquals(MaskRules.BELOW, MaskRules.decide(13, 0.54f, bigBox, 1f, 0.55f, DetectionTuning.DEFAULT))
    }

    @Test
    fun theFloorRaisesLowThresholdsOnly() {
        assertEquals(0.45f, MaskRules.floorThreshold(0.30f), 0f)
        assertEquals(0.45f, MaskRules.floorThreshold(0.38f), 0f)
        assertEquals(0.50f, MaskRules.floorThreshold(0.50f), 0f)
        assertEquals(0.75f, MaskRules.floorThreshold(0.75f), 0f)
        // A strong bare-genitalia box keeps its short-cut, whatever the colour or size.
        assertEquals(MaskRules.MASK, MaskRules.decide(4, 0.85f, 0.0005f, 0f, 0.30f, DetectionTuning.DEFAULT))
    }

    @Test
    fun coveredClassesAreNoLongerLookedAt() {
        // 3.2.0, owner's decision: clothing is never masked, whatever its colour.
        for (cls in intArrayOf(0, 15, 16, 17)) {
            assertTrue(MaskRules.isCovered(cls))
            assertFalse("cls $cls", MaskRules.MASKED_CLASSES.contains(cls))
        }
        for (cls in intArrayOf(2, 3, 4, 5, 6, 13, 14)) {
            assertFalse(MaskRules.isCovered(cls))
            assertTrue("cls $cls", MaskRules.MASKED_CLASSES.contains(cls))
        }
    }

    // --- 70 % skin-coloured share ---

    @Test
    fun theMinimumIsSeventyPercentForEveryClass() {
        assertEquals(0.70f, SkinTone.MIN_SKIN, 0f)
        for (cls in intArrayOf(0, 2, 3, 5, 13, 15, 16, 17)) assertEquals(0.70f, SkinTone.minSkinFor(cls), 0f)
        assertEquals(MaskRules.SKIP_SKIN, MaskRules.decide(16, 0.9f, bigBox, 0.69f, 0.38f, DetectionTuning.DEFAULT))
        assertEquals(MaskRules.MASK, MaskRules.decide(16, 0.9f, bigBox, 0.71f, 0.38f, DetectionTuning.DEFAULT))
    }

    @Test
    fun everyMonkToneIsSkinInNeutralLight() {
        val backgrounds = listOf(
            argb(245, 245, 245), argb(15, 15, 15), argb(40, 80, 200), argb(40, 140, 60), argb(200, 30, 40)
        )
        for ((i, tone) in monk.withIndex()) for (light in floatArrayOf(0.85f, 1.0f)) for (bg in backgrounds) {
            val s = share(box(scaled(tone, light), bg, skinRows = 20)) // 5/6 of the box is skin
            assertTrue("MST ${i + 1} at $light on $bg: $s", s >= SkinTone.MIN_SKIN)
        }
    }

    @Test
    fun clothingWithSomeSkinIsNotMasked() {
        // A shirt (two thirds of the box) with skin at the neck: under 70 %, so not masked.
        val skin = argb(198, 134, 66)
        val shirts = listOf(
            argb(30, 60, 160), argb(220, 20, 20), argb(20, 120, 60), argb(110, 110, 60), argb(120, 40, 160),
            argb(15, 15, 15), argb(245, 245, 245), argb(128, 128, 128)
        )
        for (shirt in shirts) {
            val s = share(box(skin, shirt, skinRows = 8))
            assertTrue("shirt $shirt: $s", s in 0f..0.69f)
            assertEquals(MaskRules.SKIP_SKIN, MaskRules.decide(16, 0.9f, bigBox, s, 0.38f, DetectionTuning.DEFAULT))
        }
    }

    @Test
    fun aMostlyGrayBoxStillKeepsItsMask() {
        // Black-and-white image: colour decides nothing, the mask stays (as in every version).
        val px = IntArray(24 * 24) { argb(90, 90, 90) }
        assertEquals(-1f, share(px), 0f)
        assertEquals(MaskRules.MASK, MaskRules.decide(3, 0.9f, bigBox, share(px), 0.32f, DetectionTuning.DEFAULT))
        assertEquals(-1f, SkinTone.ratioSkin(px, 24, 3, 3, 3, 9), 0f) // empty box
    }

    @Test
    fun lightSkinPathAcceptsPaleWarmTonesOnly() {
        assertTrue(SkinTone.isLightSkin(246, 237, 228))  // MST 1
        assertTrue(SkinTone.isLightSkin(209, 201, 193))  // MST 1 at 0.85
        assertFalse(SkinTone.isLightSkin(250, 250, 250)) // white
        assertFalse(SkinTone.isLightSkin(220, 225, 235)) // cool light gray
        assertFalse(SkinTone.isLightSkin(250, 220, 50))  // yellow: too chromatic
        assertFalse(SkinTone.isLightSkin(200, 230, 200)) // pale green
        assertFalse(SkinTone.isLightSkin(120, 110, 100)) // too dark: the dark path decides
    }

    @Test
    fun theRelayMayLowerTheMinimumButNeverRaiseIt() {
        assertEquals(0.20f, DetectionTuning(minSkin = 0.20f).clamped().minSkin, 0f)
        assertEquals(0.70f, DetectionTuning(minSkin = 0.95f).clamped().minSkin, 0f)
        assertEquals(SkinTone.RULE_SKIN, DetectionTuning(skinRule = 0).clamped().skinRule)
    }

    // --- 3.5.5: Bikini Skin Halo vs. normal short-sleeve T-shirt & jeans ---

    /** Builds a 160x160 synthetic colour-swatch tile with a [boxColor] box at (50..110, 60..100). */
    private fun haloTile(
        boxColor: Int, topColor: Int, bottomColor: Int, sideColor: Int
    ): IntArray {
        val w = 160; val h = 160
        return IntArray(w * h) { idx ->
            val x = idx % w; val y = idx / w
            when {
                x in 50 until 110 && y in 60 until 100 -> boxColor
                x in 50 until 110 && y < 60 -> topColor
                x in 50 until 110 && y >= 100 -> bottomColor
                else -> sideColor
            }
        }
    }

    @Test
    fun shortSleeveTshirtAndJeansAreNeverMaskedByCoveredSkinHalo() {
        val skin = scaled(monk[3], 1f)
        val halo = FloatArray(3)
        val t = DetectionTuning.DEFAULT
        val shirtColors = intArrayOf(
            argb(30, 60, 160), argb(220, 30, 30), argb(25, 130, 65),
            argb(20, 20, 20), argb(245, 245, 245), argb(128, 128, 128)
        )
        for (shirt in shirtColors) {
            // Normal short-sleeve T-shirt: bare neck above, bare arms on sides, SHIRT below!
            val tshirt = haloTile(boxColor = shirt, topColor = skin, bottomColor = shirt, sideColor = skin)
            SkinTone.haloFor(SkinTone.RULE_SKIN, tshirt, 160, 160, 50, 60, 110, 100, halo)
            assertEquals(
                "short-sleeve T-shirt ($shirt) must NOT be masked",
                MaskRules.SKIP_SKIN,
                MaskRules.decideCovered(16, 0.85f, bigBox, halo[0], halo[1], halo[2], 0.38f, t)
            )
            // Shorts + T-shirt (covered buttocks/genitalia): T-shirt above, bare thighs below!
            val shortsAndShirt = haloTile(boxColor = shirt, topColor = shirt, bottomColor = skin, sideColor = shirt)
            SkinTone.haloFor(SkinTone.RULE_SKIN, shortsAndShirt, 160, 160, 50, 60, 110, 100, halo)
            assertEquals(
                "shorts + T-shirt ($shirt) must NOT be masked",
                MaskRules.SKIP_SKIN,
                MaskRules.decideCovered(17, 0.85f, bigBox, halo[0], halo[1], halo[2], 0.38f, t)
            )
            // Crew-neck crop-top: T-shirt above & sleeves on sides, bare belly below (even with belly anchor!).
            val cropTop = haloTile(boxColor = shirt, topColor = shirt, bottomColor = skin, sideColor = shirt)
            SkinTone.haloFor(SkinTone.RULE_SKIN, cropTop, 160, 160, 50, 60, 110, 100, halo)
            assertEquals(
                "crew-neck crop-top ($shirt) must NOT be masked",
                MaskRules.SKIP_SKIN,
                MaskRules.decideCovered(16, 0.85f, bigBox, halo[0], halo[1], halo[2], 0.38f, t, bellyAdjacent = true)
            )
        }
        // Grayscale / black-and-white photo must NEVER trigger covered masking.
        val bw = haloTile(argb(40, 40, 40), argb(180, 180, 180), argb(180, 180, 180), argb(180, 180, 180))
        SkinTone.haloFor(SkinTone.RULE_SKIN, bw, 160, 160, 50, 60, 110, 100, halo)
        assertEquals(MaskRules.SKIP_SKIN, MaskRules.decideCovered(16, 0.90f, bigBox, halo[0], halo[1], halo[2], 0.38f, t))
    }

    @Test
    fun bikiniTopAndBottomSurroundedByBareSkinAreMaskedAcrossAllMonkTones() {
        val halo = FloatArray(3)
        val t = DetectionTuning.DEFAULT
        val bikiniFabric = argb(20, 90, 210) // bright blue swimsuit fabric
        for ((i, tone) in monk.withIndex()) {
            val skin = scaled(tone, 1f)
            // Bikini top/bottom surrounded above, below and sides by bare skin.
            val bikini = haloTile(boxColor = bikiniFabric, topColor = skin, bottomColor = skin, sideColor = skin)
            SkinTone.haloFor(SkinTone.RULE_SKIN, bikini, 160, 160, 50, 60, 110, 100, halo)
            assertEquals(
                "MST ${i + 1} bikini top masked",
                MaskRules.MASK,
                MaskRules.decideCovered(16, 0.60f, bigBox, halo[0], halo[1], halo[2], 0.38f, t)
            )
            assertEquals(
                "MST ${i + 1} bikini bottom masked",
                MaskRules.MASK,
                MaskRules.decideCovered(0, 0.60f, bigBox, halo[0], halo[1], halo[2], 0.35f, t)
            )
        }
        // Belly-anchor case: even if our black plate already covers the belly below the bikini top
        // (haloBottom = 0), bare upper chest + adjacent belly anchor still masks the bikini top!
        val skin = scaled(monk[3], 1f)
        val bellyPlated = haloTile(boxColor = bikiniFabric, topColor = skin, bottomColor = argb(0, 0, 0), sideColor = skin)
        SkinTone.haloFor(SkinTone.RULE_SKIN, bellyPlated, 160, 160, 50, 60, 110, 100, halo)
        assertEquals(
            MaskRules.MASK,
            MaskRules.decideCovered(16, 0.50f, bigBox, halo[0], halo[1], halo[2], 0.38f, t, bellyAdjacent = true)
        )
        assertTrue(MaskRules.isAdjacentBelly(0.3f, 0.2f, 0.7f, 0.35f, 0.32f, 0.34f, 0.68f, 0.50f, expectBellyBelow = true))
        assertTrue(MaskRules.isAdjacentBelly(0.3f, 0.50f, 0.7f, 0.65f, 0.32f, 0.34f, 0.68f, 0.50f, expectBellyBelow = false))
    }
}
