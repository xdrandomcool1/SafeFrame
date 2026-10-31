package com.childsafety.engine.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.metrics.EngineMetricsSnapshot
import com.childsafety.engine.ui.theme.DecorClock
import com.childsafety.engine.ui.theme.GlassPill
import com.childsafety.engine.ui.theme.HudLabel
import com.childsafety.engine.ui.theme.LabStat
import com.childsafety.engine.ui.theme.MagneticToggle
import com.childsafety.engine.ui.theme.PulseDot
import com.childsafety.engine.ui.theme.SafeFrameBrushes
import com.childsafety.engine.ui.theme.SafeFrameColors
import com.childsafety.engine.ui.theme.SafeFrameTypography
import com.childsafety.engine.ui.theme.SlideButton
import com.childsafety.engine.ui.theme.labReveal
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Home status hero: HUD corners, pseudo-3D ring system with the magnetic start/stop orb,
 * "Safe*Frame*" title, status copy, live stats and the primary slide action.
 */
@Composable
fun ProtectionHero(
    isServiceRunning: Boolean,
    metricsFlow: StateFlow<EngineMetricsSnapshot>,
    clock: DecorClock,
    onToggleClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(Modifier.fillMaxWidth().labReveal(0), horizontalArrangement = Arrangement.SpaceBetween) {
            HudLabel(if (isServiceRunning) "SYS // ONLINE" else "SYS // STANDBY", clock, caret = true)
            ModelHud(metricsFlow, clock)
        }

        Box(
            modifier = Modifier
                .widthIn(max = 360.dp)
                .fillMaxWidth()
                .aspectRatio(1f)
                .labReveal(1),
            contentAlignment = Alignment.Center
        ) {
            HeroRings(clock = clock, active = isServiceRunning, modifier = Modifier.matchParentSize())
            MagneticToggle(
                running = isServiceRunning,
                label = if (isServiceRunning) "Aktív" else "Indítás",
                onClick = onToggleClick,
                clock = clock,
                accessibilityLabel = if (isServiceRunning) "Védelem leállítása (Szülői PIN)" else "Védelem bekapcsolása"
            )
        }

        GlassPill(Modifier.labReveal(2)) {
            PulseDot(clock, active = isServiceRunning, modifier = Modifier.padding(start = 0.dp))
            Text(
                (if (isServiceRunning) "Védve • On-Device AI" else "Védelem készenlétben").uppercase(),
                style = SafeFrameTypography.Micro.copy(color = SafeFrameColors.White)
            )
        }

        HeroWordmark(Modifier.labReveal(3))

        Column(
            Modifier.labReveal(4),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = if (isServiceRunning) "A kijelző aktívan védett" else "A védelem kikapcsolva",
                style = SafeFrameTypography.TitleM,
                textAlign = TextAlign.Center
            )
            Text(
                text = if (isServiceRunning)
                    "Minden vizuális tartalom valós időben, közvetlenül az eszközön kerül ellenőrzésre. Semmilyen képi adat nem hagyja el a telefont."
                else
                    "A védelem szünetel. A telefon jelenleg nincs védve a veszélyes, felnőtt vagy erőszakos képektől.",
                style = SafeFrameTypography.Body,
                textAlign = TextAlign.Center
            )
        }

        HeroStats(metricsFlow, Modifier.labReveal(5))

        SlideButton(
            text = if (isServiceRunning) "Védelem leállítása (Szülői PIN)" else "Védelem bekapcsolása",
            onClick = onToggleClick,
            accent = if (isServiceRunning) SafeFrameColors.Blue else SafeFrameColors.Violet,
            prominent = !isServiceRunning,
            modifier = Modifier.fillMaxWidth().labReveal(6)
        )
    }
}

/** "Safe" in Unbounded Black with the white->lavender fill, "Frame" italic serif gradient. */
@Composable
private fun HeroWordmark(modifier: Modifier = Modifier) {
    Row(modifier = modifier, verticalAlignment = Alignment.Bottom) {
        Text("Safe", style = SafeFrameTypography.DisplayXL.copy(brush = SafeFrameBrushes.TitleFill))
        Text(
            "Frame",
            style = SafeFrameTypography.SerifAccent.copy(
                fontSize = 50.sp,
                lineHeight = 50.sp,
                brush = SafeFrameBrushes.Signature
            ),
            modifier = Modifier.padding(start = 6.dp)
        )
    }
}

@Composable
private fun ModelHud(metricsFlow: StateFlow<EngineMetricsSnapshot>, clock: DecorClock) {
    val metrics by metricsFlow.collectAsStateWithLifecycle()
    val model = metrics.activeModel
    val tag = when {
        model.contains("int8", ignoreCase = true) -> "AI // 320·INT8"
        model.isNotEmpty() -> "AI // 320·FP32"
        else -> "AI // 320"
    }
    HudLabel(tag, clock)
}

/** Collects metrics locally so the 1 Hz updates recompose only this row. */
@Composable
private fun HeroStats(metricsFlow: StateFlow<EngineMetricsSnapshot>, modifier: Modifier = Modifier) {
    val metrics by metricsFlow.collectAsStateWithLifecycle()
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        LabStat(metrics.tier2DeepScansTotal.toString(), "Detekció", Modifier.weight(1f))
        LabStat("${metrics.currentFps}", "AI FPS", Modifier.weight(1f))
        LabStat("${metrics.avgInferenceLatencyMs.toInt()} ms", "Válaszidő", Modifier.weight(1f))
    }
}

private class RingSpec(val inset: Float, val tiltDeg: Float, val yawDeg: Float, val periodS: Float, val width: Float, val dashed: Boolean)

// Periods divide DecorClock.WRAP_SECONDS (600 s) so the time wrap is seamless.
private val RINGS = arrayOf(
    RingSpec(0.00f, 74f, 0f, 20f, 2f, false),
    RingSpec(0.09f, 62f, 32f, -15f, 1f, false),
    RingSpec(0.19f, 80f, -42f, 12f, 1f, true),
    RingSpec(0.31f, 18f, 70f, -30f, 3f, false)
)

/**
 * Lightweight pseudo-3D ring set on a single Canvas (no live 3D): each ring is an ellipse
 * squashed by cos(tilt), yawed in-plane, with a rotating cyan/white highlight arc. The whole
 * system turns slowly (40 s). One layer, read-only from the shared clock.
 */
@Composable
fun HeroRings(clock: DecorClock, active: Boolean, modifier: Modifier = Modifier) {
    Spacer(
        modifier
            .graphicsLayer()
            .drawWithCache {
                val dp = density
                val base = SafeFrameColors.Violet.copy(alpha = 0.35f)
                val dash = PathEffect.dashPathEffect(floatArrayOf(6f * dp, 6f * dp))
                val haloBrush = Brush.radialGradient(
                    0f to SafeFrameColors.Violet.copy(alpha = 0.35f),
                    0.5f to SafeFrameColors.Blue.copy(alpha = 0.12f),
                    1f to Color.Transparent,
                    center = Offset.Zero, radius = 1f
                )
                val strokes = RINGS.map { Stroke(width = it.width * dp, pathEffect = if (it.dashed) dash else null) }
                val highlight = Stroke(width = 2f * dp)
                onDrawBehind {
                    val t = clock.time
                    val c = center
                    val half = size.minDimension / 2f
                    val k = if (active) 1f else 0.55f
                    val systemTurn = (t % 40f) / 40f * 360f

                    // Breathing halo (4 s); the magnetic toggle sits on top as the core
                    val breathe = 1f + 0.06f * ((sin(t / 4f * 2f * PI.toFloat()) + 1f) / 2f)
                    withTransform({ translate(c.x, c.y); scale(half * 0.9f * breathe, half * 0.9f * breathe, Offset.Zero) }) {
                        drawCircle(haloBrush, radius = 1f, center = Offset.Zero, alpha = k)
                    }

                    RINGS.forEachIndexed { i, ring ->
                        val r = half * (1f - ring.inset * 2f) * 0.94f
                        val squash = cos(Math.toRadians(ring.tiltDeg.toDouble())).toFloat().coerceAtLeast(0.12f)
                        val spin = (t % kotlin.math.abs(ring.periodS)) / ring.periodS * 360f
                        rotate(ring.yawDeg + systemTurn * (if (i % 2 == 0) 1f else -0.6f), c) {
                            scale(1f, squash, c) {
                                val topLeft = Offset(c.x - r, c.y - r)
                                val ovalSize = Size(r * 2f, r * 2f)
                                drawOval(base, topLeft, ovalSize, alpha = k, style = strokes[i])
                                drawArc(SafeFrameColors.Cyan, spin, 70f, false, topLeft, ovalSize, alpha = k, style = highlight)
                                drawArc(Color.White.copy(alpha = 0.6f), spin + 90f, 45f, false, topLeft, ovalSize, alpha = k, style = strokes[i])
                            }
                        }
                    }
                }
            }
    )
}
