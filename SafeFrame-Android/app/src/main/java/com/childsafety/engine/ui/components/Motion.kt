package com.childsafety.engine.ui.components

import android.provider.Settings
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/*
 * Feedback motion: short, one-shot answers to a tap or a state change (an icon that
 * swaps, a wrong PIN, a copy). Nothing here loops or idles: on-screen motion wakes the screen
 * protection's change detector (GEMINI.md §3), so every animation ends and the screen is still.
 */

/** System "Remove animations": no sliding, turning or bouncing. */
@Composable
fun rememberReduceMotion(): Boolean {
    val context = LocalContext.current
    return remember {
        runCatching { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)
    }
}

/** The icon-morph spring of amicro.dev/buttons (stiffness 600, damping 28, mass 1) in Compose terms. */
private const val MORPH_DAMPING = 0.57f
private const val MORPH_STIFFNESS = 600f

/**
 * Swap for [androidx.compose.animation.AnimatedContent]: the new icon grows in from half size as
 * the old one shrinks away, on the morph spring (~0.3 s). The fade uses the same stiffness without
 * the bounce, so the alpha never overshoots. No size animation: the slot keeps its place.
 * Reduced motion: a short cross-fade only.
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
