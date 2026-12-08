package com.childsafety.engine

import com.childsafety.engine.ai.FrameTiling
import com.childsafety.engine.ai.LetterboxGeometry
import com.childsafety.engine.ai.ModelRuntime
import com.childsafety.engine.ai.TilePack
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.Random

/**
 * 3.4.0 (#6): the row-bulk pack writes the exact tensor the 3.3.0 per-pixel loop wrote, bit for
 * bit, and never touches the letterbox padding.
 */
class TilePackTest {

    private val size = ModelRuntime.INPUT_SIZE
    private val plane = ModelRuntime.PLANE
    private val lut = FloatArray(256) { it * (1.0f / 255.0f) }

    private fun buffer(): FloatBuffer =
        ByteBuffer.allocateDirect(3 * plane * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    /** `PreciseSpatialDetector.packTile`'s loop as it was until 3.3.0. */
    private fun reference(pixels: IntArray, g: LetterboxGeometry, buf: FloatBuffer) {
        var src = 0
        for (y in 0 until g.drawHeight) {
            var dst = (y + g.padY) * size + g.padX
            for (x in 0 until g.drawWidth) {
                val px = pixels[src++]
                buf.put(dst, lut[(px shr 16) and 0xFF])
                buf.put(plane + dst, lut[(px shr 8) and 0xFF])
                buf.put(2 * plane + dst, lut[px and 0xFF])
                dst++
            }
        }
    }

    private fun check(g: LetterboxGeometry, pixels: IntArray) {
        val sentinel = Float.fromBits(0x7FC0_1234) // a NaN payload nothing else writes
        val a = buffer()
        val b = buffer()
        for (i in 0 until 3 * plane) {
            a.put(i, sentinel); b.put(i, sentinel)
        }
        reference(pixels, g, a)
        TilePack.pack(
            pixels, g.drawWidth, g.drawHeight, g.padX, g.padY, size, b, lut,
            FloatArray(size), FloatArray(size), FloatArray(size)
        )
        for (i in 0 until 3 * plane) {
            assertEquals("index $i (${g.drawWidth}x${g.drawHeight})", a.get(i).toRawBits(), b.get(i).toRawBits())
        }
        assertEquals(0, b.position())
    }

    private fun randomPixels(n: Int, seed: Long): IntArray {
        val r = Random(seed)
        return IntArray(n) { r.nextInt() }
    }

    @Test
    fun tallTileStretchedToTheFullInput() {
        // A 1080x2400 phone at a third: 360x800, two 55 % tiles, stretched to 320x320 (no padding).
        val box = IntArray(4)
        FrameTiling.tileBounds(0, 0, 360, 800, 2, 0, box)
        val g = LetterboxGeometry(box[3] - box[1], box[3] - box[1], size)
        assertEquals(size, g.drawWidth)
        check(g, randomPixels(g.drawWidth * g.drawHeight, 1))
    }

    @Test
    fun portraitLetterboxPadsLeftAndRight() {
        val g = LetterboxGeometry(360, 800, size) // one tile of a whole tall frame
        assertEquals(true, g.padX > 0)
        check(g, randomPixels(g.drawWidth * g.drawHeight, 2))
    }

    @Test
    fun landscapeLetterboxPadsTopAndBottom() {
        val g = LetterboxGeometry(800, 360, size)
        assertEquals(true, g.padY > 0)
        check(g, randomPixels(g.drawWidth * g.drawHeight, 3))
    }

    @Test
    fun harmlessScreensFlatGradientAndExtremes() {
        val g = LetterboxGeometry(360, 440, size)
        val n = g.drawWidth * g.drawHeight
        check(g, IntArray(n) { 0xFF000000.toInt() })                 // black screen
        check(g, IntArray(n) { -1 })                                  // white screen
        check(g, IntArray(n) { 0xFF000000.toInt() or (it % 256 * 0x010101) }) // gray ramp
        check(g, IntArray(n) { 0xFFC96F4F.toInt() })                  // the app's terracotta
    }
}
