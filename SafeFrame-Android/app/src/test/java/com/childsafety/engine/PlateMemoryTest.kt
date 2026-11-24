package com.childsafety.engine

import android.graphics.Rect
import android.graphics.RectF
import com.childsafety.engine.ai.DetectedObject
import com.childsafety.engine.ai.DetectionTuning
import com.childsafety.engine.ai.PlateMemory
import com.childsafety.engine.ai.ScrollEstimator
import com.childsafety.engine.policy.MaskAction
import com.childsafety.engine.policy.PolicyEngine
import com.childsafety.engine.policy.ResolvedMaskRegion
import com.childsafety.engine.policy.SafetyCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlateMemoryTest {

    private fun box(l: Float, t: Float, r: Float, b: Float) = RectF().also { it.left = l; it.top = t; it.right = r; it.bottom = b }

    private fun det(cls: Int, score: Float, l: Float, t: Float, r: Float, b: Float, threshold: Float = 0.38f) =
        DetectedObject(SafetyCategory.NUDITY, score, box(l, t, r, b), cls, skin = 0.5f, threshold = threshold)

    private val black = { _: RectF -> 1f }
    private val visible = { _: RectF -> 0f }

    @Test
    fun boxUnderOurPlateIsHeldWhileTheModelSeesOnlyBlack() {
        val m = PlateMemory()
        assertEquals(1, m.merge(listOf(det(3, 0.7f, 0.2f, 0.2f, 0.5f, 0.5f)), 0, sceneCut = false, blackShare = black).size)
        // Next analysis: the model sees our black plate, finds nothing; the box stays masked.
        val held = m.merge(emptyList(), 1_000, sceneCut = false, blackShare = black)
        assertEquals(1, held.size)
        assertEquals(3, held[0].classId)
    }

    @Test
    fun heldBoxGoesWhenThePlateIsNotThereOrTooOldOrSceneCut() {
        val m = PlateMemory()
        m.merge(listOf(det(3, 0.7f, 0.2f, 0.2f, 0.5f, 0.5f)), 0, false, blackShare = black)
        assertEquals(0, m.merge(emptyList(), 500, false, blackShare = visible).size)

        m.merge(listOf(det(3, 0.7f, 0.2f, 0.2f, 0.5f, 0.5f)), 0, false, blackShare = black)
        assertEquals(0, m.merge(emptyList(), PlateMemory.HOLD_MAX_MS + 1, false, blackShare = black).size)

        m.merge(listOf(det(3, 0.7f, 0.2f, 0.2f, 0.5f, 0.5f)), 0, false, blackShare = black)
        assertEquals(0, m.merge(emptyList(), 500, sceneCut = true, blackShare = black).size)
        assertEquals(0, m.size)
    }

    @Test
    fun aNewDetectionRefreshesTheHeldBoxInsteadOfDuplicatingIt() {
        val m = PlateMemory()
        m.merge(listOf(det(3, 0.7f, 0.2f, 0.2f, 0.5f, 0.5f)), 0, false, blackShare = black)
        val out = m.merge(listOf(det(3, 0.8f, 0.21f, 0.2f, 0.5f, 0.52f)), 20_000, false, blackShare = black)
        assertEquals(1, out.size)
        assertEquals(0.8f, out[0].confidence, 0f)
        // Refreshed: still held 20 s after the refresh.
        assertEquals(1, m.merge(emptyList(), 39_000, false, blackShare = black).size)
    }

    @Test
    fun boxesFollowTheScrollAndLeaveOffScreen() {
        val m = PlateMemory()
        m.merge(listOf(det(3, 0.7f, 0.2f, 0.2f, 0.5f, 0.3f)), 0, false, blackShare = black)
        m.shift(-0.1f)
        var seen: RectF? = null
        m.merge(emptyList(), 100, false) { seen = it; 1f }
        // Sampled 15% inside the shifted box (0.1..0.2).
        assertEquals(0.115f, seen!!.top, 0.0001f)
        m.shift(-0.5f)
        assertEquals(0, m.size)
    }

    @Test
    fun confirmationDelaysOnlyLowCoveredBoxesWhenSwitchedOn() {
        val m = PlateMemory()
        val covered = det(16, 0.45f, 0.1f, 0.1f, 0.4f, 0.4f, threshold = 0.38f)
        // Off (default): masked at once.
        assertEquals(1, m.merge(listOf(covered), 0, false, confirmFrames = 1, blackShare = visible).size)

        val m2 = PlateMemory()
        assertEquals(0, m2.merge(listOf(covered), 0, false, confirmFrames = 2, blackShare = visible).size)
        assertEquals(1, m2.merge(listOf(covered), 200, false, confirmFrames = 2, blackShare = visible).size)

        // Bare classes and confident covered boxes never wait.
        val m3 = PlateMemory()
        assertEquals(1, m3.merge(listOf(det(4, 0.45f, 0.1f, 0.1f, 0.4f, 0.4f, 0.30f)), 0, false, confirmFrames = 2, blackShare = visible).size)
        assertEquals(1, m3.merge(listOf(det(16, 0.9f, 0.6f, 0.6f, 0.9f, 0.9f)), 0, false, confirmFrames = 2, blackShare = visible).size)

        // A pending box seen again too late starts over.
        val m4 = PlateMemory()
        m4.merge(listOf(covered), 0, false, confirmFrames = 2, blackShare = visible)
        assertEquals(0, m4.merge(listOf(covered), PlateMemory.PENDING_MAX_MS + 10, false, confirmFrames = 2, blackShare = visible).size)
    }

    // --- ScrollEstimator ---

    private fun texture(y: Int) = 60 + ((y * 37) % 101) + (y % 7) * 9

    @Test
    fun scrollIsFoundInBothDirections() {
        val e = ScrollEstimator(200)
        for (y in 0 until 200) e.profile[y] = texture(y)
        assertEquals(0, e.estimate())
        // Content moved up by 12 rows: row y now shows what was at y + 12.
        for (y in 0 until 200) e.profile[y] = texture(y + 12)
        assertEquals(12, e.estimate())
        for (y in 0 until 200) e.profile[y] = texture(y + 5)
        assertEquals(-7, e.estimate())
    }

    @Test
    fun aStillFrameOrFlatContentIsNoScroll() {
        val e = ScrollEstimator(200)
        for (y in 0 until 200) e.profile[y] = texture(y)
        e.estimate()
        for (y in 0 until 200) e.profile[y] = texture(y)
        assertEquals(0, e.estimate())
        val flat = ScrollEstimator(200)
        for (y in 0 until 200) flat.profile[y] = 120
        flat.estimate()
        for (y in 0 until 200) flat.profile[y] = 121
        assertEquals(0, flat.estimate())
    }

    @Test
    fun blackPlateRowsAreIgnored() {
        val e = ScrollEstimator(200)
        for (y in 0 until 200) e.profile[y] = if (y in 80..120) ScrollEstimator.EMPTY else texture(y)
        e.estimate()
        // The plate stays (rows 80..120 empty in both), the content around it moves up 10 rows.
        for (y in 0 until 200) e.profile[y] = if (y in 80..120) ScrollEstimator.EMPTY else texture(y + 10)
        assertEquals(10, e.estimate())
    }

    @Test
    fun repeatingContentIsAmbiguous() {
        val e = ScrollEstimator(200)
        for (y in 0 until 200) e.profile[y] = if (y % 20 < 10) 50 else 200
        e.estimate()
        // Shifted by 5 rows: 5, -15, 25, 45 ... all match equally well.
        for (y in 0 until 200) e.profile[y] = if ((y + 5) % 20 < 10) 50 else 200
        assertEquals(0, e.estimate())
    }

    // --- Escalation / tuning ---

    private fun region(l: Int, t: Int, r: Int, b: Int) = ResolvedMaskRegion(
        SafetyCategory.NUDITY, MaskAction.MASK_SOLID_SHIELD, Rect().also { it.left = l; it.top = t; it.right = r; it.bottom = b }, 0.7f
    )

    @Test
    fun maskedShareSumsPlateAreas() {
        val p = PolicyEngine()
        val share = p.maskedShare(listOf(region(0, 0, 500, 1000), region(0, 1000, 1000, 1200)), 1000, 2000)
        assertEquals(0.35f, share, 0.0001f)
        assertEquals(1f, p.maskedShare(listOf(region(0, 0, 2000, 4000)), 1000, 2000), 0f)
    }

    @Test
    fun newTuningFieldsAreClampedOnlyStricter() {
        val t = DetectionTuning(confirmFrames = 7, blockAreaShare = 0.05f).clamped()
        assertEquals(1, t.confirmFrames)
        assertEquals(DetectionTuning.MIN_BLOCK_AREA, t.blockAreaShare, 0f)
        assertEquals(0f, DetectionTuning(blockAreaShare = Float.NaN).clamped().blockAreaShare, 0f)
        assertEquals(0f, DetectionTuning(blockAreaShare = -1f).clamped().blockAreaShare, 0f)
        assertEquals(DetectionTuning.MAX_BLOCK_AREA, DetectionTuning(blockAreaShare = 0.9f).clamped().blockAreaShare, 0f)
        assertEquals(2, DetectionTuning(confirmFrames = 2).clamped().confirmFrames)
        assertTrue(DetectionTuning.DEFAULT.blockAreaShare == 0f && DetectionTuning.DEFAULT.confirmFrames == 1)
    }
}
