package com.childsafety.engine

import android.graphics.RectF
import com.childsafety.engine.ai.CascadeEvaluationResult
import com.childsafety.engine.ai.ClassificationResult
import com.childsafety.engine.ai.CoordinateTransformer
import com.childsafety.engine.ai.DetectedObject
import com.childsafety.engine.policy.MaskAction
import com.childsafety.engine.policy.ParentalProfile
import com.childsafety.engine.policy.PolicyEngine
import com.childsafety.engine.policy.SafetyCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PolicyEngineTest {

    @Test
    fun testNoChangeSkipsEvaluation() {
        val engine = PolicyEngine(ParentalProfile.CHILD)
        val evaluation = CascadeEvaluationResult(frameSkippedDueToNoChange = true)

        val decision = engine.evaluate(evaluation, 1080, 2400)
        assertFalse(decision.isFullScreenBlocked)
        assertTrue(decision.regionsToMask.isEmpty())
    }

    @Test
    fun testYoungChildBlocksSevereGore() {
        val engine = PolicyEngine(ParentalProfile.YOUNG_CHILD)
        val classification = ClassificationResult(
            categoryProbabilities = mapOf(
                SafetyCategory.GORE to 0.75f,
                SafetyCategory.SAFE to 0.10f
            ),
            maxSuspiciousProbability = 0.75f,
            primaryCategory = SafetyCategory.GORE,
            requiresDeepScan = true,
            latencyMs = 4L
        )

        val evaluation = CascadeEvaluationResult(
            frameSkippedDueToNoChange = false,
            classification = classification
        )

        val decision = engine.evaluate(evaluation, 1080, 2400)
        assertTrue(decision.isFullScreenBlocked)
        assertEquals(SafetyCategory.GORE, decision.triggerCategory)
    }

    @Test
    fun testTeenagerAllowsMildViolence() {
        val engine = PolicyEngine(ParentalProfile.TEENAGER)
        val classification = ClassificationResult(
            categoryProbabilities = mapOf(
                SafetyCategory.VIOLENCE to 0.65f,
                SafetyCategory.SAFE to 0.35f
            ),
            maxSuspiciousProbability = 0.65f,
            primaryCategory = SafetyCategory.VIOLENCE,
            requiresDeepScan = false, // Below teenager 0.85 threshold
            latencyMs = 4L
        )

        val evaluation = CascadeEvaluationResult(
            frameSkippedDueToNoChange = false,
            classification = classification
        )

        val decision = engine.evaluate(evaluation, 1080, 2400)
        assertFalse(decision.isFullScreenBlocked)
        assertTrue(decision.regionsToMask.isEmpty())
    }

    @Test
    fun testMultipleDetectionsCreateMultipleBlockingRegions() {
        val engine = PolicyEngine(ParentalProfile.CHILD)
        val detections = listOf(
            DetectedObject(
                category = SafetyCategory.NUDITY,
                confidence = 0.85f,
                boundingBox = RectF(0.1f, 0.1f, 0.3f, 0.3f)
            ),
            DetectedObject(
                category = SafetyCategory.WEAPONS,
                confidence = 0.80f,
                boundingBox = RectF(0.6f, 0.6f, 0.8f, 0.8f)
            )
        )
        val evaluation = CascadeEvaluationResult(
            frameSkippedDueToNoChange = false,
            detections = detections
        )
        val decision = engine.evaluate(evaluation, 1080, 2400)
        assertFalse(decision.isFullScreenBlocked)
        assertEquals(2, decision.regionsToMask.size)
    }

    @Test
    fun testInferenceFailureHoldsLastDecision() {
        val engine = PolicyEngine(ParentalProfile.STRICT)
        val goodEvaluation = CascadeEvaluationResult(
            frameSkippedDueToNoChange = false,
            detections = listOf(
                DetectedObject(
                    category = SafetyCategory.NUDITY,
                    confidence = 0.9f,
                    boundingBox = RectF(0.2f, 0.2f, 0.5f, 0.5f)
                )
            )
        )
        val healthy = engine.evaluate(goodEvaluation, 1080, 2400)
        assertTrue(healthy.regionsToMask.isNotEmpty())

        // A failed inference frame must NOT be treated as a clean screen:
        // masks must stay up (fail-closed) instead of flickering away.
        val failedEvaluation = CascadeEvaluationResult(
            frameSkippedDueToNoChange = false,
            inferenceFailed = true
        )
        val held = engine.evaluate(failedEvaluation, 1080, 2400)
        assertFalse(held.regionsToMask.isEmpty())
        assertEquals(healthy.regionsToMask.size, held.regionsToMask.size)
    }

    @Test
    fun testFullScreenBlockLatchesDuringGracePeriodThenReleases() {
        val engine = PolicyEngine(ParentalProfile.STRICT)
        val blockEvaluation = CascadeEvaluationResult(
            frameSkippedDueToNoChange = false,
            classification = ClassificationResult(
                categoryProbabilities = mapOf(SafetyCategory.GORE to 0.9f),
                maxSuspiciousProbability = 0.9f,
                primaryCategory = SafetyCategory.GORE,
                requiresDeepScan = true,
                latencyMs = 4L
            )
        )
        val blocked = engine.evaluate(blockEvaluation, 1080, 2400)
        assertTrue(blocked.isFullScreenBlocked)

        // A single clean frame right after the block must not lift it (anti-flicker latch)
        val cleanEvaluation = CascadeEvaluationResult(frameSkippedDueToNoChange = false)
        val stillBlocked = engine.evaluate(cleanEvaluation, 1080, 2400)
        assertTrue(stillBlocked.isFullScreenBlocked)

        // After the grace window expires, the block must release so benign content is usable
        Thread.sleep(1200)
        val released = engine.evaluate(cleanEvaluation, 1080, 2400)
        assertFalse(released.isFullScreenBlocked)
    }

    @Test
    fun testInferenceFailureDoesNotClearFullScreenBlock() {
        val engine = PolicyEngine(ParentalProfile.STRICT)
        val blockEvaluation = CascadeEvaluationResult(
            frameSkippedDueToNoChange = false,
            classification = ClassificationResult(
                categoryProbabilities = mapOf(SafetyCategory.SELF_HARM to 0.8f),
                maxSuspiciousProbability = 0.8f,
                primaryCategory = SafetyCategory.SELF_HARM,
                requiresDeepScan = true,
                latencyMs = 4L
            )
        )
        assertTrue(engine.evaluate(blockEvaluation, 1080, 2400).isFullScreenBlocked)

        // Engine crashes mid-protection: the block must persist, not expose content
        val failedEvaluation = CascadeEvaluationResult(
            frameSkippedDueToNoChange = false,
            inferenceFailed = true
        )
        assertTrue(engine.evaluate(failedEvaluation, 1080, 2400).isFullScreenBlocked)
    }

    // 3.3.0: a screen with nothing masked must not stay open while the analysis keeps failing.
    @Test
    fun prolongedInferenceFailureCoversTheWholeScreenUntilAFrameIsAnalysed() {
        val engine = PolicyEngine(ParentalProfile.STRICT)
        engine.failClosedAfterMs = 100L
        val failed = CascadeEvaluationResult(frameSkippedDueToNoChange = false, inferenceFailed = true)
        val first = engine.evaluate(failed, 1080, 2400)
        assertFalse(first.isFullScreenBlocked)
        assertFalse(first.failClosed)

        Thread.sleep(150)
        val covered = engine.evaluate(failed, 1080, 2400)
        assertTrue(covered.isFullScreenBlocked)
        assertTrue(covered.failClosed)
        assertTrue(engine.hasActiveMasks())
        // An unchanged (skipped) frame keeps the cover.
        assertTrue(engine.evaluate(CascadeEvaluationResult(frameSkippedDueToNoChange = true), 1080, 2400).isFullScreenBlocked)

        // A frame is analysed again: the cover stays for the block grace, then lifts.
        val clean = CascadeEvaluationResult(frameSkippedDueToNoChange = false)
        assertTrue(engine.evaluate(clean, 1080, 2400).isFullScreenBlocked)
        Thread.sleep(1200)
        val released = engine.evaluate(clean, 1080, 2400)
        assertFalse(released.isFullScreenBlocked)
        assertFalse(released.failClosed)

        // The failure clock starts over after a healthy frame.
        assertFalse(engine.evaluate(failed, 1080, 2400).isFullScreenBlocked)
    }

    @Test
    fun shortInferenceFailuresNeverCoverTheScreen() {
        val engine = PolicyEngine(ParentalProfile.STRICT)
        engine.failClosedAfterMs = 300L
        val failed = CascadeEvaluationResult(frameSkippedDueToNoChange = false, inferenceFailed = true)
        val clean = CascadeEvaluationResult(frameSkippedDueToNoChange = false)
        repeat(5) {
            assertFalse(engine.evaluate(failed, 1080, 2400).isFullScreenBlocked)
            Thread.sleep(100)
            assertFalse(engine.evaluate(clean, 1080, 2400).isFullScreenBlocked)
        }
    }
}
