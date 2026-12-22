package com.childsafety.engine.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.R
import com.childsafety.engine.ui.rememberHaptics
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfPalette
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.draw.drawBehind
import androidx.compose.runtime.getValue
import kotlin.math.PI
import kotlin.math.sin

const val PIN_LENGTH = 4

/** One wrong-PIN shake: two decaying swings of up to 10 dp, ending at rest. */
private const val SHAKE_MS = 300
private const val SHAKE_DP = 10f

/**
 * Calm numeric keypad: title, dots, optional message, 3x4 keys (64dp circles).
 * The caller owns the entered digits so it can verify or confirm.
 * [errorCount] counts rejected attempts: each increase shakes the dots and the message once.
 */
@Composable
fun PinPad(
    title: String?,
    entered: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    message: String? = null,
    messageIsError: Boolean = false,
    enabled: Boolean = true,
    errorCount: Int = 0
) {
    val haptics = rememberHaptics()
    // A wrong or mismatched PIN is felt as well as read.
    LaunchedEffect(message, messageIsError) { if (message != null && messageIsError) haptics.reject() }
    // ... and seen: a short horizontal shake. Keyed on the counter, not the message, so a second
    // identical "wrong PIN" shakes again and the lockout countdown does not. The count the pad
    // starts with is taken as already shown, so opening or restoring the screen stays still.
    val reduceMotion = rememberReduceMotion()
    val shake = remember { Animatable(1f) }
    val shownErrors = remember { mutableIntStateOf(errorCount) }
    LaunchedEffect(errorCount) {
        if (errorCount == shownErrors.intValue) return@LaunchedEffect
        shownErrors.intValue = errorCount
        if (reduceMotion) return@LaunchedEffect
        shake.snapTo(0f)
        shake.animateTo(1f, tween(SHAKE_MS, easing = LinearEasing))
    }
    val shakeModifier = Modifier.graphicsLayer {
        val p = shake.value
        translationX = (SHAKE_DP * sin(p * 4f * PI.toFloat()) * (1f - p)).dp.toPx()
    }
    Column(
        modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Null when the page's own headline already says what to type.
        if (title != null) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Sf.colors.ink, textAlign = TextAlign.Center)
            Spacer(Modifier.height(20.dp))
        }
        val dotsLabel = stringResource(R.string.pin_dots_a11y, entered.length, PIN_LENGTH)
        Row(
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            modifier = shakeModifier.semantics { contentDescription = dotsLabel }
        ) {
            // 2.16: a dot fills with a little spring pop in the terracotta accent.
            repeat(PIN_LENGTH) { i ->
                val filled = i < entered.length
                val f by animateFloatAsState(
                    if (filled) 1f else 0f,
                    if (reduceMotion) tween(0) else spring(dampingRatio = 0.45f, stiffness = 700f),
                    label = "pinDot"
                )
                Box(
                    Modifier
                        .size(16.dp)
                        .graphicsLayer { val s = 1f + 0.18f * f * (1f - f) * 4f; scaleX = s; scaleY = s }
                        .clip(CircleShape)
                        .background(Sf.colors.surface)
                        .border(1.5.dp, Sf.colors.ink.copy(alpha = 0.35f), CircleShape)
                        .drawBehind { drawCircle(SfPalette.Terra, radius = size.minDimension / 2 * f.coerceIn(0f, 1f)) }
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        Text(
            message ?: " ",
            style = MaterialTheme.typography.bodySmall,
            color = if (messageIsError) Sf.colors.serious else Sf.colors.secondary,
            textAlign = TextAlign.Center,
            modifier = shakeModifier
                .padding(horizontal = 24.dp)
                .semantics { liveRegion = LiveRegionMode.Polite }
        )
        Spacer(Modifier.height(18.dp))
        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "", "0", "<")
        val deleteLabel = stringResource(R.string.pin_delete)
        keys.chunked(3).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp), modifier = Modifier.padding(vertical = 7.dp)) {
                row.forEach { key ->
                    when (key) {
                        "" -> Spacer(Modifier.size(72.dp))
                        "<" -> Box(
                            Modifier
                                .size(72.dp)
                                .clip(CircleShape)
                                .clickable(enabled = enabled && entered.isNotEmpty(), role = Role.Button) {
                                    haptics.tick()
                                    onChange(entered.dropLast(1))
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.AutoMirrored.Outlined.Backspace, contentDescription = deleteLabel, tint = Sf.colors.ink)
                        }
                        else -> {
                            // 2.16: hairline keys that sink on a spring when pressed.
                            val interaction = remember { MutableInteractionSource() }
                            Box(
                                Modifier
                                    .size(72.dp)
                                    .pressScale(interaction, 0.9f)
                                    .clip(CircleShape)
                                    .background(Sf.colors.raised)
                                    .border(1.dp, SfPalette.Hairline, CircleShape)
                                    .clickable(interaction, androidx.compose.material.ripple.rememberRipple(), enabled = enabled && entered.length < PIN_LENGTH, role = Role.Button) {
                                        haptics.tick()
                                        onChange(entered + key)
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(key, style = MaterialTheme.typography.headlineSmall.copy(fontSize = 28.sp, lineHeight = 32.sp), color = Sf.colors.ink)
                            }
                        }
                    }
                }
            }
        }
    }
}
