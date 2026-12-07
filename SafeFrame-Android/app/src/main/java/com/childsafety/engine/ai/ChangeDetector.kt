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
 *
 * 2.8.0 (idea 52): two thresholds instead of one. [changeThreshold] stays the "worth analysing /
 * reset the static counter" level; [skipThreshold] is the much higher "the cached detections are
 * certainly stale" level. A playing video moves every block a little, so a single ultra-sensitive
 * threshold either analysed every frame or (once raised) reused old boxes over new content.
 * [hasChanged] keeps its old meaning (the frame-rate policy and the existing tests depend on it);
 * the higher threshold is published separately as [lastFrameChangedStrongly], so a caller may
 * reuse its cached result while that is false and the forced-rescan window has not elapsed.
 * Skipping at 0.8 only ever costs more inference than skipping at 2.5, so a caller that keeps
 * using [hasChanged] stays correct, just less cheap.
 *
 * Grid note (idea 52): 64x36 in an 8x8 block grid gives 8x4.5 px blocks, i.e. they are not
 * square, so a vertical edge and a horizontal one are averaged over different pixel counts. A
 * square grid would be 8 columns x 6 rows (8x6 px blocks). The grid is deliberately left as it is:
 * every threshold here was tuned against the current block size, and changing it silently changes
 * how much motion counts as "changed" - that needs a phone measurement, not a refactor.
 */
class ChangeDetector(
    val lowResWidth: Int = 64,
    val lowResHeight: Int = 36,
    val changeThreshold: Float = 0.8f, // Ultra-sensitive threshold to catch all visual changes
    val skipThreshold: Float = 2.5f // Only this much change may reuse the previous detections
) : TileChangeSource {
    companion object {
        private const val BLOCK_COLS = 8
        private const val BLOCK_ROWS = 8
        /** Luma spread (0..255) at or under which a frame counts as one flat colour. */
        const val BLANK_LUMA_SPREAD = 3
        /** Detector lanes with a keyframe ([markAnalysed]); ModelRuntime.LANE_COUNT. */
        const val LANES = 2
        /** A block needs this many open low-res pixels inside the region to be scored there. */
        private const val MIN_REGION_PIXELS = 4
    }

    private val totalPixels = lowResWidth * lowResHeight
    private var previousLumaBuffer: ByteArray? = null
    private val currentLumaBuffer = ByteArray(totalPixels)
    private val pixelIntBuffer = IntArray(totalPixels)
    private val blockSums = LongArray(BLOCK_COLS * BLOCK_ROWS)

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

    // 2.18.3: our own plates. The capture records them, so a plate appearing would look like a
    // change and re-run the model on a frame where it can only see black. Pixels under a plate
    // that is on screen now (plus one low-res pixel around it) are left out of the change score;
    // a plate going away is still a change, because its pixels are no longer exempt then.
    @Volatile private var exemptRegions: FloatArray? = null
    private var builtRegions: FloatArray? = null
    private val exempt = BooleanArray(totalPixels)
    private var anyExempt = false
    /** Pixels per block (fixed) and of them those not under a plate; rebuilt with the regions. */
    private val blockPixels = IntArray(BLOCK_COLS * BLOCK_ROWS).also { counts ->
        for (row in 0 until lowResHeight) for (col in 0 until lowResWidth) {
            counts[(row * BLOCK_ROWS / lowResHeight) * BLOCK_COLS + col * BLOCK_COLS / lowResWidth]++
        }
    }
    private val blockOpen = blockPixels.copyOf()

    // Per-lane keyframes (tile reuse, after 3.2.0): the low-res luma of the frame on which each
    // detector lane last ran the model. Unlike [hasChanged] (frame to frame) a region is compared
    // with the picture its cached candidates came from, so slow drift still counts.
    private val laneKey = Array(LANES) { ByteArray(totalPixels) }
    private val laneKeyValid = BooleanArray(LANES)
    private val regionSums = LongArray(BLOCK_COLS * BLOCK_ROWS)
    private val regionCounts = IntArray(BLOCK_COLS * BLOCK_ROWS)

    /**
     * 2.18.3: share of the blocks (not fully under a plate) that changed by at least
     * [changeThreshold] on the last frame. Most of the screen changing at once is a scene cut.
     */
    var lastChangedShare: Float = 0f
        private set

    /** Score of the last [hasChanged] call (most-changed block's average luma delta). */
    var lastScore: Float = 0f
        private set

    /**
     * 2.8.0: the last frame changed by at least [skipThreshold], so the detections of the previous
     * analysed frame cannot be reused. False means "same picture": cheap for the caller to check
     * (e.g. before polling the foreground app). [hasChanged] stays the per-frame analysis decision.
     *
     * Volatile: written on the single inference lane, read on the ImageReader callback thread.
     */
    @Volatile
    var lastFrameChangedStrongly: Boolean = false
        private set

    /**
     * 2.7.0: the last frame was one flat colour (brightest and darkest pixel within
     * [BLANK_LUMA_SPREAD]): a screen turning off, a FLAG_SECURE app that captures black, a loading
     * page. There is nothing to cover, so the cascade skips the model on it.
     */
    var lastFrameBlank: Boolean = false
        private set

    /**
     * 2.18.3: the plates on screen as normalized `l, t, r, b` quadruples (null or empty = none).
     * Set from the capture thread; the mask is rebuilt on the next frame only when the array
     * changed (the overlay publishes a new one only when a plate moved, came or went).
     */
    fun setExemptRegions(regions: FloatArray?) {
        exemptRegions = regions
    }

    private fun rebuildExempt(regions: FloatArray?) {
        builtRegions = regions
        java.util.Arrays.fill(exempt, false)
        System.arraycopy(blockPixels, 0, blockOpen, 0, blockPixels.size)
        anyExempt = false
        if (regions == null || regions.size < 4) return
        var k = 0
        while (k + 3 < regions.size) {
            // One low-res pixel of slack: the plate's edge blends with the content when downscaled.
            val x0 = maxOf(0, (regions[k] * lowResWidth).toInt() - 1)
            val y0 = maxOf(0, (regions[k + 1] * lowResHeight).toInt() - 1)
            val x1 = minOf(lowResWidth - 1, (regions[k + 2] * lowResWidth).toInt() + 1)
            val y1 = minOf(lowResHeight - 1, (regions[k + 3] * lowResHeight).toInt() + 1)
            for (y in y0..y1) for (x in x0..x1) {
                val i = y * lowResWidth + x
                if (!exempt[i]) {
                    exempt[i] = true
                    blockOpen[blockRowBase[y] + blockColOf[x]]--
                    anyExempt = true
                }
            }
            k += 4
        }
    }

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
        val regions = exemptRegions
        if (regions !== builtRegions) rebuildExempt(regions)
        val skipExempt = anyExempt
        java.util.Arrays.fill(blockSums, 0L)
        var minLuma = 255
        var maxLuma = 0

        var i = 0
        for (row in 0 until lowResHeight) {
            val rowBase = blockRowBase[row]
            for (col in 0 until lowResWidth) {
                val pixel = pixels[i]
                val r = (pixel shr 16) and 0xFF
                val g = (pixel shr 8) and 0xFF
                val b = pixel and 0xFF
                // Integer luma (BT.601 weights scaled by 1024): no division
                val y = (306 * r + 601 * g + 117 * b) shr 10
                if (y < minLuma) minLuma = y
                if (y > maxLuma) maxLuma = y
                currentLumaBuffer[i] = y.toByte()
                if (prev != null && !(skipExempt && exempt[i])) {
                    val idx = rowBase + blockColOf[col]
                    blockSums[idx] = blockSums[idx] + abs(y - (prev[i].toInt() and 0xFF))
                }
                i++
            }
        }

        lastFrameBlank = maxLuma - minLuma <= BLANK_LUMA_SPREAD

        if (prev == null) {
            // First frame: initialize buffer
            previousLumaBuffer = currentLumaBuffer.clone()
            consecutiveStaticFrames = 0
            lastScore = 100f
            lastFrameChangedStrongly = true
            lastChangedShare = 1f
            return true
        }

        // Max of per-block average deltas: any single region changing is enough to trigger.
        // Without plates every block is divided by the same pixelsPerBlock as before 2.18.3, so
        // the tuned thresholds keep their meaning; a block partly under a plate is averaged over
        // its open pixels only, so a change next to a plate is not diluted by the exempt ones.
        val pixelsPerBlock = totalPixels / (BLOCK_COLS * BLOCK_ROWS)
        var maxDelta = 0f
        var openBlocks = 0
        var changedBlocks = 0
        for (b in blockSums.indices) {
            val delta = if (!skipExempt) {
                blockSums[b].toFloat() / pixelsPerBlock
            } else {
                val open = blockOpen[b]
                if (open <= 0) continue
                blockSums[b].toFloat() / (pixelsPerBlock.toFloat() * open / blockPixels[b])
            }
            openBlocks++
            if (delta >= changeThreshold) changedBlocks++
            if (delta > maxDelta) maxDelta = delta
        }
        val averageDelta = maxDelta
        lastChangedShare = if (openBlocks == 0) 0f else changedBlocks.toFloat() / openBlocks

        // Store copy for next evaluation
        System.arraycopy(currentLumaBuffer, 0, prev, 0, totalPixels)

        val changed = averageDelta >= changeThreshold
        if (changed) {
            consecutiveStaticFrames = 0
        } else {
            consecutiveStaticFrames++
        }

        lastScore = averageDelta
        lastFrameChangedStrongly = averageDelta >= skipThreshold
        return changed
    }

    fun getConsecutiveStaticFrames(): Int = consecutiveStaticFrames

    /** The frame last scored by [hasChanged] becomes [lane]'s keyframe (the model just ran on it). */
    @Synchronized
    override fun markAnalysed(lane: Int) {
        val current = previousLumaBuffer ?: return
        if (lane !in 0 until LANES) return
        System.arraycopy(current, 0, laneKey[lane], 0, totalPixels)
        laneKeyValid[lane] = true
    }

    /** Forgets every lane's keyframe: the next [changedSince] answers true. */
    @Synchronized
    override fun invalidateLanes() {
        java.util.Arrays.fill(laneKeyValid, false)
    }

    /**
     * Whether the frame-normalized region [l, t, r, b] of the frame last scored by [hasChanged]
     * differs from [lane]'s keyframe by at least [skipThreshold] (the most-changed block's average
     * luma delta, the same measure and limit as [lastFrameChangedStrongly], over the low-res pixels
     * inside the region grown by one pixel). Our own plates are left out as in [hasChanged]. True
     * (= run the model) when there is no keyframe or nothing comparable: it never invents "unchanged".
     */
    @Synchronized
    override fun changedSince(lane: Int, l: Float, t: Float, r: Float, b: Float): Boolean {
        val current = previousLumaBuffer ?: return true
        if (lane !in 0 until LANES || !laneKeyValid[lane]) return true
        val key = laneKey[lane]
        val x0 = maxOf(0, (l * lowResWidth).toInt() - 1)
        val y0 = maxOf(0, (t * lowResHeight).toInt() - 1)
        val x1 = minOf(lowResWidth, kotlin.math.ceil(r * lowResWidth).toInt() + 1)
        val y1 = minOf(lowResHeight, kotlin.math.ceil(b * lowResHeight).toInt() + 1)
        if (x1 <= x0 || y1 <= y0) return true
        java.util.Arrays.fill(regionSums, 0L)
        java.util.Arrays.fill(regionCounts, 0)
        val skipExempt = anyExempt
        for (y in y0 until y1) {
            val rowBase = blockRowBase[y]
            var i = y * lowResWidth + x0
            for (x in x0 until x1) {
                if (!(skipExempt && exempt[i])) {
                    val idx = rowBase + blockColOf[x]
                    regionSums[idx] += abs((current[i].toInt() and 0xFF) - (key[i].toInt() and 0xFF)).toLong()
                    regionCounts[idx]++
                }
                i++
            }
        }
        var scored = false
        for (k in regionSums.indices) {
            val n = regionCounts[k]
            if (n < MIN_REGION_PIXELS) continue
            scored = true
            if (regionSums[k].toFloat() / n >= skipThreshold) return true
        }
        return !scored
    }

    fun reset() {
        java.util.Arrays.fill(laneKeyValid, false)
        previousLumaBuffer = null
        lastChangedShare = 0f
        consecutiveStaticFrames = 0
        lastFrameBlank = false
        lastFrameChangedStrongly = false
    }
}
