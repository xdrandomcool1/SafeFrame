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

    // 2.7.0: a quiet "SafeFrame" in dark gray on plates big enough for it, so the child knows what
    // covers the picture (and that it is not a broken app). Near black, so the plate stays a plate.
    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0x2E, 0x2E, 0x33)
        textSize = 11f * resources.displayMetrics.scaledDensity
        typeface = Typeface.MONOSPACE
        textAlign = Paint.Align.CENTER
        letterSpacing = 0.08f
    }
    private val markText = context.getString(com.childsafety.engine.R.string.app_name)
    private var showMark = false

    fun setRegion(region: ResolvedMaskRegion) {
        this.currentRegion = region
        val newLabel = if (OverlayDebug.showConfidence(context)) debugLabel(region) else null
        if (newLabel != label) {
            label = newLabel
            setWillNotDraw(newLabel == null && !showMark)
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val mark = w >= MARK_MIN_WIDTH_DP * density && h >= MARK_MIN_HEIGHT_DP * density
        if (mark != showMark) {
            showMark = mark
            setWillNotDraw(label == null && !showMark)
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
        val text = label
        if (text != null) {
            canvas.drawText(text, 8f * density, 8f * density - labelPaint.ascent(), labelPaint)
        } else if (showMark) {
            val fm = markPaint.fontMetrics
            canvas.drawText(markText, width / 2f, height / 2f - (fm.ascent + fm.descent) / 2f, markPaint)
        }
    }

    private companion object {
        const val MARK_MIN_WIDTH_DP = 140
        const val MARK_MIN_HEIGHT_DP = 56
    }

    fun getCurrentRegion(): ResolvedMaskRegion? = currentRegion

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Absorb touch events on the sensitive masked area so unwanted content cannot be tapped
        return true
    }
}
