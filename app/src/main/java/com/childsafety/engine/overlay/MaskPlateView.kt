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
 * Clean, minimal, zero distraction: strictly a pure black rectangle covering unwanted content.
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

    fun setRegion(region: ResolvedMaskRegion) {
        this.currentRegion = region
        postInvalidate()
    }

    fun getCurrentRegion(): ResolvedMaskRegion? = currentRegion

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // 100% solid, pure black rectangle - zero text, zero icons, zero buttons
        canvas.drawColor(Color.BLACK)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Do not intercept touches: let interactions flow freely to the underlying app
        return false
    }
}
