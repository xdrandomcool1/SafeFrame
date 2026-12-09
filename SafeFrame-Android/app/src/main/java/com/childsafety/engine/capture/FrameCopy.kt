package com.childsafety.engine.capture

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Pixel-buffer preparation between `ImageReader` and a pooled `Bitmap`, plus capture-surface
 * dimension alignment.
 *
 * Pure JVM (no Android types) so both tight-stride and padded-stride RGBA paths and 64-pixel
 * gralloc width alignment are directly unit-tested in JUnit.
 */
internal class FrameCopy {

    private var unpackBuffer: ByteBuffer? = null

    /** Exposed for tests/diagnostics: current capacity of the fallback unpack buffer (0 on tight stride). */
    internal val unpackCapacity: Int
        get() = unpackBuffer?.capacity() ?: 0

    /**
     * Prepares a tightly packed RGBA_8888 [ByteBuffer] ready for `Bitmap.copyPixelsFromBuffer`.
     *
     * - **Fast path (`rowStride == imageWidth * 4`)**: returns [src] directly (rewound and limited
     *   to `imageWidth * imageHeight * 4`) with zero intermediate copy and zero buffer allocation.
     * - **Strided fallback (`rowStride > imageWidth * 4`)**: copies row-by-row into a single reused
     *   direct [unpackBuffer] and returns it flipped. Always restores `src.limit(src.capacity())`.
     * - Returns null on any dimension mismatch, non-RGBA pixel stride, or truncated buffer so the
     *   caller drops the frame instead of crashing mid-resize or analysing stale pixels.
     */
    fun prepareRgbaBuffer(
        src: ByteBuffer,
        imageWidth: Int,
        imageHeight: Int,
        targetWidth: Int,
        targetHeight: Int,
        pixelStride: Int,
        rowStride: Int
    ): ByteBuffer? {
        if (imageWidth <= 0 || imageHeight <= 0) return null
        if (imageWidth != targetWidth || imageHeight != targetHeight) return null
        if (pixelStride != BYTES_PER_PIXEL) return null

        val rowLenLong = imageWidth.toLong() * pixelStride
        val totalBytesLong = rowLenLong * imageHeight
        if (rowLenLong <= 0L || rowLenLong > Int.MAX_VALUE || totalBytesLong > Int.MAX_VALUE) return null
        val rowLen = rowLenLong.toInt()
        val totalBytes = totalBytesLong.toInt()

        if (rowStride < rowLen) return null
        val capacity = src.capacity()
        val requiredSrcBytes = (imageHeight - 1).toLong() * rowStride + rowLen
        if (requiredSrcBytes > capacity) return null

        if (rowStride == rowLen) {
            src.clear()
            src.limit(totalBytes)
            return src
        }

        val unpack = unpackBuffer?.takeIf { it.capacity() >= totalBytes }
            ?: ByteBuffer.allocateDirect(totalBytes).order(ByteOrder.nativeOrder()).also { unpackBuffer = it }
        unpack.clear()

        try {
            for (y in 0 until imageHeight) {
                val start = y * rowStride
                src.limit(start + rowLen)
                src.position(start)
                unpack.put(src)
            }
        } finally {
            try {
                src.limit(capacity)
            } catch (_: Throwable) {
            }
        }
        unpack.flip()
        return unpack
    }

    /** Releases reference to the fallback direct buffer on shutdown. */
    fun clear() {
        unpackBuffer = null
    }

    companion object {
        private const val BYTES_PER_PIXEL = 4

        /** 2.8.0 (idea 46/47): default divisor between screen and capture surface. */
        const val CAPTURE_SCALE = 3

        /** Short side target floor so small screens do not lose detail. */
        private const val MIN_SHORT_SIDE_PX = 360

        /** Long side ceiling for tablets / desktop mode. */
        private const val MAX_LONG_SIDE_PX = 1600

        /**
         * 64-pixel width alignment = 256-byte RGBA row stride. Matches hardware gralloc alignment
         * on Qualcomm Adreno, ARM Mali, and Samsung Exynos so `ImageReader` delivers tight rows
         * (`rowPadding == 0`), avoiding the per-frame 800-row unpack copy and 1+ MB unpack buffer.
         */
        const val WIDTH_ALIGNMENT = 64

        /** Height rounded to 8 pixels while tracking the screen's aspect ratio. */
        const val HEIGHT_ALIGNMENT = 8

        /**
         * Computes capture surface dimensions for a [width] x [height] screen:
         * - scales by [CAPTURE_SCALE] clamped to `[MIN_SHORT_SIDE_PX, MAX_LONG_SIDE_PX]`;
         * - aligns width to [WIDTH_ALIGNMENT] (64 px) when the screen is wide enough (never
         *   exceeding [width]);
         * - adjusts height proportionally to the aligned width (rounded to [HEIGHT_ALIGNMENT]) so
         *   VirtualDisplay mirroring keeps the screen aspect ratio without black letterbox bars.
         */
        fun captureSizeFor(width: Int, height: Int): IntArray {
            if (width <= 0 || height <= 0) return intArrayOf(HEIGHT_ALIGNMENT, HEIGHT_ALIGNMENT)

            val longSide = maxOf(width, height)
            val shortSide = minOf(width, height)
            var divisor = CAPTURE_SCALE
            while (divisor > 1 && shortSide / divisor < MIN_SHORT_SIDE_PX) divisor--
            while (longSide / divisor > MAX_LONG_SIDE_PX && shortSide / (divisor + 1) >= MIN_SHORT_SIDE_PX) divisor++

            val rawW = width / divisor
            val alignedW = alignWidth(rawW, width)
            val scaledH = ((alignedW.toDouble() * height.toDouble()) / width.toDouble()).roundToInt()
            val alignedH = alignHeight(scaledH, height)
            return intArrayOf(alignedW, alignedH)
        }

        private fun alignWidth(rawW: Int, maxW: Int): Int {
            // Prefer rounding up to 64 px so the short side never drops below MIN_SHORT_SIDE_PX,
            // provided that stays within the physical screen width.
            val ceil64 = ((rawW + WIDTH_ALIGNMENT - 1) / WIDTH_ALIGNMENT) * WIDTH_ALIGNMENT
            if (ceil64 in WIDTH_ALIGNMENT..maxW) return ceil64
            val floor64 = (rawW / WIDTH_ALIGNMENT) * WIDTH_ALIGNMENT
            if (floor64 >= WIDTH_ALIGNMENT) return floor64
            val floor8 = (rawW / HEIGHT_ALIGNMENT) * HEIGHT_ALIGNMENT
            return maxOf(floor8, HEIGHT_ALIGNMENT)
        }

        private fun alignHeight(rawH: Int, maxH: Int): Int {
            val rounded = ((rawH + HEIGHT_ALIGNMENT / 2) / HEIGHT_ALIGNMENT) * HEIGHT_ALIGNMENT
            val clamped = rounded.coerceAtMost((maxH / HEIGHT_ALIGNMENT) * HEIGHT_ALIGNMENT)
            return maxOf(clamped, HEIGHT_ALIGNMENT)
        }
    }
}
