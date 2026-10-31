package com.childsafety.engine.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

/**
 * The page atmosphere in one composable: drifting orbs, the hairline grid, an optional
 * perspective floor and film grain.
 *
 * Performance contract (see GEMINI.md, design section). HWUI replays every visible draw op
 * on every frame, so anything that animates must not drag static drawing along with it:
 * - Grid, floor columns, vignette and grain are rasterized ONCE into an offscreen layer
 *   (a cached texture); per frame they cost a single blit.
 * - Each orb is a small (160dp) offscreen radial-gradient texture, moved and scaled up by
 *   graphicsLayer properties only: no re-record, no re-raster. "Blur" = gradient, never blur.
 * - Only the 9 floor rows are re-recorded per tick.
 * - Grain is one pre-generated 128px tile through a repeating ShaderBrush, static.
 */
@Composable
fun AmbientBackground(
    clock: DecorClock,
    modifier: Modifier = Modifier,
    showFloor: Boolean = false,
    calm: Boolean = false,
    content: @Composable BoxScope.() -> Unit
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize().background(SafeFrameColors.Bg)) {
        val localDensity = LocalDensity.current
        val w = with(localDensity) { maxWidth.toPx() }
        val h = with(localDensity) { maxHeight.toPx() }
        val k = if (calm) 0.55f else 1f

        // Violet orb top-left: bob 12 s + breathe 6 s
        Orb(clock, Color(0xFFC084FC), SafeFrameColors.VioletDeep, 0.55f * k) { t ->
            OrbPose(w * 0.08f, h * (0.16f + 0.012f * wave(t, 12f)), w * (0.62f + 0.05f * wave(t, 6f)))
        }
        // Blue orb bottom-right: bob-x 15 s
        Orb(clock, Color(0xFF60A5FA), SafeFrameColors.Blue, 0.42f * k) { t ->
            OrbPose(
                w * (0.96f + 0.025f * wave(t, 15f)),
                h * (0.86f - 0.01f * wave(t, 15f, 0.25f)),
                w * (0.58f + 0.04f * wave(t, 10f, 0.3f))
            )
        }
        // White/cyan orb: bob 10 s + breathe 4 s
        Orb(clock, Color.White, SafeFrameColors.Cyan, 0.16f * k) { t ->
            OrbPose(w * 0.78f, h * (0.24f + 0.01f * wave(t, 10f, 0.5f)), w * (0.24f + 0.03f * wave(t, 4f)))
        }

        // Static layer: rasterized once, re-drawn only when size/flags change
        Spacer(
            Modifier
                .fillMaxSize()
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                .drawWithCache {
                    val grain = ShaderBrush(ImageShader(GrainTile.bitmap, TileMode.Repeated, TileMode.Repeated))
                    val gridStep = 72f * density
                    val gridColor = SafeFrameColors.White.copy(alpha = if (calm) 0.035f else 0.06f)
                    val vignette = Brush.radialGradient(
                        0f to Color.Transparent,
                        0.55f to Color.Transparent,
                        1f to SafeFrameColors.Bg,
                        center = Offset(size.width / 2f, size.height * 0.42f),
                        radius = size.maxDimension * 0.62f
                    )
                    val floorColumn = Brush.verticalGradient(
                        0f to Color.Transparent, 0.5f to SafeFrameColors.Blue.copy(alpha = 0.22f), 1f to Color.Transparent,
                        startY = size.height * FLOOR_HORIZON, endY = size.height
                    )
                    onDrawBehind {
                        drawGrid(gridStep, gridColor)
                        if (showFloor) drawFloorColumns(floorColumn)
                        drawRect(vignette)
                        drawRect(grain, alpha = 0.07f)
                    }
                }
        )

        if (showFloor) {
            // floor-move: rows scroll toward the viewer, one row per 3 s
            Spacer(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer()
                    .drawBehind { drawFloorRows(clock.time) }
            )
        }

        content()
    }
}

private class OrbPose(val cx: Float, val cy: Float, val radius: Float)

private val ORB_TEXTURE = 160.dp

@Composable
private fun Orb(clock: DecorClock, inner: Color, outer: Color, alpha: Float, pose: (Float) -> OrbPose) {
    Spacer(
        Modifier
            .size(ORB_TEXTURE)
            .graphicsLayer {
                // Offscreen = cached texture; everything below is a layer property update
                compositingStrategy = CompositingStrategy.Offscreen
                val p = pose(clock.time)
                val tex = ORB_TEXTURE.toPx()
                val s = p.radius * 2f / tex
                scaleX = s
                scaleY = s
                translationX = p.cx - tex / 2f
                translationY = p.cy - tex / 2f
                this.alpha = alpha
            }
            .drawWithCache {
                val brush = Brush.radialGradient(
                    0f to inner,
                    0.6f to outer.copy(alpha = 0.55f),
                    1f to Color.Transparent
                )
                onDrawBehind { drawCircle(brush) }
            }
    )
}

private const val FLOOR_HORIZON = 0.60f

private fun wave(t: Float, period: Float, phase: Float = 0f): Float =
    sin((t / period + phase) * 2f * PI.toFloat())

private fun DrawScope.drawGrid(step: Float, color: Color) {
    var x = 0f
    while (x < size.width) {
        drawLine(color, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
        x += step
    }
    var y = 0f
    while (y < size.height) {
        drawLine(color, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
        y += step
    }
}

/** Converging verticals of the perspective floor (static). */
private fun DrawScope.drawFloorColumns(columnBrush: Brush) {
    val w = size.width
    val horizon = size.height * FLOOR_HORIZON
    val vanishX = w / 2f
    for (i in -14..14) {
        drawLine(
            brush = columnBrush,
            start = Offset(vanishX + i * (w / 60f), horizon),
            end = Offset(vanishX + i * (w / 5.5f), size.height),
            strokeWidth = 1f
        )
    }
}

/** Horizontal rows with perspective spacing (animated). */
private fun DrawScope.drawFloorRows(t: Float) {
    val horizon = size.height * FLOOR_HORIZON
    val depth = size.height - horizon
    val phase = (t % 3f) / 3f
    val rows = 9
    for (r in 0 until rows) {
        val z = (r + phase) / rows // 0 at horizon .. 1 at viewer
        val y = horizon + depth * z * z
        val a = (0.32f * z * (1f - z) * 4f).coerceIn(0f, 0.32f)
        drawLine(SafeFrameColors.Violet.copy(alpha = a), Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
    }
}

/** 128x128 monochrome noise tile, generated once per process (deterministic). */
private object GrainTile {
    val bitmap: ImageBitmap by lazy {
        val size = 128
        val pixels = IntArray(size * size)
        var seed = 0x2F6E2B1
        for (i in pixels.indices) {
            // xorshift32
            seed = seed xor (seed shl 13)
            seed = seed xor (seed ushr 17)
            seed = seed xor (seed shl 5)
            val v = (seed ushr 24) and 0xFF
            pixels[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        android.graphics.Bitmap.createBitmap(pixels, size, size, android.graphics.Bitmap.Config.ARGB_8888)
            .asImageBitmap()
    }
}
