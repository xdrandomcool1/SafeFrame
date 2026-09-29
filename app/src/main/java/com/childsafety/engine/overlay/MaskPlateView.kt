package com.childsafety.engine.overlay

import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.View
import android.widget.Toast
import com.childsafety.engine.policy.ResolvedMaskRegion

/**
 * 100% Opaque Frosted Glass Privacy Shield (Apple Screen Time / Communication Safety style).
 * Completely eliminates any transparency (Alpha = 255, zero silhouette visible),
 * while delivering a modern, elegant, frosted glass aesthetic with parental controls.
 */
class MaskPlateView(context: Context) : View(context) {

    private var currentRegion: ResolvedMaskRegion? = null
    var onUnlockRequested: (() -> Unit)? = null

    // Base background paint
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    // Frosted glass inner glow
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    // Subtle frosted border
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(71, 85, 105) // Slate-600 (#475569)
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }

    // Floating Glass Card
    private val cardBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(30, 41, 59) // Slate-800 (#1E293B)
        style = Paint.Style.FILL
    }

    private val cardBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(51, 65, 85) // Slate-700 (#334155)
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }

    // Shield Badge Circle
    private val badgeCirclePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(37, 50, 72)
        style = Paint.Style.FILL
    }

    private val badgeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(96, 165, 250) // Blue-400 (#60A5FA)
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }

    private val shieldIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(96, 165, 250)
        style = Paint.Style.FILL
    }

    // Action Button Pill
    private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(51, 65, 85)
        style = Paint.Style.FILL
    }

    private val pillBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(100, 116, 139)
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }

    // Typography
    private val titleTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(248, 250, 252) // Slate-50 (#F8FAFC)
        textSize = 34f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val subtitleTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(148, 163, 184) // Slate-400 (#94A3B8)
        textSize = 21f
        textAlign = Paint.Align.CENTER
    }

    private val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(226, 232, 240) // Slate-200 (#E2E8F0)
        textSize = 21f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private var buttonBounds = RectF()

    fun setRegion(region: ResolvedMaskRegion) {
        this.currentRegion = region
        postInvalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return

        // 100% Opaque Frosted Glass Linear Gradient (Zero light through)
        bgPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            Color.rgb(26, 34, 48), // #1A2230
            Color.rgb(14, 18, 26), // #0E121A
            Shader.TileMode.CLAMP
        )

        // Frosted Center Glow
        glowPaint.shader = RadialGradient(
            w / 2f, h / 2f,
            maxOf(w, h) * 0.7f,
            Color.rgb(38, 49, 68),
            Color.rgb(18, 24, 34),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val outerRect = RectF(2f, 2f, w - 2f, h - 2f)

        // 1. Draw 100% Solid Frosted Base (Completely Opaque, Alpha 255)
        canvas.drawRoundRect(outerRect, 28f, 28f, bgPaint)
        canvas.drawRoundRect(outerRect, 28f, 28f, glowPaint)
        canvas.drawRoundRect(outerRect, 28f, 28f, borderPaint)

        val cx = w / 2f
        val cy = h / 2f

        // 2. Adaptive Apple Screen Time Style Card
        if (w >= 300f && h >= 280f) {
            val cardW = minOf(w - 48f, 480f)
            val cardH = 260f
            val cardRect = RectF(cx - cardW / 2f, cy - cardH / 2f, cx + cardW / 2f, cy + cardH / 2f)

            // Card background & subtle border
            canvas.drawRoundRect(cardRect, 22f, 22f, cardBgPaint)
            canvas.drawRoundRect(cardRect, 22f, 22f, cardBorderPaint)

            // Shield circle icon
            val badgeY = cy - 65f
            canvas.drawCircle(cx, badgeY, 28f, badgeCirclePaint)
            canvas.drawCircle(cx, badgeY, 28f, badgeBorderPaint)

            // Vector Shield Path
            val shieldPath = Path().apply {
                moveTo(cx, badgeY - 14f)
                lineTo(cx + 12f, badgeY - 8f)
                lineTo(cx + 12f, badgeY + 4f)
                quadTo(cx + 12f, badgeY + 14f, cx, badgeY + 18f)
                quadTo(cx - 12f, badgeY + 14f, cx - 12f, badgeY + 4f)
                lineTo(cx - 12f, badgeY - 8f)
                close()
            }
            canvas.drawPath(shieldPath, shieldIconPaint)

            // Title & Subtitle
            canvas.drawText("Érzékeny tartalom elrejtve", cx, cy - 2f, titleTextPaint)
            canvas.drawText("A ChildSafety szülői felügyelet által védve", cx, cy + 30f, subtitleTextPaint)

            // Interactive Action Pill Button
            val pillW = minOf(cardW - 48f, 340f)
            val pillH = 54f
            val pillTop = cy + 54f
            buttonBounds.set(cx - pillW / 2f, pillTop, cx + pillW / 2f, pillTop + pillH)

            canvas.drawRoundRect(buttonBounds, 27f, 27f, pillBgPaint)
            canvas.drawRoundRect(buttonBounds, 27f, 27f, pillBorderPaint)
            canvas.drawText("🔒 Megtekintés (PIN szükséges)", cx, pillTop + 35f, pillTextPaint)

        } else if (h >= 100f && w >= 180f) {
            // Compact Mode
            canvas.drawText("🛡️ Érzékeny tartalom", cx, cy - 6f, titleTextPaint)
            canvas.drawText("ChildSafety által védve", cx, cy + 24f, subtitleTextPaint)
        } else {
            // Micro Mode
            canvas.drawText("🛡️ Védve", cx, cy + 10f, titleTextPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_UP) {
            if (buttonBounds.contains(event.x, event.y)) {
                if (onUnlockRequested != null) {
                    onUnlockRequested?.invoke()
                } else {
                    Toast.makeText(context, "A feloldáshoz nyisd meg a ChildSafety appot!", Toast.LENGTH_SHORT).show()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
