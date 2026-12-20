package com.childsafety.engine.overlay

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.view.MotionEvent
import android.view.View
import androidx.core.content.res.ResourcesCompat
import com.childsafety.engine.MainActivity
import com.childsafety.engine.R

/**
 * Full-screen block for high-danger content: the whole screen becomes the plate (opaque black,
 * the same as [MaskPlateView]), with one short line and one way out to the home screen.
 * Sizes are in dp so the text reads the same on every density.
 */
class FullScreenBlockView(context: Context) : View(context) {

    var onDismissRequested: (() -> Unit)? = null

    private val dp = resources.displayMetrics.density
    // 2.16: the site's Inter (tight, heavy title) instead of the old serif; colours from the forest palette.
    private val inter: Typeface = runCatching { ResourcesCompat.getFont(context, R.font.inter) }.getOrNull() ?: Typeface.DEFAULT
    // 2.16.1: every font call is guarded; on any failure the overlay draws with the system font.
    private val titleFace: Typeface = runCatching { Typeface.create(inter, 650, false) }.getOrNull() ?: Typeface.DEFAULT_BOLD
    private val bodyFace: Typeface = runCatching { Typeface.create(inter, 400, false) }.getOrNull() ?: Typeface.DEFAULT

    private val ink = Color.rgb(0xF1, 0xED, 0xE3)
    private val ink2 = Color.rgb(0xBD, 0xBA, 0xB0)
    private val terra = Color.rgb(0xC9, 0x6F, 0x4F)

    private val bgPaint = Paint().apply { color = Color.BLACK; style = Paint.Style.FILL }
    private val hairlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(0x5A, 0xD9, 0xC9, 0xB2); style = Paint.Style.STROKE; strokeWidth = 1 * dp
    }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ink; textSize = 30 * dp; textAlign = Paint.Align.CENTER
        typeface = titleFace; letterSpacing = -0.035f; trySetVariation("'wght' 650, 'opsz' 32")
    }
    private val subTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ink2; textSize = 14.5f * dp; textAlign = Paint.Align.CENTER; typeface = bodyFace; trySetVariation("'wght' 400")
    }
    private val buttonBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; style = Paint.Style.FILL }
    private val buttonTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0x0E, 0x13, 0x10); textSize = 16 * dp; textAlign = Paint.Align.CENTER
        typeface = runCatching { Typeface.create(inter, 600, false) }.getOrNull() ?: Typeface.DEFAULT_BOLD; trySetVariation("'wght' 600")
    }
    private val buttonFontMetrics = buttonTextPaint.fontMetrics

    private var titleText = context.getString(R.string.block_overlay_title)
    private var subTitleText = context.getString(R.string.block_overlay_subtitle)
    private var instructionText = ""
    private val buttonText = context.getString(R.string.block_overlay_home)
    // 3.0.0 (research plan, the Instagram / Apple pattern): a second way out that is not "go
    // away" but "tell someone", and the free helpline as one quiet line. Static, nothing moves.
    private val helpText = context.getString(R.string.block_overlay_help)
    private val helplineText = context.getString(R.string.block_overlay_helpline)
    private val helpBounds = RectF()
    private val helplineBounds = RectF()
    private val helpStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(0x8C, 0xF1, 0xED, 0xE3); style = Paint.Style.STROKE; strokeWidth = 1.2f * dp
    }
    private val helpTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ink; textSize = 16 * dp; textAlign = Paint.Align.CENTER
        typeface = runCatching { Typeface.create(inter, 600, false) }.getOrNull() ?: Typeface.DEFAULT_BOLD; trySetVariation("'wght' 600")
    }
    private val helpFontMetrics = helpTextPaint.fontMetrics

    private val rulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = terra; style = Paint.Style.FILL }

    private val buttonBounds = RectF()
    private val markRect = RectF()

    fun setMessage(title: String, subtitle: String, instruction: String = "") {
        // Blocked frames repeat the same text at the scan rate; only a real change invalidates.
        if (titleText == title && subTitleText == subtitle && instructionText == instruction) return
        titleText = title
        subTitleText = subtitle
        instructionText = instruction
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        val cx = width / 2f
        val cy = height / 2f

        // A small outlined plate above the text: the signature, not decoration.
        val mw = 56 * dp; val mh = 40 * dp
        markRect.set(cx - mw / 2, cy - 120 * dp, cx + mw / 2, cy - 120 * dp + mh)
        canvas.drawRoundRect(markRect, 6 * dp, 6 * dp, hairlinePaint)
        // The site's short terracotta rule under the plate.
        canvas.drawRoundRect(cx - 9 * dp, markRect.bottom + 14 * dp, cx + 9 * dp, markRect.bottom + 16 * dp, dp, dp, rulePaint)

        canvas.drawText(titleText, cx, cy - 28 * dp, titlePaint)
        canvas.drawText(subTitleText, cx, cy - 4 * dp, subTitlePaint)
        if (instructionText.isNotEmpty()) canvas.drawText(instructionText, cx, cy + 20 * dp, subTitlePaint)

        val btnW = minOf(width - 48 * dp, 320 * dp)
        val btnH = 52 * dp
        val btnTop = cy + 48 * dp
        buttonBounds.set(cx - btnW / 2f, btnTop, cx + btnW / 2f, btnTop + btnH)
        canvas.drawRoundRect(buttonBounds, btnH / 2, btnH / 2, buttonBgPaint)
        val fm = buttonFontMetrics
        canvas.drawText(buttonText, cx, buttonBounds.centerY() - (fm.ascent + fm.descent) / 2, buttonTextPaint)

        val helpTop = buttonBounds.bottom + 12 * dp
        helpBounds.set(cx - btnW / 2f, helpTop, cx + btnW / 2f, helpTop + btnH)
        canvas.drawRoundRect(helpBounds, btnH / 2, btnH / 2, helpStrokePaint)
        val hfm = helpFontMetrics
        canvas.drawText(helpText, cx, helpBounds.centerY() - (hfm.ascent + hfm.descent) / 2, helpTextPaint)

        val lineY = helpBounds.bottom + 30 * dp
        canvas.drawText(helplineText, cx, lineY, subTitlePaint)
        // A finger-sized target around the one line (48 dp tall).
        helplineBounds.set(cx - btnW / 2f, lineY - 30 * dp, cx + btnW / 2f, lineY + 18 * dp)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action != MotionEvent.ACTION_UP) return true // the content underneath stays untouchable
        val target = when {
            buttonBounds.contains(event.x, event.y) -> Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            // "Szólok valakinek": SafeFrame's "Ma" has the SOS row and the Kék Vonal.
            helpBounds.contains(event.x, event.y) -> Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            helplineBounds.contains(event.x, event.y) -> Intent(Intent.ACTION_DIAL, Uri.parse("tel:116111"))
            else -> return true
        }
        try {
            context.startActivity(target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
        }
        onDismissRequested?.invoke()
        return true
    }
}

/** Font variation on a paint, ignored where the platform refuses it (the face keeps its weight). */
private fun Paint.trySetVariation(settings: String) {
    runCatching { fontVariationSettings = settings }
}
