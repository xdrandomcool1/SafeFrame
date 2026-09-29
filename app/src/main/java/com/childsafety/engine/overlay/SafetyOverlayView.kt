package com.childsafety.engine.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.childsafety.engine.policy.MaskAction
import com.childsafety.engine.policy.ResolvedMaskRegion

/**
 * Transparent overlay view that paints privacy masks, shields, or warnings directly
 * over problematic screen regions.
 */
class SafetyOverlayView(context: Context) : View(context) {

    private var activeMasks: List<ResolvedMaskRegion> = emptyList()
    private var isFullScreenBlocked: Boolean = false

    private val solidMaskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(240, 18, 18, 22)
        style = Paint.Style.FILL
    }

    private val blurFallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 30, 30, 36)
        style = Paint.Style.FILL
    }

    private val warningBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 235, 60, 60)
        style = Paint.Style.STROKE
        strokeWidth = 10f
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 36f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 220, 220, 220)
        textSize = 26f
        textAlign = Paint.Align.CENTER
    }

    private val fullScreenBlockPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(250, 15, 15, 18)
        style = Paint.Style.FILL
    }

    fun updateMasks(masks: List<ResolvedMaskRegion>, fullScreenBlock: Boolean) {
        if (masks.isNotEmpty() || fullScreenBlock) {
            android.util.Log.i("SafetyEngine", "Overlay updating: ${masks.size} masks, fullBlock=$fullScreenBlock")
        }
        this.activeMasks = masks
        this.isFullScreenBlocked = fullScreenBlock
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        if (isFullScreenBlocked) {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fullScreenBlockPaint)
            val centerX = width / 2f
            val centerY = height / 2f
            canvas.drawText("🛡️ Content Blocked by Child Safety Engine", centerX, centerY - 20f, textPaint)
            canvas.drawText("Harmful visual content detected", centerX, centerY + 35f, subTextPaint)
            return
        }

        for (mask in activeMasks) {
            val rectF = RectF(
                mask.screenBounds.left.toFloat(),
                mask.screenBounds.top.toFloat(),
                mask.screenBounds.right.toFloat(),
                mask.screenBounds.bottom.toFloat()
            )

            when (mask.action) {
                MaskAction.MASK_SOLID_SHIELD -> {
                    // Dark privacy shield with rounded corners
                    canvas.drawRoundRect(rectF, 24f, 24f, solidMaskPaint)
                    canvas.drawRoundRect(rectF, 24f, 24f, warningBorderPaint)

                    val cx = rectF.centerX()
                    val cy = rectF.centerY()
                    canvas.drawText("🛡️ Protected Content", cx, cy, textPaint)
                    canvas.drawText(mask.category.displayName, cx, cy + 40f, subTextPaint)
                }

                MaskAction.MASK_BLUR -> {
                    canvas.drawRoundRect(rectF, 20f, 20f, blurFallbackPaint)
                    canvas.drawRoundRect(rectF, 20f, 20f, warningBorderPaint)
                    val cx = rectF.centerX()
                    val cy = rectF.centerY()
                    canvas.drawText("⚠️ Hidden", cx, cy + 12f, textPaint)
                }

                MaskAction.WARNING_BORDER -> {
                    canvas.drawRoundRect(rectF, 16f, 16f, warningBorderPaint)
                }

                else -> {}
            }
        }
    }
}
