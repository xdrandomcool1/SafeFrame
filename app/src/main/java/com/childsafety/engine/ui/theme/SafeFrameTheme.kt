package com.childsafety.engine.ui.theme

import android.content.Context
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.withFrameMillis
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.currentStateAsState
import com.childsafety.engine.R
import kotlinx.coroutines.delay

/**
 * IMPSBL/LAB design tokens, ported from the reference page's :root.
 */
object SafeFrameColors {
    val Bg = Color(0xFF05040B)
    val Bg2 = Color(0xFF0B0920)
    val Violet = Color(0xFFA855F7)
    val VioletDeep = Color(0xFF6D28D9)
    val VioletSoft = Color(0xFFC4B5FD)
    val Blue = Color(0xFF3B82F6)
    val Cyan = Color(0xFF22D3EE)
    val White = Color(0xFFF5F3FF)

    /** Body text on Bg: ~6.4:1 contrast. */
    val Muted = White.copy(alpha = 0.58f)
    /** Decorative only (HUD micro-labels, dividers), never for essential text. */
    val Faint = White.copy(alpha = 0.38f)
    val Line = White.copy(alpha = 0.12f)
    val Glass = Color.White.copy(alpha = 0.045f)
    val GlassStrong = Color.White.copy(alpha = 0.08f)
    val CardInk = Color(0xCC0C0A1E) // rgba(12,10,30,.8)
    val DockInk = Color(0xF50A0818)

    // Semantic accents (kept within the palette's temperature)
    val Warn = Color(0xFFFBBF24)
    val Danger = Color(0xFFFB7185)
    val Ok = Cyan
}

object SafeFrameBrushes {
    /** Signature gradient: violet -> blue (45%) -> cyan (70%) -> white (85%) -> violet. */
    val SignatureStops = arrayOf(
        0f to SafeFrameColors.Violet,
        0.45f to SafeFrameColors.Blue,
        0.70f to SafeFrameColors.Cyan,
        0.85f to Color.White,
        1f to SafeFrameColors.Violet
    )

    /** Spans the drawn bounds diagonally (used for gradient-filled text). */
    val Signature: Brush = Brush.linearGradient(colorStops = SignatureStops)

    /** Shorter accent ramp for fills where the white peak would read as a hot spot. */
    val Accent: Brush = Brush.linearGradient(
        colorStops = arrayOf(0f to SafeFrameColors.Violet, 0.55f to SafeFrameColors.Blue, 1f to SafeFrameColors.Cyan),
        start = Offset.Zero,
        end = Offset(Float.POSITIVE_INFINITY, 0f)
    )

    val TitleFill: Brush = Brush.verticalGradient(listOf(Color.White, SafeFrameColors.VioletSoft))
}

object SafeFrameFonts {
    /** Variable font (wght 200..900); each weight maps to the wght axis. */
    val Unbounded = FontFamily(
        Font(R.font.unbounded, FontWeight.Medium),
        Font(R.font.unbounded, FontWeight.Bold),
        Font(R.font.unbounded, FontWeight.ExtraBold),
        Font(R.font.unbounded, FontWeight.Black)
    )
    val InstrumentSerif = FontFamily(
        Font(R.font.instrument_serif_italic, FontWeight.Normal, FontStyle.Italic)
    )
    val SpaceMono = FontFamily(
        Font(R.font.space_mono_regular, FontWeight.Normal),
        Font(R.font.space_mono_bold, FontWeight.Bold)
    )
}

object SafeFrameTypography {
    val DisplayXL = TextStyle(
        fontFamily = SafeFrameFonts.Unbounded, fontWeight = FontWeight.Black,
        fontSize = 46.sp, lineHeight = 46.sp, letterSpacing = (-0.045).em, color = SafeFrameColors.White
    )
    val DisplayL = TextStyle(
        fontFamily = SafeFrameFonts.Unbounded, fontWeight = FontWeight.Bold,
        fontSize = 26.sp, lineHeight = 28.sp, letterSpacing = (-0.035).em, color = SafeFrameColors.White
    )
    val TitleM = TextStyle(
        fontFamily = SafeFrameFonts.Unbounded, fontWeight = FontWeight.Bold,
        fontSize = 16.sp, lineHeight = 20.sp, letterSpacing = (-0.02).em, color = SafeFrameColors.White
    )
    val Value = TextStyle(
        fontFamily = SafeFrameFonts.Unbounded, fontWeight = FontWeight.Medium,
        fontSize = 30.sp, lineHeight = 32.sp, letterSpacing = (-0.02).em, color = SafeFrameColors.White
    )
    val ValueS = Value.copy(fontSize = 19.sp, lineHeight = 22.sp)
    val SerifAccent = TextStyle(
        fontFamily = SafeFrameFonts.InstrumentSerif, fontStyle = FontStyle.Italic, fontWeight = FontWeight.Normal,
        letterSpacing = (-0.01).em
    )
    val Body = TextStyle(
        fontFamily = SafeFrameFonts.SpaceMono, fontSize = 13.sp, lineHeight = 20.sp, color = SafeFrameColors.Muted
    )
    val BodyStrong = Body.copy(color = SafeFrameColors.White, fontWeight = FontWeight.Bold)
    /** Uppercase labels: pass text already uppercased. */
    val Label = TextStyle(
        fontFamily = SafeFrameFonts.SpaceMono, fontWeight = FontWeight.Bold,
        fontSize = 11.sp, lineHeight = 15.sp, letterSpacing = 0.14.em, color = SafeFrameColors.White
    )
    val Micro = TextStyle(
        fontFamily = SafeFrameFonts.SpaceMono, fontSize = 10.sp, lineHeight = 14.sp,
        letterSpacing = 0.2.em, color = SafeFrameColors.Muted
    )
}

object SafeFrameShapes {
    val Pill = RoundedCornerShape(percent = 50)
    val Card = RoundedCornerShape(22.dp)
    val CardS = RoundedCornerShape(16.dp)
}

object SafeFrameSpacing {
    val Gutter = 16.dp
    val Section = 36.dp
    val Gap = 12.dp
    val TouchMin = 48.dp
}

object SafeFrameMotion {
    /** cubic-bezier(.16, 1, .3, 1) - "ease-out-expo" for entrances and presses. */
    val EaseOutExpo = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
    val EaseInOut = CubicBezierEasing(0.65f, 0f, 0.35f, 1f)
    const val ENTER_MS = 900
    const val STAGGER_MS = 70L
}

/**
 * Decorative motion is allowed only while the screen is RESUMED, system animations are on
 * (ANIMATOR_DURATION_SCALE != 0) and battery saver is off. When the service runs and the
 * app is in the background, nothing decorative ticks.
 */
val LocalDecorMotion = staticCompositionLocalOf { true }

/** True when the user disabled animations: entrances render in their final state. */
val LocalReducedMotion = staticCompositionLocalOf { false }

/**
 * One shared time source per screen. Decor reads [time] only inside draw/graphicsLayer
 * lambdas, so ticking invalidates draw of the affected layers and never recomposes.
 * Ticks at most [MAX_FPS]; frozen (no frames requested at all) when motion is disabled.
 */
@Stable
class DecorClock internal constructor(private val seconds: State<Float>, val isRunning: Boolean) {
    val time: Float get() = seconds.value

    companion object {
        const val MAX_FPS = 30
        /** Time wraps here; all decor periods divide it evenly so the wrap is seamless. */
        const val WRAP_SECONDS = 600f
        val Static = DecorClock(mutableFloatStateOf(0f), isRunning = false)
    }
}

/** [active] = false freezes the clock for screens that should stay still (Metrics, Logs, Vault). */
@Composable
fun rememberDecorClock(active: Boolean = true): DecorClock {
    val enabled = LocalDecorMotion.current && active
    val seconds = remember { mutableFloatStateOf(0f) }
    if (enabled) {
        LaunchedEffect(seconds) {
            val frameBudgetMs = 1000L / DecorClock.MAX_FPS
            var origin = -1L
            while (true) {
                withFrameMillis { now ->
                    if (origin < 0) origin = now - (seconds.floatValue * 1000f).toLong()
                    seconds.floatValue = ((now - origin) % (DecorClock.WRAP_SECONDS * 1000f).toLong()) / 1000f
                }
                delay(frameBudgetMs)
            }
        }
    }
    return remember(enabled) { DecorClock(seconds, enabled) }
}

@Composable
private fun rememberMotionFlags(): Pair<Boolean, Boolean> {
    val context = LocalContext.current
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val resumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    // System settings are re-read on every resume (cheap, no listener needed)
    val (animationsOn, powerSave) = remember(resumed) { readSystemMotion(context) }
    return (resumed && animationsOn && !powerSave) to !animationsOn
}

private fun readSystemMotion(context: Context): Pair<Boolean, Boolean> {
    val scale = try {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    } catch (_: Exception) {
        1f
    }
    val powerSave = (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isPowerSaveMode == true
    return (scale != 0f) to powerSave
}

@Composable
fun SafeFrameTheme(content: @Composable () -> Unit) {
    val (decorMotion, reducedMotion) = rememberMotionFlags()
    val scheme = darkColorScheme(
        primary = SafeFrameColors.Violet,
        onPrimary = Color.White,
        secondary = SafeFrameColors.Cyan,
        background = SafeFrameColors.Bg,
        onBackground = SafeFrameColors.White,
        surface = SafeFrameColors.Bg2,
        onSurface = SafeFrameColors.White,
        onSurfaceVariant = SafeFrameColors.Muted,
        outline = SafeFrameColors.Line,
        error = SafeFrameColors.Danger
    )
    CompositionLocalProvider(
        LocalDecorMotion provides decorMotion,
        LocalReducedMotion provides reducedMotion
    ) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
