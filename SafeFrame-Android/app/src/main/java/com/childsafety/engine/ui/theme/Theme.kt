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
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.R

/**
 * SafeFrame tokens (2.0): an evening at home. Surfaces are a dark graphite ramp tinted a little
 * warm, text has three roles, and one lamp-amber accent marks the primary action, the selection
 * and the one figure that matters. The only other "colour" is pure black: the plate the screen
 * protection puts over content, used as the product's signature. No gradients, no glows.
 */
object SfPalette {
    /** Deepest surface: the tab bar and the status strip. */
    val Deep = Color(0xFF12110F)
    /** Page background. */
    val Page = Color(0xFF161513)
    /** Cards and grouped lists. */
    val Card = Color(0xFF1C1A18)
    /** Raised: icon wells, inputs, selected rows, secondary buttons. */
    val Raised = Color(0xFF262421)
    /** Sheets and dialogs sit one step above cards. */
    val Sheet = Color(0xFF211F1C)

    val Ink = Color(0xFFEFE9DE)
    val Ink2 = Color(0xFFAAA398)
    val Muted = Color(0xFF8A847A)
    val Hairline = Ink.copy(alpha = 0.08f)

    /** The lamp: the single accent. Dark text on it (9:1). */
    val Lamp = Color(0xFFE8A44A)
    val OnLamp = Color(0xFF161513)

    val Positive = Color(0xFF4CC38A)
    val Negative = Color(0xFFE5484D)

    /** The protection plate itself: opaque black, the signature detail. */
    val Plate = Color(0xFF000000)
}

@Immutable
data class SfColors(
    val background: Color,
    val surface: Color,
    val raised: Color,
    val ink: Color,
    val secondary: Color,
    val muted: Color,
    val separator: Color,
    val accent: Color,
    val accentSoft: Color,
    val onAccent: Color,
    val ok: Color,
    val attention: Color,
    val serious: Color,
    val isDark: Boolean
)

val HomeSf = SfColors(
    background = SfPalette.Page,
    surface = SfPalette.Card,
    raised = SfPalette.Raised,
    ink = SfPalette.Ink,
    secondary = SfPalette.Ink2,
    muted = SfPalette.Muted,
    separator = SfPalette.Hairline,
    accent = SfPalette.Lamp,
    accentSoft = SfPalette.Lamp.copy(alpha = 0.14f),
    onAccent = SfPalette.OnLamp,
    ok = SfPalette.Positive,
    attention = SfPalette.Lamp,
    serious = SfPalette.Negative,
    isDark = true
)

val LocalSf = staticCompositionLocalOf { HomeSf }

@OptIn(ExperimentalTextApi::class)
private fun variable(res: Int, weight: Int) =
    Font(res, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))

/** Figtree: warm, open and calm at small sizes (OFL, assets/licenses). */
val Figtree = FontFamily(variable(R.font.figtree, 400), variable(R.font.figtree, 500), variable(R.font.figtree, 600))

/** JetBrains Mono for times, counts and meta (OFL, assets/licenses). */
val SfMono = FontFamily(variable(R.font.jetbrains_mono, 400), variable(R.font.jetbrains_mono, 500))

object Sf {
    val text75 = SfPalette.Ink2
    val text70 = SfPalette.Ink2
    val text60 = SfPalette.Muted
    /** Text on the off-white button. */
    val onWhite = SfPalette.Page

    val colors: SfColors @Composable get() = LocalSf.current

    // Spacing, 4 dp grid: 20 page edge, 12 inside groups, 24 between groups.
    val gutter = 20.dp
    val groupGap = 24.dp
    val rowPadding = 16.dp
    val minTouch = 48.dp
    val rowHeight = 56.dp

    // Radii by size: controls 12, cards and groups 16, icon wells 10, sheets 24.
    val cardShape = RoundedCornerShape(16.dp)
    val groupShape = RoundedCornerShape(16.dp)
    val tileShape = RoundedCornerShape(16.dp)
    val iconTileShape = RoundedCornerShape(10.dp)
    val chipShape = RoundedCornerShape(10.dp)
    val buttonShape = RoundedCornerShape(12.dp)
    val sheetShape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)

    /** Figures: mono, tabular by nature. */
    val figure = TextStyle(fontFamily = SfMono, fontWeight = FontWeight.Medium, letterSpacing = 0.sp)
}

private val base = TextStyle(fontFamily = Figtree, letterSpacing = 0.sp, fontFeatureSettings = "tnum")

val SfTypography = Typography(
    displayLarge = base.copy(fontSize = 56.sp, lineHeight = 60.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.5).sp),
    displaySmall = base.copy(fontSize = 32.sp, lineHeight = 38.sp, fontWeight = FontWeight.Medium, letterSpacing = (-0.3).sp),
    headlineSmall = base.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Medium),
    titleMedium = base.copy(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium),
    bodyLarge = base.copy(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal),
    bodyMedium = base.copy(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal),
    bodySmall = base.copy(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal),
    labelLarge = base.copy(fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    labelMedium = base.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium)
)

@Composable
fun SafeFrameTheme(content: @Composable () -> Unit) {
    val sf = HomeSf
    val scheme = darkColorScheme(
        primary = sf.accent, onPrimary = sf.onAccent, primaryContainer = sf.accentSoft, onPrimaryContainer = sf.ink,
        secondary = sf.accent, onSecondary = sf.onAccent, secondaryContainer = SfPalette.Raised, onSecondaryContainer = sf.ink,
        tertiary = sf.accent,
        background = sf.background, onBackground = sf.ink, surface = SfPalette.Sheet, onSurface = sf.ink,
        surfaceVariant = SfPalette.Raised, onSurfaceVariant = sf.secondary, surfaceContainer = SfPalette.Sheet,
        surfaceContainerHigh = SfPalette.Sheet, surfaceContainerHighest = SfPalette.Raised, surfaceContainerLow = SfPalette.Card,
        outline = SfPalette.Ink.copy(alpha = 0.24f), outlineVariant = sf.separator, error = sf.serious, onError = SfPalette.Ink,
        scrim = Color.Black.copy(alpha = 0.55f)
    )
    CompositionLocalProvider(LocalSf provides sf) {
        MaterialTheme(
            colorScheme = scheme,
            typography = SfTypography,
            shapes = Shapes(
                small = Sf.chipShape,
                medium = Sf.buttonShape,
                large = Sf.groupShape,
                extraLarge = RoundedCornerShape(24.dp)
            ),
            content = content
        )
    }
}
