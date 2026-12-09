package com.childsafety.engine

import com.childsafety.engine.capture.FrameCopy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.abs

/** Pure-JVM tests for [FrameCopy]: tight-stride zero-copy, strided unpack reuse, 64 px width alignment. */
class FrameCopyTest {

    @Test
    fun tightStrideReturnsSourceDirectlyWithZeroUnpackAllocation() {
        val copy = FrameCopy()
        val w = 4
        val h = 3
        val total = w * h * 4
        val src = ByteBuffer.allocateDirect(total + 16)
        for (i in 0 until total) src.put(i, (i and 0xFF).toByte())
        src.position(7) // dirty position before call

        val prepared = copy.prepareRgbaBuffer(
            src = src,
            imageWidth = w,
            imageHeight = h,
            targetWidth = w,
            targetHeight = h,
            pixelStride = 4,
            rowStride = w * 4
        )

        assertSame(src, prepared)
        assertEquals(0, prepared!!.position())
        assertEquals(total, prepared.limit())
        assertEquals(0, copy.unpackCapacity)
        for (i in 0 until total) {
            assertEquals((i and 0xFF).toByte(), prepared.get(i))
        }
    }

    @Test
    fun stridedPlaneUnpacksExactPixelsReusesDirectBufferAndRestoresSrcLimit() {
        val copy = FrameCopy()
        val w = 4
        val h = 3
        val rowLen = w * 4
        val rowStride = rowLen + 12 // 3 pixels of gralloc padding per row
        val srcCap = rowStride * h
        val src = ByteBuffer.allocateDirect(srcCap)

        // Fill active pixels with recognizable bytes and padding with 0xEE sentinel.
        for (y in 0 until h) {
            val base = y * rowStride
            for (x in 0 until rowLen) {
                src.put(base + x, ((y * 32) + x + 1).toByte())
            }
            for (p in rowLen until rowStride) {
                src.put(base + p, 0xEE.toByte())
            }
        }

        val out1 = copy.prepareRgbaBuffer(src, w, h, w, h, pixelStride = 4, rowStride = rowStride)
        assertNotNull(out1)
        assertEquals(srcCap, src.limit()) // source buffer limit restored cleanly
        assertEquals(w * h * 4, out1!!.remaining())
        assertEquals(w * h * 4, copy.unpackCapacity)

        for (y in 0 until h) {
            for (x in 0 until rowLen) {
                assertEquals(((y * 32) + x + 1).toByte(), out1.get(y * rowLen + x))
            }
        }

        // Second strided frame of same or smaller size reuses the exact same unpack direct buffer.
        val out2 = copy.prepareRgbaBuffer(src, w, h, w, h, pixelStride = 4, rowStride = rowStride)
        assertSame(out1, out2)

        copy.clear()
        assertEquals(0, copy.unpackCapacity)
    }

    @Test
    fun rejectsDimensionMismatchBadStrideAndTruncatedBuffer() {
        val copy = FrameCopy()
        val src = ByteBuffer.allocateDirect(4 * 3 * 4)

        // Mismatched dimensions (e.g. stale Image arriving mid-resize)
        assertNull(copy.prepareRgbaBuffer(src, 4, 3, 8, 3, pixelStride = 4, rowStride = 16))
        // Invalid pixel stride
        assertNull(copy.prepareRgbaBuffer(src, 4, 3, 4, 3, pixelStride = 3, rowStride = 16))
        // Row stride narrower than row length
        assertNull(copy.prepareRgbaBuffer(src, 4, 3, 4, 3, pixelStride = 4, rowStride = 12))
        // Truncated source buffer
        assertNull(copy.prepareRgbaBuffer(src, 4, 3, 4, 3, pixelStride = 4, rowStride = 32))
        // Zero / negative dimensions
        assertNull(copy.prepareRgbaBuffer(src, 0, 3, 0, 3, pixelStride = 4, rowStride = 16))
    }

    @Test
    fun captureSizeAlignsWidthTo64PixelsAndPreservesAspectRatio() {
        val cases = listOf(
            1080 to 2400, // modern 20:9 phone portrait
            2400 to 1080, // modern 20:9 phone landscape
            1440 to 3200, // WQHD portrait
            720 to 1600,  // HD+ portrait
            1080 to 1920, // 16:9 portrait
            1920 to 1080, // 16:9 landscape
            2560 to 1600  // tablet landscape
        )
        for ((w, h) in cases) {
            val size = FrameCopy.captureSizeFor(w, h)
            val cw = size[0]
            val ch = size[1]
            assertEquals("width $cw for ${w}x${h} must be 64-aligned", 0, cw % 64)
            assertEquals("height $ch for ${w}x${h} must be 8-aligned", 0, ch % 8)
            assertTrue("capture width $cw must not exceed screen $w", cw <= w)
            assertTrue("capture height $ch must not exceed screen $h", ch <= h)
            val srcAspect = w.toDouble() / h.toDouble()
            val capAspect = cw.toDouble() / ch.toDouble()
            val relErr = abs(capAspect - srcAspect) / srcAspect
            assertTrue("aspect drift too large for ${w}x${h}: ${cw}x${ch} (err=$relErr)", relErr < 0.02)
        }

        // Small / degenerate screens never crash or upscale above source.
        val tiny = FrameCopy.captureSizeFor(48, 80)
        assertTrue(tiny[0] in 8..48)
        assertTrue(tiny[1] in 8..80)
        val invalid = FrameCopy.captureSizeFor(0, -10)
        assertEquals(8, invalid[0])
        assertEquals(8, invalid[1])
    }
}
