package com.childsafety.engine.ai

import com.childsafety.engine.nativebridge.SafeFrameNative
import java.nio.FloatBuffer

/**
 * 3.4.0 (#6): packs a tile's ARGB pixels into the model's normalized CHW input, row by row.
 *
 * Until 3.3.0 `PreciseSpatialDetector.packTile` wrote every value with an absolute
 * `FloatBuffer.put(index, value)` into the direct input buffer: three bounds-checked native-memory
 * stores per pixel, 307 200 per 320x320 tile. Measured with the app's geometry (androidTest
 * `PackBenchTest`, x86_64 emulator): 9.1 ms p50 for the loop next to a 55 ms ORT run, the bulk of
 * the 15.7 % that copy + scale + pack took. Filling three plane rows on the heap and handing each to
 * one bulk `put(float[], off, len)` (a memory copy) took 0.65 ms for the same tensor.
 *
 * The values are the same lookup-table floats in the same places, so the tensor is bit-identical
 * (TilePackTest); the padding outside the content rect is never touched. The row arrays are the
 * caller's (one set per lane), so nothing is allocated per frame. [buf]'s position is used for
 * the bulk puts and set back to 0; the caller holds the lane lock, so nothing else reads it then.
 */
internal object TilePack {

    /**
     * Writes the [dw] x [dh] [pixels] (stride [dw]) into [buf] at ([padX], [padY]) of a
     * [size] x [size] CHW tensor, channel planes [size]² floats apart. [lut] maps a byte to its
     * normalized float; [r], [g], [b] are scratch rows of at least [dw] floats.
     */
    fun pack(
        pixels: IntArray, dw: Int, dh: Int, padX: Int, padY: Int, size: Int,
        buf: FloatBuffer, lut: FloatArray, r: FloatArray, g: FloatArray, b: FloatArray
    ) {
        if (SafeFrameNative.enabled &&
            SafeFrameNative.nativePackArgbToChw(pixels, dw, dh, padX, padY, size, buf)
        ) {
            buf.position(0)
            return
        }
        val plane = size * size
        var src = 0
        for (y in 0 until dh) {
            for (x in 0 until dw) {
                val px = pixels[src++]
                r[x] = lut[(px shr 16) and 0xFF]
                g[x] = lut[(px shr 8) and 0xFF]
                b[x] = lut[px and 0xFF]
            }
            val dst = (y + padY) * size + padX
            buf.position(dst)
            buf.put(r, 0, dw)
            buf.position(plane + dst)
            buf.put(g, 0, dw)
            buf.position(2 * plane + dst)
            buf.put(b, 0, dw)
        }
        buf.position(0)
    }
}
