package com.childsafety.engine.keyboard.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import com.childsafety.engine.keyboard.logic.ShiftState
import com.childsafety.engine.keyboard.model.Key
import com.childsafety.engine.keyboard.model.KeyCode
import com.childsafety.engine.keyboard.model.KeyGeometry
import com.childsafety.engine.keyboard.model.KeyIcon
import com.childsafety.engine.keyboard.model.KeyKind
import com.childsafety.engine.keyboard.model.KeyboardLayout
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The key area. Draws every key on one canvas and tracks up to [MAX_POINTERS] fingers at once.
 *
 * - **Rollover**: a key is typed when its finger lifts; when another finger lands first, the earlier
 *   key is typed at that moment, so fast two-thumb typing keeps every letter in order.
 * - **Hit areas** come from [KeyGeometry]: no dead gaps between keys or on the row stagger.
 * - Long press opens the key's choices (slide to pick, lift to type); a drag over letters starts a
 *   glide; a sideways drag on space moves the cursor; a leftward drag from delete selects words.
 * - Nothing here allocates per touch or per frame: pointers, paints, rectangles and the glide path
 *   buffer are preallocated. Feedback is one-shot (preview while pressed); nothing animates by itself.
 */
@SuppressLint("ViewConstructor")
class KeyboardView(context: Context, private val listener: Listener) : View(context) {

    interface Listener {
        /** A character or text key was typed ([text] already shifted). */
        fun onText(text: String, key: Key?)
        fun onFunction(code: Int)
        /** Delete held: [step] counts the repeats (the service speeds up and switches to words). */
        fun onDeleteRepeat(step: Int)
        /** Delete swiped left over [words] words; [done] = finger lifted (0 = cancelled). */
        fun onDeleteSwipe(words: Int, done: Boolean)
        /** Space swiped: move the cursor by [chars] (negative = left). */
        fun onCursorMove(chars: Int)
        fun onGlide(xs: FloatArray, ys: FloatArray, n: Int)
        fun onSpaceLongPress()
        fun feedback(code: Int)
    }

    private class Pointer {
        var id = -1
        var key = -1
        var downX = 0f
        var downY = 0f
        var mode = MODE_NONE
        var committed = false
        var steps = 0
        var choice = 0
        fun clear() { id = -1; key = -1; mode = MODE_NONE; committed = false; steps = 0; choice = 0 }
    }

    var popupLayer: PopupLayer? = null
    var theme: KeyboardTheme = KeyboardTheme.LIGHT
        set(v) { field = v; invalidate() }
    var keyPreview = true
    var glideEnabled = true
    var glideTrail = true
    var spaceCursor = true
    var deleteSwipe = true
    var longPressMs = 300L
    var rowHeightPx = 0f
    var spaceLabel = ""
        set(v) { field = v; invalidate() }
    var shiftMode: ShiftState.Mode = ShiftState.Mode.OFF
        set(v) { if (field != v) { field = v; invalidate(); a11y.invalidateAll() } }
    var enterIcon: KeyIcon = KeyIcon.ENTER
        set(v) { if (field != v) { field = v; invalidate() } }
    var enterLabel = ""

    private var layout: KeyboardLayout? = null
    var geometry: KeyGeometry? = null
        private set
    private var upper: Array<String> = emptyArray()

    private val pointers = Array(MAX_POINTERS) { Pointer() }
    private val longPress = Array(MAX_POINTERS) { slot -> Runnable { onLongPress(slot) } }
    private val repeat = Array(MAX_POINTERS) { slot -> Runnable { onRepeat(slot) } }
    private var chordedWhileShift = false

    // Glide path (one finger at a time).
    val glideX = FloatArray(MAX_GLIDE)
    val glideY = FloatArray(MAX_GLIDE)
    var glideCount = 0
        private set

    private val density = resources.displayMetrics.density
    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif", Typeface.NORMAL) }
    private val fnPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.RIGHT }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val radius = 6f * density
    private val a11y = A11y()

    init {
        isHapticFeedbackEnabled = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    fun setLayout(l: KeyboardLayout) {
        cancelAll()
        layout = l
        upper = Array(l.keys.size) { i -> val k = l.keys[i]; if (k.isLetter) k.label.uppercase() else k.label }
        rebuild()
        requestLayout()
        invalidate()
        a11y.invalidateAll()
    }

    val currentLayout: KeyboardLayout? get() = layout

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val rows = layout?.rows?.size ?: 4
        setMeasuredDimension(w, (rowHeightPx * rows).toInt() + paddingTop + paddingBottom)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = rebuild()

    private fun rebuild() {
        val l = layout ?: return
        if (width == 0 || height == 0) return
        geometry = KeyGeometry(l, width.toFloat(), (height - paddingTop - paddingBottom).toFloat(), 6f * density, 9f * density)
        val g = geometry!!
        labelPaint.textSize = (g.rowHeight * 0.42f).coerceAtMost(g.unit * 0.62f)
        fnPaint.textSize = (g.rowHeight * 0.27f).coerceAtMost(g.unit * 0.34f)
        hintPaint.textSize = g.rowHeight * 0.2f
    }

    override fun onDetachedFromWindow() {
        // 2.14.1: no repeat or long press may outlive its key (or reach the next editor).
        cancelAll()
        super.onDetachedFromWindow()
    }

    /** Drops every finger, timer and popup (new layout, new editor, hidden keyboard). */
    fun cancelAll() {
        for (i in 0 until MAX_POINTERS) {
            removeCallbacks(longPress[i]); removeCallbacks(repeat[i])
            pointers[i].clear()
        }
        glideCount = 0
        popupLayer?.clearAll()
        invalidate()
    }

    // --- drawing ---

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(theme.background)
        val g = geometry ?: return
        val l = layout ?: return
        canvas.save()
        canvas.translate(0f, paddingTop.toFloat())
        val shifted = shiftMode != ShiftState.Mode.OFF
        for (i in 0 until g.keyCount) {
            val k = l.keys[i]
            val pressed = isPressed(i)
            keyPaint.color = when (k.kind) {
                KeyKind.ACTION -> if (pressed) theme.actionPressed else theme.action
                KeyKind.FUNCTION -> if (pressed) theme.functionPressed else theme.function
                else -> if (pressed) theme.keyPressed else theme.key
            }
            rect.set(g.visual[i * 4], g.visual[i * 4 + 1], g.visual[i * 4 + 2], g.visual[i * 4 + 3])
            canvas.drawRoundRect(rect, radius, radius, keyPaint)
            val cx = rect.centerX()
            val cy = rect.centerY()
            val glyph = glyphFor(k)
            val color = if (k.kind == KeyKind.ACTION) theme.onAction else theme.label
            when {
                glyph != null -> {
                    iconPaint.color = color
                    KeyIcons.draw(canvas, glyph, cx, cy, (rect.height() * 0.46f).coerceAtMost(rect.width() * 0.5f), iconPaint)
                }
                k.kind == KeyKind.SPACE -> {
                    hintPaint.color = theme.hint
                    hintPaint.textAlign = Paint.Align.CENTER
                    canvas.drawText(spaceLabel, cx, cy + hintPaint.textSize * 0.35f, hintPaint)
                    hintPaint.textAlign = Paint.Align.RIGHT
                }
                k.kind == KeyKind.FUNCTION || k.label.length > 2 -> {
                    fnPaint.color = color
                    canvas.drawText(k.label, cx, cy + fnPaint.textSize * 0.36f, fnPaint)
                }
                else -> {
                    labelPaint.color = color
                    val text = if (shifted) upper[i] else k.label
                    canvas.drawText(text, cx, cy + labelPaint.textSize * 0.36f, labelPaint)
                }
            }
            if (k.hint != null && k.kind == KeyKind.CHAR) {
                hintPaint.color = theme.hint
                canvas.drawText(k.hint, rect.right - 4f * density, rect.top + hintPaint.textSize + 2f * density, hintPaint)
            }
        }
        canvas.restore()
    }

    private fun glyphFor(k: Key): KeyIcons.Glyph? = when (k.code) {
        KeyCode.SHIFT -> when (shiftMode) {
            ShiftState.Mode.OFF -> KeyIcons.Glyph.SHIFT
            ShiftState.Mode.ONE_SHOT -> KeyIcons.Glyph.SHIFT_ON
            ShiftState.Mode.LOCKED -> KeyIcons.Glyph.SHIFT_LOCKED
        }
        KeyCode.ENTER -> KeyIcons.of(enterIcon)
        else -> k.icon?.let { KeyIcons.of(it) }
    }

    private fun isPressed(i: Int): Boolean {
        for (p in pointers) if (p.id >= 0 && p.key == i && p.mode != MODE_GLIDE) return true
        return false
    }

    // --- touch ---

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val g = geometry ?: return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = e.actionIndex
                // Rollover: whatever the other fingers are on is typed now, in order.
                for (slot in 0 until MAX_POINTERS) {
                    val p = pointers[slot]
                    if (p.id >= 0 && p.mode == MODE_KEY && !p.committed) commitRollover(slot)
                }
                val slot = freeSlot() ?: return true
                val p = pointers[slot]
                p.clear()
                p.id = e.getPointerId(idx)
                p.downX = e.getX(idx)
                p.downY = e.getY(idx) - paddingTop
                p.key = g.keyAt(p.downX, p.downY)
                p.mode = MODE_KEY
                onKeyDown(slot)
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until e.pointerCount) {
                    val slot = slotOf(e.getPointerId(i))
                    if (slot >= 0) onMove(slot, e, i)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val idx = e.actionIndex
                val slot = slotOf(e.getPointerId(idx))
                if (slot >= 0) onUp(slot, e.getX(idx), e.getY(idx) - paddingTop)
            }
            MotionEvent.ACTION_CANCEL -> cancelAll()
        }
        return true
    }

    private fun onKeyDown(slot: Int) {
        val p = pointers[slot]
        val k = geometry?.key(p.key) ?: return
        listener.feedback(k.code)
        if (k.code == KeyCode.SHIFT) {
            listener.onFunction(KeyCode.SHIFT)
            chordedWhileShift = false
            p.committed = true
        }
        if (k.kind == KeyKind.CHAR && keyPreview) popupLayer?.showPreview(slot, this, p.key)
        if (k.code == KeyCode.DELETE) postDelayed(repeat[slot], INITIAL_REPEAT_MS)
        else if (k.popup.isNotEmpty() || k.code == KeyCode.SPACE) postDelayed(longPress[slot], longPressMs)
        invalidate()
    }

    private fun onMove(slot: Int, e: MotionEvent, i: Int) {
        val g = geometry ?: return
        val p = pointers[slot]
        val x = e.getX(i)
        val y = e.getY(i) - paddingTop
        val k = g.key(p.key)
        when (p.mode) {
            MODE_LONGPRESS -> popupLayer?.let { p.choice = it.choiceAt(x, y + paddingTop) }
            MODE_GLIDE -> {
                for (h in 0 until e.historySize) addGlidePoint(e.getHistoricalX(i, h), e.getHistoricalY(i, h) - paddingTop)
                addGlidePoint(x, y)
                if (glideTrail) popupLayer?.showTrail(this)
            }
            MODE_SPACE -> {
                val steps = ((x - p.downX) / (g.unit * 0.33f)).toInt()
                if (steps != p.steps) { listener.onCursorMove(steps - p.steps); p.steps = steps }
            }
            MODE_DELETE -> {
                val words = if (x - p.downX > -g.unit * 0.5f) 0 else ((p.downX - x) / (g.unit * 1.1f)).toInt() + 1
                if (words != p.steps) { p.steps = words; listener.onDeleteSwipe(words, false) }
            }
            MODE_KEY -> {
                val dx = x - p.downX
                if (k.code == KeyCode.SPACE && spaceCursor && abs(dx) > g.unit * 0.6f) {
                    removeCallbacks(longPress[slot])
                    p.mode = MODE_SPACE; p.steps = 0
                    return
                }
                if (k.code == KeyCode.DELETE && deleteSwipe && dx < -g.unit * 0.8f && !p.committed) {
                    removeCallbacks(repeat[slot])
                    p.mode = MODE_DELETE; p.steps = 0
                    return
                }
                val now = g.keyAt(x, y)
                if (now == p.key) return
                val single = activeCount() == 1
                if (glideEnabled && single && k.isLetter && hypot(dx, y - p.downY) > g.unit * 0.7f && !p.committed) {
                    removeCallbacks(longPress[slot])
                    popupLayer?.hidePreview(slot)
                    p.mode = MODE_GLIDE
                    glideCount = 0
                    addGlidePoint(p.downX, p.downY)
                    addGlidePoint(x, y)
                    return
                }
                // Sliding onto another key retypes it (no glide): the preview follows.
                if (p.committed) return
                removeCallbacks(longPress[slot])
                removeCallbacks(repeat[slot])
                p.key = now
                val nk = g.key(now)
                if (nk.kind == KeyKind.CHAR && keyPreview) popupLayer?.showPreview(slot, this, now) else popupLayer?.hidePreview(slot)
                if (nk.popup.isNotEmpty() || nk.code == KeyCode.SPACE) postDelayed(longPress[slot], longPressMs)
                invalidate()
            }
        }
    }

    private fun onUp(slot: Int, x: Float, y: Float) {
        val g = geometry
        val p = pointers[slot]
        removeCallbacks(longPress[slot]); removeCallbacks(repeat[slot])
        popupLayer?.hidePreview(slot)
        if (g != null) when (p.mode) {
            MODE_LONGPRESS -> {
                val choice = popupLayer?.choiceText(p.choice)
                popupLayer?.hidePopup()
                val letter = g.key(p.key).isLetter
                if (choice != null) listener.onText(if (letter && shiftMode != ShiftState.Mode.OFF) choice.uppercase() else choice, null)
            }
            MODE_GLIDE -> {
                popupLayer?.hideTrail()
                if (glideCount >= 2) listener.onGlide(glideX, glideY, glideCount)
            }
            MODE_SPACE -> Unit
            MODE_DELETE -> listener.onDeleteSwipe(p.steps, true)
            MODE_KEY -> if (!p.committed) type(p.key) else {
                val k = g.key(p.key)
                // Shift held while typing letters: back to lower case when it lifts (chord).
                if (k.code == KeyCode.SHIFT && chordedWhileShift) listener.onFunction(SHIFT_CHORD_END)
                if (k.code == KeyCode.DELETE && p.steps == 0) listener.onDeleteRepeat(0)
            }
        }
        p.clear()
        invalidate()
    }

    private fun commitRollover(slot: Int) {
        val p = pointers[slot]
        val k = geometry?.key(p.key) ?: return
        if (k.kind != KeyKind.CHAR && k.kind != KeyKind.SPACE) return
        removeCallbacks(longPress[slot])
        popupLayer?.hidePreview(slot)
        type(p.key)
        p.committed = true
    }

    private fun type(index: Int) {
        val g = geometry ?: return
        val k = g.key(index)
        when {
            k.kind == KeyKind.CHAR -> {
                if (isShiftHeld()) chordedWhileShift = true
                listener.onText(k.output(shiftMode != ShiftState.Mode.OFF), k)
            }
            k.code == KeyCode.SPACE -> listener.onText(" ", k)
            k.code == KeyCode.DELETE -> listener.onDeleteRepeat(0)
            k.code == KeyCode.SHIFT -> Unit
            else -> listener.onFunction(k.code)
        }
    }

    /** A finger is on shift right now (a chord: capitals until it lifts). */
    fun isShiftHeld(): Boolean {
        val g = geometry ?: return false
        for (p in pointers) if (p.id >= 0 && p.key >= 0 && g.key(p.key).code == KeyCode.SHIFT) return true
        return false
    }

    private fun onLongPress(slot: Int) {
        val p = pointers[slot]
        if (p.id < 0 || p.mode != MODE_KEY || !isAttachedToWindow) return
        val k = geometry?.key(p.key) ?: return
        if (k.code == KeyCode.SPACE) {
            p.committed = true
            listener.onSpaceLongPress()
            return
        }
        popupLayer?.hidePreview(slot)
        val layer = popupLayer ?: return
        p.mode = MODE_LONGPRESS
        p.choice = layer.showPopup(this, p.key, k.popup, shiftMode != ShiftState.Mode.OFF && k.isLetter)
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        invalidate()
    }

    private fun onRepeat(slot: Int) {
        val p = pointers[slot]
        // 2.14.1: the loop dies with its key.
        if (p.id < 0 || p.mode != MODE_KEY || !isAttachedToWindow) return
        p.committed = true
        p.steps++
        listener.onDeleteRepeat(p.steps)
        val delay = when {
            p.steps < 6 -> 80L
            p.steps < 16 -> 55L
            else -> 35L
        }
        postDelayed(repeat[slot], delay)
    }

    private fun addGlidePoint(x: Float, y: Float) {
        if (glideCount >= MAX_GLIDE) return
        if (glideCount > 0 && hypot(x - glideX[glideCount - 1], y - glideY[glideCount - 1]) < 2f * density) return
        glideX[glideCount] = x
        glideY[glideCount] = y
        glideCount++
    }

    private fun activeCount(): Int = pointers.count { it.id >= 0 }
    private fun freeSlot(): Int? = (0 until MAX_POINTERS).firstOrNull { pointers[it].id < 0 }
    private fun slotOf(id: Int): Int {
        for (i in 0 until MAX_POINTERS) if (pointers[i].id == id) return i
        return -1
    }

    /** Key rectangle in this view's coordinates (for the popup layer). */
    fun keyRect(index: Int, out: RectF) {
        val g = geometry ?: return
        out.set(g.visual[index * 4], g.visual[index * 4 + 1] + paddingTop, g.visual[index * 4 + 2], g.visual[index * 4 + 3] + paddingTop)
    }

    fun upperLabel(index: Int) = upper.getOrElse(index) { "" }

    // --- accessibility: one virtual node per key; TalkBack's lift-to-type clicks it ---

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider = a11y

    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        val am = context.getSystemService(AccessibilityManager::class.java)
        if (am?.isTouchExplorationEnabled != true) return super.dispatchHoverEvent(event)
        val g = geometry ?: return true
        val k = g.keyAt(event.x, event.y - paddingTop)
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> a11y.hover(k)
            MotionEvent.ACTION_HOVER_EXIT -> {
                // Lift to type: the key under the finger when it leaves the screen.
                if (k >= 0 && k == a11y.hovered && event.y in 0f..height.toFloat()) a11y.performAction(k, AccessibilityNodeInfo.ACTION_CLICK, null)
                a11y.hover(-1)
            }
        }
        return true
    }

    var describe: (Key, Boolean) -> String = { k, _ -> k.label }

    private inner class A11y : AccessibilityNodeProvider() {
        var hovered = -1
        private val bounds = Rect()
        private val loc = IntArray(2)

        fun invalidateAll() {
            if (!isAttachedToWindow) return
            val am = context.getSystemService(AccessibilityManager::class.java)
            if (am?.isEnabled != true) return
            sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        }

        fun hover(k: Int) {
            if (k == hovered) return
            if (hovered >= 0) send(hovered, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
            hovered = k
            if (k >= 0) send(k, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER)
        }

        private fun send(k: Int, type: Int) {
            val am = context.getSystemService(AccessibilityManager::class.java) ?: return
            if (!am.isEnabled) return
            val ev = AccessibilityEvent.obtain(type)
            ev.packageName = context.packageName
            ev.className = KeyboardView::class.java.name
            ev.setSource(this@KeyboardView, k)
            ev.contentDescription = label(k)
            parent?.requestSendAccessibilityEvent(this@KeyboardView, ev)
        }

        private fun label(k: Int): String {
            val key = geometry?.key(k) ?: return ""
            return describe(key, shiftMode != ShiftState.Mode.OFF)
        }

        override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? {
            val g = geometry
            if (virtualViewId == HOST_VIEW_ID) {
                val info = AccessibilityNodeInfo.obtain(this@KeyboardView)
                onInitializeAccessibilityNodeInfo(info)
                if (g != null) for (i in 0 until g.keyCount) info.addChild(this@KeyboardView, i)
                return info
            }
            if (g == null || virtualViewId !in 0 until g.keyCount) return null
            val info = AccessibilityNodeInfo.obtain(this@KeyboardView, virtualViewId)
            info.packageName = context.packageName
            info.className = "android.inputmethodservice.Keyboard\$Key"
            info.contentDescription = label(virtualViewId)
            info.setParent(this@KeyboardView)
            info.setSource(this@KeyboardView, virtualViewId)
            bounds.set(g.visual[virtualViewId * 4].toInt(), (g.visual[virtualViewId * 4 + 1] + paddingTop).toInt(),
                g.visual[virtualViewId * 4 + 2].toInt(), (g.visual[virtualViewId * 4 + 3] + paddingTop).toInt())
            @Suppress("DEPRECATION") info.setBoundsInParent(bounds)
            getLocationOnScreen(loc)
            bounds.offset(loc[0], loc[1])
            info.setBoundsInScreen(bounds)
            info.isVisibleToUser = true
            info.isEnabled = true
            info.isClickable = true
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
            return info
        }

        override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
            if (virtualViewId == HOST_VIEW_ID) return performAccessibilityAction(action, arguments)
            val g = geometry ?: return false
            if (virtualViewId !in 0 until g.keyCount || action != AccessibilityNodeInfo.ACTION_CLICK) return false
            val k = g.key(virtualViewId)
            listener.feedback(k.code)
            if (k.code == KeyCode.SHIFT) listener.onFunction(KeyCode.SHIFT) else type(virtualViewId)
            send(virtualViewId, AccessibilityEvent.TYPE_VIEW_CLICKED)
            return true
        }
    }

    companion object {
        const val MAX_POINTERS = 10
        const val MAX_GLIDE = 600
        const val INITIAL_REPEAT_MS = 400L
        /** Shift was held while letters were typed and has now been lifted. */
        const val SHIFT_CHORD_END = -100

        private const val MODE_NONE = 0
        private const val MODE_KEY = 1
        private const val MODE_LONGPRESS = 2
        private const val MODE_GLIDE = 3
        private const val MODE_SPACE = 4
        private const val MODE_DELETE = 5
    }
}
