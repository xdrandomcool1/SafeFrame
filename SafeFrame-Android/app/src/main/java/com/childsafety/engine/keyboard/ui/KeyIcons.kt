package com.childsafety.engine.keyboard.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import com.childsafety.engine.keyboard.model.KeyIcon

/**
 * SafeFrame's own key and toolbar glyphs, drawn as vector paths on a 24-unit grid with a 2-unit
 * stroke (no icon font, no bitmaps, no emoji characters). Paths are built once and reused; drawing
 * only scales the canvas, so a frame allocates nothing.
 */
object KeyIcons {
    enum class Glyph {
        SHIFT, SHIFT_ON, SHIFT_LOCKED, DELETE, ENTER, SEARCH, SEND, GO, NEXT, PREVIOUS, DONE, GLOBE, EMOJI,
        CLIPBOARD, SETTINGS, MIC, ONE_HANDED, HIDE, KEYBOARD, CLOCK, PERSON, LEAF, FOOD, BALL, CAR, BULB, HEART, FLAG,
        ARROW_LEFT, ARROW_RIGHT, EXPAND, TRASH
    }

    private class Shape(val stroke: Path, val fill: Path?)

    private val shapes = HashMap<Glyph, Shape>()

    fun of(icon: KeyIcon): Glyph? = when (icon) {
        KeyIcon.SHIFT -> Glyph.SHIFT
        KeyIcon.SHIFT_ON -> Glyph.SHIFT_ON
        KeyIcon.SHIFT_LOCKED -> Glyph.SHIFT_LOCKED
        KeyIcon.DELETE -> Glyph.DELETE
        KeyIcon.ENTER -> Glyph.ENTER
        KeyIcon.SEARCH -> Glyph.SEARCH
        KeyIcon.SEND -> Glyph.SEND
        KeyIcon.GO -> Glyph.GO
        KeyIcon.NEXT -> Glyph.NEXT
        KeyIcon.PREVIOUS -> Glyph.PREVIOUS
        KeyIcon.DONE -> Glyph.DONE
        KeyIcon.GLOBE -> Glyph.GLOBE
        KeyIcon.EMOJI -> Glyph.EMOJI
        KeyIcon.SPACE -> null
    }

    /** Draws [glyph] centred at (cx, cy), [size] px square, in [paint]'s colour. [paint] is restored. */
    fun draw(canvas: Canvas, glyph: Glyph, cx: Float, cy: Float, size: Float, paint: Paint) {
        val s = shapes.getOrPut(glyph) { build(glyph) }
        val style = paint.style
        val width = paint.strokeWidth
        val cap = paint.strokeCap
        val join = paint.strokeJoin
        canvas.save()
        canvas.translate(cx - size / 2f, cy - size / 2f)
        canvas.scale(size / 24f, size / 24f)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2f
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        canvas.drawPath(s.stroke, paint)
        if (s.fill != null) {
            paint.style = Paint.Style.FILL
            canvas.drawPath(s.fill, paint)
        }
        canvas.restore()
        paint.style = style
        paint.strokeWidth = width
        paint.strokeCap = cap
        paint.strokeJoin = join
    }

    private fun build(g: Glyph): Shape {
        val p = Path()
        var f: Path? = null
        fun fill(block: Path.() -> Unit) { f = (f ?: Path()).apply(block) }
        when (g) {
            Glyph.SHIFT -> p.arrowUp()
            Glyph.SHIFT_ON -> { p.arrowUp(); fill { arrowUp() } }
            Glyph.SHIFT_LOCKED -> { p.arrowUp(); p.moveTo(8.5f, 22.5f); p.lineTo(15.5f, 22.5f); fill { arrowUp() } }
            Glyph.DELETE -> {
                p.moveTo(8f, 5f); p.lineTo(20f, 5f); p.lineTo(21.5f, 6.5f); p.lineTo(21.5f, 17.5f); p.lineTo(20f, 19f); p.lineTo(8f, 19f); p.lineTo(2f, 12f); p.close()
                p.moveTo(11f, 9f); p.lineTo(17f, 15f); p.moveTo(17f, 9f); p.lineTo(11f, 15f)
            }
            Glyph.ENTER -> { p.moveTo(20f, 5f); p.lineTo(20f, 13f); p.lineTo(5f, 13f); p.moveTo(9f, 9f); p.lineTo(5f, 13f); p.lineTo(9f, 17f) }
            Glyph.SEARCH -> { p.addCircle(10f, 10f, 6f, Path.Direction.CW); p.moveTo(14.5f, 14.5f); p.lineTo(20f, 20f) }
            Glyph.SEND -> { p.moveTo(3f, 20f); p.lineTo(21f, 12f); p.lineTo(3f, 4f); p.lineTo(5.5f, 12f); p.close(); p.moveTo(5.5f, 12f); p.lineTo(13f, 12f) }
            Glyph.GO -> p.arrowRight()
            Glyph.NEXT -> { p.arrowRight(); p.moveTo(21f, 6f); p.lineTo(21f, 18f) }
            Glyph.PREVIOUS -> { p.moveTo(20f, 12f); p.lineTo(5f, 12f); p.moveTo(11f, 6f); p.lineTo(5f, 12f); p.lineTo(11f, 18f); p.moveTo(3f, 6f); p.lineTo(3f, 18f) }
            Glyph.DONE -> { p.moveTo(4f, 12.5f); p.lineTo(9.5f, 18f); p.lineTo(20f, 6.5f) }
            Glyph.GLOBE -> {
                p.addCircle(12f, 12f, 9f, Path.Direction.CW); p.addOval(RectF(8f, 3f, 16f, 21f), Path.Direction.CW)
                p.moveTo(3f, 12f); p.lineTo(21f, 12f)
            }
            Glyph.EMOJI -> {
                p.addCircle(12f, 12f, 9f, Path.Direction.CW); p.addArc(RectF(7.5f, 8.5f, 16.5f, 17f), 25f, 130f)
                fill { addCircle(9f, 10f, 1.3f, Path.Direction.CW); addCircle(15f, 10f, 1.3f, Path.Direction.CW) }
            }
            Glyph.CLIPBOARD -> {
                p.addRoundRect(RectF(5f, 5f, 19f, 21f), 2f, 2f, Path.Direction.CW); p.addRoundRect(RectF(9f, 3f, 15f, 7f), 1f, 1f, Path.Direction.CW)
                p.moveTo(8.5f, 12f); p.lineTo(15.5f, 12f); p.moveTo(8.5f, 16f); p.lineTo(13.5f, 16f)
            }
            Glyph.SETTINGS -> {
                p.addCircle(12f, 12f, 3f, Path.Direction.CW); p.addCircle(12f, 12f, 7f, Path.Direction.CW)
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0)
                    p.moveTo(12f + 7f * Math.cos(a).toFloat(), 12f + 7f * Math.sin(a).toFloat())
                    p.lineTo(12f + 9.5f * Math.cos(a).toFloat(), 12f + 9.5f * Math.sin(a).toFloat())
                }
            }
            Glyph.MIC -> {
                p.addRoundRect(RectF(9f, 3f, 15f, 14f), 3f, 3f, Path.Direction.CW); p.addArc(RectF(5.5f, 5f, 18.5f, 17.5f), 0f, 180f)
                p.moveTo(12f, 17.5f); p.lineTo(12f, 21f); p.moveTo(8.5f, 21f); p.lineTo(15.5f, 21f)
            }
            Glyph.ONE_HANDED -> {
                p.addRoundRect(RectF(5f, 2.5f, 19f, 21.5f), 2.5f, 2.5f, Path.Direction.CW)
                p.addRoundRect(RectF(7.5f, 12f, 14.5f, 18.5f), 1f, 1f, Path.Direction.CW)
            }
            Glyph.HIDE -> { p.moveTo(6f, 9f); p.lineTo(12f, 15f); p.lineTo(18f, 9f) }
            Glyph.KEYBOARD -> {
                p.addRoundRect(RectF(2.5f, 6f, 21.5f, 18f), 2f, 2f, Path.Direction.CW)
                p.moveTo(8f, 14.5f); p.lineTo(16f, 14.5f)
                fill { for (x in listOf(6.5f, 10f, 13.5f, 17f)) addCircle(x, 10f, 0.9f, Path.Direction.CW) }
            }
            Glyph.CLOCK -> { p.addCircle(12f, 12f, 9f, Path.Direction.CW); p.moveTo(12f, 7f); p.lineTo(12f, 12f); p.lineTo(15.5f, 14f) }
            Glyph.PERSON -> { p.addCircle(12f, 8f, 3.5f, Path.Direction.CW); p.addArc(RectF(5f, 14f, 19f, 28f), 180f, 180f) }
            Glyph.LEAF -> {
                p.moveTo(5f, 19f); p.cubicTo(5f, 9f, 12f, 4f, 20f, 4f); p.cubicTo(20f, 12f, 15f, 19f, 5f, 19f); p.close()
                p.moveTo(5f, 19f); p.lineTo(14f, 10f)
            }
            Glyph.FOOD -> { p.addOval(RectF(5f, 7f, 19f, 21f), Path.Direction.CW); p.moveTo(12f, 7f); p.cubicTo(12f, 5f, 13f, 3.5f, 15f, 3f) }
            Glyph.BALL -> {
                p.addCircle(12f, 12f, 9f, Path.Direction.CW)
                p.moveTo(3.5f, 9.5f); p.cubicTo(8f, 12f, 16f, 12f, 20.5f, 9.5f); p.moveTo(12f, 3f); p.lineTo(12f, 21f)
            }
            Glyph.CAR -> {
                p.moveTo(3f, 16f); p.lineTo(3f, 11f); p.lineTo(6f, 7f); p.lineTo(18f, 7f); p.lineTo(21f, 11f); p.lineTo(21f, 16f); p.close()
                p.addCircle(7.5f, 17f, 2f, Path.Direction.CW); p.addCircle(16.5f, 17f, 2f, Path.Direction.CW)
            }
            Glyph.BULB -> { p.addCircle(12f, 10f, 6f, Path.Direction.CW); p.moveTo(9.5f, 16f); p.lineTo(9.5f, 19.5f); p.lineTo(14.5f, 19.5f); p.lineTo(14.5f, 16f) }
            Glyph.HEART -> {
                p.moveTo(12f, 20f); p.cubicTo(4f, 14f, 3f, 9f, 6f, 6.5f); p.cubicTo(8.5f, 4.5f, 11f, 5.5f, 12f, 7.5f)
                p.cubicTo(13f, 5.5f, 15.5f, 4.5f, 18f, 6.5f); p.cubicTo(21f, 9f, 20f, 14f, 12f, 20f); p.close()
            }
            Glyph.FLAG -> { p.moveTo(5f, 21f); p.lineTo(5f, 3f); p.moveTo(5f, 4f); p.lineTo(18f, 4f); p.lineTo(15.5f, 8f); p.lineTo(18f, 12f); p.lineTo(5f, 12f) }
            Glyph.ARROW_LEFT -> { p.moveTo(15f, 5f); p.lineTo(8f, 12f); p.lineTo(15f, 19f) }
            Glyph.ARROW_RIGHT -> { p.moveTo(9f, 5f); p.lineTo(16f, 12f); p.lineTo(9f, 19f) }
            Glyph.EXPAND -> {
                p.moveTo(3f, 12f); p.lineTo(21f, 12f); p.moveTo(7f, 8f); p.lineTo(3f, 12f); p.lineTo(7f, 16f)
                p.moveTo(17f, 8f); p.lineTo(21f, 12f); p.lineTo(17f, 16f)
            }
            Glyph.TRASH -> {
                p.moveTo(4.5f, 7f); p.lineTo(19.5f, 7f); p.moveTo(9f, 7f); p.lineTo(9f, 4f); p.lineTo(15f, 4f); p.lineTo(15f, 7f)
                p.moveTo(6.5f, 7f); p.lineTo(7.5f, 21f); p.lineTo(16.5f, 21f); p.lineTo(17.5f, 7f)
            }
        }
        return Shape(p, f)
    }

    private fun Path.arrowUp() {
        moveTo(12f, 3.5f); lineTo(3.5f, 12.5f); lineTo(8.5f, 12.5f); lineTo(8.5f, 19.5f); lineTo(15.5f, 19.5f); lineTo(15.5f, 12.5f); lineTo(20.5f, 12.5f); close()
    }

    private fun Path.arrowRight() {
        moveTo(4f, 12f); lineTo(19f, 12f); moveTo(13f, 6f); lineTo(19f, 12f); lineTo(13f, 18f)
    }
}
