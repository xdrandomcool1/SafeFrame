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
import androidx.compose.ui.text.font.FontLoadingStrategy
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.childsafety.engine.R

/**
 * SafeFrame tokens (2.16, "forest"), taken from the website's stylesheet
 * (SafeFrame-Backend/web/static/site.css `:root`): a dark, cinematic near-black forest green,
 * off-white text, sand light, sage and a little terracotta; sand-coloured cards are the light
 * moments (#F8F6EE family with deep green ink #2E3A2F). Inter for everything (tight and heavy for
 * headlines), Anton for the condensed wordmark and step numbers, JetBrains Mono only for codes.
 * The black plate the screen protection draws stays the product's signature.
 */
object SfPalette {
    // --- dark base (site.css --night, --night-2, --forest) ---
    /** Page base. */
    val Page = Color(0xFF0E1310)
    val Deep = Color(0xFF121914)
    val Forest = Color(0xFF18211B)
    /** A dark card on the page (flat fallback of [CardTop] → [CardBottom]). */
    val Card = Color(0xFF19221C)
    val CardTop = Color(0xFF1F2A23)
    val CardBottom = Color(0xFF151C17)
    /** Sheets and dialogs. */
    val Sheet = Color(0xFF151C17)
    /** Wells, inputs, unselected chips: off-white at 8 %. */
    val Raised = Color(0x14F1EDE3)

    /** Off-white text (site.css --text) and its 76 % / 60 % steps, flattened onto the page. */
    val Ink = Color(0xFFF1EDE3)
    val Ink2 = Color(0xFFBDBAB0)
    val Muted = Color(0xFF97968E)
    /** Hairlines (--hair). */
    val Hairline = Color(0x24F1EDE3)
    val Line2 = Color(0x38F1EDE3)

    // --- shared (site.css) ---
    val Sage = Color(0xFF6B7F5B)
    val SageLight = Color(0xFFA3B58F)
    val Sand = Color(0xFFD9C9B2)
    val Sand2 = Color(0xFFE9DFCF)
    val Sand3 = Color(0xFFF1EBDF)
    val Terra = Color(0xFFC96F4F)
    val TerraButton = Color(0xFFA8543A)
    val TerraPressed = Color(0xFF934731)
    /** Warm light of the arch and the pools (rgb 233 211 170). */
    val SandLight = Color(0xFFE9D3AA)

    /** The accent: terracotta. On the page it is 5.2:1, so it may carry small text. */
    val Primary = Terra
    val OnPrimary = Color(0xFF0E1310)
    /** The one primary action: a terracotta pill with warm white text (5:1). */
    val Button = TerraButton
    val OnButton = Color(0xFFFFFAF3)
    /** Selected tab, filled capsule: an off-white pill with night text. */
    val Pill = Ink
    val OnPill = Page

    val Secondary = SageLight
    val Positive = SageLight
    val Attention = Color(0xFFE2B56A)
    val Negative = Color(0xFFE8806E)

    // --- light moments (site.css --bg, --ink, --ink-2, --muted, scard/fcard) ---
    val Paper = Color(0xFFF8F6EE)
    val Paper2 = Color(0xFFE9DFCB)
    val Cream = Color(0xFFF4EFE4)
    val PaperInk = Color(0xFF2E3A2F)
    val PaperSec = Color(0xFF4A574A)
    val PaperMuted = Color(0xFF5C6A55)
    val Stamp = TerraButton

    /** Old names kept for callers that only need "warm light". */
    val Glow = Terra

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

/** Text on the forest page and on dark cards (the default). */
val NightColors = SfColors(
    background = SfPalette.Page, surface = SfPalette.Card, raised = SfPalette.Raised,
    ink = SfPalette.Ink, secondary = SfPalette.Ink2, muted = SfPalette.Muted, separator = SfPalette.Hairline,
    accent = SfPalette.Primary, accentSoft = SfPalette.Primary.copy(alpha = 0.16f), onAccent = SfPalette.OnPrimary,
    ok = SfPalette.Positive, attention = SfPalette.Attention, serious = SfPalette.Negative, isDark = true
)

/** Text on a sand card (the light moments): deep green ink, terracotta stamp. */
val PaperColors = SfColors(
    background = SfPalette.Cream, surface = Color(0xFFFBF8F1), raised = Color(0x142E3A2F),
    ink = SfPalette.PaperInk, secondary = SfPalette.PaperSec, muted = SfPalette.PaperMuted, separator = Color(0x242E3A2F),
    accent = SfPalette.Stamp, accentSoft = SfPalette.Stamp.copy(alpha = 0.12f), onAccent = Color(0xFFFFFAF3),
    ok = Color(0xFF3F5034), attention = Color(0xFF8A5A12), serious = Color(0xFFA3321F), isDark = false
)

val LocalSf = staticCompositionLocalOf { NightColors }

/**
 * Inter (Rasmus Andersson, OFL, assets/licenses/OFL-inter.txt), the website's own variable file
 * converted to TTF. Text sizes use the small optical size, headlines the large one, as the
 * browser's `font-optical-sizing: auto` does on the page.
 */
@OptIn(ExperimentalTextApi::class)
private fun inter(weight: Int, opsz: Float) = Font(
    R.font.inter, FontWeight(weight),
    // 2.16.1: OptionalLocal, not the default Blocking. A Blocking font that fails to load throws
    // "Unable to load font" from every Text on the screen; an optional one falls back to the system
    // font instead. Nothing changes where the font loads (all phones we could test).
    loadingStrategy = FontLoadingStrategy.OptionalLocal,
    variationSettings = FontVariation.Settings(FontVariation.weight(weight), FontVariation.Setting("opsz", opsz))
)

/** Interface text: Inter at the text optical size. */
val SfSans = FontFamily(inter(400, 14f), inter(500, 14f), inter(600, 14f), inter(700, 14f))

/** Headlines: Inter at the display optical size, 600–650 weight (site.css "Display type"). */
val SfDisplay = FontFamily(inter(500, 32f), inter(600, 32f), inter(650, 32f), inter(700, 32f))

/** Anton (Vernon Adams, OFL): the giant wordmark and step numbers ("01 / 03"). */
val SfCondensed = FontFamily(Font(R.font.anton, FontWeight.Normal, loadingStrategy = FontLoadingStrategy.OptionalLocal))

@OptIn(ExperimentalTextApi::class)
private fun mono(weight: Int) =
    Font(R.font.jetbrains_mono, FontWeight(weight), loadingStrategy = FontLoadingStrategy.OptionalLocal, variationSettings = FontVariation.Settings(FontVariation.weight(weight)))

/** JetBrains Mono: only codes, hashes and fingerprints (OFL, assets/licenses). */
val SfMono = FontFamily(mono(400), mono(500), mono(600))

/** Former serif slot: big words are Inter display now. */
val SfSerif = SfDisplay

private val Trim = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)

object Sf {
    val text75 = SfPalette.Ink2
    val text70 = SfPalette.Ink2
    val text60 = SfPalette.Muted
    val onWhite = SfPalette.OnPill

    /** Colours for the current surface: off-white on forest by default, green ink on sand cards. */
    val colors: SfColors @Composable get() = LocalSf.current

    val gutter = 20.dp
    val groupGap = 22.dp
    val rowPadding = 16.dp
    val minTouch = 48.dp
    val rowHeight = 56.dp

    // Radii from the site: cards 28–32, tiles 20, chips/pills full.
    val frameShape = RoundedCornerShape(30.dp)
    val cardShape = RoundedCornerShape(28.dp)
    val groupShape = RoundedCornerShape(26.dp)
    val tileShape = RoundedCornerShape(22.dp)
    val iconTileShape = RoundedCornerShape(12.dp)
    val chipShape = RoundedCornerShape(percent = 50)
    val buttonShape = RoundedCornerShape(percent = 50)
    val sheetShape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp)

    /** Codes, hashes, fingerprints: mono. */
    val figure = TextStyle(fontFamily = SfMono, fontWeight = FontWeight.Medium, letterSpacing = 0.sp)
    /** A small emphasised label (13 sp, 600). */
    val label = TextStyle(fontFamily = SfSans, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, lineHeight = 18.sp, letterSpacing = 0.01.em)
    /**
     * The site's section label ("01 / VÉDELEM"): 12.5 sp, 500, tracked 0.16 em. Callers upper-case
     * the text with the current locale ([eyebrowText]).
     */
    val eyebrow = TextStyle(fontFamily = SfSans, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.16.em)
    /** Anton figures: step numbers and the wordmark. */
    val numeral = TextStyle(fontFamily = SfCondensed, fontWeight = FontWeight.Normal, letterSpacing = 0.01.em)
}

private val sans = TextStyle(fontFamily = SfSans, letterSpacing = 0.sp, lineHeightStyle = Trim)
private val display = TextStyle(fontFamily = SfDisplay, fontWeight = FontWeight(650), lineHeightStyle = Trim)

/** Headline tracking from the site: -0.045 em for display, -0.03 em for card titles. */
val SfTypography = Typography(
    displayLarge = display.copy(fontSize = 60.sp, lineHeight = 60.sp, letterSpacing = (-0.045).em),
    displayMedium = display.copy(fontSize = 48.sp, lineHeight = 50.sp, letterSpacing = (-0.045).em),
    displaySmall = display.copy(fontSize = 38.sp, lineHeight = 40.sp, letterSpacing = (-0.045).em),
    headlineSmall = display.copy(fontSize = 24.sp, lineHeight = 28.sp, fontWeight = FontWeight(620), letterSpacing = (-0.03).em),
    titleLarge = display.copy(fontSize = 22.sp, lineHeight = 27.sp, fontWeight = FontWeight(620), letterSpacing = (-0.03).em),
    titleMedium = sans.copy(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.01).em),
    titleSmall = sans.copy(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = sans.copy(fontSize = 15.sp, lineHeight = 23.sp, fontWeight = FontWeight.Normal),
    bodyMedium = sans.copy(fontSize = 13.5.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal),
    bodySmall = sans.copy(fontSize = 12.5.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal),
    labelLarge = sans.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = sans.copy(fontSize = 12.5.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold),
    labelSmall = sans.copy(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.04.em)
)

@Composable
fun SafeFrameTheme(content: @Composable () -> Unit) {
    val scheme = darkColorScheme(
        primary = SfPalette.Primary, onPrimary = SfPalette.OnPrimary, primaryContainer = SfPalette.Primary.copy(alpha = 0.16f), onPrimaryContainer = SfPalette.Ink,
        secondary = SfPalette.SageLight, onSecondary = SfPalette.Page, secondaryContainer = SfPalette.Raised, onSecondaryContainer = SfPalette.Ink,
        tertiary = SfPalette.Attention,
        background = SfPalette.Page, onBackground = SfPalette.Ink, surface = SfPalette.Sheet, onSurface = SfPalette.Ink,
        surfaceVariant = SfPalette.Sheet, onSurfaceVariant = SfPalette.Ink2, surfaceContainer = SfPalette.Sheet,
        surfaceContainerHigh = SfPalette.Sheet, surfaceContainerHighest = SfPalette.Card, surfaceContainerLow = SfPalette.Deep,
        surfaceContainerLowest = SfPalette.Page,
        outline = SfPalette.Line2, outlineVariant = SfPalette.Hairline, error = SfPalette.Negative, onError = SfPalette.Page,
        scrim = Color(0xFF050705).copy(alpha = 0.66f)
    )
    CompositionLocalProvider(LocalSf provides NightColors) {
        MaterialTheme(
            colorScheme = scheme,
            typography = SfTypography,
            shapes = Shapes(
                small = RoundedCornerShape(12.dp),
                medium = RoundedCornerShape(18.dp),
                large = Sf.cardShape,
                extraLarge = Sf.frameShape
            ),
            content = content
        )
    }
}
