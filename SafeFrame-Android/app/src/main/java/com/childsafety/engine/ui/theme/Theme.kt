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
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.R

/**
 * SafeFrame tokens (2.0), in the style of burner.njszg.com: night navy with a blue light curtain
 * and a warm glow at the bottom, glass frames around dark or paper-coloured cards, Instrument
 * Serif for big words and numbers, mono for labels, white pill buttons and one coral accent.
 * The black plate the screen protection draws stays the product's own signature.
 */
object SfPalette {
    /** Page base under the curtain. */
    val Page = Color(0xFF03050F)
    val Deep = Color(0xFF0B0D14)
    /** Dark card inside a glass frame (burner `.inner.dark`). */
    val Card = Color(0xFF0D1530)
    val Sheet = Color(0xFF11141C)
    /** Wells, inputs, selected rows: white on navy. */
    val Raised = Color(0x1AFFFFFF)

    val Ink = Color(0xFFEEF0F5)
    val Ink2 = Color(0xFFC5CCE0)
    val Muted = Color(0xFF8A93A8)
    val Hairline = Color(0x14EEF0F5)
    val Line2 = Color(0x2EEEF0F5)

    /** The accent (burner `--accent`). Dark text on it. */
    val Primary = Color(0xFFFF8A5C)
    val OnPrimary = Color(0xFF2A1006)
    /** Buttons are white pills with navy text. */
    val Button = Color(0xFFFFFFFF)
    val OnButton = Color(0xFF0B0D14)

    val Secondary = Color(0xFF7BE0B0)
    val Positive = Secondary
    val Attention = Color(0xFFFFB86B)
    val Negative = Color(0xFFFF7B7B)

    /** Paper cards ("ticket"): cream, brown ink, a stamp. */
    val Paper = Color(0xFFFFEDDC)
    val Paper2 = Color(0xFFF9D2B3)
    val Cream = Color(0xF0FFF8F2)
    val PaperInk = Color(0xFF21140C)
    val PaperSec = Color(0xFF6E4A35)
    val Stamp = Color(0xFFB0380C)

    /** Curtain light and glow. */
    val CurtainBlue = Color(0xFF3B6CFF)
    val CurtainLight = Color(0xFF8DB4FF)
    val Glow = Color(0xFFFF8A5C)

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

/** Text on navy (the default). */
val NightColors = SfColors(
    background = SfPalette.Page, surface = SfPalette.Card, raised = SfPalette.Raised,
    ink = SfPalette.Ink, secondary = SfPalette.Ink2, muted = SfPalette.Muted, separator = SfPalette.Hairline,
    accent = SfPalette.Primary, accentSoft = SfPalette.Primary.copy(alpha = 0.16f), onAccent = SfPalette.OnPrimary,
    ok = SfPalette.Positive, attention = SfPalette.Attention, serious = SfPalette.Negative, isDark = true
)

/** Text on a paper card (burner `.inner.light`). */
val PaperColors = SfColors(
    background = SfPalette.Cream, surface = SfPalette.Cream, raised = Color(0x1421140C),
    ink = SfPalette.PaperInk, secondary = SfPalette.PaperSec, muted = Color(0xFF8A6A55), separator = Color(0x1A21140C),
    accent = SfPalette.Stamp, accentSoft = SfPalette.Stamp.copy(alpha = 0.12f), onAccent = Color.White,
    ok = Color(0xFF1F7A4D), attention = Color(0xFFB4530A), serious = Color(0xFFB42318), isDark = false
)

val LocalSf = staticCompositionLocalOf { NightColors }

@OptIn(ExperimentalTextApi::class)
private fun mono(weight: Int) =
    Font(R.font.jetbrains_mono, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))

/** Instrument Serif: big words and numbers (OFL, assets/licenses). */
val SfSerif = FontFamily(
    Font(R.font.instrument_serif, FontWeight.Normal),
    Font(R.font.instrument_serif_italic, FontWeight.Normal, FontStyle.Italic)
)

/** JetBrains Mono: labels, meta, codes (OFL, assets/licenses). */
val SfMono = FontFamily(mono(400), mono(500), mono(600))

/** The interface text is the phone's own sans, like burner's system-ui. */
val SfSans = FontFamily.Default

object Sf {
    val text75 = SfPalette.Ink2
    val text70 = SfPalette.Ink2
    val text60 = SfPalette.Muted
    val onWhite = SfPalette.OnButton

    /** Colours for the current surface: navy by default, brown ink inside paper cards. */
    val colors: SfColors @Composable get() = LocalSf.current

    val gutter = 20.dp
    val groupGap = 24.dp
    val rowPadding = 16.dp
    val minTouch = 48.dp
    val rowHeight = 56.dp

    // burner radii: frame 28, inner card 16, pills, inputs 12.
    val frameShape = RoundedCornerShape(28.dp)
    val cardShape = RoundedCornerShape(18.dp)
    val groupShape = RoundedCornerShape(18.dp)
    val tileShape = RoundedCornerShape(20.dp)
    val iconTileShape = RoundedCornerShape(12.dp)
    val chipShape = RoundedCornerShape(percent = 50)
    val buttonShape = RoundedCornerShape(percent = 50)
    val sheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)

    /** Mono labels and meta. */
    val figure = TextStyle(fontFamily = SfMono, fontWeight = FontWeight.Medium, letterSpacing = 0.sp)
    /** Mono section label ("• Jelzések"). */
    val label = TextStyle(fontFamily = SfMono, fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 20.sp, letterSpacing = 0.sp)
}

private val sans = TextStyle(fontFamily = SfSans, letterSpacing = 0.sp)
private val serif = TextStyle(fontFamily = SfSerif, fontWeight = FontWeight.Normal)

val SfTypography = Typography(
    displayLarge = serif.copy(fontSize = 64.sp, lineHeight = 66.sp, letterSpacing = (-1).sp),
    displayMedium = serif.copy(fontSize = 52.sp, lineHeight = 56.sp, letterSpacing = (-0.8).sp),
    displaySmall = serif.copy(fontSize = 44.sp, lineHeight = 48.sp, letterSpacing = (-0.6).sp),
    headlineSmall = serif.copy(fontSize = 28.sp, lineHeight = 32.sp, letterSpacing = (-0.2).sp),
    titleLarge = serif.copy(fontSize = 28.sp, lineHeight = 32.sp),
    titleMedium = sans.copy(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium),
    titleSmall = sans.copy(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    bodyLarge = sans.copy(fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal),
    bodyMedium = sans.copy(fontSize = 13.sp, lineHeight = 19.sp, fontWeight = FontWeight.Normal),
    bodySmall = TextStyle(fontFamily = SfMono, fontSize = 12.sp, lineHeight = 17.sp, fontWeight = FontWeight.Normal),
    labelLarge = sans.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontFamily = SfMono, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontFamily = SfMono, fontSize = 11.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium)
)

@Composable
fun SafeFrameTheme(content: @Composable () -> Unit) {
    val scheme = darkColorScheme(
        primary = SfPalette.Primary, onPrimary = SfPalette.OnPrimary, primaryContainer = SfPalette.Primary.copy(alpha = 0.16f), onPrimaryContainer = SfPalette.Ink,
        secondary = SfPalette.Primary, onSecondary = SfPalette.OnPrimary, secondaryContainer = SfPalette.Raised, onSecondaryContainer = SfPalette.Ink,
        tertiary = SfPalette.Attention,
        background = SfPalette.Page, onBackground = SfPalette.Ink, surface = SfPalette.Sheet, onSurface = SfPalette.Ink,
        surfaceVariant = SfPalette.Sheet, onSurfaceVariant = SfPalette.Ink2, surfaceContainer = SfPalette.Sheet,
        surfaceContainerHigh = SfPalette.Sheet, surfaceContainerHighest = SfPalette.Card, surfaceContainerLow = SfPalette.Deep,
        surfaceContainerLowest = SfPalette.Page,
        outline = SfPalette.Line2, outlineVariant = SfPalette.Hairline, error = SfPalette.Negative, onError = SfPalette.OnPrimary,
        scrim = Color.Black.copy(alpha = 0.6f)
    )
    CompositionLocalProvider(LocalSf provides NightColors) {
        MaterialTheme(
            colorScheme = scheme,
            typography = SfTypography,
            shapes = Shapes(
                small = RoundedCornerShape(12.dp),
                medium = RoundedCornerShape(16.dp),
                large = Sf.cardShape,
                extraLarge = Sf.frameShape
            ),
            content = content
        )
    }
}
