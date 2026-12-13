package com.childsafety.engine

import com.childsafety.engine.ai.DetectionTuning
import com.childsafety.engine.ai.MaskRules
import com.childsafety.engine.ai.SkinTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * 3.4.0 skin filter (#9): Monk Skin Tone 1-2 and 9-10 survive sensor-like noise (σ = 7) at the
 * owner's 70 % skin minimum, while clothing with skin at the neck stays dropped. Colour swatches
 * only; no image of a person is used or generated.
 */
class Accuracy340SkinTest {

    private fun argb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    /** Monk Skin Tone scale 1..10 (Google, CC BY 4.0). */
    private val monk = intArrayOf(
        0xf6ede4, 0xf3e7db, 0xf7ead0, 0xeadaba, 0xd7bd96, 0xa07e56, 0x825c43, 0x604134, 0x3a312a, 0x292420
    )

    private val lights = floatArrayOf(0.4f, 0.55f, 0.7f, 0.85f, 1.0f, 1.15f)
    private val casts = arrayOf(
        floatArrayOf(1f, 1f, 1f),       // neutral
        floatArrayOf(1f, 0.9f, 0.72f),  // warm
        floatArrayOf(0.88f, 0.96f, 1.1f), // cool
        floatArrayOf(1.08f, 0.82f, 1f)  // magenta
    )
    private val backgrounds = intArrayOf(
        argb(245, 245, 245), argb(15, 15, 15), argb(128, 128, 128), argb(40, 80, 200),
        argb(40, 140, 60), argb(200, 30, 40), argb(225, 205, 175), argb(120, 80, 50),
        argb(25, 30, 60), argb(255, 182, 193)
    )

    private fun noisyBox(rng: Random, fgR: Float, fgG: Float, fgB: Float, bg: Int, fgShare: Float, noise: Double): IntArray {
        val n = SkinTone.GRID * SkinTone.GRID
        val k = Math.round(fgShare * n)
        val bgR = ((bg shr 16) and 0xFF).toDouble()
        val bgG = ((bg shr 8) and 0xFF).toDouble()
        val bgB = (bg and 0xFF).toDouble()
        fun clamp(v: Double) = v.toInt().coerceIn(0, 255)
        return IntArray(n) { idx ->
            if (idx < k) {
                argb(
                    clamp(fgR + rng.nextGaussian() * noise),
                    clamp(fgG + rng.nextGaussian() * noise),
                    clamp(fgB + rng.nextGaussian() * noise)
                )
            } else {
                argb(
                    clamp(bgR + rng.nextGaussian() * 3.0),
                    clamp(bgG + rng.nextGaussian() * 3.0),
                    clamp(bgB + rng.nextGaussian() * 3.0)
                )
            }
        }
    }

    @Test
    fun ninetyPercentSkinWithSensorNoiseKeptOverNinetyPercentForEveryMonkTone() {
        val rng = Random(42L)
        for ((i, hex) in monk.withIndex()) {
            val baseR = ((hex shr 16) and 0xFF).toFloat()
            val baseG = ((hex shr 8) and 0xFF).toFloat()
            val baseB = (hex and 0xFF).toFloat()
            var kept = 0
            var total = 0
            for (cast in casts) for (light in lights) {
                val fgR = (baseR * light * cast[0]).coerceIn(0f, 255f)
                val fgG = (baseG * light * cast[1]).coerceIn(0f, 255f)
                val fgB = (baseB * light * cast[2]).coerceIn(0f, 255f)
                for (bg in backgrounds) {
                    val px = noisyBox(rng, fgR, fgG, fgB, bg, 0.90f, 7.0)
                    val s = SkinTone.ratioSkin(px, SkinTone.GRID, 0, 0, SkinTone.GRID, SkinTone.GRID)
                    if (s < 0f || s >= SkinTone.MIN_SKIN) kept++
                    total++
                }
            }
            val rate = kept.toFloat() / total
            assertTrue("MST ${i + 1} kept rate $rate < 0.90 ($kept/$total)", rate >= 0.90f)
        }
    }

    @Test
    fun denoisedSkinCoversExtremeMonkTonesAndRejectsNonSkin() {
        // MST 1-2 across dim, mid (the old 100..149 luma gap) and bright light
        assertTrue(SkinTone.isDenoisedSkin(246, 237, 228)) // MST 1 @ 1.0
        assertTrue(SkinTone.isDenoisedSkin(135, 130, 125)) // MST 1 @ 0.55 (mid luma)
        assertTrue(SkinTone.isDenoisedSkin(243, 231, 219)) // MST 2 @ 1.0
        // MST 9-10 neutral and magenta-cast
        assertTrue(SkinTone.isDenoisedSkin(58, 49, 42))    // MST 9
        assertTrue(SkinTone.isDenoisedSkin(41, 36, 32))    // MST 10
        assertTrue(SkinTone.isDenoisedSkin(62, 40, 42))    // MST 9 magenta
        assertTrue(SkinTone.isDenoisedSkin(44, 29, 32))    // MST 10 magenta
        // Non-skin colours and neutrals stay rejected
        val nonSkin = listOf(
            Triple(30, 60, 160),   // blue shirt
            Triple(220, 20, 20),   // red shirt
            Triple(255, 140, 0),   // orange
            Triple(20, 120, 60),   // green shirt
            Triple(120, 40, 160),  // purple
            Triple(0, 150, 170),   // teal
            Triple(120, 200, 255), // sky
            Triple(110, 110, 60),  // olive
            Triple(15, 15, 15),    // black
            Triple(128, 128, 128), // gray
            Triple(245, 245, 245), // white
            Triple(70, 80, 95),    // muted blue
            Triple(70, 95, 75),    // muted green
            Triple(150, 158, 174)  // cool gray
        )
        for ((r, g, b) in nonSkin) {
            assertFalse("($r,$g,$b) should not be chromatic skin", SkinTone.isChromaticSkin(r, g, b))
            assertFalse("($r,$g,$b) should not be denoised skin", SkinTone.isDenoisedSkin(r, g, b))
        }
    }

    @Test
    fun clothingWithSkinAtTheNeckIsStillDroppedEvenWithNoise() {
        val rng = Random(7L)
        val shirts = listOf(
            argb(30, 60, 160), argb(220, 20, 20), argb(20, 120, 60), argb(110, 110, 60),
            argb(120, 40, 160), argb(15, 15, 15), argb(245, 245, 245), argb(128, 128, 128),
            argb(45, 45, 45), argb(70, 80, 95), argb(70, 95, 75), argb(150, 158, 174)
        )
        for (shirt in shirts) {
            for (rep in 0 until 10) {
                val px = noisyBox(rng, 198f, 134f, 66f, shirt, 0.33f, 5.0)
                val s = SkinTone.ratioSkin(px, SkinTone.GRID, 0, 0, SkinTone.GRID, SkinTone.GRID)
                assertTrue("shirt $shirt rep $rep share=$s", s in 0f..0.69f)
                assertEquals(
                    MaskRules.SKIP_SKIN,
                    MaskRules.decide(5, 0.90f, 0.05f, s, 0.50f, DetectionTuning.DEFAULT)
                )
            }
        }
    }

    @Test
    fun noisyGrayscaleBoxStillAnswersMinusOne() {
        val rng = Random(99L)
        val px = noisyBox(rng, 120f, 120f, 120f, argb(120, 120, 120), 0.90f, 7.0)
        val s = SkinTone.ratioSkin(px, SkinTone.GRID, 0, 0, SkinTone.GRID, SkinTone.GRID)
        assertEquals(-1f, s, 0f)
        assertEquals(MaskRules.MASK, MaskRules.decide(3, 0.90f, 0.05f, s, 0.32f, DetectionTuning.DEFAULT))
    }

    @Test
    fun killSwitchesStillSelectStrictAndFairRules() {
        val px = IntArray(SkinTone.GRID * SkinTone.GRID) { argb(41, 36, 32) } // MST 10
        assertEquals(-1f, SkinTone.ratioFor(SkinTone.RULE_STRICT, px, SkinTone.GRID, 0, 0, SkinTone.GRID, SkinTone.GRID), 0f)
        assertEquals(-1f, SkinTone.ratioFor(SkinTone.RULE_FAIR, px, SkinTone.GRID, 0, 0, SkinTone.GRID, SkinTone.GRID), 0f)
        assertEquals(1f, SkinTone.ratioFor(SkinTone.RULE_SKIN, px, SkinTone.GRID, 0, 0, SkinTone.GRID, SkinTone.GRID), 0f)
    }
}
