package com.childsafety.engine.ai

import android.graphics.Bitmap
import kotlin.math.abs

/**
 * Ultra-low power Temporal Change Detector (Tier 0 in the AI cascade).
 * Operates on downscaled luminance (grayscale) to determine if significant visual motion occurred.
 */
class ChangeDetector(
    val lowResWidth: Int = 64,
    val lowResHeight: Int = 36,
    val changeThreshold: Float = 0.8f // Ultra-sensitive threshold to catch all visual changes
) {
    private val totalPixels = lowResWidth * lowResHeight
    private var previousLumaBuffer: ByteArray? = null
    private val currentLumaBuffer = ByteArray(totalPixels)
    private val pixelIntBuffer = IntArray(totalPixels)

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

        // Convert to Luminance: Y = 0.299R + 0.587G + 0.114B
        var sumDelta = 0L
        val prev = previousLumaBuffer

        for (i in 0 until totalPixels) {
            val pixel = pixelIntBuffer[i]
            val r = (pixel shr 16) and 0xFF
            val g = (pixel shr 8) and 0xFF
            val b = pixel and 0xFF
            val y = ((299 * r + 587 * g + 114 * b) / 1000).toByte()
            currentLumaBuffer[i] = y

            if (prev != null) {
                val diff = abs((y.toInt() and 0xFF) - (prev[i].toInt() and 0xFF))
                sumDelta += diff
            }
        }

        if (prev == null) {
            // First frame: initialize buffer
            previousLumaBuffer = currentLumaBuffer.clone()
            consecutiveStaticFrames = 0
            return Pair(true, 100f)
        }

        val averageDelta = sumDelta.toFloat() / totalPixels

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
