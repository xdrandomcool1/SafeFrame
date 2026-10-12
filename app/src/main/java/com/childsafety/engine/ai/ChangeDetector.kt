package com.childsafety.engine.ai

import android.graphics.Bitmap
import kotlin.math.abs

/**
 * Ultra-low power Temporal Change Detector (Tier 0 in the AI cascade).
 * Operates on downscaled luminance (grayscale) to determine if significant visual motion occurred.
 *
 * Deltas are accumulated per 8x8 block instead of one global average: a localized content
 * change (feed swap, popup, video cut) must trigger the AI even when the global average
 * luminance barely moves. The reported score is the most-changed block's average delta.
 */
class ChangeDetector(
    val lowResWidth: Int = 64,
    val lowResHeight: Int = 36,
    val changeThreshold: Float = 0.8f // Ultra-sensitive threshold to catch all visual changes
) {
    companion object {
        private const val BLOCK_COLS = 8
        private const val BLOCK_ROWS = 8
    }

    private val totalPixels = lowResWidth * lowResHeight
    private var previousLumaBuffer: ByteArray? = null
    private val currentLumaBuffer = ByteArray(totalPixels)
    private val pixelIntBuffer = IntArray(totalPixels)
    private val blockSums = LongArray(BLOCK_COLS * BLOCK_ROWS)

    // Preallocated canvas and bitmap to eliminate all heap allocation and GC pauses
    private val lowResBitmap = Bitmap.createBitmap(lowResWidth, lowResHeight, Bitmap.Config.ARGB_8888)
    private val lowResCanvas = android.graphics.Canvas(lowResBitmap)
    private val lowResPaint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
    private val dstRect = android.graphics.Rect(0, 0, lowResWidth, lowResHeight)

    private var consecutiveStaticFrames = 0

    /**
     * Inspects a downscaled preview bitmap.
     * Returns true if visual content changed significantly compared to previous frame.
     */
    @Synchronized
    fun hasChanged(scaledBitmap: Bitmap): Pair<Boolean, Float> {
        if (scaledBitmap.width != lowResWidth || scaledBitmap.height != lowResHeight) {
            lowResCanvas.drawBitmap(scaledBitmap, null, dstRect, lowResPaint)
            lowResBitmap.getPixels(pixelIntBuffer, 0, lowResWidth, 0, 0, lowResWidth, lowResHeight)
        } else {
            scaledBitmap.getPixels(pixelIntBuffer, 0, lowResWidth, 0, 0, lowResWidth, lowResHeight)
        }

        val prev = previousLumaBuffer
        java.util.Arrays.fill(blockSums, 0L)

        var i = 0
        while (i < totalPixels) {
            val pixel = pixelIntBuffer[i]
            val r = (pixel shr 16) and 0xFF
            val g = (pixel shr 8) and 0xFF
            val b = pixel and 0xFF
            val y = ((299 * r + 587 * g + 114 * b) / 1000).toByte()
            currentLumaBuffer[i] = y

            if (prev != null) {
                val diff = abs((y.toInt() and 0xFF) - (prev[i].toInt() and 0xFF))
                val col = i % lowResWidth
                val row = i / lowResWidth
                val blockIdx = (row * BLOCK_ROWS / lowResHeight) * BLOCK_COLS + (col * BLOCK_COLS / lowResWidth)
                blockSums[blockIdx] = blockSums[blockIdx] + diff
            }
            i++
        }

        if (prev == null) {
            // First frame: initialize buffer
            previousLumaBuffer = currentLumaBuffer.clone()
            consecutiveStaticFrames = 0
            return Pair(true, 100f)
        }

        // Max of per-block average deltas: any single region changing is enough to trigger
        val pixelsPerBlock = totalPixels / (BLOCK_COLS * BLOCK_ROWS)
        val averageDelta = blockSums.max().toFloat() / pixelsPerBlock

        // Store copy for next evaluation
        System.arraycopy(currentLumaBuffer, 0, prev, 0, totalPixels)

        val changed = averageDelta >= changeThreshold
        if (changed) {
            consecutiveStaticFrames = 0
        } else {
            consecutiveStaticFrames++
        }

        return Pair(changed, averageDelta)
    }

    fun getConsecutiveStaticFrames(): Int = consecutiveStaticFrames

    fun reset() {
        previousLumaBuffer = null
        consecutiveStaticFrames = 0
    }
}
