package com.childsafety.engine.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * SafeFrame Liquid Glass tokens, taken from Figma (docs/design/figma-export/design-system,
 * docs/DESIGN_SYSTEM.md). Dark aurora is the brand: there is no light theme and no dynamic colour.
 */
object SfPalette {
    /** Android frames use #0A0B16; the design-system swatch "Midnight" is #070914. */
    val Midnight = Color(0xFF0A0B16)
    val AuroraBlue = Color(0xFF4A7DFF)
    val Violet = Color(0xFF9B5CFF)
    val Mint = Color(0xFF2EE6B8)
    val Sunset = Color(0xFFFF8A5C)
    val Rose = Color(0xFFFF4D6D)
    val Lilac = Color(0xFFB9A0FF)
    /** Floating toolbar fill (82 % in Figma). */
    val Toolbar = Color(0xFF1C1E2E)
    /** Bottom sheet surface. */
    val Sheet = Color(0xFF1B1D2E)

    // Aurora blob colours (blurred circles behind every screen).
    val BlobBlue = Color(0xFF3B5BFF)
    val BlobTeal = Color(0xFF14C8A8)
}

@Immutable
data class SfColors(
    val background: Color,
    /** Glass fill: white at 10–14 %, drawn over the aurora. */
    val surface: Color,
    val ink: Color,
    val secondary: Color,
    val separator: Color,
    val accent: Color,
    val accentSoft: Color,
    val onAccent: Color,
    val ok: Color,
    val attention: Color,
    val serious: Color,
    val isDark: Boolean
)

val GlassSf = SfColors(
    background = SfPalette.Midnight,
    surface = Color.White.copy(alpha = 0.12f),
    ink = Color.White,
    secondary = Color.White.copy(alpha = 0.65f),
    separator = Color.White.copy(alpha = 0.12f),
    accent = SfPalette.AuroraBlue,
    accentSoft = SfPalette.AuroraBlue.copy(alpha = 0.22f),
    onAccent = Color.White,
    ok = SfPalette.Mint,
    attention = SfPalette.Sunset,
    serious = SfPalette.Rose,
    isDark = true
)

val LocalSf = staticCompositionLocalOf { GlassSf }

object Sf {
    /** Figma's secondary text alphas: 65 % labels, 75 % body on cards, 70 % hints, 60 % stat labels. */
    val text75 = Color.White.copy(alpha = 0.75f)
    val text70 = Color.White.copy(alpha = 0.70f)
    val text60 = Color.White.copy(alpha = 0.60f)
    /** Text on the white "Mehet" button. */
    val onWhite = Color(0xFF1B1640)

    val colors: SfColors @Composable get() = LocalSf.current

    // Spacing: 16 dp gutter as in every Figma frame.
    val gutter = 16.dp
    val groupGap = 16.dp
    val rowPadding = 16.dp
    val minTouch = 48.dp
    val rowHeight = 64.dp

    // Figma radii: sheet 44, card 32, list group 28, tiles 28, inner chips 12–22, capsules.
    val cardShape = RoundedCornerShape(32.dp)
    val groupShape = RoundedCornerShape(28.dp)
    val tileShape = RoundedCornerShape(28.dp)
    val iconTileShape = RoundedCornerShape(14.dp)
    val chipShape = RoundedCornerShape(12.dp)
    val buttonShape = RoundedCornerShape(percent = 50)
    val sheetShape = RoundedCornerShape(topStart = 44.dp, topEnd = 44.dp)
}

// System font (Google Sans / Roboto); sizes and weights from the Figma type scale.
private val base = TextStyle(fontFamily = FontFamily.Default, letterSpacing = 0.sp)

val SfTypography = Typography(
    displayLarge = base.copy(fontSize = 64.sp, lineHeight = 70.sp, fontWeight = FontWeight.Bold),      // hero numeral
    displaySmall = base.copy(fontSize = 34.sp, lineHeight = 41.sp, fontWeight = FontWeight.Bold),      // large title
    headlineSmall = base.copy(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold),     // title 2
    titleMedium = base.copy(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),   // headline
    bodyLarge = base.copy(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal),       // body
    bodyMedium = base.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal),      // subheadline
    bodySmall = base.copy(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal),       // footnote
    labelLarge = base.copy(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),    // buttons
    labelMedium = base.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium)      // caption
)

@Composable
fun SafeFrameTheme(content: @Composable () -> Unit) {
    val sf = GlassSf
    val scheme = darkColorScheme(
        primary = sf.accent, onPrimary = sf.onAccent, primaryContainer = sf.accentSoft, onPrimaryContainer = sf.ink,
        secondary = SfPalette.Violet, onSecondary = sf.onAccent, secondaryContainer = sf.accentSoft, onSecondaryContainer = sf.ink,
        tertiary = SfPalette.Mint,
        background = sf.background, onBackground = sf.ink, surface = SfPalette.Sheet, onSurface = sf.ink,
        surfaceVariant = sf.surface, onSurfaceVariant = sf.secondary, surfaceContainer = SfPalette.Sheet,
        surfaceContainerHigh = SfPalette.Sheet, surfaceContainerHighest = SfPalette.Toolbar, surfaceContainerLow = sf.background,
        outline = Color.White.copy(alpha = 0.35f), outlineVariant = sf.separator, error = sf.serious, onError = sf.onAccent,
        scrim = Color.Black.copy(alpha = 0.45f)
    )
    CompositionLocalProvider(LocalSf provides sf) {
        MaterialTheme(
            colorScheme = scheme,
            typography = SfTypography,
            shapes = Shapes(
                small = Sf.chipShape,
                medium = RoundedCornerShape(22.dp),
                large = Sf.groupShape,
                extraLarge = Sf.cardShape
            ),
            content = content
        )
    }
}
