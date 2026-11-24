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
    /** Average luma delta per block of the last frame (row-major, [BLOCK_ROWS] x [BLOCK_COLS]). */
    private val blockDelta = FloatArray(BLOCK_COLS * BLOCK_ROWS)
    private var hasPrevious = false

    /** Brightest low-res luma per row / per column of the last frame (letterbox bars, ContentCrop). */
    val rowMaxLuma = IntArray(lowResHeight)
    val colMaxLuma = IntArray(lowResWidth)

    /** Share of skin-coloured / gray low-res pixels in the last frame (SkinGate). */
    var skinShare = 0f
        private set
    var grayShare = 0f
        private set

    /** Blocks over the threshold in the last frame (0..64; 64 on the first frame). */
    var changedBlocks = 0
        private set

    // Block lookup tables: avoid per-pixel division/modulo in the scoring loop
    private val blockColOf = IntArray(lowResWidth) { it * BLOCK_COLS / lowResWidth }
    private val blockRowBase = IntArray(lowResHeight) { (it * BLOCK_ROWS / lowResHeight) * BLOCK_COLS }

    // Preallocated canvas and bitmap to eliminate all heap allocation and GC pauses
    // (lazy so the pure scoring path is testable on the JVM without Android stubs)
    private val lowResBitmap by lazy { Bitmap.createBitmap(lowResWidth, lowResHeight, Bitmap.Config.ARGB_8888) }
    private val lowResCanvas by lazy { android.graphics.Canvas(lowResBitmap) }
    private val lowResPaint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
    private val dstRect = android.graphics.Rect(0, 0, lowResWidth, lowResHeight)

    private var consecutiveStaticFrames = 0

    /** Score of the last [hasChanged] call (most-changed block's average luma delta). */
    var lastScore: Float = 0f
        private set

    /**
     * Inspects a downscaled preview bitmap.
     * Returns true if visual content changed significantly compared to previous frame.
     */
    @Synchronized
    fun hasChanged(scaledBitmap: Bitmap): Boolean {
        if (scaledBitmap.width != lowResWidth || scaledBitmap.height != lowResHeight) {
            lowResCanvas.drawBitmap(scaledBitmap, null, dstRect, lowResPaint)
            lowResBitmap.getPixels(pixelIntBuffer, 0, lowResWidth, 0, 0, lowResWidth, lowResHeight)
        } else {
            scaledBitmap.getPixels(pixelIntBuffer, 0, lowResWidth, 0, 0, lowResWidth, lowResHeight)
        }
        return evaluatePixels(pixelIntBuffer)
    }

    /**
     * Scores one low-res ARGB frame ([lowResWidth] x [lowResHeight]) against the previous one.
     */
    @Synchronized
    internal fun evaluatePixels(pixels: IntArray): Boolean {
        val prev = previousLumaBuffer
        java.util.Arrays.fill(blockSums, 0L)
        java.util.Arrays.fill(colMaxLuma, 0)
        var skin = 0
        var gray = 0

        var i = 0
        for (row in 0 until lowResHeight) {
            val rowBase = blockRowBase[row]
            var rowMax = 0
            for (col in 0 until lowResWidth) {
                val pixel = pixels[i]
                val r = (pixel shr 16) and 0xFF
                val g = (pixel shr 8) and 0xFF
                val b = pixel and 0xFF
                // Integer luma (BT.601 weights scaled by 1024): no division
                val y = (306 * r + 601 * g + 117 * b) shr 10
                currentLumaBuffer[i] = y.toByte()
                if (y > rowMax) rowMax = y
                if (y > colMaxLuma[col]) colMaxLuma[col] = y
                if (SkinTone.isGray(r, g, b)) gray++ else if (SkinTone.isSkin(r, g, b)) skin++
                if (prev != null) {
                    val idx = rowBase + blockColOf[col]
                    blockSums[idx] = blockSums[idx] + abs(y - (prev[i].toInt() and 0xFF))
                }
                i++
            }
            rowMaxLuma[row] = rowMax
        }
        skinShare = skin.toFloat() / totalPixels
        grayShare = gray.toFloat() / totalPixels

        if (prev == null) {
            // First frame: initialize buffer
            previousLumaBuffer = currentLumaBuffer.clone()
            consecutiveStaticFrames = 0
            lastScore = 100f
            hasPrevious = false
            changedBlocks = BLOCK_COLS * BLOCK_ROWS
            return true
        }

        // Max of per-block average deltas: any single region changing is enough to trigger
        val pixelsPerBlock = totalPixels / (BLOCK_COLS * BLOCK_ROWS)
        var changedCount = 0
        for (k in blockSums.indices) {
            val d = blockSums[k].toFloat() / pixelsPerBlock
            blockDelta[k] = d
            if (d >= changeThreshold) changedCount++
        }
        changedBlocks = changedCount
        hasPrevious = true
        val averageDelta = blockSums.max().toFloat() / pixelsPerBlock

        // Store copy for next evaluation
        System.arraycopy(currentLumaBuffer, 0, prev, 0, totalPixels)

        val changed = averageDelta >= changeThreshold
        if (changed) {
            consecutiveStaticFrames = 0
        } else {
            consecutiveStaticFrames++
        }

        lastScore = averageDelta
        return changed
    }

    fun getConsecutiveStaticFrames(): Int = consecutiveStaticFrames

    /**
     * Whether anything changed in the last frame inside the frame-normalized rectangle
     * [x0, x1) x [y0, y1) (every block it touches is checked). True on the first frame.
     */
    @Synchronized
    fun regionChanged(x0: Float, y0: Float, x1: Float, y1: Float): Boolean {
        if (!hasPrevious) return true
        val c0 = (x0 * BLOCK_COLS).toInt().coerceIn(0, BLOCK_COLS - 1)
        val c1 = kotlin.math.ceil(x1 * BLOCK_COLS).toInt().coerceIn(c0 + 1, BLOCK_COLS)
        val r0 = (y0 * BLOCK_ROWS).toInt().coerceIn(0, BLOCK_ROWS - 1)
        val r1 = kotlin.math.ceil(y1 * BLOCK_ROWS).toInt().coerceIn(r0 + 1, BLOCK_ROWS)
        for (r in r0 until r1) for (c in c0 until c1) {
            if (blockDelta[r * BLOCK_COLS + c] >= changeThreshold) return true
        }
        return false
    }

    /** Share of blocks that changed in the last frame (a scene cut changes most of them). */
    val changedShare: Float get() = changedBlocks.toFloat() / (BLOCK_COLS * BLOCK_ROWS)

    fun reset() {
        previousLumaBuffer = null
        hasPrevious = false
        consecutiveStaticFrames = 0
    }
}
