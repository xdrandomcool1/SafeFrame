package com.childsafety.engine.keyboard.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View

/**
 * Drawn over the whole keyboard window (strip included), so key previews and long-press choices can
 * rise above the top row. Takes no touches and is invisible to accessibility; the key view drives
 * it. Everything is preallocated; previews appear and disappear with the finger (no animation).
 */
@SuppressLint("ViewConstructor")
class PopupLayer(context: Context) : View(context) {
    var theme: KeyboardTheme = KeyboardTheme.LIGHT

    private val density = resources.displayMetrics.density
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = density }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val rect = RectF()
    private val keyRect = RectF()
    private val here = IntArray(2)
    private val there = IntArray(2)
    private var offX = 0f
    private var offY = 0f

    // Previews per finger slot.
    private val previewKey = IntArray(KeyboardView.MAX_POINTERS) { -1 }
    private val previewRects = Array(KeyboardView.MAX_POINTERS) { RectF() }
    private val previewText = arrayOfNulls<String>(KeyboardView.MAX_POINTERS)

    // Long-press choices.
    private var choices: List<String> = emptyList()
    private var choiceUpper = false
    private val choiceRect = RectF()
    private var cellW = 0f
    private var cellH = 0f
    private var perRow = 1
    private var selected = -1

    // Glide trail.
    private val trail = Path()
    private var trailOn = false
    private var source: KeyboardView? = null

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        isClickable = false
        isFocusable = false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = false

    /**
     * The layer must not decide the keyboard's height: it asks for nothing on the parent's first
     * (wrap) pass and takes the exact size of the keys + strip on the second. Asking for the full
     * window made the keyboard fill the screen (found on the emulator).
     */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else 0
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), h)
    }

    private fun syncOffset(kb: View) {
        getLocationInWindow(here)
        kb.getLocationInWindow(there)
        offX = (there[0] - here[0]).toFloat()
        offY = (there[1] - here[1]).toFloat()
    }

    fun showPreview(slot: Int, kb: KeyboardView, key: Int) {
        syncOffset(kb)
        kb.keyRect(key, keyRect)
        keyRect.offset(offX, offY)
        val w = keyRect.width().coerceAtLeast(40f * density) * 1.15f
        val h = keyRect.height() * 1.15f
        val r = previewRects[slot]
        r.set(keyRect.centerX() - w / 2, keyRect.top - h - 4f * density, keyRect.centerX() + w / 2, keyRect.top - 4f * density)
        if (r.left < 0) r.offset(-r.left, 0f)
        if (r.right > width) r.offset(width - r.right, 0f)
        previewKey[slot] = key
        previewText[slot] = if (kb.shiftMode != com.childsafety.engine.keyboard.logic.ShiftState.Mode.OFF) kb.upperLabel(key)
            else kb.geometry?.key(key)?.label
        invalidate()
    }

    fun hidePreview(slot: Int) {
        if (previewKey[slot] < 0) return
        previewKey[slot] = -1
        invalidate()
    }

    /** Opens the long-press choices over [key]; returns the initially selected choice. */
    fun showPopup(kb: KeyboardView, key: Int, list: List<String>, upper: Boolean): Int {
        syncOffset(kb)
        kb.keyRect(key, keyRect)
        keyRect.offset(offX, offY)
        choices = list
        choiceUpper = upper
        cellW = keyRect.width().coerceAtLeast(36f * density)
        cellH = keyRect.height().coerceAtLeast(44f * density)
        perRow = list.size.coerceAtMost(((width - 8f * density) / cellW).toInt().coerceAtLeast(1)).coerceAtMost(8)
        val rows = (list.size + perRow - 1) / perRow
        val w = cellW * perRow
        val h = cellH * rows
        choiceRect.set(keyRect.centerX() - cellW / 2, keyRect.top - h - 6f * density, keyRect.centerX() - cellW / 2 + w, keyRect.top - 6f * density)
        if (choiceRect.right > width - 4f * density) choiceRect.offset(width - 4f * density - choiceRect.right, 0f)
        if (choiceRect.left < 4f * density) choiceRect.offset(4f * density - choiceRect.left, 0f)
        if (choiceRect.top < 0) choiceRect.offset(0f, -choiceRect.top)
        selected = 0
        text.textSize = cellH * 0.42f
        invalidate()
        return selected
    }

    /** The choice under a finger at (x, y) in the key view's coordinates. */
    fun choiceAt(x: Float, y: Float): Int {
        if (choices.isEmpty()) return -1
        val lx = x + offX
        val ly = y + offY
        val col = ((lx - choiceRect.left) / cellW).toInt().coerceIn(0, perRow - 1)
        val rows = (choices.size + perRow - 1) / perRow
        // The finger usually stays on the key below: rows count from the bottom row of choices upward.
        val rowFromTop = if (ly >= choiceRect.bottom) rows - 1 else ((ly - choiceRect.top) / cellH).toInt().coerceIn(0, rows - 1)
        val i = (rowFromTop * perRow + col).coerceIn(0, choices.size - 1)
        if (i != selected) { selected = i; invalidate() }
        return selected
    }

    fun choiceText(i: Int): String? = choices.getOrNull(i)

    fun hidePopup() {
        choices = emptyList()
        selected = -1
        invalidate()
    }

    fun showTrail(kb: KeyboardView) {
        if (source !== kb || !trailOn) syncOffset(kb)
        source = kb
        trailOn = true
        trail.rewind()
        val n = kb.glideCount
        if (n > 0) {
            trail.moveTo(kb.glideX[0] + offX, kb.glideY[0] + offY + kb.paddingTop)
            for (i in 1 until n) trail.lineTo(kb.glideX[i] + offX, kb.glideY[i] + offY + kb.paddingTop)
        }
        invalidate()
    }

    fun hideTrail() {
        trailOn = false
        trail.rewind()
        invalidate()
    }

    fun clearAll() {
        for (i in previewKey.indices) previewKey[i] = -1
        hidePopup()
        hideTrail()
    }

    override fun onDraw(canvas: Canvas) {
        val r6 = 8f * density
        if (trailOn) {
            trailPaint.color = theme.trail
            trailPaint.alpha = 200
            trailPaint.strokeWidth = 5f * density
            canvas.drawPath(trail, trailPaint)
        }
        for (slot in previewKey.indices) {
            if (previewKey[slot] < 0) continue
            val r = previewRects[slot]
            bg.color = theme.popup
            canvas.drawRoundRect(r, r6, r6, bg)
            border.color = theme.divider
            canvas.drawRoundRect(r, r6, r6, border)
            text.color = theme.label
            text.textSize = r.height() * 0.5f
            canvas.drawText(previewText[slot] ?: "", r.centerX(), r.centerY() + text.textSize * 0.36f, text)
        }
        if (choices.isNotEmpty()) {
            bg.color = theme.popup
            canvas.drawRoundRect(choiceRect, r6, r6, bg)
            border.color = theme.divider
            canvas.drawRoundRect(choiceRect, r6, r6, border)
            text.textSize = cellH * 0.42f
            for (i in choices.indices) {
                val col = i % perRow
                val row = i / perRow
                rect.set(choiceRect.left + col * cellW, choiceRect.top + row * cellH, choiceRect.left + (col + 1) * cellW, choiceRect.top + (row + 1) * cellH)
                if (i == selected) {
                    bg.color = theme.popupSelected
                    canvas.drawRoundRect(rect, r6, r6, bg)
                }
                text.color = if (i == selected) theme.onPopupSelected else theme.label
                val label = if (choiceUpper) choices[i].uppercase() else choices[i]
                canvas.drawText(label, rect.centerX(), rect.centerY() + text.textSize * 0.36f, text)
            }
        }
    }
}
