package com.childsafety.engine

import com.childsafety.engine.ai.FrameTiling
import com.childsafety.engine.ai.LetterboxGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameTilingTest {
    @Test
    fun tallPhoneFrameIsTwoTiles() {
        // 1080x2400 phone captured at half size
        assertEquals(2, FrameTiling.tileCount(540, 1200))
        assertEquals(2, FrameTiling.tileCount(1200, 540)) // landscape video
        assertEquals(1, FrameTiling.tileCount(1000, 1200)) // tablet-ish: one pass
    }

    @Test
    fun tilesOverlapAndCoverTheWholeSide() {
        val len = FrameTiling.tileLength(1200)
        assertEquals(660, len)
        val secondTop = 1200 - len
        assertTrue("tiles overlap", secondTop < len)
        assertEquals(1200, secondTop + len)
    }

    @Test
    fun eachTileGetsMoreDetailThanTheWholeFrame() {
        val whole = LetterboxGeometry(540, 1200, 320)
        val tile = LetterboxGeometry(540, FrameTiling.tileLength(1200), 320)
        assertEquals(144, whole.drawWidth)
        assertTrue("tile width ${tile.drawWidth}", tile.drawWidth >= 260)
    }

    @Test
    fun tallTilesAreStretchedAsShippedWideOnesLetterboxed() {
        // The app's capture of a 1080x2400 phone: 360x800, two tiles of 360x440.
        val box = IntArray(4)
        FrameTiling.tileBounds(0, 0, 360, 800, 2, 0, box)
        assertEquals(listOf(0, 0, 360, 440), box.toList())
        FrameTiling.tileBounds(0, 0, 360, 800, 2, 1, box)
        assertEquals(listOf(0, 360, 360, 800), box.toList())
        // Pinned 2.13.0 behaviour (owner decision pending): a tall frame's tiles fill 320x320.
        assertTrue(FrameTiling.stretchesTiles(2, 360, 800))
        val stretched = LetterboxGeometry(440, 440, 320)
        assertEquals(320, stretched.drawWidth)
        assertEquals(0, stretched.padX)
        // The letterbox it would get otherwise: 262x320 with gray bars.
        val letterbox = LetterboxGeometry(360, 440, 320)
        assertEquals(262, letterbox.drawWidth)
        assertEquals(29, letterbox.padX)
        // Wide regions (a landscape screen) and single tiles are always letterboxed.
        assertEquals(false, FrameTiling.stretchesTiles(2, 360, 162))
        assertEquals(false, FrameTiling.stretchesTiles(1, 360, 800))
    }

    @Test
    fun tilesOfARegionStayInsideIt() {
        // A landscape screen mirrored into the portrait capture: the band 360x162 at y = 295.
        val box = IntArray(4)
        FrameTiling.tileBounds(0, 295, 360, 162, 2, 0, box)
        assertEquals(listOf(0, 295, 198, 457), box.toList())
        FrameTiling.tileBounds(0, 295, 360, 162, 2, 1, box)
        assertEquals(listOf(162, 295, 360, 457), box.toList())
        FrameTiling.tileBounds(10, 20, 300, 280, 1, 0, box)
        assertEquals(listOf(10, 20, 310, 300), box.toList())
    }
}
