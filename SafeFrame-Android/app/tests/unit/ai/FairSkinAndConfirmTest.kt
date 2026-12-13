package com.childsafety.engine

import com.childsafety.engine.ai.DetectionTuning
import com.childsafety.engine.ai.MaskRules
import com.childsafety.engine.ai.SkinTone
import com.childsafety.engine.ai.TemporalConfirm
import com.childsafety.engine.config.RemoteConfig
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 3.1.0: the fair skin share (every skin tone, only confidently non-skin colour drops a box) and
 * the "2 of the last 3 frames" confirmation, with their kill switches. Colour swatches only: no
 * image of a person is used or generated (tools/eval/skin_fairness.py measures the same rule).
 */
class FairSkinAndConfirmTest {

    private fun argb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    private fun hex(h: Int) = argb((h shr 16) and 0xFF, (h shr 8) and 0xFF, h and 0xFF)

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

    private fun shareOf(rule: Int, px: IntArray) = SkinTone.ratioFor(rule, px, 24, 0, 0, 24, 24)

    /** 3.1.0 minimums (torso 0.30, others 0.20): this file tests the 3.1.0 rules, kept as switches. */
    private fun dropped(share: Float, min: Float = 0.30f) = share >= 0f && share < min

    private val backgrounds = listOf(
        argb(245, 245, 245), argb(15, 15, 15), argb(40, 80, 200), argb(40, 140, 60),
        argb(200, 30, 40), argb(225, 205, 175), argb(120, 80, 50), argb(25, 30, 60)
    )

    @Test
    fun everyMonkToneSurvivesTheFairRuleInNeutralLight() {
        for ((i, tone) in monk.withIndex()) for (light in floatArrayOf(0.85f, 1.0f)) for (bg in backgrounds) {
            val px = box(scaled(tone, light), bg, skinRows = 16) // 2/3 of the box is skin
            assertFalse("MST ${i + 1} at $light dropped", dropped(shareOf(SkinTone.RULE_FAIR, px)))
        }
    }

    @Test
    fun theStrictRuleIsUnchangedAndMissedTheDarkestTones() {
        // 3.0.0 behaviour kept for the kill switch: MST 9 on a blue background had no skin at all.
        val px = box(hex(monk[8]), argb(40, 80, 200), skinRows = 16)
        assertEquals(0f, shareOf(SkinTone.RULE_STRICT, px), 0f)
        assertTrue(dropped(shareOf(SkinTone.RULE_STRICT, px)))
        assertFalse(dropped(shareOf(SkinTone.RULE_FAIR, px)))
        assertEquals(SkinTone.ratio(px, 24, 0, 0, 24, 24), shareOf(SkinTone.RULE_STRICT, px), 0f)
    }

    @Test
    fun darkSkinInShadeIsSkinButNeutralAndCoolDarksAreNot() {
        assertTrue(SkinTone.isDarkSkin(58, 49, 42))   // MST 9
        assertTrue(SkinTone.isDarkSkin(41, 36, 32))   // MST 10
        assertTrue(SkinTone.isDarkSkin(55, 30, 20))   // MST 7 in deep shade (failed y > 40)
        assertFalse(SkinTone.isDarkSkin(18, 18, 18))  // #121212 dark mode
        assertFalse(SkinTone.isDarkSkin(28, 27, 31))  // Material dark surface (cool)
        assertFalse(SkinTone.isDarkSkin(25, 30, 60))  // navy
        assertFalse(SkinTone.isDarkSkin(30, 60, 35))  // dark green
        assertFalse(SkinTone.isDarkSkin(90, 20, 30))  // maroon (b > g)
        assertFalse(SkinTone.isDarkSkin(5, 4, 3))     // black
        assertFalse(SkinTone.isDarkSkin(160, 120, 90)) // bright: the YCbCr box decides
    }

    @Test
    fun saturatedClothingIsStillDropped() {
        // What the skin filter is for: a coloured shirt with a little skin at the neck.
        for (shirt in listOf(argb(30, 60, 160), argb(220, 20, 20), argb(255, 140, 0), argb(20, 120, 60))) {
            val px = box(hex(monk[4]), shirt, skinRows = 4)
            val share = shareOf(SkinTone.RULE_FAIR, px)
            assertTrue("shirt $shirt kept", dropped(share, 0.20f))
            assertEquals(MaskRules.SKIP_SKIN, MaskRules.decide(16, 0.6f, 0.05f, share, 0.38f, DetectionTuning.DEFAULT))
        }
    }

    @Test
    fun grayBoxStillAnswersMinusOne() {
        val px = IntArray(24 * 24) { argb(128, 128, 128) }
        assertEquals(-1f, shareOf(SkinTone.RULE_FAIR, px), 0f)
        assertEquals(-1f, shareOf(SkinTone.RULE_STRICT, px), 0f)
        assertEquals(-1f, SkinTone.ratioFair(px, 24, 3, 3, 3, 9), 0f) // empty box
    }

    private val margin = TemporalConfirm.DEFAULT_MARGIN

    @Test
    fun twoOfTheLastThreeConfirmsAHitWithAGap() {
        for (window in intArrayOf(1, 2)) {
            val t = TemporalConfirm()
            t.begin(0); t.add(3, 0.1f, 0.1f, 0.3f, 0.3f); t.end()   // hit
            t.begin(200); t.end()                                    // dipped under the threshold
            t.begin(400)
            val waits = t.mustWait(3, 0.40f, 0.32f, margin, 0.1f, 0.1f, 0.3f, 0.3f, window)
            // Window 1 (3.0.0, the kill switch) never masks an A, -, A pattern; window 2 does.
            assertEquals("window $window", window == 1, waits)
        }
    }

    @Test
    fun consecutiveHitsAreConfirmedAsEarlyAsBefore() {
        val t = TemporalConfirm()
        t.begin(0)
        assertTrue(t.mustWait(3, 0.40f, 0.32f, margin, 0.1f, 0.1f, 0.3f, 0.3f, 2))
        t.add(3, 0.1f, 0.1f, 0.3f, 0.3f); t.end()
        t.begin(200)
        assertFalse(t.mustWait(3, 0.40f, 0.32f, margin, 0.1f, 0.1f, 0.3f, 0.3f, 2))
    }

    @Test
    fun aHitThreeFramesBackOrTooOldDoesNotConfirm() {
        val t = TemporalConfirm()
        t.begin(0); t.add(3, 0.1f, 0.1f, 0.3f, 0.3f); t.end()
        t.begin(200); t.end()
        t.begin(400); t.end()
        t.begin(600)
        assertTrue(t.mustWait(3, 0.40f, 0.32f, margin, 0.1f, 0.1f, 0.3f, 0.3f, 2))

        val u = TemporalConfirm()
        u.begin(0); u.add(3, 0.1f, 0.1f, 0.3f, 0.3f); u.end()
        u.begin(1_000); u.end()
        u.begin(1_000 + TemporalConfirm.MAX_GAP_MS) // prev2 is older than the gap
        assertTrue(u.mustWait(3, 0.40f, 0.32f, margin, 0.1f, 0.1f, 0.3f, 0.3f, 2))
    }

    @Test
    fun aFailedFrameForgetsBothEarlierFrames() {
        val t = TemporalConfirm()
        t.begin(0); t.add(3, 0.1f, 0.1f, 0.3f, 0.3f); t.end()
        t.begin(200); t.add(3, 0.1f, 0.1f, 0.3f, 0.3f); t.end()
        t.reset()
        t.begin(400)
        assertTrue(t.mustWait(3, 0.40f, 0.32f, margin, 0.1f, 0.1f, 0.3f, 0.3f, 2))
    }

    @Test
    fun defaultsAndKillSwitches() {
        // 3.2.0: the default is the skin-coloured share; 2 and 1 stay as switches.
        assertEquals(SkinTone.RULE_SKIN, DetectionTuning.DEFAULT.skinRule)
        assertEquals(SkinTone.RULE_FAIR, RemoteConfig.parse(JSONObject("{\"skinRule\":2}")).skinRule)
        assertEquals(2, DetectionTuning.DEFAULT.confirmWindow)
        val off = RemoteConfig.parse(JSONObject("""{"skinRule":1,"confirmWindow":1}"""))
        assertEquals(SkinTone.RULE_STRICT, off.skinRule)
        assertEquals(1, off.confirmWindow)
        val hostile = RemoteConfig.parse(JSONObject("""{"skinRule":7,"confirmWindow":9}"""))
        assertEquals(SkinTone.RULE_SKIN, hostile.skinRule)
        assertEquals(TemporalConfirm.MAX_WINDOW, hostile.confirmWindow)
        assertEquals(1, RemoteConfig.parse(JSONObject("""{"confirmWindow":0}""")).confirmWindow)
        assertEquals(DetectionTuning.DEFAULT, RemoteConfig.parse(JSONObject("""{"skinRule":"x","confirmWindow":null}""")))
    }
}
