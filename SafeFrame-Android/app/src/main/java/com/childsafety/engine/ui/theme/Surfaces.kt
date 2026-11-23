package com.childsafety.engine.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import kotlin.random.Random

/**
 * Glass frame around a card (burner `.frame`): white 30 % fading to 12 %, with a 1 dp white
 * inner line. Drawn flat (no blur), so it costs one gradient fill.
 */
fun Modifier.frame(shape: Shape = Sf.frameShape): Modifier = this
    .clip(shape)
    .background(FrameBrush, shape)
    .border(1.dp, Color.White.copy(alpha = 0.40f), shape)

private val FrameBrush = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.26f), Color.White.copy(alpha = 0.10f)))

/** The card inside a frame: night navy (burner `.inner.dark`), or a raised white well. */
fun Modifier.surface(shape: Shape, raised: Boolean = false): Modifier = this
    .clip(shape)
    .background(if (raised) SfPalette.Raised else SfPalette.Card, shape)
    .then(if (raised) Modifier.border(1.dp, SfPalette.Line2, shape) else Modifier)

/** Paper card (burner `.inner.light`). */
fun Modifier.paper(shape: Shape): Modifier = this.clip(shape).background(SfPalette.Cream, shape)

/**
 * The light curtain: night navy, vertical blue light streaks that fade towards the bottom, and a
 * warm glow rising from the bottom edge. Static (built once per size, no animation), so the app's
 * own screens never wake the protection's change detector.
 *
 * It is rendered once into a half-resolution bitmap (the curtain is all soft gradients, so the
 * upscale is invisible) and every later frame blits that one image: the 70 streaks, the offscreen
 * layer and the DstIn mask used to be replayed on the GPU whenever the page redrew.
 */
fun Modifier.screenBackground(): Modifier = drawWithCache {
    val w = size.width
    val h = size.height
    val bw = (w / CURTAIN_SCALE).toInt().coerceAtLeast(1)
    val bh = (h / CURTAIN_SCALE).toInt().coerceAtLeast(1)
    val image = ImageBitmap(bw, bh, ImageBitmapConfig.Argb8888)
    CanvasDrawScope().draw(this, layoutDirection, Canvas(image), Size(bw.toFloat(), bh.toFloat())) {
        drawCurtain(bw.toFloat(), bh.toFloat(), density / CURTAIN_SCALE)
    }
    val dstSize = IntSize(w.toInt(), h.toInt())
    onDrawBehind {
        drawImage(image, dstSize = dstSize, filterQuality = FilterQuality.Low)
    }
}

private const val CURTAIN_SCALE = 2f

private fun DrawScope.drawCurtain(w: Float, h: Float, px: Float) {
    val rnd = Random(7)
    drawRect(SfPalette.Page)
    drawContext.canvas.saveLayer(androidx.compose.ui.geometry.Rect(0f, 0f, w, h), Paint())
    repeat(70) {
        val x = rnd.nextFloat() * w
        val width = (4f + rnd.nextFloat() * 22f) * px
        val alpha = 0.06f + rnd.nextFloat() * 0.22f
        val c = if (rnd.nextFloat() < 0.25f) SfPalette.CurtainLight else SfPalette.CurtainBlue
        drawRect(
            Brush.horizontalGradient(
                listOf(Color.Transparent, c.copy(alpha = alpha), Color.Transparent),
                startX = x - width / 2, endX = x + width / 2
            ),
            topLeft = Offset(x - width / 2, 0f), size = Size(width, h)
        )
    }
    // Strongest in the upper third, gone by 60 % of the height.
    drawRect(
        Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.35f), 0.28f to Color.Black, 0.6f to Color.Transparent, 1f to Color.Transparent),
        blendMode = BlendMode.DstIn
    )
    drawContext.canvas.restore()
    drawRect(Brush.verticalGradient(0f to SfPalette.Page, 0.12f to Color.Transparent))
    drawRect(
        Brush.radialGradient(
            listOf(SfPalette.Glow.copy(alpha = 0.26f), SfPalette.Glow.copy(alpha = 0.10f), Color.Transparent),
            center = Offset(w / 2, h * 1.02f), radius = w * 0.9f
        )
    )
}

/**
 * Fades scrolled content out under the status bar and, with [bottom], above a docked bar, so
 * nothing runs under the status icons and pages never end in a hard cut. One offscreen layer.
 */
@Composable
fun Modifier.edgeFade(top: Boolean = true, bottom: Dp = 0.dp): Modifier {
    val topInset = if (top) WindowInsets.statusBars.getTop(LocalDensity.current).toFloat() else 0f
    return this
        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
        .drawWithCache {
            val h = size.height.coerceAtLeast(1f)
            val ramp = 20.dp.toPx()
            val bottomPx = bottom.toPx()
            val stops = buildList {
                if (top) {
                    add(0f to Color.Transparent)
                    add((topInset / h).coerceIn(0f, 1f) to Color.Transparent)
                    add(((topInset + ramp) / h).coerceIn(0f, 1f) to Color.Black)
                } else {
                    add(0f to Color.Black)
                }
                if (bottomPx > 0f) {
                    add(((h - bottomPx) / h).coerceIn(0f, 1f) to Color.Black)
                    add(1f to Color.Transparent)
                } else {
                    add(1f to Color.Black)
                }
            }.toTypedArray()
            val mask = Brush.verticalGradient(*stops)
            onDrawWithContent {
                drawContent()
                drawRect(mask, blendMode = BlendMode.DstIn)
            }
        }
}

@Composable
fun ScreenBackground(
    modifier: Modifier = Modifier,
    /** Fade the content out under the status bar (off when a child does its own [edgeFade]). */
    fadeTop: Boolean = true,
    content: @Composable BoxScope.() -> Unit
) {
    Box(modifier.fillMaxSize().screenBackground()) {
        Box(Modifier.fillMaxSize().then(if (fadeTop) Modifier.edgeFade() else Modifier), content = content)
    }
}
