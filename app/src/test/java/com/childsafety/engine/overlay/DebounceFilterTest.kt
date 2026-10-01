package com.childsafety.engine.overlay

import android.graphics.Rect
import com.childsafety.engine.policy.MaskAction
import com.childsafety.engine.policy.ResolvedMaskRegion
import com.childsafety.engine.policy.SafetyCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DebounceFilterTest {

    private lateinit var filter: DebounceFilter

    private fun rect(left: Int, top: Int, right: Int, bottom: Int): Rect {
        return Rect(left, top, right, bottom).apply {
            this.left = left
            this.top = top
            this.right = right
            this.bottom = bottom
        }
    }

    @Before
    fun setUp() {
        filter = DebounceFilter(persistenceMs = 1200L)
    }

    @Test
    fun testNearbyTargetsWithin140PxProduceTwoDistinctPlatesWithoutSwallowing() {
        // Two distinct targets separated by 80px center-to-center (within 140px Euclidean distance)
        val region1 = ResolvedMaskRegion(
            category = SafetyCategory.EXPLICIT_SEXUAL,
            action = MaskAction.MASK_SOLID_SHIELD,
            screenBounds = rect(100, 200, 180, 280), // center: (140, 240)
            confidence = 0.90f
        )
        val region2 = ResolvedMaskRegion(
            category = SafetyCategory.NUDITY,
            action = MaskAction.MASK_SOLID_SHIELD,
            screenBounds = rect(180, 200, 260, 280), // center: (220, 240) -> distance = 80px (< 140px)
            confidence = 0.85f
        )

        val output = filter.filter(listOf(region1, region2), currentTimeMs = 1000L)

        // Both plates must be preserved simultaneously — neither may swallow the other!
        assertEquals("Both nearby targets must produce distinct active plates", 2, output.size)

        val bounds = output.map { it.screenBounds }
        assertTrue("Output must contain region 1 bounds", bounds.any { it.left == 100 && it.right == 180 })
        assertTrue("Output must contain region 2 bounds", bounds.any { it.left == 180 && it.right == 260 })
    }

    @Test
    fun testConsecutiveFramesWithNearbyTargetsPreservesBothPlates() {
        // Frame 1: Initial placement
        val region1 = ResolvedMaskRegion(
            category = SafetyCategory.EXPLICIT_SEXUAL,
            action = MaskAction.MASK_SOLID_SHIELD,
            screenBounds = rect(100, 200, 180, 280),
            confidence = 0.90f
        )
        val region2 = ResolvedMaskRegion(
            category = SafetyCategory.NUDITY,
            action = MaskAction.MASK_SOLID_SHIELD,
            screenBounds = rect(180, 200, 260, 280),
            confidence = 0.85f
        )
        val frame1Output = filter.filter(listOf(region1, region2), currentTimeMs = 1000L)
        assertEquals(2, frame1Output.size)

        // Frame 2: Micro-movement (<= 14px jitter) -> deadband stabilizes coordinates
        val region1Jitter = region1.copy(screenBounds = rect(105, 205, 185, 285)) // +5px
        val region2Jitter = region2.copy(screenBounds = rect(185, 205, 265, 285)) // +5px

        val frame2Output = filter.filter(listOf(region1Jitter, region2Jitter), currentTimeMs = 1100L)
        assertEquals(2, frame2Output.size)

        // Deadband check: coordinates should remain frozen at initial bounds to suppress micro-jitter
        val bounds = frame2Output.map { it.screenBounds }
        assertTrue("Region 1 must maintain stabilized deadband bounds", bounds.any { it.left == 100 && it.top == 200 })
        assertTrue("Region 2 must maintain stabilized deadband bounds", bounds.any { it.left == 180 && it.top == 200 })

        // Frame 3: Larger movement (> 14px) -> coordinates update to new positions
        val region1Moved = region1.copy(screenBounds = rect(130, 230, 210, 310)) // +30px
        val region2Moved = region2.copy(screenBounds = rect(210, 230, 290, 310)) // +30px

        val frame3Output = filter.filter(listOf(region1Moved, region2Moved), currentTimeMs = 1200L)
        assertEquals(2, frame3Output.size)
        val movedBounds = frame3Output.map { it.screenBounds }
        assertTrue("Region 1 must update to moved position", movedBounds.any { it.left == 130 && it.top == 230 })
        assertTrue("Region 2 must update to moved position", movedBounds.any { it.left == 210 && it.top == 230 })
    }

    @Test
    fun testReversedInputOrderMatchesCorrectlyViaOneToOneReservation() {
        val regionA = ResolvedMaskRegion(
            category = SafetyCategory.EXPLICIT_SEXUAL,
            action = MaskAction.MASK_SOLID_SHIELD,
            screenBounds = rect(100, 100, 200, 200),
            confidence = 0.90f
        )
        val regionB = ResolvedMaskRegion(
            category = SafetyCategory.NUDITY,
            action = MaskAction.MASK_SOLID_SHIELD,
            screenBounds = rect(220, 100, 320, 200),
            confidence = 0.85f
        )

        // Frame 1: Order [A, B]
        filter.filter(listOf(regionA, regionB), currentTimeMs = 1000L)

        // Frame 2: Order [B, A] (reversed)
        val reversedOutput = filter.filter(listOf(regionB, regionA), currentTimeMs = 1100L)
        assertEquals(2, reversedOutput.size)

        // Both regions must be preserved
        val bounds = reversedOutput.map { it.screenBounds }
        assertTrue("Output must contain region A", bounds.any { it.left == 100 && it.right == 200 })
        assertTrue("Output must contain region B", bounds.any { it.left == 220 && it.right == 320 })
    }

    @Test
    fun testTemporalPersistenceRetainsMasksAcrossEmptyFramesUntilExpiry() {
        val region = ResolvedMaskRegion(
            category = SafetyCategory.EXPLICIT_SEXUAL,
            action = MaskAction.MASK_SOLID_SHIELD,
            screenBounds = rect(100, 100, 300, 300),
            confidence = 0.95f
        )

        // Frame 1 at 1000ms: region active
        val out1 = filter.filter(listOf(region), currentTimeMs = 1000L)
        assertEquals(1, out1.size)

        // Frame 2 at 1500ms (500ms later, within 1200ms persistence): empty incoming
        val out2 = filter.filter(emptyList(), currentTimeMs = 1500L)
        assertEquals("Active mask must persist across empty frames within grace period", 1, out2.size)

        // Frame 3 at 2300ms (1300ms later, exceeding 1200ms persistence): empty incoming
        val out3 = filter.filter(emptyList(), currentTimeMs = 2300L)
        assertEquals("Active mask must expire once persistenceMs is exceeded", 0, out3.size)
    }

    @Test
    fun testClearResetsAllActiveEntries() {
        val region = ResolvedMaskRegion(
            category = SafetyCategory.NUDITY,
            action = MaskAction.MASK_SOLID_SHIELD,
            screenBounds = rect(50, 50, 150, 150),
            confidence = 0.80f
        )
        filter.filter(listOf(region), currentTimeMs = 1000L)
        filter.clear()

        val output = filter.filter(emptyList(), currentTimeMs = 1050L)
        assertTrue("Filter output must be empty after clear()", output.isEmpty())
    }
}
