package com.childsafety.engine.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Quiet Dark Design System.
 * Clean, modern, and minimalist. No neon glows, no glassmorphism, no pulsating orbs.
 * Just crisp surfaces, subtle borders, and a calm, professional dark palette.
 */
object Glassmorphism {

    // Core Canvas & Surface Tones
    val ObsidianBg = Color(0xFF0F1115)
    val ObsidianSurface = Color(0xFF181A20)
    val ObsidianElevated = Color(0xFF1E2028)
    val ObsidianMuted = Color(0xFF262933)

    // Accent Colors (Calm, not neon)
    val CyberLime = Color(0xFF10B981)        // Primary active / protection green (emerald, not lime)
    val CyberLimeDark = Color(0xFF064E3B)    // Dark green for contrast
    val ElectricCyan = Color(0xFF6366F1)     // Indigo - replaces electric cyan
    val ElectricBlue = Color(0xFF4F46E5)
    val NeonViolet = Color(0xFF8B5CF6)       // Softer violet
    val NeonMagenta = Color(0xFFA78BFA)      // Soft lavender
    val SunsetOrange = Color(0xFFF59E0B)     // Warm amber
    val SunsetCoral = Color(0xFFEF4444)      // Clean red
    val NeonMint = Color(0xFF10B981)         // Same emerald
    val AmberWarning = Color(0xFFF59E0B)

    // Simple single-tone gradients (kept for API compatibility but much subtler)
    val ProtectionGradient = Brush.horizontalGradient(
        listOf(Color(0xFF10B981), Color(0xFF059669))
    )
    val RulesGradient = Brush.horizontalGradient(
        listOf(Color(0xFF6366F1), Color(0xFF4F46E5))
    )
    val VaultGradient = Brush.horizontalGradient(
        listOf(Color(0xFF8B5CF6), Color(0xFF7C3AED))
    )
    val LogsGradient = Brush.horizontalGradient(
        listOf(Color(0xFFF59E0B), Color(0xFFD97706))
    )

    // Surface fill (simple solid, no gradient)
    val GlassFillLight = Brush.linearGradient(
        colors = listOf(
            Color.White.copy(alpha = 0.04f),
            Color.White.copy(alpha = 0.02f)
        )
    )

    val GlassFillDark = Brush.linearGradient(
        colors = listOf(
            ObsidianSurface,
            ObsidianSurface
        )
    )

    // Subtle borders (no specular highlight, just clean edges)
    val GlassBorderSpecular = Brush.linearGradient(
        colors = listOf(
            Color.White.copy(alpha = 0.08f),
            Color.White.copy(alpha = 0.04f)
        )
    )

    val GlassBorderActive = Brush.linearGradient(
        colors = listOf(
            CyberLime.copy(alpha = 0.40f),
            CyberLime.copy(alpha = 0.15f)
        )
    )

    val GlassBorderCyan = Brush.linearGradient(
        colors = listOf(
            ElectricCyan.copy(alpha = 0.35f),
            ElectricCyan.copy(alpha = 0.12f)
        )
    )

    val GlassBorderDanger = Brush.linearGradient(
        colors = listOf(
            SunsetCoral.copy(alpha = 0.45f),
            SunsetCoral.copy(alpha = 0.15f)
        )
    )
}

/**
 * Clean dark background. No animated orbs, no aurora, just a solid dark canvas.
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
            .background(Glassmorphism.ObsidianBg)
    ) {
        content()
    }
}

/**
 * Clean elevated card with subtle border. No frosted glass, no blur.
 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(16.dp),
    borderBrush: Brush = Glassmorphism.GlassBorderSpecular,
    borderWidth: Dp = 1.dp,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = modifier
            .clip(shape)
            .background(Glassmorphism.ObsidianSurface)
            .border(borderWidth, borderBrush, shape)
    ) {
        content()
    }
}

/**
 * Minimal card variant for grid items.
 */
@Composable
fun BentoCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(14.dp),
    borderBrush: Brush = Glassmorphism.GlassBorderSpecular,
    borderWidth: Dp = 1.dp,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = modifier
            .clip(shape)
            .background(Glassmorphism.ObsidianElevated)
            .border(borderWidth, borderBrush, shape)
    ) {
        content()
    }
}
