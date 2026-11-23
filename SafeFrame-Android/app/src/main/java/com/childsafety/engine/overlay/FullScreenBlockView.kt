package com.childsafety.engine.overlay

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import androidx.core.content.res.ResourcesCompat
import com.childsafety.engine.R

/**
 * Full-screen block for high-danger content: the whole screen becomes the plate (opaque black,
 * the same as [MaskPlateView]), with one short line and one way out to the home screen.
 * Sizes are in dp so the text reads the same on every density.
 */
class FullScreenBlockView(context: Context) : View(context) {

    var onDismissRequested: (() -> Unit)? = null

    private val dp = resources.displayMetrics.density
    private val serif: Typeface = runCatching { ResourcesCompat.getFont(context, R.font.instrument_serif) }.getOrNull() ?: Typeface.DEFAULT

    private val ink = Color.rgb(0xEF, 0xE9, 0xDE)
    private val ink2 = Color.rgb(0xAA, 0xA3, 0x98)

    private val bgPaint = Paint().apply { color = Color.BLACK; style = Paint.Style.FILL }
    private val hairlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(0x24, 0xEF, 0xE9, 0xDE); style = Paint.Style.STROKE; strokeWidth = 1 * dp
    }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ink; textSize = 34 * dp; textAlign = Paint.Align.CENTER
        typeface = serif
    }
    private val subTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ink2; textSize = 14 * dp; textAlign = Paint.Align.CENTER; typeface = Typeface.MONOSPACE
    }
    private val buttonBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; style = Paint.Style.FILL }
    private val buttonTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0x16, 0x15, 0x13); textSize = 16 * dp; textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, 500, false)
    }

    private var titleText = context.getString(R.string.block_overlay_title)
    private var subTitleText = context.getString(R.string.block_overlay_subtitle)
    private var instructionText = ""
    private val buttonText = context.getString(R.string.block_overlay_home)

    private val buttonBounds = RectF()
    private val markRect = RectF()

    fun setMessage(title: String, subtitle: String, instruction: String = "") {
        titleText = title
        subTitleText = subtitle
        instructionText = instruction
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        val cx = width / 2f
        val cy = height / 2f

        // A small outlined plate above the text: the signature, not decoration.
        val mw = 56 * dp; val mh = 40 * dp
        markRect.set(cx - mw / 2, cy - 120 * dp, cx + mw / 2, cy - 120 * dp + mh)
        canvas.drawRoundRect(markRect, 6 * dp, 6 * dp, hairlinePaint)

        canvas.drawText(titleText, cx, cy - 28 * dp, titlePaint)
        canvas.drawText(subTitleText, cx, cy - 4 * dp, subTitlePaint)
        if (instructionText.isNotEmpty()) canvas.drawText(instructionText, cx, cy + 20 * dp, subTitlePaint)

        val btnW = minOf(width - 48 * dp, 320 * dp)
        val btnH = 52 * dp
        val btnTop = cy + 48 * dp
        buttonBounds.set(cx - btnW / 2f, btnTop, cx + btnW / 2f, btnTop + btnH)
        canvas.drawRoundRect(buttonBounds, 12 * dp, 12 * dp, buttonBgPaint)
        val fm = buttonTextPaint.fontMetrics
        canvas.drawText(buttonText, cx, buttonBounds.centerY() - (fm.ascent + fm.descent) / 2, buttonTextPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_UP && buttonBounds.contains(event.x, event.y)) {
            try {
                context.startActivity(
                    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) {
            }
            onDismissRequested?.invoke()
            return true
        }
        return true // the content underneath stays untouchable
    }
}
