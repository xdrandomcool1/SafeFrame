package com.childsafety.engine.ui.components

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

/*
 * Motion (2.16). The owner asked for a lot of it, so the app now moves: screens rise in, headlines
 * reveal word by word, the tab pill springs, rings sweep, figures count up, the mask preview sweeps,
 * sand drifts on the hero moments. One rule keeps that compatible with the screen protection
 * (GEMINI.md §3, §23): NOTHING LOOPS. Every animation either ends within a few seconds, or follows
 * a finger or the scroll position. On a still screen the app's own window stops producing frames.
 *
 * Every animation also checks [rememberReduceMotion]: the system "Remove animations" setting or
 * battery saver turns them into a short fade or the final state; content is always fully visible.
 */

/** Site easing `--ease-out`: cubic-bezier(0.16, 1, 0.3, 1). */
val EaseOutExpo = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
/** Site easing `--ease`: cubic-bezier(0.2, 0.7, 0.2, 1). */
val EaseSoft = CubicBezierEasing(0.2f, 0.7f, 0.2f, 1f)
/** The plate's sweep: cubic-bezier(0.65, 0, 0.35, 1). */
val EaseInOut = CubicBezierEasing(0.65f, 0f, 0.35f, 1f)

/**
 * Battery saver, process-wide. 2.16.1: one receiver on the application context, registered once,
 * instead of one per composable (2.16.0 registered and unregistered a receiver for every button,
 * tile and key on screen: a binder call each, on the main thread).
 */
private object PowerSaveWatcher {
    val state = MutableStateFlow(false)
    @Volatile private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            state.value = read(c)
        }
    }

    private fun read(c: Context): Boolean =
        runCatching { c.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true }.getOrDefault(false)

    fun ensure(context: Context) {
        if (registered) return
        synchronized(this) {
            if (registered) return
            val app = context.applicationContext ?: context
            state.value = read(app)
            runCatching {
                androidx.core.content.ContextCompat.registerReceiver(
                    app, receiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
                )
            }
            registered = true
        }
    }
}

/**
 * True when motion must stay out: system "Remove animations" (animator scale 0) or battery saver.
 * Follows battery saver while the app runs.
 */
@Composable
fun rememberReduceMotion(): Boolean {
    val context = LocalContext.current
    val noAnimations = remember {
        runCatching { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)
    }
    PowerSaveWatcher.ensure(context) // a volatile check after the first call
    val saver by PowerSaveWatcher.state.collectAsState()
    return noAnimations || saver
}

/** Whether the screen is in front (RESUMED). Ambient effects run only then. */
@Composable
fun rememberResumed(): State<Boolean> {
    val owner = LocalLifecycleOwner.current
    val resumed = remember { mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, _ -> resumed.value = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    return resumed
}

/**
 * A wall-clock "now" that re-reads every [intervalMs] while the screen is RESUMED and stops when
 * it leaves (4.0.8: the "most" labels and the expired requests on "Ma" stayed stale until some
 * other state change happened to recompose the page). Gated on [rememberResumed], so the ticker
 * never runs in the background — the same "nothing loops" rule as every ambient effect here.
 * Reading the returned state in composition recomposes once per tick, not per frame.
 */
@Composable
fun rememberNowTick(intervalMs: Long = 60_000L): State<Long> {
    val resumed by rememberResumed()
    val now = remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(resumed, intervalMs) {
        if (!resumed) return@LaunchedEffect
        now.longValue = System.currentTimeMillis()
        while (true) {
            delay(intervalMs)
            now.longValue = System.currentTimeMillis()
        }
    }
    return now
}

/**
 * A clock for ambient effects (sand, light): milliseconds since start, advancing only while the
 * screen is resumed and motion is allowed, and stopping for good at [durationMs]. Read it in a
 * draw or graphicsLayer lambda, never in composition, so a frame costs a redraw, not a recomposition.
 * Returns [durationMs] at once under reduced motion. [key] restarts it (a replay on tap).
 */
@Composable
fun rememberSettlingClock(durationMs: Long, key: Any? = Unit): State<Float> {
    val reduce = rememberReduceMotion()
    val resumed by rememberResumed()
    val time = remember(key) { mutableFloatStateOf(if (reduce) durationMs.toFloat() else 0f) }
    LaunchedEffect(key, reduce, resumed) {
        if (reduce) { time.floatValue = durationMs.toFloat(); return@LaunchedEffect }
        if (!resumed) return@LaunchedEffect
        var last = -1L
        while (time.floatValue < durationMs) {
            withFrameNanos { now ->
                if (last >= 0) time.floatValue = (time.floatValue + (now - last) / 1_000_000f).coerceAtMost(durationMs.toFloat())
                last = now
            }
        }
    }
    return time
}

// --- staggered entrance ---

/**
 * One per screen: a single animated value from 0 to [END]; every [entrance] modifier on the screen
 * reads it in its graphicsLayer with its own delay. One coroutine per screen, no recomposition.
 */
class EntranceClock internal constructor(val animatable: Animatable<Float, AnimationVector1D>?, private val active: Boolean) {
    private var next = 0
    internal fun nextIndex(): Int = if (active) next++ else 0
    internal val running: Boolean get() = active

    companion object {
        /** Long enough for the last staggered item plus a hero's extra delay (≤ 1.4 s). */
        const val END = 3_600f
        /** Delay between two items, and how long one item takes. */
        const val STEP_MS = 55f
        const val ITEM_MS = 760f
        const val MAX_STAGGER = 12
        val Still = EntranceClock(null, false)
    }
}

val LocalEntrance = staticCompositionLocalOf { EntranceClock.Still }

/** Starts the screen's entrance clock (once per screen instance). Under reduced motion: none. */
@Composable
fun rememberEntranceClock(key: Any? = Unit): EntranceClock {
    val reduce = rememberReduceMotion()
    val clock = remember(key, reduce) {
        if (reduce) EntranceClock.Still else EntranceClock(Animatable(0f), true)
    }
    LaunchedEffect(clock) {
        clock.animatable?.animateTo(EntranceClock.END, tween(EntranceClock.END.toInt(), easing = LinearEasing))
    }
    return clock
}

/**
 * Rise-in for one block of a screen: from 22 dp lower and transparent to its place, on the site's
 * ease-out, [EntranceClock.STEP_MS] after the block before it. Draw-phase only.
 */
@Composable
fun Modifier.entrance(extraDelayMs: Float = 0f, distance: Float = 22f): Modifier {
    val clock = LocalEntrance.current
    if (!clock.running) return this
    val index = remember(clock) { clock.nextIndex() }
    val anim = clock.animatable ?: return this
    val delay = index.coerceAtMost(EntranceClock.MAX_STAGGER) * EntranceClock.STEP_MS + extraDelayMs
    return this.graphicsLayer {
        val p = ((anim.value - delay) / EntranceClock.ITEM_MS).coerceIn(0f, 1f)
        val e = EaseOutExpo.transform(p)
        alpha = EaseSoft.transform(p)
        translationY = (1f - e) * distance.dp.toPx()
        // 3.7.4: the block also grows the last 2.5 % into place from its top edge, so the page
        // assembles itself instead of merely fading in (the iOS parent app's reveal).
        val sc = 0.975f + 0.025f * e
        scaleX = sc
        scaleY = sc
        transformOrigin = TransformOrigin(0.5f, 0f)
    }
}

/**
 * 3.7.4: a single band of light that glides across the element once, [delayMs] after it first
 * appears (the hero day card). Never repeats; nothing under reduced motion. Draw-phase only: the
 * band brush is built once per size, each frame only translates it.
 */
@Composable
fun Modifier.sheenOnce(delayMs: Int = 1200, strength: Float = 0.35f, tint: Color = Color.White): Modifier {
    val reduce = rememberReduceMotion()
    if (reduce) return this
    val x = remember { Animatable(0f) }
    LaunchedEffect(Unit) { x.animateTo(1f, tween(1100, delayMillis = delayMs, easing = EaseInOut)) }
    return this.drawWithCache {
        val band = kotlin.math.max(size.width * 0.35f, 60.dp.toPx())
        val brush = Brush.horizontalGradient(
            listOf(Color.Transparent, tint.copy(alpha = strength), Color.Transparent),
            startX = 0f, endX = band
        )
        val travel = size.width + band * 2
        onDrawWithContent {
            drawContent()
            val v = x.value
            if (v <= 0f || v >= 1f) return@onDrawWithContent
            translate(left = -band + travel * v - band * 0.5f) {
                rotate(18f, pivot = Offset(band / 2, size.height / 2)) {
                    drawRect(brush, topLeft = Offset(0f, -size.height * 0.5f), size = Size(band, size.height * 2f))
                }
            }
        }
    }
}

// --- press feedback ---

/** Press: scale to [pressed] on a soft spring, back on release (buttons, tiles, keys). */
@Composable
fun Modifier.pressScale(interaction: MutableInteractionSource, pressed: Float = 0.96f): Modifier {
    val reduce = rememberReduceMotion()
    if (reduce) return this
    val isPressed by interaction.collectIsPressedAsState()
    val s by animateFloatAsState(
        if (isPressed) pressed else 1f,
        spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow),
        label = "press"
    )
    return this.graphicsLayer { scaleX = s; scaleY = s }
}

/** The icon-morph spring of amicro.dev/buttons (stiffness 600, damping 28, mass 1) in Compose terms. */
private const val MORPH_DAMPING = 0.57f
private const val MORPH_STIFFNESS = 600f

/**
 * Swap for [androidx.compose.animation.AnimatedContent]: the new icon grows in from half size as
 * the old one shrinks away, on the morph spring (~0.3 s). Reduced motion: a short cross-fade only.
 */
fun morphTransform(reduceMotion: Boolean): ContentTransform =
    if (reduceMotion) {
        ContentTransform(fadeIn(tween(150)), fadeOut(tween(150)), sizeTransform = null)
    } else {
        ContentTransform(
            targetContentEnter = scaleIn(spring(dampingRatio = MORPH_DAMPING, stiffness = MORPH_STIFFNESS), initialScale = 0.5f) +
                fadeIn(spring(stiffness = MORPH_STIFFNESS)),
            initialContentExit = scaleOut(spring(dampingRatio = MORPH_DAMPING, stiffness = MORPH_STIFFNESS), targetScale = 0.5f) +
                fadeOut(spring(stiffness = MORPH_STIFFNESS)),
            sizeTransform = null
        )
    }

// --- sub-pages and state changes (2.19.0) ---

/**
 * Opening a sub-page (forward) or going back: the new page comes in a little from the side it
 * belongs to and fades up while the old one sinks back and fades (≈ 0.4 s, the tab swap's
 * easing). Reduced motion: a 150 ms cross-fade. For [androidx.compose.animation.AnimatedContent].
 */
fun subPageTransform(reduceMotion: Boolean, forward: Boolean): ContentTransform =
    if (reduceMotion) {
        ContentTransform(fadeIn(tween(150)), fadeOut(tween(150)), sizeTransform = null)
    } else {
        val dir = if (forward) 1 else -1
        ContentTransform(
            targetContentEnter = fadeIn(tween(300, delayMillis = 60, easing = EaseOutExpo)) +
                slideInHorizontally(tween(420, delayMillis = 60, easing = EaseOutExpo)) { dir * it / 9 },
            initialContentExit = fadeOut(tween(140)) +
                scaleOut(tween(220, easing = EaseSoft), targetScale = 0.97f) +
                slideOutHorizontally(tween(220, easing = EaseSoft)) { -dir * it / 28 },
            sizeTransform = null
        )
    }

/**
 * A card that comes and goes with the data (a time request, the offline row): it unfolds and
 * fades in, then folds away (≈ 0.4 s). Reduced motion: a 150 ms fade, no size change.
 */
fun cardEnter(reduceMotion: Boolean): EnterTransition =
    if (reduceMotion) fadeIn(tween(150))
    else expandVertically(tween(420, easing = EaseOutExpo), expandFrom = Alignment.Top) + fadeIn(tween(320, delayMillis = 80, easing = EaseSoft))

fun cardExit(reduceMotion: Boolean): ExitTransition =
    if (reduceMotion) fadeOut(tween(150))
    else fadeOut(tween(160)) + shrinkVertically(tween(320, delayMillis = 60, easing = EaseInOut), shrinkTowards = Alignment.Top)

/**
 * A status that changes in place (protection on / stopped / running): the old one fades out as the
 * new one fades up from a little lower, and the height follows on the soft ease (≈ 0.45 s).
 * Reduced motion: a 150 ms cross-fade, the height jumps.
 */
fun statusSwapTransform(reduceMotion: Boolean): ContentTransform =
    if (reduceMotion) {
        ContentTransform(fadeIn(tween(150)), fadeOut(tween(150)), sizeTransform = null)
    } else {
        ContentTransform(
            targetContentEnter = fadeIn(tween(320, delayMillis = 90, easing = EaseSoft)) +
                slideInVertically(tween(420, delayMillis = 90, easing = EaseOutExpo)) { it / 10 },
            initialContentExit = fadeOut(tween(120)),
            sizeTransform = SizeTransform(clip = false) { _, _ -> tween(420, easing = EaseOutExpo) }
        )
    }
