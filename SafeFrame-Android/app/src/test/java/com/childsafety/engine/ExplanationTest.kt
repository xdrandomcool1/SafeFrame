package com.childsafety.engine

import android.graphics.RectF
import com.childsafety.engine.ai.BoxExplanation
import com.childsafety.engine.ai.DetectionTuning
import com.childsafety.engine.ai.Explanation
import com.childsafety.engine.ai.MaskRules
import com.childsafety.engine.ai.SizeRule
import com.childsafety.engine.ai.SkinTone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExplanationTest {

    private val d = DetectionTuning.DEFAULT

    private fun box(
        cls: Int = 16,
        score: Float = 0.9f,
        area: Float = 0.05f,
        skin: Float = 1f,
        threshold: Float = 0.38f,
        required: Float = -1f,
        aspect: Float = 1f,
        decision: Int = MaskRules.MASK
    ) = BoxExplanation(cls, score, area, skin, threshold, required, aspect, decision, RectF(0f, 0f, 1f, 1f))

    /**
     * Exactly what `PreciseSpatialDetector.finish()` builds: [MaskRules.decide] makes the decision
     * and `required` is the [SizeRule] threshold the box had to beat.
     */
    private fun explain(
        cls: Int,
        score: Float,
        area: Float,
        skin: Float,
        threshold: Float,
        aspect: Float = 1f,
        spread: Float = -1f,
        edgeDensity: Float = -1f,
        chrome: Boolean = false
    ): BoxExplanation {
        // 3.2.0: finish() raises the class threshold to MaskRules.MIN_MASK_SCORE first.
        val th = MaskRules.floorThreshold(threshold)
        val decision = MaskRules.decide(cls, score, area, skin, th, d, aspect, spread, edgeDensity, chrome)
        return BoxExplanation(
            classId = cls, score = score, area = area, skin = skin, threshold = th,
            required = SizeRule.threshold(th, area, d), aspect = aspect,
            decision = decision, box = RectF(0.1f, 0.1f, 0.5f, 0.5f)
        )
    }

    // --- tokens ---

    @Test
    fun everyDecisionCodeHasItsOwnToken() {
        assertEquals("mask", Explanation.decisionToken(MaskRules.MASK))
        assertEquals("below", Explanation.decisionToken(MaskRules.BELOW))
        assertEquals("skin", Explanation.decisionToken(MaskRules.SKIP_SKIN))
        assertEquals("size", Explanation.decisionToken(MaskRules.SKIP_SIZE))
        assertEquals("wait", Explanation.decisionToken(MaskRules.SKIP_UNCONFIRMED))
        assertEquals("shape", Explanation.decisionToken(MaskRules.SKIP_SHAPE))
        assertEquals("huge", Explanation.decisionToken(MaskRules.SKIP_HUGE))
        assertEquals("aspect", Explanation.decisionToken(MaskRules.SKIP_ASPECT))
        assertEquals("flat", Explanation.decisionToken(MaskRules.SKIP_FLAT))
        assertEquals("edge", Explanation.decisionToken(MaskRules.SKIP_EDGE))
        assertEquals("chrome", Explanation.decisionToken(MaskRules.SKIP_CHROME))
    }

    @Test
    fun outOfRangeCodesAreUnknown() {
        assertEquals("unknown", Explanation.decisionToken(-1))
        assertEquals("unknown", Explanation.decisionToken(11))
        assertEquals("unknown", Explanation.decisionToken(99))
        assertEquals("unknown", Explanation.decisionToken(255))
    }

    @Test
    fun tokensListEveryReachableTokenExactlyOnce() {
        // No duplicates, and "unknown" is not a bucket: the histogram has no room for it.
        assertEquals(Explanation.TOKENS.size, Explanation.TOKENS.toSet().size)
        assertFalse(Explanation.TOKENS.contains("unknown"))
        // No orphans: every listed token is the answer of at least one code, and no code answers
        // with a token that is not listed. Decisions are logged as a byte, so the range is 0..255.
        val reachable = (0..255).map { Explanation.decisionToken(it) }.filter { it != "unknown" }.toSet()
        assertEquals(Explanation.TOKENS.toSet(), reachable)
    }

    // --- BoxExplanation ---

    @Test
    fun classNameIsTheNudeNetLabelOrAQuestionMark() {
        assertEquals("BREAST", box(cls = 3).className)
        assertEquals("MALE_CHEST", box(cls = 5).className)
        assertEquals("BREAST_COVERED", box(cls = 16).className)
        assertEquals("GENITALIA_F", box(cls = 4).className)
        assertEquals("?", box(cls = 18).className)
        assertEquals("?", box(cls = -1).className)
        assertEquals("?", box(cls = 999).className)
    }

    @Test
    fun maskedFollowsTheMaskConstant() {
        assertTrue(box(decision = MaskRules.MASK).masked)
        assertFalse(box(decision = MaskRules.SKIP_SKIN).masked)
        assertFalse(box(decision = MaskRules.BELOW).masked)
    }

    @Test
    fun alwaysMaskedOnlyForBareGenitaliaAndAnusAtTheHighScore() {
        for (cls in intArrayOf(4, 14, 6)) {
            assertTrue("cls $cls at 0.80", box(cls = cls, score = 0.80f, decision = MaskRules.MASK).alwaysMasked)
            assertTrue("cls $cls at 0.95", box(cls = cls, score = 0.95f, decision = MaskRules.MASK).alwaysMasked)
            // Just under the line the ordinary rules decided, not the explicit short-cut.
            assertFalse("cls $cls at 0.79", box(cls = cls, score = 0.79f, decision = MaskRules.MASK).alwaysMasked)
            // Not masked at all: nothing "always" about it.
            assertFalse("cls $cls skipped", box(cls = cls, score = 0.95f, decision = MaskRules.SKIP_SKIN).alwaysMasked)
        }
        // Masked for another reason: a covered breast at 0.99 is not the explicit short-cut.
        assertFalse(box(cls = 16, score = 0.99f, decision = MaskRules.MASK).alwaysMasked)
        assertFalse(box(cls = 3, score = 0.99f, decision = MaskRules.MASK).alwaysMasked)
    }

    // --- the one-line verdict ---

    @Test
    fun belowReportsTheScoreAgainstTheRequiredScore() {
        val e = box(score = 0.31f, threshold = 0.32f, required = 0.32f, decision = MaskRules.BELOW)
        assertEquals(0.32f, Explanation.thresholdFor(e, SkinTone.MIN_SKIN), 0f)
        assertEquals(0.31f, Explanation.measuredFor(e), 0f)
    }

    @Test
    fun skipSizeReportsTheScoreAgainstTheSizeRule() {
        val e = box(cls = 16, score = 0.50f, area = 0.005f, threshold = 0.38f, required = 0.58f, decision = MaskRules.SKIP_SIZE)
        assertEquals(0.58f, Explanation.thresholdFor(e, SkinTone.MIN_SKIN), 0f)
        assertEquals(0.50f, Explanation.measuredFor(e), 0f)
        // Without a known size-rule threshold the class threshold is the honest fallback.
        assertEquals(0.38f, Explanation.thresholdFor(e.copy(required = -1f), SkinTone.MIN_SKIN), 0f)
    }

    @Test
    fun skipSkinReportsTheSkinShareAgainstTheMinimum() {
        val e = box(cls = 5, score = 0.70f, skin = 0.05f, decision = MaskRules.SKIP_SKIN)
        val minSkin = SkinTone.minSkinFor(5)
        assertEquals(SkinTone.MIN_SKIN_TORSO, Explanation.thresholdFor(e, minSkin), 0f)
        assertEquals(0.05f, Explanation.measuredFor(e), 0f)
    }

    @Test
    fun skipShapeAndAspectReportTheAspectAgainstTheClassLimit() {
        val shape = box(cls = 5, aspect = 8f, decision = MaskRules.SKIP_SHAPE)
        assertEquals(MaskRules.MAX_ASPECT, Explanation.thresholdFor(shape, SkinTone.MIN_SKIN), 0f)
        assertEquals(8f, Explanation.measuredFor(shape), 0f)
        // The per-class limit, not the global one: a covered breast stops at 4:1.
        val aspect = box(cls = 16, aspect = 5f, decision = MaskRules.SKIP_ASPECT)
        assertEquals(MaskRules.MAX_ASPECT_WIDE, Explanation.thresholdFor(aspect, SkinTone.MIN_SKIN), 0f)
        assertEquals(MaskRules.maxAspectFor(16), Explanation.thresholdFor(aspect, SkinTone.MIN_SKIN), 0f)
        assertEquals(5f, Explanation.measuredFor(aspect), 0f)
    }

    @Test
    fun maskAndReasonlessSkipsHaveNoNumber() {
        listOf(
            box(decision = MaskRules.MASK),
            box(decision = MaskRules.SKIP_UNCONFIRMED),
            box(decision = MaskRules.SKIP_CHROME),
            box(decision = MaskRules.SKIP_FLAT),
            box(decision = MaskRules.SKIP_EDGE)
        ).forEach { e ->
            assertEquals("decision ${e.decision}", -1f, Explanation.thresholdFor(e, SkinTone.MIN_SKIN), 0f)
            assertEquals("decision ${e.decision}", -1f, Explanation.measuredFor(e), 0f)
        }
        // The huge-box rule reports the area it measured; its limit is a constant, not a number
        // this API hands out.
        val huge = box(cls = 16, area = 0.50f, decision = MaskRules.SKIP_HUGE)
        assertEquals(-1f, Explanation.thresholdFor(huge, SkinTone.MIN_SKIN), 0f)
        assertEquals(0.50f, Explanation.measuredFor(huge), 0f)
    }

    // --- cross-check against MaskRules.decide: the Proof Room must tell the truth ---

    private data class Case(
        val name: String,
        val cls: Int,
        val score: Float,
        val area: Float,
        val skin: Float,
        val threshold: Float,
        val token: String,
        val aspect: Float = 1f,
        val spread: Float = -1f,
        val edge: Float = -1f,
        val chrome: Boolean = false
    )

    @Test
    fun theTokenMatchesWhatDecideActuallyDecided() {
        listOf(
            // Under its class threshold.
            Case("below", 16, 0.30f, 0.05f, 1f, 0.38f, "below"),
            // Masked (at the 0.45 floor).
            Case("mask", 16, 0.45f, 0.05f, 1f, 0.38f, "mask"),
            // Over the threshold, too little skin (a shirt over a chest).
            Case("skin", 5, 0.70f, 0.05f, 0.05f, 0.50f, "skin"),
            // Over the class threshold (raised to 0.45), under the size rule (0.55 for 0.1 % box).
            Case("size", 16, 0.50f, 0.001f, 1f, 0.38f, "size"),
            // A body part covering half the screen: a detector bug.
            Case("huge", 16, 0.90f, 0.50f, 1f, 0.38f, "huge"),
            // An 8:1 strip: a text line, whatever the class.
            Case("shape", 5, 0.90f, 0.05f, 1f, 0.50f, "shape", aspect = 8f),
            // 5:1 passes the global rule but not the per-class one.
            Case("aspect", 16, 0.90f, 0.05f, 1f, 0.38f, "aspect", aspect = 5f),
            // In the status bar.
            Case("chrome", 16, 0.90f, 0.02f, 1f, 0.38f, "chrome", chrome = true),
            // Small, skin-coloured and perfectly flat: a printed shirt.
            Case("flat", 5, 0.85f, 0.005f, 1f, 0.50f, "flat", spread = 1f),
            // Small and full of edges: text or an icon.
            Case("edge", 5, 0.85f, 0.005f, 1f, 0.50f, "edge", edge = 0.80f)
        ).forEach { c ->
            val e = explain(c.cls, c.score, c.area, c.skin, c.threshold, c.aspect, c.spread, c.edge, c.chrome)
            assertEquals(c.name, c.token, Explanation.decisionToken(e.decision))

            val required = Explanation.thresholdFor(e, SkinTone.minSkinFor(c.cls))
            val measured = Explanation.measuredFor(e)
            when (e.decision) {
                // Masked, or skipped for a reason with no number to compare.
                MaskRules.MASK, MaskRules.SKIP_UNCONFIRMED, MaskRules.SKIP_CHROME,
                MaskRules.SKIP_FLAT, MaskRules.SKIP_EDGE -> {
                    assertEquals("${c.name}: no limit", -1f, required, 0f)
                    assertEquals("${c.name}: no measurement", -1f, measured, 0f)
                }
                MaskRules.SKIP_HUGE -> {
                    assertEquals("${c.name}: area is the measurement", e.area, measured, 0f)
                    assertEquals("${c.name}: no numeric limit", -1f, required, 0f)
                }
                // A maximum: the measured aspect must be over it.
                MaskRules.SKIP_SHAPE, MaskRules.SKIP_ASPECT ->
                    assertTrue("${c.name}: aspect $measured not over $required", measured > required)
                // A minimum: the measured value must be under it.
                else -> assertTrue("${c.name}: $measured not below $required", measured < required)
            }
        }
    }

    @Test
    fun aStrongExplicitBoxIsMarkedAlwaysMaskedByDecideItself() {
        for (cls in intArrayOf(4, 14, 6)) {
            // Tiny and colourless: the explicit short-cut alone keeps it masked.
            val e = explain(cls, 0.85f, 0.002f, 0f, 0.30f)
            assertEquals("cls $cls", MaskRules.MASK, e.decision)
            assertTrue("cls $cls", e.alwaysMasked)
        }
        // Under the short-cut the ordinary rules decide, and the trace says so.
        val weak = explain(4, 0.79f, 0.05f, 0.05f, 0.30f)
        assertEquals(MaskRules.SKIP_SKIN, weak.decision)
        assertFalse(weak.alwaysMasked)
    }
}
