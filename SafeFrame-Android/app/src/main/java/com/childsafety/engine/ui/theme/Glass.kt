package com.childsafety.engine.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

object SfBrush {
    /** Primary actions, selected chips, the selected tab pill. */
    val Primary = Brush.horizontalGradient(listOf(SfPalette.AuroraBlue, SfPalette.Violet))
    /** Time rings and progress. */
    val Time = Brush.horizontalGradient(listOf(SfPalette.Mint, SfPalette.AuroraBlue))
    /** Avatar badge. */
    val Avatar = Brush.horizontalGradient(listOf(SfPalette.Sunset, SfPalette.Violet))
    /** Pending-request card tint. */
    val Request = Brush.horizontalGradient(listOf(SfPalette.Violet.copy(alpha = 0.45f), SfPalette.Sunset.copy(alpha = 0.30f)))
    /** Figma's gradient hairline on every glass surface (top-lit, fades mid-way, faint at the bottom). */
    val Hairline = Brush.verticalGradient(
        0f to Color.White.copy(alpha = 0.40f),
        0.5f to Color.White.copy(alpha = 0.04f),
        1f to Color.White.copy(alpha = 0.18f)
    )
}

/**
 * A glass surface: translucent white over the aurora plus the gradient hairline. The aurora is
 * already blurred, so no backdrop blur is needed behind cards (and none runs per frame).
 */
fun Modifier.glass(
    shape: Shape,
    fillAlpha: Float = 0.12f,
    tint: Brush? = null,
    stroke: Dp = 1.dp
): Modifier = this
    .clip(shape)
    .then(if (tint != null) Modifier.background(tint, shape) else Modifier.background(Color.White.copy(alpha = fillAlpha), shape))
    .border(stroke, SfBrush.Hairline, shape)

/** One blurred circle of the aurora, in Figma frame coordinates (412 dp wide frame). */
@Immutable
data class AuroraBlob(val cx: Float, val cy: Float, val radius: Float, val blur: Float, val color: Color, val alpha: Float)

enum class Aurora(val blobs: List<AuroraBlob>) {
    /** Parent screens: blue top-left, violet top-right, teal bottom-right. */
    Parent(
        listOf(
            AuroraBlob(80f, 100f, 220f, 83.6f, SfPalette.BlobBlue, 0.85f),
            AuroraBlob(410f, 130f, 170f, 64.6f, SfPalette.Violet, 0.75f),
            AuroraBlob(360f, 780f, 220f, 83.6f, SfPalette.BlobTeal, 0.50f)
        )
    ),

    /** Child screens: teal top-left, blue top-right, violet at the bottom. */
    Child(
        listOf(
            AuroraBlob(90f, 110f, 210f, 79.8f, SfPalette.BlobTeal, 0.70f),
            AuroraBlob(400f, 160f, 180f, 68.4f, SfPalette.AuroraBlue, 0.85f),
            AuroraBlob(192f, 820f, 220f, 83.6f, SfPalette.Violet, 0.55f)
        )
    )
}

private const val FRAME_WIDTH = 412f
private const val FRAME_HEIGHT = 915f

// A Gaussian-blurred disc seen along a radius is ≈ alpha · Φ((r − d) / σ). Sampling Φ at
// −2σ…+2σ around the edge reproduces Figma's layer blur with a plain radial gradient, which
// costs one draw call and no RenderEffect.
private val PHI = listOf(-2f to 0.977f, -1f to 0.841f, 0f to 0.5f, 1f to 0.159f, 2f to 0.023f)

private fun blobBrush(b: AuroraBlob, center: Offset, scale: Float): Brush {
    val r = b.radius * scale
    val s = b.blur * scale
    val outer = r + 2.5f * s
    val stops = buildList {
        add(0f to b.color.copy(alpha = b.alpha))
        PHI.forEach { (k, phi) ->
            val d = (r + k * s).coerceIn(0f, outer)
            add(d / outer to b.color.copy(alpha = b.alpha * phi))
        }
        add(1f to b.color.copy(alpha = 0f))
    }.distinctBy { it.first }.sortedBy { it.first }
    return Brush.radialGradient(*stops.toTypedArray(), center = center, radius = outer)
}

/** The static aurora background; drawn once per size, never animated. */
fun Modifier.aurora(kind: Aurora): Modifier = drawWithCache {
    // Figma frames are 412×915; scale to the width, keep vertical placement proportional.
    val scale = size.width / FRAME_WIDTH
    val yScale = size.height / FRAME_HEIGHT
    val brushes = kind.blobs.map { blobBrush(it, Offset(it.cx * scale, it.cy * yScale), scale) }
    onDrawBehind {
        drawRect(SfPalette.Midnight)
        brushes.forEach { drawRect(it) }
    }
}

@Composable
fun AuroraBackground(kind: Aurora, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(modifier.fillMaxSize().aurora(kind), content = content)
}
