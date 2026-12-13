package com.childsafety.engine.ui.parent

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.res.ResourcesCompat
import com.childsafety.engine.R
import com.childsafety.engine.ai.BoxExplanation
import com.childsafety.engine.ui.theme.Sf
import kotlin.math.roundToInt

/**
 * The picked photo with every candidate box of the report drawn on it, and nothing else.
 *
 * Why it is drawn by hand instead of stacking an `Image` and an overlay: the boxes are normalized
 * to the analysed image, so the outline and the pixels must come from the *same* rect. One
 * [Canvas] that computes that rect once (letterboxing included, the way `ContentScale.Fit` would)
 * cannot drift from the image, which is exactly the failure that would make the screen decorative
 * instead of evidence.
 *
 * Static by design: no animation, no glow, no blur (docs/DESIGN_SYSTEM.md). Coral outline = the
 * box was masked, grey dashed = it was skipped, near-white = the one the parent selected.
 *
 * @param selected index into [boxes], or -1 for none.
 * @param onSelect receives the tapped index, or -1 when the tap missed every box.
 */
@Composable
fun ProofRoomCanvas(
    image: ImageBitmap,
    boxes: List<BoxExplanation>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val description = stringResource(R.string.proof10_canvas_a11y, boxes.size)
    // Colours come from the surface's tokens, not from the palette directly, so the outlines stay
    // legible if the canvas is ever placed inside a paper card.
    val colors = BoxColors(
        accent = Sf.colors.accent,
        selected = Sf.colors.ink,
        skipped = Sf.colors.secondary.copy(alpha = 0.55f),
        labelPlate = Sf.colors.ink,
        labelText = Sf.colors.background
    )
    // The one label the canvas draws (the selected box's name) uses the interface's mono face.
    // A missing font asset falls back to the system mono rather than failing the draw.
    val labelPaint = remember(context) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = ResourcesCompat.getFont(context, R.font.jetbrains_mono) ?: Typeface.MONOSPACE
        }
    }
    val select = rememberUpdatedState(onSelect)

    Canvas(
        modifier
            .semantics { contentDescription = description }
            .pointerInput(boxes, image) {
                detectTapGestures { tap ->
                    val frame = fitFrame(Size(size.width.toFloat(), size.height.toFloat()), image)
                    // A real candidate can be a handful of pixels wide, so the tap area is padded;
                    // the padding only ever widens the hit test, never the drawn outline.
                    select.value(hitTest(tap, boxes, frame, 8.dp.toPx()))
                }
            }
    ) {
        val frame = fitFrame(size, image)
        if (frame.width <= 0f || frame.height <= 0f) return@Canvas
        val offset = IntOffset(frame.left.roundToInt(), frame.top.roundToInt())
        val drawnSize = IntSize(frame.width.roundToInt(), frame.height.roundToInt())
        drawImage(image, dstOffset = offset, dstSize = drawnSize, filterQuality = FilterQuality.Medium)
        // Round the same way the image was rounded, so an outline never sits half a pixel off its
        // box at the photo's edge.
        val drawn = Rect(
            offset.x.toFloat(),
            offset.y.toFloat(),
            (offset.x + drawnSize.width).toFloat(),
            (offset.y + drawnSize.height).toFloat()
        )
        boxes.forEachIndexed { index, box -> drawCandidate(box, boxRect(box, drawn), index == selected, colors) }
        val chosen = boxes.getOrNull(selected)
        if (chosen != null) {
            drawSelectedLabel("#${selected + 1} ${chosen.className}", boxRect(chosen, drawn), labelPaint, drawn, colors)
        }
    }
}

/** The colours the canvas draws with, read once from the current surface. */
private data class BoxColors(
    val accent: Color,
    val selected: Color,
    val skipped: Color,
    val labelPlate: Color,
    val labelText: Color
)

/**
 * The rect [image] occupies inside [bounds] under `ContentScale.Fit`: centred, aspect preserved,
 * never stretched. Everything drawn on top uses this rect, so a letterboxed photo keeps its boxes
 * on the body part they belong to.
 */
private fun fitFrame(bounds: Size, image: ImageBitmap): Rect {
    if (image.width <= 0 || image.height <= 0 || bounds.width <= 0f || bounds.height <= 0f) return Rect.Zero
    val scale = minOf(bounds.width / image.width, bounds.height / image.height)
    val width = image.width * scale
    val height = image.height * scale
    val left = (bounds.width - width) / 2f
    val top = (bounds.height - height) / 2f
    return Rect(left, top, left + width, top + height)
}

/** A candidate's normalized coordinates projected onto [frame]. */
private fun boxRect(candidate: BoxExplanation, frame: Rect): Rect = Rect(
    frame.left + candidate.box.left.coerceIn(0f, 1f) * frame.width,
    frame.top + candidate.box.top.coerceIn(0f, 1f) * frame.height,
    frame.left + candidate.box.right.coerceIn(0f, 1f) * frame.width,
    frame.top + candidate.box.bottom.coerceIn(0f, 1f) * frame.height
)

/**
 * The tapped box, or -1. The smallest box under the finger wins, because boxes overlap (a breast
 * inside a belly, a face inside a chest) and the inner one is the one the parent is pointing at.
 */
private fun hitTest(tap: Offset, boxes: List<BoxExplanation>, frame: Rect, slop: Float): Int {
    if (frame.width <= 0f || frame.height <= 0f) return -1
    var best = -1
    var bestArea = Float.MAX_VALUE
    boxes.forEachIndexed { index, box ->
        val rect = boxRect(box, frame)
        val inside = tap.x >= rect.left - slop && tap.x <= rect.right + slop &&
            tap.y >= rect.top - slop && tap.y <= rect.bottom + slop
        if (inside) {
            val area = rect.width * rect.height
            if (area < bestArea) {
                bestArea = area
                best = index
            }
        }
    }
    return best
}

/** Outline of one candidate: coral and solid when masked, grey and dashed when skipped. */
private fun DrawScope.drawCandidate(box: BoxExplanation, rect: Rect, selected: Boolean, colors: BoxColors) {
    val color = when {
        selected -> colors.selected
        box.masked -> colors.accent
        else -> colors.skipped
    }
    val width = when {
        selected -> 2.5.dp.toPx()
        box.masked -> 2.dp.toPx()
        else -> 1.dp.toPx()
    }
    val dash = if (!box.masked && !selected) {
        PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))
    } else {
        null
    }
    drawRect(color = color, topLeft = rect.topLeft, size = rect.size, style = Stroke(width = width, pathEffect = dash))
}

/**
 * The selected box's name on a small light plate, above it when the photo has room and inside it
 * otherwise, so the label never leaves the image or covers another box's outline.
 */
private fun DrawScope.drawSelectedLabel(text: String, rect: Rect, paint: Paint, frame: Rect, colors: BoxColors) {
    // dp, not sp: the label annotates pixels of the photo, so it keeps the photo's scale.
    paint.textSize = 10.dp.toPx()
    paint.color = colors.labelText.toArgb()
    val padX = 5.dp.toPx()
    val padY = 3.dp.toPx()
    val textWidth = paint.measureText(text)
    val height = paint.textSize + padY * 2
    val top = if (rect.top - height >= frame.top) rect.top - height else rect.top
    val left = rect.left.coerceIn(frame.left, (frame.right - textWidth - padX * 2).coerceAtLeast(frame.left))
    drawRoundRect(colors.labelPlate, Offset(left, top), Size(textWidth + padX * 2, height), CornerRadius(3.dp.toPx()))
    drawContext.canvas.nativeCanvas.drawText(text, left + padX, top + padY - paint.fontMetrics.ascent, paint)
}
