package com.childsafety.engine.overlay

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View

/**
 * 100% Solid Fullscreen Block View for High-Danger Content.
 */
class FullScreenBlockView(context: Context) : View(context) {

    var onDismissRequested: (() -> Unit)? = null

    private val bgPaint = Paint().apply {
        color = Color.rgb(8, 10, 14)
        style = Paint.Style.FILL
    }

    private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(24, 27, 34)
        style = Paint.Style.FILL
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(239, 68, 68)
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }

    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 42f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val subTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(209, 213, 219)
        textSize = 26f
        textAlign = Paint.Align.CENTER
    }

    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(156, 163, 175)
        textSize = 22f
        textAlign = Paint.Align.CENTER
    }

    private val buttonBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(79, 70, 229) // Indigo-600
        style = Paint.Style.FILL
    }

    private val buttonTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 26f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private var titleText = "🛡️ Képernyő Zárolva"
    private var subTitleText = "Gyermekvédelem által letiltott tartalom"
    private var instructionText = "A folytatáshoz lépj vissza a biztonságos oldalra"

    private val buttonBounds = RectF()
    private val cardRect = RectF()

    fun setMessage(title: String, subtitle: String, instruction: String = "") {
        titleText = title
        subTitleText = subtitle
        instructionText = instruction
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // 100% solid pitch-black screen
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        val cx = width / 2f
        val cy = height / 2f

        val cardW = minOf(width - 60f, 820f)
        val cardH = 440f
        cardRect.set(cx - cardW / 2f, cy - cardH / 2f, cx + cardW / 2f, cy + cardH / 2f)
        canvas.drawRoundRect(cardRect, 32f, 32f, badgePaint)
        canvas.drawRoundRect(cardRect, 32f, 32f, borderPaint)

        canvas.drawText(titleText, cx, cy - 120f, titlePaint)
        canvas.drawText(subTitleText, cx, cy - 65f, subTitlePaint)
        if (instructionText.isNotEmpty()) {
            canvas.drawText(instructionText, cx, cy - 15f, hintPaint)
        }

        // Draw Action Button
        val btnW = minOf(cardW - 80f, 520f)
        val btnH = 80f
        val btnTop = cy + 55f
        buttonBounds.set(cx - btnW / 2f, btnTop, cx + btnW / 2f, btnTop + btnH)

        canvas.drawRoundRect(buttonBounds, 24f, 24f, buttonBgPaint)
        canvas.drawText("🏠 Vissza a kezdőképernyőre", cx, btnTop + 50f, buttonTextPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_UP) {
            if (buttonBounds.contains(event.x, event.y)) {
                try {
                    val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                        addCategory(Intent.CATEGORY_HOME)
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    }
                    context.startActivity(homeIntent)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
                onDismissRequested?.invoke()
                return true
            }
        }
        return true // Prevent interaction with underlying blocked app
    }
}
