package com.childsafety.engine.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.metrics.EngineMetricsSnapshot
import com.childsafety.engine.policy.MaskAction
import com.childsafety.engine.policy.ParentalProfile
import com.childsafety.engine.ui.theme.DecorClock
import com.childsafety.engine.ui.theme.EqualizerBars
import com.childsafety.engine.ui.theme.GlowBorderCard
import com.childsafety.engine.ui.theme.LabGrid
import com.childsafety.engine.ui.theme.LabTag
import com.childsafety.engine.ui.theme.SafeFrameColors
import com.childsafety.engine.ui.theme.SafeFrameTypography
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

/**
 * Category rules of the active profile as a hairline lab grid (read-only: thresholds are
 * owned by the policy, not tunable from the UI).
 */
@Composable
fun CategoryControlCard(
    currentProfile: ParentalProfile,
    modifier: Modifier = Modifier
) {
    val rules = remember(currentProfile) { currentProfile.rules.entries.toList() }
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Automatikus on-device szűrési szabályok", style = SafeFrameTypography.Body.copy(fontSize = 12.sp), modifier = Modifier.weight(1f))
            LabTag("${currentProfile.rules.size} aktív")
        }
        LabGrid(items = rules, columns = 2) { index, entry ->
            val (category, rule) = entry
            val (label, color) = actionStyle(rule.action)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "C/${(index + 1).toString().padStart(2, '0')}",
                        style = SafeFrameTypography.Micro.copy(color = SafeFrameColors.Violet, fontSize = 9.sp)
                    )
                    Text(
                        String.format(Locale.US, "≥ %.2f", rule.threshold),
                        style = SafeFrameTypography.Micro.copy(fontSize = 9.sp)
                    )
                }
                Text(
                    category.displayName,
                    style = SafeFrameTypography.TitleM.copy(fontSize = 13.sp, lineHeight = 17.sp),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
                LabTag(label, color)
            }
        }
    }
}

private fun actionStyle(action: MaskAction): Pair<String, Color> = when (action) {
    MaskAction.MASK_SOLID_SHIELD -> "Tömör Maszk" to SafeFrameColors.Cyan
    MaskAction.MASK_BLUR -> "Homályosítás" to SafeFrameColors.Blue
    MaskAction.BLOCK_FULLSCREEN -> "Teljes blokk" to SafeFrameColors.Danger
    MaskAction.WARNING_BORDER -> "Figyelmeztetés" to SafeFrameColors.Warn
    MaskAction.ALLOW -> "Engedélyezve" to SafeFrameColors.Muted
}

/**
 * Live protection card (glow-card): rotating conic border while the service runs and
 * equalizer bars driven by the real FPS / latency.
 */
@Composable
fun LiveProtectionCard(
    isServiceRunning: Boolean,
    metricsFlow: StateFlow<EngineMetricsSnapshot>,
    clock: DecorClock,
    modifier: Modifier = Modifier
) {
    val metrics by metricsFlow.collectAsStateWithLifecycle()
    val live = isServiceRunning && metrics.isRunning
    // Energy: achieved FPS vs. target, damped when latency eats the frame budget
    val fpsRatio = metrics.currentFps / metrics.targetFps.coerceAtLeast(1).toFloat()
    val budgetMs = 1000f / metrics.targetFps.coerceAtLeast(1)
    val latencyHeadroom = (1f - metrics.avgInferenceLatencyMs / budgetMs).coerceIn(0.3f, 1f)
    val energy = (fpsRatio * latencyHeadroom).coerceIn(0f, 1f)

    GlowBorderCard(clock = clock, active = live, modifier = modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("AI MOTOR // NUDENET 320", style = SafeFrameTypography.Micro)
            LabTag(if (live) "● Élő" else "○ Szünetel", if (live) SafeFrameColors.Cyan else SafeFrameColors.Muted)
        }
        Row {
            Text(
                "${metrics.currentFps}",
                style = SafeFrameTypography.Value.copy(fontSize = 40.sp, lineHeight = 42.sp),
                modifier = Modifier.alignByBaseline()
            )
            Text(
                " FPS / ${metrics.targetFps}",
                style = SafeFrameTypography.Label.copy(color = SafeFrameColors.Violet),
                modifier = Modifier.alignByBaseline()
            )
        }
        EqualizerBars(clock = clock, energy = energy, active = live)
        Text(
            "Válaszidő: ${metrics.avgInferenceLatencyMs} ms • Mozgáskihagyás: ${metrics.skipRatioPercent}%".uppercase(),
            style = SafeFrameTypography.Micro.copy(fontSize = 9.sp)
        )
        if (metrics.activeModel.isNotEmpty()) {
            Text("Modell: ${metrics.activeModel}".uppercase(), style = SafeFrameTypography.Micro.copy(fontSize = 9.sp, color = SafeFrameColors.Faint))
        }
    }
}
