package com.childsafety.engine.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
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

    private val blackPaint = Paint().apply {
        color = Color.BLACK
        style = Paint.Style.FILL
    }

    init {
        // Enforce 100% solid black background at the View level
        setBackgroundColor(Color.BLACK)
        setWillNotDraw(false)
        alpha = 1.0f
    }

    /**
     * Informs Android RenderNode and SurfaceFlinger that this view is strictly opaque,
     * preventing any alpha blending or translucent compositor passes.
     */
    override fun isOpaque(): Boolean = true

    fun setRegion(region: ResolvedMaskRegion) {
        this.currentRegion = region
        postInvalidate()
    }

    fun getCurrentRegion(): ResolvedMaskRegion? = currentRegion

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // 100% solid, pitch-black rectangle - strictly no opacity / no translucency
        canvas.drawColor(Color.BLACK)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), blackPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Absorb touch events on the sensitive masked area so unwanted content cannot be tapped
        return true
    }
}
