package com.childsafety.engine.ui.components

import android.content.Context
import android.graphics.RuntimeShader
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.childsafety.engine.ui.theme.SfImages
import com.childsafety.engine.ui.theme.SfPalette
import com.childsafety.engine.ui.theme.rememberSfImage
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

// ============================================================ sand particles

/** How the sand moves: drifting up through a light beam, flying out of a point, or circling. */
enum class DustMode { BEAM, BURST, ORBIT }

/**
 * Sand on canvas (site `Dust`): [count] grains in preallocated float arrays, positions computed
 * from one clock in the draw phase, so a frame is a redraw with no allocation and no recomposition.
 * It always settles: the grains fade out over the last second of [durationMs] and the clock stops
 * (GEMINI.md §23). Nothing is drawn under reduced motion, battery saver, or while not resumed.
 */
@Composable
fun SandDust(
    modifier: Modifier = Modifier,
    mode: DustMode = DustMode.BEAM,
    count: Int = 60,
    durationMs: Long = 4_200L,
    color: Color = SfPalette.SandLight,
    seed: Int = 7,
    key: Any? = Unit
) {
    val grains = remember(count, seed, mode) { Grains(count, seed, mode) }
    val clock = rememberSettlingClock(durationMs, key)
    Canvas(modifier.fillMaxSize()) {
        val ms = clock.value
        if (ms >= durationMs) return@Canvas
        val t = ms / 1000f
        val total = durationMs / 1000f
        val envelope = (t / 0.6f).coerceIn(0f, 1f) * ((total - t) / 1.1f).coerceIn(0f, 1f)
        if (envelope <= 0f) return@Canvas
        grains.draw(this, t, envelope, color)
    }
}

private class Grains(val n: Int, seed: Int, val mode: DustMode) {
    val x = FloatArray(n)
    val y = FloatArray(n)
    val vx = FloatArray(n)
    val vy = FloatArray(n)
    val r = FloatArray(n)
    val a = FloatArray(n)
    val ph = FloatArray(n)

    init {
        val rnd = kotlin.random.Random(seed)
        fun f(lo: Float, hi: Float) = lo + rnd.nextFloat() * (hi - lo)
        for (i in 0 until n) {
            when (mode) {
                DustMode.BEAM -> {
                    x[i] = 0.30f + Math.pow(rnd.nextDouble(), 0.7).toFloat() * 0.70f
                    y[i] = f(0.05f, 1.0f)
                    vx[i] = f(-0.010f, 0.018f)
                    vy[i] = f(-0.065f, -0.018f)
                }
                DustMode.BURST -> {
                    val ang = f(0f, (2 * PI).toFloat())
                    val speed = f(0.18f, 0.62f)
                    x[i] = cos(ang); y[i] = sin(ang)
                    vx[i] = speed; vy[i] = f(1.6f, 3.2f)
                }
                DustMode.ORBIT -> {
                    x[i] = f(0f, (2 * PI).toFloat())
                    y[i] = f(0.62f, 1.12f)
                    vx[i] = f(0.22f, 0.48f) * (if (rnd.nextFloat() < 0.85f) 1f else 1.6f)
                    vy[i] = f(-1f, 1f)
                }
            }
            r[i] = f(0.6f, 1.9f)
            a[i] = f(0.18f, 0.7f)
            ph[i] = f(0f, (2 * PI).toFloat())
        }
    }

    fun draw(scope: DrawScope, t: Float, envelope: Float, color: Color) = with(scope) {
        val w = size.width
        val h = size.height
        val px = density
        for (i in 0 until n) {
            val twinkle = 0.65f + 0.35f * sin(ph[i] + t * 2.1f)
            var cx: Float
            var cy: Float
            when (mode) {
                DustMode.BEAM -> {
                    cx = (x[i] + vx[i] * t + sin(ph[i] + t * 0.8f) * 0.008f) * w
                    cy = (((y[i] + vy[i] * t) % 1f + 1f) % 1f) * h
                }
                DustMode.BURST -> {
                    val travel = vx[i] * (1f - exp(-t * vy[i]))
                    val radius = minOf(w, h) * 0.5f * travel
                    cx = w / 2 + x[i] * radius
                    cy = h / 2 + y[i] * radius - t * 6f * px
                }
                DustMode.ORBIT -> {
                    val ang = x[i] + vx[i] * t
                    val rx = w * 0.46f * y[i]
                    val ry = h * 0.20f * y[i]
                    cx = w / 2 + cos(ang) * rx
                    cy = h / 2 + sin(ang) * ry + vy[i] * 6f * px
                }
            }
            drawCircle(color, radius = r[i] * px, center = Offset(cx, cy), alpha = (a[i] * twinkle * envelope).coerceIn(0f, 1f))
        }
    }
}

// ============================================================ the logo

/** The shield of the launcher icon and the site's `#sf-logo` (viewBox 200 180 624 704). */
fun shieldPath(size: Size, into: Path = Path()): Path {
    val sx = size.width / 624f
    val sy = size.height / 704f
    fun X(v: Float) = (v - 200f) * sx
    fun Y(v: Float) = (v - 180f) * sy
    into.reset()
    into.moveTo(X(512f), Y(196f))
    into.cubicTo(X(624f), Y(250f), X(716f), Y(268f), X(796f), Y(272f))
    into.lineTo(X(796f), Y(516f))
    into.cubicTo(X(796f), Y(690f), X(676f), Y(800f), X(512f), Y(862f))
    into.cubicTo(X(348f), Y(800f), X(228f), Y(690f), X(228f), Y(516f))
    into.lineTo(X(228f), Y(272f))
    into.cubicTo(X(308f), Y(268f), X(400f), Y(250f), X(512f), Y(196f))
    into.close()
    return into
}

/** The SafeFrame shield, drawn in code (sharp at every size). */
@Composable
fun ShieldMark(modifier: Modifier = Modifier, color: Color = SfPalette.Ink) {
    Canvas(modifier) {
        drawPath(shieldPath(size), color)
    }
}

// ============================================================ arch stage

/**
 * The site's sandstone arch with its warm glow, floor shadow and contact shadow, and [content]
 * standing between its legs (a phone, a mark). Load sequence as on the site: glow, arch rising,
 * then the content; then a single warm sheen sweeps over the stone (AGSL on Android 13+, a
 * gradient band before). About 2.6 s in all, then nothing moves.
 */
@Composable
fun ArchStage(
    width: Dp,
    modifier: Modifier = Modifier,
    warm: Boolean = false,
    contentDelayMs: Int = 700,
    content: @Composable BoxScope.() -> Unit = {}
) {
    val arch by rememberSfImage(SfImages.Img.ARCH)
    val reduce = rememberReduceMotion()
    val clock = remember { Animatable(if (reduce) ARCH_END else 0f) }
    val context = LocalContext.current.applicationContext
    val sheen = rememberSheen(context)
    LaunchedEffect(Unit) {
        if (reduce) return@LaunchedEffect
        val agsl = sheen.usesGpuShader
        // 2.16.1: crash-loop breaker for the GPU shader (see SheenGuard).
        if (agsl) withContext(Dispatchers.IO) { SheenGuard.markTried(context) }
        try {
            clock.animateTo(ARCH_END, tween(ARCH_END.toInt(), easing = LinearEasing))
        } finally {
            if (agsl && clock.value >= SHEEN_DONE) SheenGuard.markOk(context)
        }
    }
    fun phase(delay: Float, dur: Float) = ((clock.value - delay) / dur).coerceIn(0f, 1f)
    val height = width * (1266f / 900f)
    Box(modifier.size(width, height), contentAlignment = Alignment.BottomCenter) {
        // Glow and floor, outside the arch's own box (drawn larger than it, never clipped).
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = EaseSoft.transform(phase(400f, 2200f)) }
                .drawBehind {
                    val glow = if (warm) SfPalette.SandLight.copy(alpha = 0.55f) else SfPalette.SandLight.copy(alpha = 0.26f)
                    drawCircle(
                        Brush.radialGradient(
                            listOf(glow, SfPalette.Terra.copy(alpha = 0.07f), Color.Transparent),
                            center = Offset(size.width / 2, size.height * 0.46f), radius = size.width * 1.25f
                        ),
                        radius = size.width * 1.25f, center = Offset(size.width / 2, size.height * 0.46f)
                    )
                    val floorH = size.height * 0.13f
                    drawOval(
                        Brush.radialGradient(
                            listOf(Color.Black.copy(alpha = if (warm) 0.18f else 0.42f), Color.Black.copy(alpha = if (warm) 0.06f else 0.14f), Color.Transparent),
                            center = Offset(size.width / 2, size.height), radius = size.width * 0.62f
                        ),
                        topLeft = Offset(-size.width * 0.12f, size.height - floorH / 2), size = Size(size.width * 1.24f, floorH)
                    )
                }
        )
        val img = arch
        if (img != null) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val p = phase(250f, 1500f)
                        val e = EaseOutExpo.transform(p)
                        alpha = EaseSoft.transform(p)
                        translationY = (1f - e) * height.toPx() * 0.055f
                        scaleX = 0.97f + 0.03f * e
                        scaleY = scaleX
                        compositingStrategy = CompositingStrategy.Offscreen
                    }
                    .drawWithContent {
                        drawImage(img, dstSize = IntSize(size.width.toInt(), size.height.toInt()), filterQuality = FilterQuality.Medium)
                        val s = phase(1500f, 1100f)
                        if (s > 0f && s < 1f) sheen.draw(this, EaseInOut.transform(s))
                    }
            )
        }
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val p = phase(contentDelayMs.toFloat(), 1400f)
                    val e = EaseOutExpo.transform(p)
                    alpha = EaseSoft.transform(p)
                    translationY = (1f - e) * height.toPx() * 0.12f
                    scaleX = 0.94f + 0.06f * e
                    scaleY = scaleX
                },
            contentAlignment = Alignment.BottomCenter,
            content = content
        )
    }
}

private const val ARCH_END = 2_700f

/** A one-shot warm light band over the stone; AGSL with sand glints on API 33+, a gradient before. */
private interface Sheen {
    /** True for the AGSL one (checked without touching the API 33 class on older phones). */
    val usesGpuShader: Boolean get() = false
    fun draw(scope: DrawScope, progress: Float)
}

/** The sheen has swept past the stone (1.5 s + 1.1 s into the arch's clock). */
private const val SHEEN_DONE = 2_600f

@Composable
private fun rememberSheen(context: Context): Sheen = remember {
    if (Build.VERSION.SDK_INT >= 33 && SheenGuard.allowed(context)) runCatching { AgslSheen() }.getOrNull() ?: GradientSheen() else GradientSheen()
}

/**
 * 2.16.1: the AGSL sheen runs on the phone's GPU driver, where a failure can kill the process
 * natively (no exception to catch). Before the first AGSL sweep a flag is written; it is confirmed
 * once a sweep finished. If the process died in between, every later sweep uses the gradient, so a
 * bad driver costs one crash, never a crash loop. Any storage error means "no AGSL".
 */
private object SheenGuard {
    private const val PREFS = "sf_ui_guard"
    private const val TRIED = "agsl_sheen_tried"
    private const val OK = "agsl_sheen_ok"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun allowed(context: Context): Boolean = runCatching {
        val p = prefs(context)
        p.getBoolean(OK, false) || !p.getBoolean(TRIED, false)
    }.getOrDefault(false)

    fun markTried(context: Context) {
        runCatching { if (!prefs(context).getBoolean(OK, false)) prefs(context).edit().putBoolean(TRIED, true).commit() }
    }

    fun markOk(context: Context) {
        runCatching { prefs(context).edit().putBoolean(OK, true).apply() }
    }
}

private class GradientSheen : Sheen {
    private val band = Brush.horizontalGradient(
        0f to Color.Transparent, 0.5f to Color(0xFFFFEBC8).copy(alpha = 0.42f), 1f to Color.Transparent,
        startX = 0f, endX = 400f
    )

    override fun draw(scope: DrawScope, progress: Float) = with(scope) {
        val bandW = 400f
        val x = -bandW + (size.width + bandW * 2) * progress
        translate(left = x) {
            drawRect(band, topLeft = Offset(0f, 0f), size = Size(bandW, size.height), blendMode = BlendMode.SrcAtop)
        }
    }
}

@RequiresApi(33)
private class AgslSheen : Sheen {
    override val usesGpuShader: Boolean get() = true
    private val shader = RuntimeShader(SHEEN_AGSL)
    private val brush = ShaderBrush(shader)
    private val fallback = GradientSheen()
    /** 2.16.1: an error while drawing switches this sheen to the gradient for good. */
    private var failed = false

    override fun draw(scope: DrawScope, progress: Float) {
        if (failed || scope.size.width < 1f || scope.size.height < 1f) return fallback.draw(scope, progress)
        try {
            shader.setFloatUniform("size", scope.size.width, scope.size.height)
            shader.setFloatUniform("progress", progress)
            scope.drawRect(brush, blendMode = BlendMode.SrcAtop)
        } catch (e: RuntimeException) {
            failed = true
            fallback.draw(scope, progress)
        }
    }
}

/** Light band along a diagonal, plus a hash-noise glint so the sand sparkles where it passes. */
private const val SHEEN_AGSL = """
uniform float2 size;
uniform float progress;
float hash(float2 p) { return fract(sin(dot(p, float2(12.9898, 78.233))) * 43758.5453); }
half4 main(float2 p) {
    float x = (p.x + p.y * 0.35) / (size.x + size.y * 0.35);
    float c = progress * 1.4 - 0.2;
    float band = smoothstep(c - 0.16, c, x) * (1.0 - smoothstep(c, c + 0.16, x));
    float glint = step(0.985, hash(floor(p / 2.0))) * band;
    float a = band * 0.34 + glint * 0.55;
    return half4(1.0, 0.93, 0.80, 1.0) * a;
}
"""

// ============================================================ phone

/**
 * A handset as the site draws it (`.phone`): brushed-metal frame with side buttons, an even black
 * bezel, a dynamic island and a faint glass reflection. Everything is in fractions of [width].
 */
@Composable
fun PhoneMock(
    width: Dp,
    modifier: Modifier = Modifier,
    screen: Color = Color(0xFFF6F3EA),
    content: @Composable BoxScope.() -> Unit
) {
    val em = width / 13.6f
    val height = em * 28f
    Box(
        modifier
            .size(width, height)
            .drawWithCache {
                val e = size.width / 13.6f
                val frame = Brush.horizontalGradient(
                    0f to Color(0xFF4F514C), 0.035f to Color(0xFFCFCCC2), 0.09f to Color(0xFF8D8B83), 0.22f to Color(0xFF3A3C38),
                    0.5f to Color(0xFF2B2D2A), 0.78f to Color(0xFF3A3C38), 0.91f to Color(0xFF8D8B83), 0.965f to Color(0xFFCFCCC2), 1f to Color(0xFF4F514C)
                )
                val sheen = Brush.verticalGradient(0f to Color.White.copy(alpha = 0.18f), 0.12f to Color.Transparent, 0.88f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.25f))
                val button = Brush.horizontalGradient(listOf(Color(0xFF3F413C), Color(0xFFB9B6AC), Color(0xFF6C6B64)))
                onDrawBehind {
                    // Shadow on the ground and around.
                    drawOval(
                        Brush.radialGradient(listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent), center = Offset(size.width / 2, size.height), radius = size.width * 0.7f),
                        topLeft = Offset(-size.width * 0.1f, size.height - e * 1.4f), size = Size(size.width * 1.2f, e * 2.8f)
                    )
                    // Side buttons.
                    drawRoundRect(button, Offset(-e * 0.12f, e * 5f), Size(e * 0.15f, e * 1.3f), CornerRadius(e * 0.08f))
                    drawRoundRect(button, Offset(-e * 0.12f, e * 7.1f), Size(e * 0.15f, e * 1.3f), CornerRadius(e * 0.08f))
                    drawRoundRect(button, Offset(-e * 0.12f, e * 9.6f), Size(e * 0.15f, e * 1.3f), CornerRadius(e * 0.08f))
                    drawRoundRect(button, Offset(size.width - e * 0.03f, e * 7.6f), Size(e * 0.15f, e * 3.2f), CornerRadius(e * 0.08f))
                    val r = CornerRadius(e * 2.6f)
                    drawRoundRect(frame, cornerRadius = r)
                    drawRoundRect(sheen, cornerRadius = r)
                    drawRoundRect(Color.Black.copy(alpha = 0.65f), cornerRadius = r, style = Stroke(e * 0.03f))
                    // Bezel.
                    val b = e * 0.21f
                    drawRoundRect(Color(0xFF050605), Offset(b, b), Size(size.width - 2 * b, size.height - 2 * b), CornerRadius(e * 2.4f))
                }
            }
    ) {
        val inset = em * 0.57f
        Box(
            Modifier
                .fillMaxSize()
                .padding(inset)
                .graphicsLayer {
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(em * 2.04f)
                    clip = true
                }
                .drawBehind { drawRect(screen) }
                .drawWithContent {
                    drawContent()
                    val e = size.width / 12.46f
                    // Dynamic island.
                    drawRoundRect(Color(0xFF050605), Offset(size.width / 2 - e * 2.3f, e * 0.48f), Size(e * 4.6f, e * 1.38f), CornerRadius(e * 0.77f))
                    // Glass reflection.
                    drawRect(
                        Brush.linearGradient(
                            0f to Color.White.copy(alpha = 0.14f), 0.26f to Color.White.copy(alpha = 0.04f), 0.27f to Color.Transparent,
                            0.7f to Color.Transparent, 1f to Color.White.copy(alpha = 0.04f),
                            start = Offset.Zero, end = Offset(size.width, size.height * 0.62f)
                        )
                    )
                    // Home indicator.
                    drawRoundRect(Color(0xD1141815), Offset(size.width / 2 - e * 2.4f, size.height - e * 0.6f), Size(e * 4.8f, e * 0.2f), CornerRadius(e))
                },
            content = content
        )
    }
}

// ============================================================ headline reveal

/** A clip that leaves room above the line box for accents (Ő, Ű) and a little below for descenders. */
private object LineClip : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rectangle(Rect(-size.width * 0.05f, -size.height * 0.3f, size.width * 1.05f, size.height * 1.02f))
}

/**
 * The site's headline reveal: each word rises out of its own line box (1.1 s, the site's
 * ease-out, 80 ms apart). TalkBack reads the whole [text] once, as a heading. Reduced motion:
 * plain text.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RevealHeadline(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    textAlign: TextAlign = TextAlign.Start,
    delayMs: Int = 80,
    staggerMs: Int = 80,
    isHeading: Boolean = true,
    /** 4.0.0: false shows the plain final text at once (sub-pages skip the word-by-word reveal). */
    animate: Boolean = true
) {
    val reduce = rememberReduceMotion()
    if (reduce || !animate) {
        Text(text, style = style, color = color, textAlign = textAlign, modifier = modifier.clearAndSetSemantics {
            contentDescription = text
            if (isHeading) heading()
        })
        return
    }
    val words = remember(text) { text.split(' ').filter { it.isNotEmpty() } }
    val clock = remember(text) { Animatable(0f) }
    val end = delayMs + staggerMs * words.size + 1150f
    LaunchedEffect(text) { clock.animateTo(end, tween(end.toInt(), easing = LinearEasing)) }
    FlowRow(
        modifier.clearAndSetSemantics {
            contentDescription = text
            if (isHeading) heading()
        },
        horizontalArrangement = when (textAlign) {
            TextAlign.Center -> Arrangement.spacedBy(style.fontSize.value.times(0.26f).dp, Alignment.CenterHorizontally)
            TextAlign.End, TextAlign.Right -> Arrangement.spacedBy(style.fontSize.value.times(0.26f).dp, Alignment.End)
            else -> Arrangement.spacedBy(style.fontSize.value.times(0.26f).dp)
        }
    ) {
        words.forEachIndexed { i, word ->
            Box(Modifier.graphicsLayer { shape = LineClip; clip = true }) {
                Text(
                    word, style = style, color = color, maxLines = 1, softWrap = false,
                    modifier = Modifier.graphicsLayer {
                        val p = ((clock.value - delayMs - i * staggerMs) / 1100f).coerceIn(0f, 1f)
                        translationY = (1f - EaseOutExpo.transform(p)) * size.height * 1.08f
                    }
                )
            }
        }
    }
}

// ============================================================ wordmark

/**
 * The giant condensed wordmark (site footer): Anton letters with a green-to-sage gradient on sand
 * or a sand gradient on the dark page. [progress] 0..1 assembles it letter by letter (driven by the
 * scroll position or a one-shot clock by the caller); 1 is the final frame.
 */
@Composable
fun Wordmark(
    progress: () -> Float,
    modifier: Modifier = Modifier,
    onLight: Boolean = false,
    text: String = "SAFEFRAME"
) {
    val brush = if (onLight) Brush.horizontalGradient(listOf(Color(0xFF1F2A22), Color(0xFF2E3A2F), Color(0xFF5A6D4D), Color(0xFF8B9C79)))
    else Brush.horizontalGradient(listOf(Color(0xFF6B7F5B), Color(0xFFD9C9B2), Color(0xFFE9D3AA), Color(0xFFC96F4F)))
    androidx.compose.foundation.layout.BoxWithConstraints(modifier) {
        val n = text.length
        // Anton's caps are about 0.48 em wide: fill the width.
        val fontSize = (maxWidth.value / (n * 0.5f)).coerceAtMost(140f)
        Row(Modifier.clearAndSetSemantics { contentDescription = text }) {
            text.forEachIndexed { i, ch ->
                Box(Modifier.graphicsLayer { shape = LineClip; clip = true }) {
                    Text(
                        ch.toString(),
                        style = com.childsafety.engine.ui.theme.Sf.numeral.copy(
                            fontSize = androidx.compose.ui.unit.TextUnit(fontSize, androidx.compose.ui.unit.TextUnitType.Sp),
                            lineHeight = androidx.compose.ui.unit.TextUnit(fontSize * 1.08f, androidx.compose.ui.unit.TextUnitType.Sp),
                            brush = brush
                        ),
                        modifier = Modifier.graphicsLayer {
                            val lp = ((progress() - i * 0.06f) / 0.46f).coerceIn(0f, 1f)
                            translationY = (1f - EaseOutExpo.transform(lp)) * size.height * 0.75f
                            alpha = EaseSoft.transform(lp)
                        }
                    )
                }
            }
        }
    }
}

/**
 * The site's footer finale: the giant wordmark assembles letter by letter as it scrolls into view
 * (scroll-driven only: it moves exactly as far as the finger does, and stands still otherwise).
 * Reduced motion: the finished word.
 */
@Composable
fun ScrollWordmark(modifier: Modifier = Modifier) {
    val reduce = rememberReduceMotion()
    val progress = remember { androidx.compose.runtime.mutableFloatStateOf(if (reduce) 1f else 0f) }
    val screenH = with(androidx.compose.ui.platform.LocalDensity.current) {
        androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp.toPx()
    }
    Wordmark(
        progress = { progress.floatValue },
        modifier = modifier.onGloballyPositioned { c ->
            if (reduce) return@onGloballyPositioned
            val top = c.positionInWindow().y
            // 0 when the word's top reaches the bottom of the screen, 1 once it is a third up.
            progress.floatValue = ((screenH - top) / (screenH * 0.36f)).coerceIn(0f, 1f)
        }
    )
}
// ============================================================ success

/**
 * A success moment (paired, PIN saved, setup done, time approved): a sage disc whose ring draws
 * itself, a check that writes in, and a burst of sand. One shot, ~1.6 s, then still.
 */
@Composable
fun SuccessMark(size: Dp, modifier: Modifier = Modifier, color: Color = SfPalette.SageLight, onDark: Boolean = true) {
    val reduce = rememberReduceMotion()
    val t = remember { Animatable(if (reduce) 1f else 0f) }
    LaunchedEffect(Unit) { if (!reduce) t.animateTo(1f, tween(1300, easing = LinearEasing)) }
    val tick = remember { Path() }
    val tickSeg = remember { Path() }
    val measure = remember { PathMeasure() }
    Box(modifier.size(size * 1.8f), contentAlignment = Alignment.Center) {
        SandDust(Modifier.fillMaxSize(), mode = DustMode.BURST, count = 46, durationMs = 2_600L, color = if (onDark) SfPalette.SandLight else SfPalette.Sage)
        Canvas(Modifier.size(size)) {
            val p = t.value
            val d = this.size.minDimension
            val c = center
            val disc = EaseOutExpo.transform((p / 0.45f).coerceIn(0f, 1f))
            drawCircle(color.copy(alpha = 0.16f * disc), radius = d / 2 * (0.6f + 0.4f * disc), center = c)
            val sweep = EaseInOut.transform((p / 0.55f).coerceIn(0f, 1f))
            drawArc(
                color, startAngle = -90f, sweepAngle = 360f * sweep, useCenter = false,
                topLeft = Offset(c.x - d * 0.46f, c.y - d * 0.46f), size = Size(d * 0.92f, d * 0.92f),
                style = Stroke(width = d * 0.045f, cap = StrokeCap.Round)
            )
            tick.reset()
            tick.moveTo(c.x - d * 0.19f, c.y + d * 0.01f)
            tick.lineTo(c.x - d * 0.05f, c.y + d * 0.15f)
            tick.lineTo(c.x + d * 0.22f, c.y - d * 0.14f)
            measure.setPath(tick, false)
            val w = EaseOutExpo.transform(((p - 0.45f) / 0.45f).coerceIn(0f, 1f))
            if (w > 0f) {
                tickSeg.reset()
                measure.getSegment(0f, measure.length * w, tickSeg, true)
                drawPath(tickSeg, color, style = Stroke(width = d * 0.075f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

// ============================================================ count-up

/** A number that counts up to [target] once (1.1 s, ease-out), then follows changes. */
@Composable
fun rememberCountUp(target: Int, durationMs: Int = 1100): Int {
    val reduce = rememberReduceMotion()
    val anim = remember { Animatable(if (reduce) target.toFloat() else 0f) }
    LaunchedEffect(target, reduce) {
        if (reduce) anim.snapTo(target.toFloat()) else anim.animateTo(target.toFloat(), tween(durationMs, easing = EaseOutExpo))
    }
    return anim.value.toInt()
}

// ============================================================ waiting

/**
 * Waiting (pairing, the relay): three sand dots that breathe for [activeMs], then rest as a still
 * row. Unlike an indeterminate spinner it never runs for the whole wait (GEMINI.md §23).
 */
@Composable
fun SettlingDots(modifier: Modifier = Modifier, color: Color = SfPalette.Sand, activeMs: Long = 6_000L) {
    val clock = rememberSettlingClock(activeMs)
    Canvas(modifier.width(56.dp).size(width = 56.dp, height = 14.dp)) {
        val t = clock.value / 1000f
        val settled = clock.value >= activeMs
        for (i in 0 until 3) {
            val wave = if (settled) 0.55f else 0.35f + 0.65f * ((sin(t * 4.2f - i * 0.9f) + 1f) / 2f)
            drawCircle(color, radius = size.height * 0.28f * (0.8f + 0.25f * wave), center = Offset(size.width * (0.2f + 0.3f * i), size.height / 2), alpha = wave)
        }
    }
}
