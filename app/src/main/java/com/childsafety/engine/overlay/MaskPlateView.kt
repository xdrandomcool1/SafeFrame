package com.childsafety.engine.overlay

import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import com.childsafety.engine.policy.ResolvedMaskRegion
import kotlin.math.abs

/**
 * 100% Opaque Frosted Glass Privacy Shield & Floating Blocking Window.
 * Supports multi-window creation, free dragging across the screen, z-order elevation,
 * and unified card-stacking with stack indicators.
 */
class MaskPlateView(context: Context) : View(context) {

    private var currentRegion: ResolvedMaskRegion? = null
    var windowParams: WindowManager.LayoutParams? = null

    var onUnlockRequested: (() -> Unit)? = null
    var onDragMove: ((newX: Int, newY: Int) -> Unit)? = null
    var onBringToFront: (() -> Unit)? = null
    var onToggleStackRequested: (() -> Unit)? = null

    var stackIndex: Int = 1
    var stackTotal: Int = 1
    var isStackedMode: Boolean = false

    // Base background paint
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    // Frosted glass inner glow
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    // Border paint (changes based on active/top state)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f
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

    // Header pills & badges
    private val stackBadgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(30, 58, 138) // Blue-900 (#1E3A8A)
        style = Paint.Style.FILL
    }

    private val stackBadgeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(96, 165, 250)
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }

    private val stackBtnBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(51, 65, 85) // Slate-700
        style = Paint.Style.FILL
    }

    private val stackBtnBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(148, 163, 184)
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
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
        textSize = 30f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val subtitleTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(148, 163, 184) // Slate-400 (#94A3B8)
        textSize = 20f
        textAlign = Paint.Align.CENTER
    }

    private val headerTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(226, 232, 240)
        textSize = 19f
        textAlign = Paint.Align.LEFT
        isFakeBoldText = true
    }

    private val pillTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(226, 232, 240) // Slate-200 (#E2E8F0)
        textSize = 21f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(191, 219, 254) // Blue-200
        textSize = 18f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val buttonBounds = RectF()
    private val stackToggleBounds = RectF()

    // Touch and Drag tracking
    private var initialX = 0
    private var initialY = 0
    private var initialTouchX = 0f
    private var initialTouchY = 0f
    var isDragging = false
        private set
    private val touchSlop = 14f

    fun setRegion(region: ResolvedMaskRegion) {
        this.currentRegion = region
        postInvalidate()
    }

    fun getCurrentRegion(): ResolvedMaskRegion? = currentRegion

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return

        // 100% Opaque Frosted Glass Linear Gradient
        bgPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            Color.rgb(26, 34, 48), // #1A2230
            Color.rgb(14, 18, 26), // #0E121A
            Shader.TileMode.CLAMP
        )

        // Frosted Center Glow
        glowPaint.shader = RadialGradient(
            w / 2f, h / 2f,
            maxOf(w, h) * 0.75f,
            Color.rgb(42, 54, 76),
            Color.rgb(16, 22, 32),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val outerRect = RectF(3f, 3f, w - 3f, h - 3f)

        val isTop = (stackIndex == stackTotal)

        // Highlight active / top window border
        if (isTop && stackTotal > 1) {
            borderPaint.color = Color.rgb(56, 189, 248) // Sky-400
            borderPaint.strokeWidth = 4f
        } else {
            borderPaint.color = Color.rgb(71, 85, 105) // Slate-600
            borderPaint.strokeWidth = 2.5f
        }

        // 1. Draw 100% Solid Frosted Base (Completely Opaque, Alpha 255)
        canvas.drawRoundRect(outerRect, 28f, 28f, bgPaint)
        canvas.drawRoundRect(outerRect, 28f, 28f, glowPaint)
        canvas.drawRoundRect(outerRect, 28f, 28f, borderPaint)

        val cx = w / 2f
        val cy = h / 2f

        // 2. Full Glass Window Layout (w >= 280, h >= 220)
        if (w >= 280f && h >= 200f) {
            // Top Header: Drag handle & Stack Controls
            val headerTop = 16f
            canvas.drawText("⁝⁝ Mozgatható", 22f, headerTop + 24f, headerTextPaint)

            // Stack Badge
            if (stackTotal > 1) {
                val badgeW = 120f
                val badgeH = 34f
                val badgeRight = if (w > 360f) w - 140f else w - 18f
                val badgeRect = RectF(badgeRight - badgeW, headerTop + 4f, badgeRight, headerTop + 4f + badgeH)
                canvas.drawRoundRect(badgeRect, 17f, 17f, stackBadgeBgPaint)
                canvas.drawRoundRect(badgeRect, 17f, 17f, stackBadgeBorderPaint)
                canvas.drawText("📚 $stackIndex / $stackTotal", badgeRect.centerX(), badgeRect.centerY() + 6f, badgeTextPaint)

                // Stack / Unstack Toggle Button
                if (w > 360f) {
                    val btnW = 110f
                    val btnH = 34f
                    val btnRight = w - 18f
                    stackToggleBounds.set(btnRight - btnW, headerTop + 4f, btnRight, headerTop + 4f + btnH)
                    canvas.drawRoundRect(stackToggleBounds, 17f, 17f, stackBtnBgPaint)
                    canvas.drawRoundRect(stackToggleBounds, 17f, 17f, stackBtnBorderPaint)
                    val toggleLabel = if (isStackedMode) "🗂️ Szétnyit" else "📚 Stack"
                    canvas.drawText(toggleLabel, stackToggleBounds.centerX(), stackToggleBounds.centerY() + 6f, badgeTextPaint)
                }
            } else {
                stackToggleBounds.setEmpty()
            }

            // Inner Card
            val cardW = minOf(w - 36f, 480f)
            val cardH = minOf(h - 80f, 210f)
            val cardTop = cy - cardH / 2f + 16f
            val cardRect = RectF(cx - cardW / 2f, cardTop, cx + cardW / 2f, cardTop + cardH)

            canvas.drawRoundRect(cardRect, 20f, 20f, cardBgPaint)
            canvas.drawRoundRect(cardRect, 20f, 20f, cardBorderPaint)

            // Shield circle icon
            val badgeY = cardTop + 48f
            canvas.drawCircle(cx, badgeY, 24f, badgeCirclePaint)
            canvas.drawCircle(cx, badgeY, 24f, badgeBorderPaint)

            // Vector Shield Path
            val shieldPath = Path().apply {
                moveTo(cx, badgeY - 12f)
                lineTo(cx + 10f, badgeY - 7f)
                lineTo(cx + 10f, badgeY + 3f)
                quadTo(cx + 10f, badgeY + 12f, cx, badgeY + 15f)
                quadTo(cx - 10f, badgeY + 12f, cx - 10f, badgeY + 3f)
                lineTo(cx - 10f, badgeY - 7f)
                close()
            }
            canvas.drawPath(shieldPath, shieldIconPaint)

            // Category Title & Subtitle
            val categoryName = currentRegion?.category?.displayName ?: "Érzékeny tartalom"
            canvas.drawText(categoryName, cx, cardTop + 104f, titleTextPaint)
            canvas.drawText("ChildSafety szülői védelem által zárolva", cx, cardTop + 132f, subtitleTextPaint)

            // Unlock Button
            val pillW = minOf(cardW - 40f, 320f)
            val pillH = 46f
            val pillTop = cardTop + cardH - pillH - 14f
            buttonBounds.set(cx - pillW / 2f, pillTop, cx + pillW / 2f, pillTop + pillH)

            canvas.drawRoundRect(buttonBounds, 23f, 23f, pillBgPaint)
            canvas.drawRoundRect(buttonBounds, 23f, 23f, pillBorderPaint)
            canvas.drawText("🔒 Feloldás (PIN)", cx, pillTop + 30f, pillTextPaint)

        } else if (h >= 100f && w >= 180f) {
            // Compact Mode
            canvas.drawText("🛡️ Érzékeny tartalom", cx, cy - 6f, titleTextPaint)
            val stackTxt = if (stackTotal > 1) " (Stack: $stackIndex/$stackTotal)" else ""
            canvas.drawText("ChildSafety által védve$stackTxt", cx, cy + 24f, subtitleTextPaint)
            buttonBounds.setEmpty()
            stackToggleBounds.setEmpty()
        } else {
            // Micro Mode
            canvas.drawText("🛡️ Védve ($stackIndex/$stackTotal)", cx, cy + 10f, titleTextPaint)
            buttonBounds.setEmpty()
            stackToggleBounds.setEmpty()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                initialTouchX = event.rawX
                initialTouchY = event.rawY
                initialX = windowParams?.x ?: 0
                initialY = windowParams?.y ?: 0
                isDragging = false

                // Bring this window to the top of the stack on touch
                onBringToFront?.invoke()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = (event.rawX - initialTouchX).toInt()
                val dy = (event.rawY - initialTouchY).toInt()

                if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                    isDragging = true
                }

                if (isDragging) {
                    val newX = initialX + dx
                    val newY = initialY + dy
                    onDragMove?.invoke(newX, newY)
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                if (!isDragging) {
                    val x = event.x
                    val y = event.y

                    if (!stackToggleBounds.isEmpty && stackToggleBounds.contains(x, y)) {
                        onToggleStackRequested?.invoke()
                        return true
                    }

                    if (!buttonBounds.isEmpty && buttonBounds.contains(x, y)) {
                        if (onUnlockRequested != null) {
                            onUnlockRequested?.invoke()
                        } else {
                            Toast.makeText(context, "A feloldáshoz nyisd meg a ChildSafety alkalmazást!", Toast.LENGTH_SHORT).show()
                        }
                        return true
                    }
                }
                isDragging = false
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                isDragging = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
