package com.childsafety.engine

import com.childsafety.engine.ai.CaptureMapping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CaptureMapping: the system mirrors the whole real display into the capture surface aspect-fit and
 * centred (ContentRecorder); detections are frame-normalized, plates use the real display.
 */
class CaptureMappingTest {
    private val eps = 1e-4f

    @Test
    fun sameAspectIsTheIdentity() {
        val m = CaptureMapping(360, 800, 1080, 2400)
        assertEquals(0, m.contentLeft)
        assertEquals(0, m.contentTop)
        assertEquals(360, m.contentWidth)
        assertEquals(800, m.contentHeight)
        assertFalse(m.cropForDetection)
        assertEquals(0.25f, m.displayX(0.25f), eps)
        assertEquals(0.7f, m.displayY(0.7f), eps)
        assertEquals(0.7f, m.frameY(0.7f), eps)
    }

    @Test
    fun portraitWithNavigationBarIsPillarboxed() {
        // 1080x2400 display, 126 px navigation bar: the app area 1080x2274 gives a 360x752 capture
        // (2274 / 3 = 758, down to a multiple of 8). The display is mirrored 338x752, 11 px of black
        // on each side.
        val m = CaptureMapping(360, 752, 1080, 2400)
        assertEquals(752, m.contentHeight)
        assertEquals(338, m.contentWidth)
        assertEquals(11, m.contentLeft)
        assertFalse("a few pixels of pillarbox: the whole frame is analysed", m.cropForDetection)
        // The frame's left content edge is the display's left edge, and y needs no change.
        assertEquals(0f, m.displayX(11f / 360f), eps)
        assertEquals(1f, m.displayX(349f / 360f), eps)
        assertEquals(0.5f, m.displayY(0.5f), eps)
        // The old mapping put frame x straight onto the screen: 32 px off at the left edge.
        assertEquals(11f / 360f * 1080f, 33f, 0.01f)
    }

    @Test
    fun landscapeInAPortraitCaptureIsABandThatIsCropped() {
        // The phone turned: a 2400x1080 display into the same 360x752 surface.
        val m = CaptureMapping(360, 752, 2400, 1080)
        assertEquals(360, m.contentWidth)
        assertEquals(162, m.contentHeight)
        assertEquals(295, m.contentTop)
        assertTrue(m.cropForDetection)
        // The band's top and bottom are the display's top and bottom.
        assertEquals(0f, m.displayY(295f / 752f), eps)
        assertEquals(1f, m.displayY(457f / 752f), eps)
        assertEquals(0.5f, m.displayY(376f / 752f), 0.01f)
    }

    @Test
    fun roundTripAndClamping() {
        val m = CaptureMapping(360, 752, 2400, 1080)
        for (v in listOf(0f, 0.1f, 0.33f, 0.5f, 0.9f, 1f)) {
            assertEquals(v, m.displayX(m.frameX(v)), eps)
            assertEquals(v, m.displayY(m.frameY(v)), eps)
        }
        // A box edge in the black bar clamps onto the screen's edge.
        assertEquals(0f, m.displayY(0.1f), eps)
        assertEquals(1f, m.displayY(0.95f), eps)
    }

    @Test
    fun matchesOnlyTheSameSizes() {
        val m = CaptureMapping(360, 752, 1080, 2400)
        assertTrue(m.matches(360, 752, 1080, 2400))
        assertFalse(m.matches(360, 752, 2400, 1080))
    }
}
