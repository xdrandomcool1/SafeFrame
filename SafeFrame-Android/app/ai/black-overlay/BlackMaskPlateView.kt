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
import android.view.ViewConfiguration
import android.view.WindowManager
import com.childsafety.engine.MainActivity
import com.childsafety.engine.R
import com.childsafety.engine.ai.PreciseSpatialDetector
import com.childsafety.engine.config.SteadyPlateTuning
import com.childsafety.engine.policy.ResolvedMaskRegion
import com.childsafety.engine.telemetry.FalseMask
import kotlin.math.abs

/**
 * Privacy mask overlay plate: 100% opaque, zero transparency, a solid rectangle completely blocking
 * unwanted content. Rendering follows [SteadyPlateTuning.friendlyArtEnabled] (local/test-only,
 * default OFF): OFF = the legacy 8d0900d solid black plate with the quiet gray "SafeFrame" mark;
 * ON = the 4.0.1 night sky with a sleeping moon ([PlateArt]), which must stay near-black to the
 * capture (see there).
 *
 * 2.8.0: a long press opens a small bubble on the plate itself (no extra window) with what was
 * hidden ("BREAST · 62%"), a "Mozgatás" drag handle and "Ez téves" for a wrong mask. The plate
 * always swallows touches, so the content underneath stays untouchable even with the bubble open.
 */
class MaskPlateView(context: Context) : View(context) {

    private var currentRegion: ResolvedMaskRegion? = null
    var windowParams: WindowManager.LayoutParams? = null

    /** True while the child drags the plate; the overlay manager then leaves the layout alone. */
    var isDragging: Boolean = false
        private set

    var onDragMove: ((newX: Int, newY: Int) -> Unit)? = null

    /** The finger was lifted: the manager puts the plate back over its content. */
    var onDragEnd: (() -> Unit)? = null

    init {
        // 100% solid background at the View level, following the friendly-art flag (default OFF =
        // legacy black). onSizeChanged re-applies it so a test-time flag flip re-renders correctly.
        setBackgroundColor(if (friendlyArtOn()) PlateArt.NIGHT else Color.BLACK)
        setWillNotDraw(true)
        alpha = 1.0f
        OverlayDebug.register(this)
    }

    /**
     * Informs Android RenderNode and SurfaceFlinger that this view is strictly opaque,
     * preventing any alpha blending or translucent compositor passes.
     */
    override fun isOpaque(): Boolean = true

    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    // Debug label (OverlayDebug): created only on a plate that actually shows the debug text.
    private var labelPaintValue: Paint? = null
    private val labelPaint: Paint
        get() = labelPaintValue ?: Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 13f * resources.displayMetrics.scaledDensity
            typeface = Typeface.MONOSPACE
        }.also { labelPaintValue = it }
    private var label: String? = null

    // 2.7.0 legacy (friendly art OFF, the default): a quiet "SafeFrame" in dark gray on plates big
    // enough for it, so the child knows what covers the picture (and that it is not a broken app).
    // Near black, so the plate stays a plate.
    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0x2E, 0x2E, 0x33)
        textSize = 11f * resources.displayMetrics.scaledDensity
        typeface = Typeface.MONOSPACE
        textAlign = Paint.Align.CENTER
        letterSpacing = 0.08f
    }
    private var markFontMetrics: Paint.FontMetrics? = null
    private val markText = context.getString(R.string.app_name)
    private var showMark = false

    // 4.0.1 (friendly art ON only): the sleeping moon, with "SafeFrame vigyáz rád" where it fits.
    // Replaces the gray 2.7.0 "SafeFrame" mark when the flag is on.
    private val art = PlateArt(context)

    /** Friendly artwork only via explicit local/test injection ([SteadyPlateTuning]), never remote. */
    private fun friendlyArtOn(): Boolean = SteadyPlateTuning.current.friendlyArtEnabled

    // 2.8.0 (idea 108): a plate that covers most of the screen carries a coral line on its top
    // edge, so the child can tell it is SafeFrame and not a broken app. Static, no animation.
    private val coralPaint = Paint().apply {
        color = CORAL
        style = Paint.Style.FILL
    }
    private var showCoral = false

    // 2.8.0 (ideas 6/7): the long-press bubble is rare. Its paints, strings and rectangles share
    // one lazy holder, so an ordinary solid-black plate allocates none of them.
    private var sheetResourcesValue: SheetResources? = null
    private val sheetResources: SheetResources
        get() = sheetResourcesValue ?: SheetResources(context).also { sheetResourcesValue = it }
    private val sheetBgPaint get() = sheetResources.bgPaint
    private val sheetStrokePaint get() = sheetResources.strokePaint
    private val chipPaint get() = sheetResources.chipPaint
    private val sheetTextPaint get() = sheetResources.textPaint
    private val sheetLabelPaint get() = sheetResources.labelPaint
    private val sheetAccentPaint get() = sheetResources.accentPaint
    private val dragText get() = sheetResources.dragText
    private val okText get() = sheetResources.okText
    private val falseText get() = sheetResources.falseText
    private val thanksText get() = sheetResources.thanksText
    private val closeText get() = sheetResources.closeText
    private val helpText get() = sheetResources.helpText
    private val sheetRect get() = sheetResources.sheetRect
    private val dragRect get() = sheetResources.dragRect
    private val okRect get() = sheetResources.okRect
    private val falseRect get() = sheetResources.falseRect
    private val closeRect get() = sheetResources.closeRect
    private val helpRect get() = sheetResources.helpRect
    /** The second row ("Bezárom", "Szólok valakinek") fits on this plate. */
    private var helpRow = false
    private var sheetLabel = ""
    private var sheetVisible = false
    private var thankYou = false
    private var regionDebugRevision = -1L

    private val hideSheetRunnable = Runnable { hideSheet() }
    private val longPressRunnable = Runnable { openSheet() }
    // "Mozgatás" arms the plate for one drag gesture; if the child does not use it, the plate
    // resumes following its content instead of staying frozen (it must never uncover anything).
    private val dragTimeoutRunnable = Runnable {
        dragArmed = false
        isDragging = false
    }

    private var downRawX = 0f
    private var downRawY = 0f
    private var dragStartX = 0
    private var dragStartY = 0
    private var moved = false
    // The long press fires while the finger is still down; the matching ACTION_UP must not count
    // as a tap on one of the chips.
    private var ignoreNextUp = false
    // "Mozgatás" was chosen: the next touch down starts the drag.
    private var dragArmed = false

    fun setRegion(region: ResolvedMaskRegion) {
        // Same lock as the settings writer: revision check, cached value and label update are one
        // atomic snapshot even when a background sync toggles the setting during a frame.
        synchronized(OverlayDebug.lock) { setRegionLocked(region) }
    }

    private fun setRegionLocked(region: ResolvedMaskRegion) {
        val debugRevision = OverlayDebug.revision
        // Identical metadata and debug setting need no string, layout or invalidation work. A debug
        // toggle changes the revision and posts refreshDebugLabel(), so unchanged plates refresh too.
        if (currentRegion == region && regionDebugRevision == debugRevision) return
        this.currentRegion = region
        regionDebugRevision = debugRevision
        val newLabel = if (OverlayDebug.showConfidence(context)) debugLabel(region) else null
        if (newLabel != label) {
            label = newLabel
            updateWillNotDraw()
            invalidate()
        }
        if (sheetVisible) {
            // The plate was matched to a new detection: the bubble must not show a stale score.
            // Identical text needs neither a measure/layout pass nor an invalidate on every frame.
            val newSheetLabel = questionLabel(region)
            if (newSheetLabel != sheetLabel) {
                sheetLabel = newSheetLabel
                if (!layoutSheet()) hideSheet() else invalidate()
            }
        }
    }

    /** Main-thread refresh posted by OverlayDebug after a settings change; no new frame is needed. */
    internal fun refreshDebugLabel() {
        if (!isAttachedToWindow) return
        val region = synchronized(OverlayDebug.lock) { currentRegion } ?: return
        setRegion(region)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val artOn = friendlyArtOn()
        setBackgroundColor(if (artOn) PlateArt.NIGHT else Color.BLACK)
        if (artOn) art.layout(w, h)
        // Legacy mark sizing (friendly art OFF); the art tier decides itself when ON.
        showMark = !artOn && w >= MARK_MIN_WIDTH_DP * density && h >= MARK_MIN_HEIGHT_DP * density
        val metrics = resources.displayMetrics
        val screenArea = metrics.widthPixels.toLong() * metrics.heightPixels
        val large = screenArea > 0 && w.toLong() * h * 100 >= screenArea * LARGE_PLATE_PERCENT
        showCoral = large
        updateWillNotDraw()
        invalidate()
        if (sheetVisible && !layoutSheet()) hideSheet()
    }

    private fun updateWillNotDraw() {
        val clean = if (friendlyArtOn()) art.tier == PlateArt.PLAIN else !showMark
        setWillNotDraw(label == null && clean && !showCoral && !sheetVisible)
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

    /**
     * 2.8.0 (idea 97): what the plate hides, in words the child understands: the class label when
     * the model knows it ("BREAST · 62%"), otherwise the category ("NUDITY · 62%"). Numbers only,
     * never an image; the skin share stays in the debug label.
     */
    private fun questionLabel(region: ResolvedMaskRegion): String {
        val pct = (region.confidence * 100).toInt()
        val name = if (region.classId in PreciseSpatialDetector.CLASS_LABELS.indices) {
            PreciseSpatialDetector.CLASS_LABELS[region.classId]
        } else {
            region.category.name
        }
        return context.getString(R.string.overlay_plate_label, name, pct)
    }

    override fun onDraw(canvas: Canvas) {
        if (sheetVisible) {
            drawSheet(canvas)
        } else {
            val text = label
            if (text != null) {
                canvas.drawText(text, 8f * density, 8f * density - labelPaint.ascent(), labelPaint)
            } else if (friendlyArtOn()) {
                art.draw(canvas)
            } else if (showMark) {
                // Legacy (8d0900d, friendly art OFF): the quiet gray "SafeFrame" mark.
                val fm = markFontMetrics ?: markPaint.fontMetrics.also { markFontMetrics = it }
                canvas.drawText(markText, width / 2f, height / 2f - (fm.ascent + fm.descent) / 2f, markPaint)
            }
        }
        if (showCoral) {
            canvas.drawRect(0f, 0f, width.toFloat(), CORAL_HEIGHT_DP * density, coralPaint)
        }
    }

    /** Draws the bubble: the label line and either the three chips or the thank-you line. */
    private fun drawSheet(canvas: Canvas) {
        canvas.drawRoundRect(sheetRect, 10f * density, 10f * density, sheetBgPaint)
        canvas.drawRoundRect(sheetRect, 10f * density, 10f * density, sheetStrokePaint)
        val fm = sheetResources.fontMetrics
        if (thankYou) {
            canvas.drawText(
                thanksText,
                sheetRect.centerX(),
                sheetRect.centerY() - (fm.ascent + fm.descent) / 2f,
                sheetAccentPaint
            )
            return
        }
        val pad = SHEET_PAD_DP * density
        canvas.drawText(
            sheetLabel,
            sheetRect.left + pad,
            sheetRect.top + pad - sheetLabelPaint.ascent(),
            sheetLabelPaint
        )
        drawChip(canvas, dragRect, dragText, fm, sheetTextPaint)
        drawChip(canvas, okRect, okText, fm, sheetTextPaint)
        drawChip(canvas, falseRect, falseText, fm, sheetAccentPaint)
        if (helpRow) {
            drawChip(canvas, closeRect, closeText, fm, sheetTextPaint)
            drawChip(canvas, helpRect, helpText, fm, sheetAccentPaint)
        }
    }

    private fun drawChip(canvas: Canvas, rect: RectF, text: String, fm: Paint.FontMetrics, paint: Paint) {
        canvas.drawRoundRect(rect, 6f * density, 6f * density, chipPaint)
        canvas.drawText(text, rect.centerX(), rect.centerY() - (fm.ascent + fm.descent) / 2f, paint)
    }

    /**
     * Places the bubble inside the plate. Returns false when the plate is too small to hold it (a
     * 40 px plate has no room for three chips), in which case the long press does nothing.
     */
    private fun layoutSheet(): Boolean {
        val pad = SHEET_PAD_DP * density
        val gap = 6f * density
        val lineHeight = sheetTextPaint.textSize * 1.25f
        val chipPad = 7f * density
        val chipHeight = sheetTextPaint.textSize * 1.9f

        val dragWidth = sheetTextPaint.measureText(dragText) + chipPad * 2
        val okWidth = sheetTextPaint.measureText(okText) + chipPad * 2
        val falseWidth = sheetAccentPaint.measureText(falseText) + chipPad * 2
        val rowWidth = dragWidth + gap + okWidth + gap + falseWidth
        val labelWidth = sheetTextPaint.measureText(sheetLabel)

        val closeWidth = sheetTextPaint.measureText(closeText) + chipPad * 2
        val helpWidth = sheetAccentPaint.measureText(helpText) + chipPad * 2
        val helpRowWidth = closeWidth + gap + helpWidth

        val compactWidth = maxOf(rowWidth, labelWidth) + pad * 2
        val compactHeight = pad * 2 + lineHeight + gap + chipHeight
        if (compactWidth > width - 8 * density || compactHeight > height - 8 * density) return false
        // The second row only where it fits; a small plate keeps the 2.8.0 bubble.
        val fullWidth = maxOf(compactWidth, helpRowWidth + pad * 2)
        val fullHeight = compactHeight + gap + chipHeight
        helpRow = fullWidth <= width - 8 * density && fullHeight <= height - 8 * density
        val bubbleWidth = if (helpRow) fullWidth else compactWidth
        val bubbleHeight = if (helpRow) fullHeight else compactHeight

        val left = (width - bubbleWidth) / 2f
        val top = 6f * density
        sheetRect.set(left, top, left + bubbleWidth, top + bubbleHeight)

        if (helpRow) {
            val helpTop = sheetRect.bottom - pad - chipHeight
            var hx = sheetRect.left + pad
            closeRect.set(hx, helpTop, hx + closeWidth, helpTop + chipHeight)
            hx += closeWidth + gap
            helpRect.set(hx, helpTop, hx + helpWidth, helpTop + chipHeight)
        } else {
            closeRect.setEmpty()
            helpRect.setEmpty()
        }
        val chipTop = sheetRect.top + pad + lineHeight + gap
        var x = sheetRect.left + pad
        dragRect.set(x, chipTop, x + dragWidth, chipTop + chipHeight)
        x += dragWidth + gap
        okRect.set(x, chipTop, x + okWidth, chipTop + chipHeight)
        x += okWidth + gap
        falseRect.set(x, chipTop, x + falseWidth, chipTop + chipHeight)
        return true
    }

    /**
     * 2.8.0 (idea 6): long press (500 ms) opens the bubble. It stays closed while the debug label is
     * on: the two texts would overlap on the same plate.
     */
    private fun openSheet() {
        val region = currentRegion ?: return
        if (OverlayDebug.showConfidence(context)) return
        sheetLabel = questionLabel(region)
        if (!layoutSheet()) return
        sheetVisible = true
        thankYou = false
        ignoreNextUp = true
        updateWillNotDraw()
        invalidate()
        postDelayed(hideSheetRunnable, SHEET_TIMEOUT_MS)
    }

    private fun hideSheet() {
        if (!sheetVisible) return
        sheetVisible = false
        thankYou = false
        removeCallbacks(hideSheetRunnable)
        updateWillNotDraw()
        invalidate()
    }

    /** "Ez téves" (idea 98): reports a wrong mask as numbers only, then thanks the child for 2 s. */
    private fun reportFalseMask() {
        val region = currentRegion
        if (region != null) {
            try {
                FalseMask.report(context, region.classId, region.confidence)
            } catch (_: Throwable) {
                // Telemetry must never break the protection.
            }
        }
        thankYou = true
        removeCallbacks(hideSheetRunnable)
        postDelayed(hideSheetRunnable, THANK_YOU_MS)
        invalidate()
    }

    private fun handleSheetTap(x: Float, y: Float) {
        if (thankYou) {
            hideSheet()
            return
        }
        when {
            dragRect.contains(x, y) -> {
                // "Mozgatás" arms the plate: the next touch down moves it. The tap that chose the
                // chip was lifted already, so a drag cannot start from it.
                hideSheet()
                dragArmed = true
                postDelayed(dragTimeoutRunnable, DRAG_ARM_MS)
            }
            okRect.contains(x, y) -> hideSheet()
            falseRect.contains(x, y) -> reportFalseMask()
            helpRow && closeRect.contains(x, y) -> {
                hideSheet()
                openOrNothing(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
            }
            helpRow && helpRect.contains(x, y) -> {
                hideSheet()
                openOrNothing(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
            else -> hideSheet()
        }
    }

    /** Starts [intent] from the overlay ("display over other apps" allows it); a refusal is ignored. */
    private fun openOrNothing(intent: Intent) {
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    private companion object {
        /** 2.7.0 legacy mark (friendly art OFF): only on plates at least this big. */
        const val MARK_MIN_WIDTH_DP = 140
        const val MARK_MIN_HEIGHT_DP = 56

        /** 2.8.0: a plate over this share of the screen gets the coral line (idea 108). */
        const val LARGE_PLATE_PERCENT = 40L
        const val CORAL_HEIGHT_DP = 2f
        /** 2.16: the site's terracotta (was coral); the name is kept for the callers. */
        const val CORAL = 0xFFC96F4F.toInt()

        const val SHEET_PAD_DP = 9f
        const val LONG_PRESS_MS = 500L
        const val SHEET_TIMEOUT_MS = 6_000L
        const val THANK_YOU_MS = 2_000L

        /** How long "Mozgatás" waits for the drag gesture. */
        const val DRAG_ARM_MS = 5_000L
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        OverlayDebug.register(this)
        refreshDebugLabel()
    }

    override fun onDetachedFromWindow() {
        OverlayDebug.unregister(this)
        removeCallbacks(longPressRunnable)
        removeCallbacks(hideSheetRunnable)
        removeCallbacks(dragTimeoutRunnable)
        super.onDetachedFromWindow()
    }

    fun getCurrentRegion(): ResolvedMaskRegion? = currentRegion

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                moved = false
                if (dragArmed) {
                    dragArmed = false
                    removeCallbacks(dragTimeoutRunnable)
                    dragStartX = windowParams?.x ?: 0
                    dragStartY = windowParams?.y ?: 0
                    isDragging = true
                } else if (!sheetVisible) {
                    postDelayed(longPressRunnable, LONG_PRESS_MS)
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (isDragging) {
                    val newX = dragStartX + (event.rawX - downRawX).toInt()
                    val newY = dragStartY + (event.rawY - downRawY).toInt()
                    onDragMove?.invoke(newX, newY)
                } else if (!moved && (abs(event.rawX - downRawX) > touchSlop || abs(event.rawY - downRawY) > touchSlop)) {
                    moved = true
                    removeCallbacks(longPressRunnable)
                }
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPressRunnable)
                if (ignoreNextUp) {
                    ignoreNextUp = false
                } else if (isDragging) {
                    isDragging = false
                    onDragEnd?.invoke()
                } else if (sheetVisible) {
                    handleSheetTap(event.x, event.y)
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPressRunnable)
                ignoreNextUp = false
                if (isDragging) {
                    isDragging = false
                    onDragEnd?.invoke()
                }
            }
        }
        // Absorb touch events on the sensitive masked area so unwanted content cannot be tapped
        return true
    }
}

/** Lazy, per-plate resources for the long-press bubble; absent on an ordinary black plate. */
private class SheetResources(context: Context) {
    private val density = context.resources.displayMetrics.density

    val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0x16, 0x15, 0x13)
        style = Paint.Style.FILL
    }
    val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(0x3A, 0xF1, 0xED, 0xE3)
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    val chipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(0x1A, 0xF1, 0xED, 0xE3)
        style = Paint.Style.FILL
    }
    val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0xF1, 0xED, 0xE3)
        textSize = 11f * context.resources.displayMetrics.scaledDensity
        typeface = Typeface.MONOSPACE
        textAlign = Paint.Align.CENTER
    }
    val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0xF1, 0xED, 0xE3)
        textSize = 11f * context.resources.displayMetrics.scaledDensity
        typeface = Typeface.MONOSPACE
        textAlign = Paint.Align.LEFT
    }
    val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFC96F4F.toInt()
        textSize = 11f * context.resources.displayMetrics.scaledDensity
        typeface = Typeface.MONOSPACE
        textAlign = Paint.Align.CENTER
    }

    val dragText = context.getString(R.string.overlay_plate_drag)
    val okText = context.getString(R.string.overlay_plate_ok)
    val falseText = context.getString(R.string.overlay_plate_false)
    val thanksText = context.getString(R.string.overlay_plate_thanks)
    val closeText = context.getString(R.string.overlay_plate_close)
    val helpText = context.getString(R.string.overlay_plate_help)

    val sheetRect = RectF()
    val dragRect = RectF()
    val okRect = RectF()
    val falseRect = RectF()
    val closeRect = RectF()
    val helpRect = RectF()
    val fontMetrics = textPaint.fontMetrics
}
