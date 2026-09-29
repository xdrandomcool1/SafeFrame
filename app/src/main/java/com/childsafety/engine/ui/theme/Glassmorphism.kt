package com.childsafety.engine.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Ultra-Modern Glassmorphic Visual System.
 * Refractive frosted glass, specular gradient highlights, and multi-layer ambient aurora mesh.
 */
object Glassmorphism {

    // Ambient Aurora Colors
    val AuroraMidnight = Color(0xFF090B10)
    val AuroraIndigo = Color(0xFF4338CA)
    val AuroraCyan = Color(0xFF06B6D4)
    val AuroraEmerald = Color(0xFF10B981)
    val AuroraViolet = Color(0xFF7C3AED)
    val AuroraRose = Color(0xFFE11D48)

    // Frosted Glass Fills
    val GlassFillLight = Brush.linearGradient(
        colors = listOf(
            Color.White.copy(alpha = 0.12f),
            Color.White.copy(alpha = 0.03f)
        ),
        start = Offset(0f, 0f),
        end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
    )

    val GlassFillDark = Brush.linearGradient(
        colors = listOf(
            Color(0xFF1C2230).copy(alpha = 0.70f),
            Color(0xFF0F141F).copy(alpha = 0.85f)
        ),
        start = Offset(0f, 0f),
        end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
    )

    // Specular Highlight Borders
    val GlassBorderSpecular = Brush.linearGradient(
        colors = listOf(
            Color.White.copy(alpha = 0.40f),
            Color.White.copy(alpha = 0.08f),
            Color.White.copy(alpha = 0.18f)
        ),
        start = Offset(0f, 0f),
        end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
    )

    val GlassBorderActive = Brush.linearGradient(
        colors = listOf(
            Color(0xFF34D399).copy(alpha = 0.80f),
            Color(0xFF10B981).copy(alpha = 0.30f),
            Color.White.copy(alpha = 0.40f)
        ),
        start = Offset(0f, 0f),
        end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
    )

    val GlassBorderDanger = Brush.linearGradient(
        colors = listOf(
            Color(0xFFF87171).copy(alpha = 0.80f),
            Color(0xFFEF4444).copy(alpha = 0.25f),
            Color.White.copy(alpha = 0.30f)
        ),
        start = Offset(0f, 0f),
        end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
    )
}

/**
 * Fullscreen ambient aurora mesh background filling 100% of the display edge-to-edge.
 */
@Composable
fun FullscreenGlassBackground(
    isServiceRunning: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Glassmorphism.AuroraMidnight)
    ) {
        // Top-Left Luminous Aurora Sphere
        Box(
            modifier = Modifier
                .size(340.dp)
                .offset(x = (-80).dp, y = (-60).dp)
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            if (isServiceRunning) Color(0xFF059669).copy(alpha = 0.35f) else Color(0xFF4F46E5).copy(alpha = 0.35f),
                            Color.Transparent
                        )
                    )
                )
        )

        // Center-Right Ambient Glow Sphere
        Box(
            modifier = Modifier
                .size(360.dp)
                .offset(x = 180.dp, y = 220.dp)
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            if (isServiceRunning) Color(0xFF0D9488).copy(alpha = 0.28f) else Color(0xFF7C3AED).copy(alpha = 0.30f),
                            Color.Transparent
                        )
                    )
                )
        )

        // Bottom Deep Luminous Sphere
        Box(
            modifier = Modifier
                .size(380.dp)
                .offset(x = (-40).dp, y = 560.dp)
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            if (isServiceRunning) Color(0xFF047857).copy(alpha = 0.25f) else Color(0xFF1E1B4B).copy(alpha = 0.40f),
                            Color.Transparent
                        )
                    )
                )
        )

        // Main content layered over ambient glass mesh
        content()
    }
}

/**
 * Premium Frosted Glass Card with refractive specular borders.
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(26.dp),
    borderBrush: Brush = Glassmorphism.GlassBorderSpecular,
    borderWidth: Dp = 1.dp,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = modifier
            .clip(shape)
            .background(Glassmorphism.GlassFillDark)
            .background(Glassmorphism.GlassFillLight)
            .border(borderWidth, borderBrush, shape)
    ) {
        content()
    }
}
