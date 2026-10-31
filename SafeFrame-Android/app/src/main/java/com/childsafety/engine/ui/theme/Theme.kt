package com.childsafety.engine.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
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
 * SafeFrame design tokens (docs/DESIGN_SYSTEM.md). Same values as the iOS asset catalog:
 * warm neutral greys, deep ink, one muted forest-green accent, semantic colours for status only.
 */
@Immutable
data class SfColors(
    val background: Color,   // grouped page background
    val surface: Color,      // inset group / card
    val ink: Color,          // primary text
    val secondary: Color,    // secondary text
    val separator: Color,
    val accent: Color,
    val accentSoft: Color,
    val onAccent: Color,
    val ok: Color,
    val attention: Color,
    val serious: Color,
    val isDark: Boolean
)

val LightSf = SfColors(
    background = Color(0xFFF4F4F1),
    surface = Color(0xFFFFFFFF),
    ink = Color(0xFF1C1F1D),
    secondary = Color(0xFF5D625E),
    separator = Color(0xFFE2E3DE),
    accent = Color(0xFF3F6B55),
    accentSoft = Color(0xFFE6EEE9),
    onAccent = Color(0xFFFFFFFF),
    ok = Color(0xFF2F6F4A),
    attention = Color(0xFF8A5D0F),
    serious = Color(0xFFA8322D),
    isDark = false
)

val DarkSf = SfColors(
    background = Color(0xFF111312),
    surface = Color(0xFF1B1E1C),
    ink = Color(0xFFECEFEC),
    secondary = Color(0xFFA2A8A3),
    separator = Color(0xFF2B2F2C),
    accent = Color(0xFF8FBFA6),
    accentSoft = Color(0xFF223029),
    onAccent = Color(0xFF0F1A14),
    ok = Color(0xFF86C29E),
    attention = Color(0xFFD9A54C),
    serious = Color(0xFFEFA59F),
    isDark = true
)

val LocalSf = staticCompositionLocalOf { LightSf }

object Sf {
    val colors: SfColors @Composable get() = LocalSf.current

    // Spacing (4-pt grid)
    val gutter = 16.dp
    val groupGap = 28.dp
    val rowPadding = 16.dp
    val minTouch = 48.dp
    val rowHeight = 56.dp

    // Continuous-feeling radii (Compose has no squircle; generous radii read the same)
    val groupShape = RoundedCornerShape(16.dp)
    val buttonShape = RoundedCornerShape(14.dp)
    val sheetShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
}

// System font only, two weights, generous line height.
private val base = TextStyle(fontFamily = FontFamily.Default, letterSpacing = 0.sp)

val SfTypography = Typography(
    displaySmall = base.copy(fontSize = 34.sp, lineHeight = 41.sp, fontWeight = FontWeight.SemiBold),  // large title
    headlineSmall = base.copy(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold),  // title
    titleMedium = base.copy(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),    // headline
    bodyLarge = base.copy(fontSize = 17.sp, lineHeight = 25.sp, fontWeight = FontWeight.Normal),        // body
    bodyMedium = base.copy(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.Normal),       // subheadline
    bodySmall = base.copy(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal),        // footnote
    labelLarge = base.copy(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),     // buttons
    labelMedium = base.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal)       // caption
)

@Composable
fun SafeFrameTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val sf = if (dark) DarkSf else LightSf
    val scheme = if (dark) {
        darkColorScheme(
            primary = sf.accent, onPrimary = sf.onAccent, primaryContainer = sf.accentSoft, onPrimaryContainer = sf.ink,
            secondary = sf.accent, onSecondary = sf.onAccent, secondaryContainer = sf.accentSoft, onSecondaryContainer = sf.ink,
            background = sf.background, onBackground = sf.ink, surface = sf.surface, onSurface = sf.ink,
            surfaceVariant = sf.surface, onSurfaceVariant = sf.secondary, surfaceContainer = sf.surface,
            surfaceContainerHigh = sf.surface, surfaceContainerHighest = sf.surface, surfaceContainerLow = sf.background,
            outline = sf.separator, outlineVariant = sf.separator, error = sf.serious, onError = sf.onAccent
        )
    } else {
        lightColorScheme(
            primary = sf.accent, onPrimary = sf.onAccent, primaryContainer = sf.accentSoft, onPrimaryContainer = sf.ink,
            secondary = sf.accent, onSecondary = sf.onAccent, secondaryContainer = sf.accentSoft, onSecondaryContainer = sf.ink,
            background = sf.background, onBackground = sf.ink, surface = sf.surface, onSurface = sf.ink,
            surfaceVariant = sf.surface, onSurfaceVariant = sf.secondary, surfaceContainer = sf.surface,
            surfaceContainerHigh = sf.surface, surfaceContainerHighest = sf.surface, surfaceContainerLow = sf.background,
            outline = sf.separator, outlineVariant = sf.separator, error = sf.serious, onError = sf.onAccent
        )
    }
    CompositionLocalProvider(LocalSf provides sf) {
        MaterialTheme(
            colorScheme = scheme,
            typography = SfTypography,
            shapes = Shapes(
                small = RoundedCornerShape(10.dp),
                medium = RoundedCornerShape(16.dp),
                large = RoundedCornerShape(24.dp),
                extraLarge = RoundedCornerShape(28.dp)
            ),
            content = content
        )
    }
}
