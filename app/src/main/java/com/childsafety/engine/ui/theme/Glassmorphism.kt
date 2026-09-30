package com.childsafety.engine.ui.theme

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Gorgeous Obsidian & Cyber-Glow Design System.
 * Inspired by high-end dark mode aesthetics: deep obsidian canvas, luminous Cyber Lime accents,
 * specular edge lighting, floating bento cards, and responsive gradient navigation docks.
 */
object Glassmorphism {

    // Obsidian Space Canvas & Surface Tones
    val ObsidianBg = Color(0xFF02040A)
    val ObsidianSurface = Color(0xFF070B14)
    val ObsidianElevated = Color(0xFF0D1322)
    val ObsidianMuted = Color(0xFF131A2B)

    // Luminous Cyber Accents (From Gorgeous Design System)
    val CyberLime = Color(0xFFBFF549)       // Primary action & active protection
    val CyberLimeDark = Color(0xFF031603)   // High-contrast text on Cyber Lime
    val ElectricCyan = Color(0xFF38BDF8)    // On-device AI, engine telemetry
    val ElectricBlue = Color(0xFF2563EB)
    val NeonViolet = Color(0xFFA855F7)      // Hardware TEE & Vault
    val NeonMagenta = Color(0xFFEA51FF)
    val SunsetOrange = Color(0xFFFF9966)    // Diagnostics & battery
    val SunsetCoral = Color(0xFFFF5E62)     // Danger / Stop / Alert
    val NeonMint = Color(0xFF10B981)        // Secure state
    val AmberWarning = Color(0xFFFBBF24)

    // Vibrant Gradients (Matching reference gradient-menu-inline.tsx)
    val ProtectionGradient = Brush.horizontalGradient(
        listOf(CyberLime, NeonMint)
    )
    val RulesGradient = Brush.horizontalGradient(
        listOf(Color(0xFF56CCF2), Color(0xFF2F80ED))
    )
    val VaultGradient = Brush.horizontalGradient(
        listOf(Color(0xFFA955FF), Color(0xFFEA51FF))
    )
    val LogsGradient = Brush.horizontalGradient(
        listOf(Color(0xFFFF9966), Color(0xFFFF5E62))
    )

    // Frosted Glass Layer Fills
    val GlassFillLight = Brush.linearGradient(
        colors = listOf(
            Color.White.copy(alpha = 0.08f),
            Color.White.copy(alpha = 0.02f)
        ),
        start = Offset(0f, 0f),
        end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
    )

    val GlassFillDark = Brush.linearGradient(
        colors = listOf(
            Color(0xFF0E1424).copy(alpha = 0.78f),
            Color(0xFF060913).copy(alpha = 0.88f)
        ),
        start = Offset(0f, 0f),
        end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
    )

    // Specular Highlight Borders
    val GlassBorderSpecular = Brush.linearGradient(
        colors = listOf(
            Color.White.copy(alpha = 0.35f),
            Color.White.copy(alpha = 0.06f),
            Color.White.copy(alpha = 0.16f)
        ),
        start = Offset(0f, 0f),
        end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
    )

    val GlassBorderActive = Brush.linearGradient(
        colors = listOf(
            CyberLime.copy(alpha = 0.85f),
            NeonMint.copy(alpha = 0.35f),
            Color.White.copy(alpha = 0.30f)
        ),
        start = Offset(0f, 0f),
        end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
    )

    val GlassBorderCyan = Brush.linearGradient(
        colors = listOf(
            ElectricCyan.copy(alpha = 0.80f),
            Color(0xFF2F80ED).copy(alpha = 0.30f),
            Color.White.copy(alpha = 0.25f)
        ),
        start = Offset(0f, 0f),
        end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
    )

    val GlassBorderDanger = Brush.linearGradient(
        colors = listOf(
            SunsetCoral.copy(alpha = 0.85f),
            Color(0xFFDC2626).copy(alpha = 0.30f),
            Color.White.copy(alpha = 0.30f)
        ),
        start = Offset(0f, 0f),
        end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
    )
}

/**
 * Fullscreen ambient obsidian space background with pulsating neon aurora orbs.
 */
@Composable
fun FullscreenGlassBackground(
    isServiceRunning: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "ambientGlow")
    
    // Breathing pulse for ambient lighting
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 0.90f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 5000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseScale"
    )
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.22f,
        targetValue = 0.38f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 4000, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseAlpha"
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Glassmorphism.ObsidianBg)
    ) {
        // Top-Left Luminous Aurora Sphere (Cyber Lime / Indigo breathing)
        Box(
            modifier = Modifier
                .size((360 * pulseScale).dp)
                .offset(x = (-90).dp, y = (-70).dp)
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            if (isServiceRunning) Glassmorphism.CyberLime.copy(alpha = pulseAlpha * 0.75f) 
                            else Color(0xFF4338CA).copy(alpha = pulseAlpha),
                            Color.Transparent
                        )
                    )
                )
        )

        // Center-Right Ambient Cyan Glow Sphere
        Box(
            modifier = Modifier
                .size(380.dp)
                .offset(x = 180.dp, y = 200.dp)
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            if (isServiceRunning) Glassmorphism.ElectricCyan.copy(alpha = 0.22f) 
                            else Glassmorphism.NeonViolet.copy(alpha = 0.25f),
                            Color.Transparent
                        )
                    )
                )
        )

        // Bottom Deep Purple/Obsidian Sphere
        Box(
            modifier = Modifier
                .size(400.dp)
                .offset(x = (-60).dp, y = 540.dp)
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            if (isServiceRunning) Color(0xFF047857).copy(alpha = 0.20f) 
                            else Color(0xFF1E1B4B).copy(alpha = 0.35f),
                            Color.Transparent
                        )
                    )
                )
        )

        // Main content layered over cosmic ambient glass mesh
        content()
    }
}

/**
 * Premium Frosted Obsidian Glass Card with specular refractive borders.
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

/**
 * Bento Grid Card with subtle glow aura and optional gradient border.
 */
@Composable
fun BentoCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(22.dp),
    borderBrush: Brush = Glassmorphism.GlassBorderSpecular,
    borderWidth: Dp = 1.dp,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = modifier
            .clip(shape)
            .background(Glassmorphism.GlassFillDark)
            .background(Color.White.copy(alpha = 0.03f))
            .border(borderWidth, borderBrush, shape)
    ) {
        content()
    }
}
