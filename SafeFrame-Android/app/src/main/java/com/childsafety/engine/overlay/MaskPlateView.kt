package com.childsafety.engine.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.childsafety.engine.ai.PreciseSpatialDetector
import com.childsafety.engine.policy.ResolvedMaskRegion

/**
 * Solid black privacy mask overlay plate.
 * 100% opaque, zero transparency, strictly a pitch-black solid rectangle completely blocking unwanted content.
 */
class MaskPlateView(context: Context) : View(context) {

    private var currentRegion: ResolvedMaskRegion? = null
    var windowParams: WindowManager.LayoutParams? = null

    var onUnlockRequested: (() -> Unit)? = null
    var onDragMove: ((newX: Int, newY: Int) -> Unit)? = null
    var onBringToFront: (() -> Unit)? = null
    var onToggleStackRequested: (() -> Unit)? = null
    /** Long press: the child says "this was a mistake" (2.6.0). The plate stays. */
    var onReportRequested: ((ResolvedMaskRegion) -> Unit)? = null

    var stackIndex: Int = 1
    var stackTotal: Int = 1
    var isStackedMode: Boolean = false
    val isDragging: Boolean = false

    init {
        // 100% solid black background at the View level: the background is the only fill,
        // so onDraw is skipped entirely (one opaque pass per plate instead of three).
        setBackgroundColor(Color.BLACK)
        setWillNotDraw(true)
        alpha = 1.0f
    }

    /**
     * Informs Android RenderNode and SurfaceFlinger that this view is strictly opaque,
     * preventing any alpha blending or translucent compositor passes.
     */
    override fun isOpaque(): Boolean = true

    // Debug label (OverlayDebug): category and model confidence, drawn only while switched on.
    private val density = resources.displayMetrics.density
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 13f * resources.displayMetrics.scaledDensity
        typeface = Typeface.MONOSPACE
    }
    private var label: String? = null

    fun setRegion(region: ResolvedMaskRegion) {
        this.currentRegion = region
        val newLabel = if (OverlayDebug.showConfidence(context)) debugLabel(region) else null
        if (newLabel != label) {
            label = newLabel
            setWillNotDraw(newLabel == null)
            invalidate()
        }
    }

    /**
     * e.g. "MALE_CHEST 62% (≥50%) bőr 8%": the class, the model's score, the score this box needed
     * (class threshold, raised by the size rule on small boxes) and the skin share in the box
     * ("bőr –" when colour could not decide, e.g. black-and-white).
     */
    private fun debugLabel(region: ResolvedMaskRegion): String {
        val pct = (region.confidence * 100).toInt()
        val cls = region.classId
        if (cls !in PreciseSpatialDetector.CLASS_LABELS.indices) return "${region.category.name} $pct%"
        val needed = if (region.threshold >= 0f) region.threshold else PreciseSpatialDetector.getPerClassThreshold(cls)
        val threshold = Math.round(needed * 100)
        val skin = if (region.skin >= 0f) "${Math.round(region.skin * 100)}%" else "–"
        return "${PreciseSpatialDetector.CLASS_LABELS[cls]} $pct% (≥$threshold%) bőr $skin"
    }

    override fun onDraw(canvas: Canvas) {
        var y = 8f * density - labelPaint.ascent()
        label?.let { canvas.drawText(it, 8f * density, y, labelPaint); y += labelPaint.textSize * 1.4f }
        reportedNote?.let { canvas.drawText(it, 8f * density, y, labelPaint) }
    }

    fun getCurrentRegion(): ResolvedMaskRegion? = currentRegion

    private val touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var reportedNote: String? = null
    private val longPress = Runnable {
        val region = currentRegion ?: return@Runnable
        onReportRequested?.invoke(region)
        performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        reportedNote = context.getString(com.childsafety.engine.R.string.plate_reported)
        setWillNotDraw(false)
        invalidate()
        postDelayed(clearNote, 2_500L)
    }
    private val clearNote = Runnable {
        reportedNote = null
        setWillNotDraw(label == null)
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Absorb touch events on the sensitive masked area so unwanted content cannot be tapped;
        // a long press only reports a mistake, it never uncovers anything.
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX; downY = event.rawY
                removeCallbacks(longPress)
                postDelayed(longPress, android.view.ViewConfiguration.getLongPressTimeout().toLong() + 300L)
            }
            MotionEvent.ACTION_MOVE -> if (Math.abs(event.rawX - downX) > touchSlop || Math.abs(event.rawY - downY) > touchSlop) removeCallbacks(longPress)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> removeCallbacks(longPress)
        }
        return true
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(longPress)
        removeCallbacks(clearNote)
        super.onDetachedFromWindow()
    }
}
