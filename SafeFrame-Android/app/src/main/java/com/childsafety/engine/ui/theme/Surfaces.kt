package com.childsafety.engine.ui.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.childsafety.engine.ui.components.EaseOutExpo
import com.childsafety.engine.ui.components.rememberReduceMotion

/**
 * The scroll position of the page in front, for the backdrop's parallax. The page writes it, the
 * backdrop reads it inside a graphicsLayer lambda: scrolling moves a layer, it never recomposes.
 */
@Stable
class Backdrop {
    var scroll by mutableFloatStateOf(0f)
}

val LocalBackdrop = staticCompositionLocalOf { Backdrop() }

/** A dark card (site `.note-card--green`): forest gradient, off-white hairline. */
fun Modifier.surface(shape: Shape, raised: Boolean = false): Modifier = this
    .clip(shape)
    .background(if (raised) RaisedBrush else CardBrush, shape)
    .border(1.dp, if (raised) SfPalette.Line2 else SfPalette.Hairline, shape)

private val CardBrush = Brush.verticalGradient(listOf(SfPalette.CardTop, SfPalette.CardBottom))
private val RaisedBrush = Brush.verticalGradient(listOf(Color(0xFF26322A), Color(0xFF1C251F)))

/** The light moment: a sand card (site `.scard`, `.fcard`) with green ink. */
fun Modifier.paper(shape: Shape): Modifier = this
    .clip(shape)
    .background(PaperBrush, shape)
    .border(1.dp, Color.White.copy(alpha = 0.55f), shape)

private val PaperBrush = Brush.verticalGradient(listOf(Color(0xFFF7F3EA), SfPalette.Cream, Color(0xFFEDE5D5)))

/** Kept for older call sites: the same dark card as [surface]. */
fun Modifier.frame(shape: Shape = Sf.frameShape): Modifier = surface(shape)

/**
 * The forest page (site `.hero`): night green, three soft light pools (sand top right, sage top
 * left, terracotta low) and the site's film grain tile at 7.5 %. Built once per size in a draw
 * cache; nothing in it moves, so it adds no frames of its own.
 */
@Composable
fun Modifier.screenBackground(): Modifier {
    val grain by rememberSfImage(SfImages.Img.GRAIN)
    return this.drawWithCache {
        val w = size.width
        val h = size.height
        val base = Brush.verticalGradient(0f to SfPalette.Page, 0.6f to SfPalette.Deep, 1f to Color(0xFF141C16))
        val sand = Brush.radialGradient(
            listOf(SfPalette.SandLight.copy(alpha = 0.15f), SfPalette.SandLight.copy(alpha = 0.05f), Color.Transparent),
            center = Offset(w * 0.86f, h * 0.10f), radius = w * 0.95f
        )
        val sage = Brush.radialGradient(
            listOf(SfPalette.Sage.copy(alpha = 0.16f), Color.Transparent),
            center = Offset(w * 0.08f, -h * 0.02f), radius = w * 0.9f
        )
        val terra = Brush.radialGradient(
            listOf(SfPalette.Terra.copy(alpha = 0.10f), Color.Transparent),
            center = Offset(w * 0.7f, h * 1.02f), radius = w * 0.85f
        )
        val grainBrush = grain?.let { ShaderBrush(ImageShader(it, TileMode.Repeated, TileMode.Repeated)) }
        onDrawBehind {
            drawRect(base)
            drawRect(sage)
            drawRect(sand)
            drawRect(terra)
            if (grainBrush != null) drawRect(grainBrush, alpha = 0.075f)
        }
    }
}

/**
 * The olive-branch shadow (site `.branch--hero`): the owner's image as a dark silhouette over the
 * top right, flipped. It drifts in once (1.8 s, then still) and follows the scroll at a third of
 * its speed. Both read in the graphicsLayer: a scroll frame moves one cached layer.
 */
@Composable
fun BranchShadow(modifier: Modifier = Modifier, alpha: Float = 0.42f, mirrored: Boolean = true) {
    val image by rememberSfImage(SfImages.Img.BRANCH)
    val backdrop = LocalBackdrop.current
    val reduce = rememberReduceMotion()
    val drift = remember { Animatable(if (reduce) 1f else 0f) }
    LaunchedEffect(image != null) {
        if (image != null && !reduce) drift.animateTo(1f, tween(1800, easing = EaseOutExpo))
    }
    val img = image ?: return
    Box(
        modifier
            .fillMaxSize()
            .graphicsLayer {
                val d = drift.value
                translationY = -backdrop.scroll * 0.32f + (1f - d) * 28.dp.toPx()
                translationX = (1f - d) * 18.dp.toPx()
                this.alpha = d
            }
            .drawBehind { drawBranch(img, alpha, mirrored) }
    )
}

private fun DrawScope.drawBranch(img: ImageBitmap, alpha: Float, mirrored: Boolean) {
    val w = size.width * 1.25f
    val h = w * img.height / img.width
    val left = size.width - w * 0.86f
    val top = -h * 0.12f
    scale(if (mirrored) -1f else 1f, 1f, pivot = Offset(left + w / 2, top + h / 2)) {
        drawImage(
            img,
            dstOffset = IntOffset(left.toInt(), top.toInt()),
            dstSize = IntSize(w.toInt(), h.toInt()),
            alpha = alpha,
            colorFilter = ColorFilter.tint(Color(0xFF020302), BlendMode.SrcIn),
            filterQuality = FilterQuality.Low
        )
    }
}

/**
 * Fades scrolled content out under the status bar and, with [bottom], above a docked bar, so
 * nothing runs under the status icons and pages never end in a hard cut. One offscreen layer.
 * [bottomClear] (2.16.1): the last part of [bottom] that is fully hidden, so a card edge resting just
 * above the bar disappears instead of showing as a faint sliver.
 */
@Composable
fun Modifier.edgeFade(top: Boolean = true, bottom: Dp = 0.dp, bottomClear: Dp = 0.dp): Modifier {
    val topInset = if (top) WindowInsets.statusBars.getTop(LocalDensity.current).toFloat() else 0f
    return this
        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
        .drawWithCache {
            val h = size.height.coerceAtLeast(1f)
            val ramp = 20.dp.toPx()
            val bottomPx = bottom.toPx()
            val clearPx = bottomClear.toPx().coerceIn(0f, bottomPx)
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
                    if (clearPx > 0f) add(((h - clearPx) / h).coerceIn(0f, 1f) to Color.Transparent)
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

/**
 * The page: forest background, the branch shadow (with parallax from [LocalBackdrop]) and the
 * content. [branch] off for screens that bring their own hero art.
 */
@Composable
fun ScreenBackground(
    modifier: Modifier = Modifier,
    /** Fade the content out under the status bar (off when a child does its own [edgeFade]). */
    fadeTop: Boolean = true,
    branch: Boolean = true,
    content: @Composable BoxScope.() -> Unit
) {
    val backdrop = remember { Backdrop() }
    CompositionLocalProvider(LocalBackdrop provides backdrop) {
        Box(modifier.fillMaxSize().screenBackground()) {
            if (branch) BranchShadow()
            Box(Modifier.fillMaxSize().then(if (fadeTop) Modifier.edgeFade() else Modifier), content = content)
        }
    }
}
