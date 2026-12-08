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
}
