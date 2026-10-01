package com.childsafety.engine.policy

import android.graphics.RectF
import com.childsafety.engine.ai.CascadeEvaluationResult
import com.childsafety.engine.ai.ClassificationResult
import com.childsafety.engine.ai.DetectedObject
import com.childsafety.engine.ai.PreciseSpatialDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PolicyEngineTest {

    private fun rectF(left: Float, top: Float, right: Float, bottom: Float): RectF {
        return RectF(left, top, right, bottom).apply {
            this.left = left
            this.top = top
            this.right = right
            this.bottom = bottom
        }
    }

    @Test
    fun testNoChangeSkipsEvaluation() {
        val engine = PolicyEngine(ParentalProfile.STRICT)
        val evaluation = CascadeEvaluationResult(frameSkippedDueToNoChange = true)

        val decision = engine.evaluate(evaluation, 1080, 2400)
        assertFalse(decision.isFullScreenBlocked)
        assertTrue(decision.regionsToMask.isEmpty())
    }

    @Test
    fun testSevereGoreTriggersFullScreenBlock() {
        val engine = PolicyEngine(ParentalProfile.STRICT)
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
    fun testMultipleDistinctTargetsProduceMultipleDistinctCensorPlates() {
        val engine = PolicyEngine(ParentalProfile.STRICT)
        // Three spatially separate detections across different screen sectors
        val detections = listOf(
            DetectedObject(
                category = SafetyCategory.NUDITY,
                confidence = 0.85f,
                boundingBox = rectF(0.05f, 0.10f, 0.25f, 0.30f)
            ),
            DetectedObject(
                category = SafetyCategory.EXPLICIT_SEXUAL,
                confidence = 0.90f,
                boundingBox = rectF(0.40f, 0.50f, 0.60f, 0.70f)
            ),
            DetectedObject(
                category = SafetyCategory.WEAPONS,
                confidence = 0.75f,
                boundingBox = rectF(0.75f, 0.10f, 0.95f, 0.30f)
            )
        )
        val evaluation = CascadeEvaluationResult(
            frameSkippedDueToNoChange = false,
            detections = detections
        )
        val decision = engine.evaluate(evaluation, 1080, 2400)

        assertFalse(decision.isFullScreenBlocked)
        assertEquals("Three spatially separate detections must produce 3 distinct censor plates", 3, decision.regionsToMask.size)
    }

    @Test
    fun testDirectlyTouchingRegionsAreMildlyGroupedIntoSinglePlate() {
        val engine = PolicyEngine(ParentalProfile.STRICT)
        // Two directly touching/overlapping intimate detections (e.g. adjacent anatomy)
        val detections = listOf(
            DetectedObject(
                category = SafetyCategory.NUDITY,
                confidence = 0.80f,
                boundingBox = rectF(0.30f, 0.40f, 0.45f, 0.55f)
            ),
            DetectedObject(
                category = SafetyCategory.NUDITY,
                confidence = 0.85f,
                boundingBox = rectF(0.42f, 0.40f, 0.57f, 0.55f)
            )
        )
        val evaluation = CascadeEvaluationResult(
            frameSkippedDueToNoChange = false,
            detections = detections
        )
        val decision = engine.evaluate(evaluation, 1080, 2400)

        assertFalse(decision.isFullScreenBlocked)
        assertEquals("Directly touching regions must mildly group into a single compact plate", 1, decision.regionsToMask.size)
        val mergedRegion = decision.regionsToMask[0]
        assertEquals(0.85f, mergedRegion.confidence, 0.001f)
    }

    @Test
    fun testDistantRegionsDoNotMergeDueToCompactnessConstraint() {
        val engine = PolicyEngine(ParentalProfile.STRICT)
        // Two regions with gap between them: union box would cover innocent space
        val detections = listOf(
            DetectedObject(
                category = SafetyCategory.EXPLICIT_SEXUAL,
                confidence = 0.75f,
                boundingBox = rectF(0.10f, 0.10f, 0.25f, 0.25f)
            ),
            DetectedObject(
                category = SafetyCategory.EXPLICIT_SEXUAL,
                confidence = 0.80f,
                boundingBox = rectF(0.70f, 0.70f, 0.85f, 0.85f)
            )
        )
        val evaluation = CascadeEvaluationResult(
            frameSkippedDueToNoChange = false,
            detections = detections
        )
        val decision = engine.evaluate(evaluation, 1080, 2400)

        assertFalse(decision.isFullScreenBlocked)
        assertEquals("Distant regions must not merge into one giant plate", 2, decision.regionsToMask.size)
    }

    @Test
    fun testSensitiveDetectionThresholdsAreAccepted() {
        // 1. Explicit Sexual threshold is 0.30f
        val explicitAt30 = CascadeEvaluationResult(
            frameSkippedDueToNoChange = false,
            detections = listOf(DetectedObject(SafetyCategory.EXPLICIT_SEXUAL, 0.30f, rectF(0.2f, 0.2f, 0.4f, 0.4f)))
        )
        val explicitBelow30 = CascadeEvaluationResult(
            frameSkippedDueToNoChange = false,
            detections = listOf(DetectedObject(SafetyCategory.EXPLICIT_SEXUAL, 0.29f, rectF(0.2f, 0.2f, 0.4f, 0.4f)))
        )
        assertEquals("EXPLICIT_SEXUAL at 0.30f must be accepted", 1, PolicyEngine(ParentalProfile.STRICT).evaluate(explicitAt30, 1080, 2400).regionsToMask.size)
        assertEquals("EXPLICIT_SEXUAL below 0.30f must be rejected", 0, PolicyEngine(ParentalProfile.STRICT).evaluate(explicitBelow30, 1080, 2400).regionsToMask.size)

        // 2. Nudity threshold is 0.32f
        val nudityAt32 = CascadeEvaluationResult(
            frameSkippedDueToNoChange = false,
            detections = listOf(DetectedObject(SafetyCategory.NUDITY, 0.32f, rectF(0.2f, 0.2f, 0.4f, 0.4f)))
        )
        val nudityBelow32 = CascadeEvaluationResult(
            frameSkippedDueToNoChange = false,
            detections = listOf(DetectedObject(SafetyCategory.NUDITY, 0.31f, rectF(0.2f, 0.2f, 0.4f, 0.4f)))
        )
        assertEquals("NUDITY at 0.32f must be accepted", 1, PolicyEngine(ParentalProfile.STRICT).evaluate(nudityAt32, 1080, 2400).regionsToMask.size)
        assertEquals("NUDITY below 0.32f must be rejected", 0, PolicyEngine(ParentalProfile.STRICT).evaluate(nudityBelow32, 1080, 2400).regionsToMask.size)

        // 3. Secondary category (VIOLENCE) threshold is 0.35f
        val violenceAt35 = CascadeEvaluationResult(
            frameSkippedDueToNoChange = false,
            detections = listOf(DetectedObject(SafetyCategory.VIOLENCE, 0.35f, rectF(0.2f, 0.2f, 0.4f, 0.4f)))
        )
        val violenceBelow35 = CascadeEvaluationResult(
            frameSkippedDueToNoChange = false,
            detections = listOf(DetectedObject(SafetyCategory.VIOLENCE, 0.34f, rectF(0.2f, 0.2f, 0.4f, 0.4f)))
        )
        assertEquals("VIOLENCE at 0.35f must be accepted", 1, PolicyEngine(ParentalProfile.STRICT).evaluate(violenceAt35, 1080, 2400).regionsToMask.size)
        assertEquals("VIOLENCE below 0.35f must be rejected", 0, PolicyEngine(ParentalProfile.STRICT).evaluate(violenceBelow35, 1080, 2400).regionsToMask.size)
    }

    @Test
    fun testPreciseSpatialDetectorPerClassThresholdsInSensitiveRange() {
        assertEquals(0.30f, PreciseSpatialDetector.getPerClassThreshold(4), 0.001f) // FEMALE_GENITALIA_EXPOSED
        assertEquals(0.30f, PreciseSpatialDetector.getPerClassThreshold(14), 0.001f) // MALE_GENITALIA_EXPOSED
        assertEquals(0.30f, PreciseSpatialDetector.getPerClassThreshold(6), 0.001f) // ANUS_EXPOSED

        assertEquals(0.32f, PreciseSpatialDetector.getPerClassThreshold(3), 0.001f) // FEMALE_BREAST_EXPOSED
        assertEquals(0.32f, PreciseSpatialDetector.getPerClassThreshold(2), 0.001f) // BUTTOCKS_EXPOSED

        assertEquals(0.34f, PreciseSpatialDetector.getPerClassThreshold(0), 0.001f) // FEMALE_GENITALIA_COVERED
        assertEquals(0.34f, PreciseSpatialDetector.getPerClassThreshold(15), 0.001f) // ANUS_COVERED

        assertEquals(0.34f, PreciseSpatialDetector.getPerClassThreshold(16), 0.001f) // FEMALE_BREAST_COVERED
        assertEquals(0.34f, PreciseSpatialDetector.getPerClassThreshold(17), 0.001f) // BUTTOCKS_COVERED

        assertEquals(0.35f, PreciseSpatialDetector.getPerClassThreshold(5), 0.001f) // MALE_BREAST_EXPOSED
        assertEquals(0.35f, PreciseSpatialDetector.getPerClassThreshold(13), 0.001f) // BELLY_EXPOSED
        assertEquals(0.35f, PreciseSpatialDetector.getPerClassThreshold(99), 0.001f) // default
    }

    @Test
    fun testParentalProfileDefaultStrictValues() {
        val profile = ParentalProfile.defaultStrictProfile()
        assertEquals(0.30f, profile.rules[SafetyCategory.EXPLICIT_SEXUAL]?.threshold ?: 0f, 0.001f)
        assertEquals(0.32f, profile.rules[SafetyCategory.NUDITY]?.threshold ?: 0f, 0.001f)
        assertEquals(0.30f, profile.rules[SafetyCategory.GORE]?.threshold ?: 0f, 0.001f)
        assertEquals(0.35f, profile.rules[SafetyCategory.VIOLENCE]?.threshold ?: 0f, 0.001f)
        assertEquals(0.35f, profile.rules[SafetyCategory.DRUGS]?.threshold ?: 0f, 0.001f)
        assertEquals(0.35f, profile.rules[SafetyCategory.WEAPONS]?.threshold ?: 0f, 0.001f)
        assertEquals(0.35f, profile.rules[SafetyCategory.GAMBLING]?.threshold ?: 0f, 0.001f)
        assertEquals(0.35f, profile.rules[SafetyCategory.DANGEROUS_ACTIVITIES]?.threshold ?: 0f, 0.001f)
    }
}
