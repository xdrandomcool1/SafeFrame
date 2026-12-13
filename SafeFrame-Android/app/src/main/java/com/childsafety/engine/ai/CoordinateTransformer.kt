package com.childsafety.engine.ai

import android.graphics.Rect
import android.graphics.RectF

/**
 * Maps normalized neural network detection bounding boxes (including letterboxing)
 * back to native physical display pixel coordinates.
 */
object CoordinateTransformer {

    /**
     * Scale normalized RectF [0..1, 0..1] to screen pixel Rect, with optional edge padding.
     */
    fun mapNormalizedToScreen(
        normalizedBox: RectF,
        screenWidth: Int,
        screenHeight: Int,
        paddingPx: Int = 0
    ): Rect {
        val left = (normalizedBox.left * screenWidth).toInt() - paddingPx
        val top = (normalizedBox.top * screenHeight).toInt() - paddingPx
        val right = (normalizedBox.right * screenWidth).toInt() + paddingPx
        val bottom = (normalizedBox.bottom * screenHeight).toInt() + paddingPx

        return Rect().apply {
            this.left = left.coerceIn(0, screenWidth)
            this.top = top.coerceIn(0, screenHeight)
            this.right = right.coerceIn(0, screenWidth)
            this.bottom = bottom.coerceIn(0, screenHeight)
        }
    }

    /**
     * Maps letterboxed detector coordinates back to source display dimensions.
     * When the input frame (e.g. 1080x2400) is letterboxed into a square model input (e.g. 320x320),
     * this un-letterboxes the normalized coordinates.
     */
    fun unletterboxNormalizedBox(
        box: RectF,
        srcWidth: Int,
        srcHeight: Int,
        modelInputWidth: Int = 320,
        modelInputHeight: Int = 320
    ): RectF {
        val srcAspect = srcWidth.toFloat() / srcHeight.toFloat()
        val modelAspect = modelInputWidth.toFloat() / modelInputHeight.toFloat()

        val scaleX: Float
        val scaleY: Float
        var padX = 0.0f
        var padY = 0.0f

        if (srcAspect > modelAspect) {
            // Source is wider than model input; top and bottom were padded
            scaleX = 1.0f
            scaleY = srcAspect / modelAspect
            padY = (1.0f - (1.0f / scaleY)) / 2.0f
        } else {
            // Source is taller than model input; left and right were padded
            scaleY = 1.0f
            scaleX = modelAspect / srcAspect
            padX = (1.0f - (1.0f / scaleX)) / 2.0f
        }

        val unletterboxedLeft = ((box.left - padX) * scaleX).coerceIn(0f, 1f)
        val unletterboxedTop = ((box.top - padY) * scaleY).coerceIn(0f, 1f)
        val unletterboxedRight = ((box.right - padX) * scaleX).coerceIn(0f, 1f)
        val unletterboxedBottom = ((box.bottom - padY) * scaleY).coerceIn(0f, 1f)

        return RectF(unletterboxedLeft, unletterboxedTop, unletterboxedRight, unletterboxedBottom)
    }
}
