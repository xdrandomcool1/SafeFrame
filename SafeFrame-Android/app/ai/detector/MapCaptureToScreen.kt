package com.childsafety.engine.ai

import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Where the screen sits inside the captured frame, and back (after 3.2.0). Pure arithmetic, no
 * allocation after construction; one instance per (frame size, display size), swapped only when
 * the display rotates.
 *
 * The capture surface is sized once from `resources.displayMetrics` (the app area: the real
 * display minus the navigation bar) and never resized, while the system mirrors the WHOLE display
 * into it, aspect-fit and centred (Android 13+ `ContentRecorder.updateMirroredSurface`: one float
 * scale, rounded content size, integer centring; Android 10-12 `LogicalDisplay` differs by at most
 * one pixel). So a frame is not the screen:
 *  - portrait: the frame is slightly wider than the screen's aspect, the screen is pillarboxed
 *    (about 10 px of black on each side of a 360 px frame with a 3-button navigation bar);
 *  - landscape: a portrait frame holds the landscape screen as a thin band (360 x 162 of a 360 x 752
 *    frame), the rest is black.
 * Until 3.2.0 the detections (frame-normalized) were scaled straight onto the portrait app area and
 * the plates were placed relative to the status bar's bottom edge, so a plate landed up to one
 * status bar too low in portrait and nowhere near its content in landscape.
 *
 * Coordinates: "frame" = normalized to the captured bitmap (what the detector, the change detector,
 * the plate memory and the temporal check use); "display" = normalized to the real display in its
 * current rotation (what the plates use, in absolute window coordinates).
 */
class CaptureMapping(
    val frameWidth: Int,
    val frameHeight: Int,
    val displayWidth: Int,
    val displayHeight: Int
) {
    /** The screen's rectangle inside the frame, in frame pixels. */
    val contentLeft: Int
    val contentTop: Int
    val contentWidth: Int
    val contentHeight: Int

    init {
        val fw = frameWidth.coerceAtLeast(1)
        val fh = frameHeight.coerceAtLeast(1)
        val dw = displayWidth.coerceAtLeast(1)
        val dh = displayHeight.coerceAtLeast(1)
        // ContentRecorder: scale = min(sx, sy); scaled size rounded; centred with integer division.
        val scale = min(fw / dw.toFloat(), fh / dh.toFloat())
        val sw = (scale * dw).roundToInt().coerceIn(1, fw)
        val sh = (scale * dh).roundToInt().coerceIn(1, fh)
        contentWidth = sw
        contentHeight = sh
        contentLeft = if (sw != fw) (fw - sw) / 2 else 0
        contentTop = if (sh != fh) (fh - sh) / 2 else 0
    }

    /**
     * The screen fills less than [CROP_SHARE] of the frame (a rotated screen in the portrait
     * capture): the detector analyses only [contentLeft]..[contentWidth] then, so the model sees the
     * content at the size a portrait screen would get instead of a thin band among black bars.
     * Portrait frames (pillarbox of a few pixels) are analysed whole, exactly as before.
     */
    val cropForDetection: Boolean =
        contentWidth.toLong() * contentHeight < CROP_SHARE * frameWidth.toLong() * frameHeight

    /** Frame-normalized x to display-normalized x (clamped to the screen). */
    fun displayX(frameX: Float): Float = ((frameX * frameWidth - contentLeft) / contentWidth).coerceIn(0f, 1f)

    /** Frame-normalized y to display-normalized y (clamped to the screen). */
    fun displayY(frameY: Float): Float = ((frameY * frameHeight - contentTop) / contentHeight).coerceIn(0f, 1f)

    /** Display-normalized x to frame-normalized x. */
    fun frameX(displayX: Float): Float = (contentLeft + displayX * contentWidth) / frameWidth

    /** Display-normalized y to frame-normalized y. */
    fun frameY(displayY: Float): Float = (contentTop + displayY * contentHeight) / frameHeight

    fun matches(frameW: Int, frameH: Int, displayW: Int, displayH: Int): Boolean =
        frameW == frameWidth && frameH == frameHeight && displayW == displayWidth && displayH == displayHeight

    companion object {
        /** Below this share of the frame the screen is analysed on its own (see [cropForDetection]). */
        const val CROP_SHARE = 0.90f
    }
}
