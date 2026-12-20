package com.childsafety.engine.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.content.res.ResourcesCompat
import com.childsafety.engine.R
import com.childsafety.engine.ai.SafetyCascadeEngine

/**
 * 4.0.1 (owner's request: the plates are for children): a sleeping moon on a night sky instead of a
 * bare black box. Drawn in thin light lines on the plate; never animated, never transparent.
 *
 * The look is bound by how the protection works, so keep these when changing it:
 *  - The capture records our plates, and [com.childsafety.engine.ai.PlateMemory] keeps a plate only
 *    while at least 55 % of the samples under it are darker than [SafetyCascadeEngine.PLATE_LUMA].
 *    [NIGHT] and [NIGHT_SOFT] are the only filled areas and stay under that with a margin; light
 *    colours are lines and dots only. A light or bright plate would be taken for content, released,
 *    and flicker. `SteadyPlateTest` (palette vs. the skin rules) and `PlateArtRenderTest` (device)
 *    check this for many sizes. Drawn only when [SteadyPlateTuning.friendlyArtEnabled] is on
 *    (local/test injection; default OFF = the legacy solid black plate).
 *  - No colour may count as skin (`SkinTone`), so no yellow, sand or terracotta here: a plate must
 *    never look like something to mask.
 *  - The plate is a full opaque rectangle to its edge. The rounded line is drawn inside it; cutting
 *    the corners would show the content there.
 *  - The size moves in [STEP_DP] steps, so a plate that grows by a few pixels does not make the
 *    moon wobble.
 *
 * Main thread only. One instance per plate, no allocation in [layout] or [draw].
 */
internal class PlateArt(context: Context) {

    companion object {
        /** The plate itself: night blue, luma 11 of the 16 allowed. */
        const val NIGHT = 0xFF0A0438.toInt()
        /** Moon, cap and cloud fill: a little bluer, luma 12. */
        const val NIGHT_SOFT = 0xFF08005C.toInt()
        const val LINE = 0xFFC9D2FF.toInt()
        const val MINT = 0xFFA8F0D8.toInt()
        const val LILAC = 0xFFB9A8FF.toInt()
        /** Every colour the plate can show (tested against the skin rules). */
        val PALETTE = intArrayOf(NIGHT, NIGHT_SOFT, LINE, MINT, LILAC)

        const val PLAIN = 0
        const val STAR = 1
        const val MOON = 2

        private const val STAR_MIN_DP = 22f
        private const val MOON_MIN_DP = 60f
        private const val STEP_DP = 6f
        private const val MOON_MAX_RADIUS_DP = 46f
        private const val CLOUD_MIN_HEIGHT_DP = 96f
        private const val TEXT_MIN_HEIGHT_DP = 118f

        /** What fits on a plate of this size. Pure. */
        fun tierFor(width: Int, height: Int, density: Float): Int {
            val side = minOf(width, height) / density
            return when {
                side >= MOON_MIN_DP -> MOON
                side >= STAR_MIN_DP -> STAR
                else -> PLAIN
            }
        }

        /** Moon radius in px for the plate's shorter [side] in px; changes only every [STEP_DP]. Pure. */
        fun moonRadius(side: Int, density: Float): Float {
            val stepped = (side / density / STEP_DP).toInt() * STEP_DP
            return minOf(stepped * 0.23f, MOON_MAX_RADIUS_DP) * density
        }
    }

    private val dp = context.resources.displayMetrics.density
    private val text = context.getString(R.string.overlay_plate_friendly)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = NIGHT_SOFT; style = Paint.Style.FILL }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = LINE
        textSize = 12.5f * context.resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER
        typeface = runCatching { ResourcesCompat.getFont(context, R.font.inter) }.getOrNull() ?: Typeface.DEFAULT
    }
    private val textWidth = textPaint.measureText(text)

    private val frame = Path()
    private val cap = Path()
    private val clouds = Path()
    private val star = Path()
    private val box = RectF()

    private var width = 0
    private var height = 0
    private var radius = 0f
    private var moonX = 0f
    private var moonY = 0f
    private var showText = false
    private var showClouds = false

    /** What [draw] will paint; [PLAIN] = the view needs no drawing pass at all. */
    var tier = PLAIN
        private set

    fun layout(w: Int, h: Int) {
        if (w == width && h == height) return
        width = w
        height = h
        tier = tierFor(w, h, dp)
        if (tier == PLAIN) return
        val inset = 2.5f * dp
        val corner = minOf(9 * dp, minOf(w, h) * 0.22f)
        box.set(inset, inset, w - inset, h - inset)
        frame.rewind()
        frame.addRoundRect(box, corner, corner, Path.Direction.CW)
        if (tier != MOON) return
        radius = moonRadius(minOf(w, h), dp)
        showClouds = h >= CLOUD_MIN_HEIGHT_DP * dp
        showText = h >= TEXT_MIN_HEIGHT_DP * dp && textWidth <= w - 28 * dp
        moonX = w / 2f
        moonY = h * (if (showText) 0.42f else if (showClouds) 0.47f else 0.53f)

        val r = radius
        cap.rewind()
        cap.moveTo(-0.80f * r, -0.60f * r)
        cap.quadTo(-0.42f * r, -1.46f * r, 0.46f * r, -1.40f * r)
        cap.quadTo(1.12f * r, -1.34f * r, 1.24f * r, -0.80f * r)
        cap.quadTo(0.94f * r, -1.04f * r, 0.72f * r, -0.70f * r)
        cap.quadTo(0f, -1.12f * r, -0.80f * r, -0.60f * r)
        cap.close()

        clouds.rewind()
        if (showClouds) layoutClouds(w.toFloat(), h.toFloat())
    }

    private fun layoutClouds(w: Float, h: Float) {
        val puffs = (w / (46 * dp)).toInt().coerceIn(2, 9)
        val step = w / puffs
        val base = h - minOf(h * 0.09f, 14 * dp)
        // Starts and ends below the plate, so only the puffs show as a line inside the frame.
        clouds.moveTo(0f, h + 4 * dp)
        clouds.lineTo(0f, base)
        for (i in 0 until puffs) {
            val lift = (if (i % 2 == 0) 13f else 8f) * dp
            clouds.quadTo(step * (i + 0.5f), base - lift, step * (i + 1), base)
        }
        clouds.lineTo(w, h + 4 * dp)
        clouds.close()
    }

    fun draw(canvas: Canvas) {
        when (tier) {
            STAR -> {
                drawFrame(canvas)
                drawStar(canvas, width / 2f, height / 2f, minOf(width, height) * 0.17f, MINT)
            }
            MOON -> {
                if (showClouds) {
                    canvas.save()
                    canvas.clipPath(frame)
                    canvas.drawPath(clouds, fill)
                    line.color = LILAC
                    line.strokeWidth = 1.2f * dp
                    canvas.drawPath(clouds, line)
                    canvas.restore()
                }
                drawFrame(canvas)
                drawSky(canvas)
                drawMoon(canvas)
                if (showText) canvas.drawText(text, width / 2f, moonY + radius + 25 * dp, textPaint)
            }
        }
    }

    /** The soft rounded line just inside the (square, opaque) plate. */
    private fun drawFrame(canvas: Canvas) {
        line.color = LILAC
        line.strokeWidth = 1.2f * dp
        canvas.drawPath(frame, line)
    }

    private fun drawSky(canvas: Canvas) {
        val r = radius
        starIfInside(canvas, moonX - 1.75f * r, moonY - 0.85f * r, 0.21f * r, MINT)
        starIfInside(canvas, moonX + 1.80f * r, moonY + 0.30f * r, 0.25f * r, LINE)
        starIfInside(canvas, moonX - 1.60f * r, moonY + 0.75f * r, 0.14f * r, LILAC)
        starIfInside(canvas, moonX + 1.95f * r, moonY - 1.05f * r, 0.13f * r, LILAC)
        starIfInside(canvas, moonX - 2.90f * r, moonY + 0.05f * r, 0.17f * r, LINE)
        starIfInside(canvas, moonX + 2.95f * r, moonY - 0.35f * r, 0.18f * r, MINT)
    }

    private fun starIfInside(canvas: Canvas, x: Float, y: Float, size: Float, color: Int) {
        val edge = size + 6 * dp
        if (x < edge || y < edge || x > width - edge || y > height - edge) return
        drawStar(canvas, x, y, size, color)
    }

    private fun drawStar(canvas: Canvas, x: Float, y: Float, size: Float, color: Int) {
        val k = size * 0.16f
        star.rewind()
        star.moveTo(x, y - size)
        star.quadTo(x + k, y - k, x + size, y)
        star.quadTo(x + k, y + k, x, y + size)
        star.quadTo(x - k, y + k, x - size, y)
        star.quadTo(x - k, y - k, x, y - size)
        star.close()
        dot.color = color
        canvas.drawPath(star, dot)
    }

    private fun drawMoon(canvas: Canvas) {
        val r = radius
        val stroke = maxOf(1.1f * dp, r * 0.06f)
        canvas.save()
        canvas.translate(moonX, moonY)

        canvas.drawCircle(0f, 0f, r, fill)
        line.color = LINE
        line.strokeWidth = stroke
        canvas.drawCircle(0f, 0f, r, line)

        // Closed eyes and a small smile: asleep, not watching.
        box.set(-0.56f * r, -0.22f * r, -0.16f * r, 0.10f * r)
        canvas.drawArc(box, 20f, 140f, false, line)
        box.set(0.16f * r, -0.22f * r, 0.56f * r, 0.10f * r)
        canvas.drawArc(box, 20f, 140f, false, line)
        box.set(-0.20f * r, 0.18f * r, 0.20f * r, 0.50f * r)
        canvas.drawArc(box, 25f, 130f, false, line)
        dot.color = LILAC
        canvas.drawCircle(-0.60f * r, 0.32f * r, 0.085f * r, dot)
        canvas.drawCircle(0.60f * r, 0.32f * r, 0.085f * r, dot)

        canvas.drawPath(cap, fill)
        line.color = MINT
        canvas.drawPath(cap, line)
        canvas.drawCircle(1.24f * r, -0.66f * r, 0.15f * r, fill)
        canvas.drawCircle(1.24f * r, -0.66f * r, 0.15f * r, line)
        canvas.restore()
    }
}
