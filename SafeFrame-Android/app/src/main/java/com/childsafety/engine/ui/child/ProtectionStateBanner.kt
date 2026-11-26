package com.childsafety.engine.ui.child

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.R
import com.childsafety.engine.ai.ThermalGuard
import com.childsafety.engine.capture.MediaProjectionService
import com.childsafety.engine.metrics.PerformanceMonitor
import com.childsafety.engine.ui.components.CapsuleButton
import com.childsafety.engine.ui.components.StatusDot
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfPalette

/**
 * 2.8.0 (idea 101): what the protection is doing right now. Words only, no numbers: the child
 * sees the same facts the parent's screen shows, and nothing else. The two sources already exist
 * ([PerformanceMonitor.metrics] and [MediaProjectionService.isRunningFlow]); no new telemetry is
 * created here.
 *
 * 2.10.0: the healthy case is no longer silent. [Active] says, in one plain sentence, what the
 * protection does while it runs, so the child meets an explanation instead of a bare status;
 * the weaker and stopped states keep their 2.8.0 wording and actions.
 */
enum class ProtectionState {
    /** Not the parent's choice, or nothing worth a strip: nothing to say. */
    Healthy,

    /**
     * 2.10.0: running at full strength. Shown as one plain sentence about what the protection
     * does ("this phone looks at the screen and covers what is not meant for you"), so the child
     * reads the meaning of the state instead of a technical status line. No action is offered.
     */
    Active,

    /** Running with one tile because the phone is warm (GEMINI.md §11 thermal guard). */
    DegradedHeat,

    /** Running with one tile because the analysis is slow (latency p90 over the guard's limit). */
    DegradedSlow,

    /** Running with one tile and neither reading explains it: said without a cause. */
    Degraded,

    /** The parent wants it on, it ran before, and Android ended the capture. */
    Stopped
}

/**
 * Reads the two flows the app already exposes and derives the strip's state. Kept in one place so
 * the screen and the strip never disagree; a caller that also needs the state for layout can use
 * this instead of collecting the same flows twice.
 */
@Composable
fun rememberProtectionState(protectionEnabled: Boolean, startedBefore: Boolean): ProtectionState {
    val running by MediaProjectionService.isRunningFlow.collectAsStateWithLifecycle()
    val metrics by PerformanceMonitor.metrics.collectAsStateWithLifecycle()
    return when {
        !protectionEnabled -> ProtectionState.Healthy
        !running -> if (startedBefore) ProtectionState.Stopped else ProtectionState.Healthy
        metrics.tilesAllowed >= 2 -> ProtectionState.Active
        // One tile: the thermal guard dropped it. Warmth (battery or Android's own thermal
        // status) holds it down; otherwise a p90 over the guard's fast limit is the reason.
        metrics.batteryTempC >= ThermalGuard.COOL_C ||
            metrics.thermalStatus >= ThermalGuard.STATUS_MODERATE -> ProtectionState.DegradedHeat
        metrics.latencyP90Ms >= ThermalGuard.FAST_P90_MS -> ProtectionState.DegradedSlow
        // One tile for a reason neither reading shows (a remote setting, or the guard waiting to
        // recover): say that it is weaker, without inventing a cause.
        else -> ProtectionState.Degraded
    }
}

/**
 * A slim, static strip above the protection card: a status dot, one sentence and, when the
 * capture stopped, a "Restart" pill. Attention is shown with words as well as colour; the text
 * wraps (softWrap) and the row has no fixed height, so nothing clips at a larger font scale.
 *
 * 2.10.0: [ProtectionState.Active] uses the same strip to say what the protection *does* in one
 * plain sentence instead of reporting a status. It keeps the calm "ok" dot and offers no action:
 * nothing is wrong, and the child should read it as care rather than as a warning.
 */
@Composable
fun ProtectionStateBanner(
    state: ProtectionState,
    onRestart: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (state == ProtectionState.Healthy) return
    val stopped = state == ProtectionState.Stopped
    val active = state == ProtectionState.Active
    val title = stringResource(
        when (state) {
            ProtectionState.Active -> R.string.child10_banner_active_title
            ProtectionState.Stopped -> R.string.child28_banner_stopped_title
            ProtectionState.DegradedSlow -> R.string.child28_banner_slow_title
            ProtectionState.Degraded -> R.string.child28_banner_weaker_title
            else -> R.string.child28_banner_thermal_title
        }
    )
    val body = stringResource(
        when (state) {
            ProtectionState.Active -> R.string.child10_banner_active_sub
            ProtectionState.Stopped -> R.string.child28_banner_stopped_sub
            ProtectionState.DegradedSlow -> R.string.child28_banner_slow_sub
            ProtectionState.Degraded -> R.string.child28_banner_weaker_sub
            else -> R.string.child28_banner_thermal_sub
        }
    )
    val spoken = stringResource(
        when (state) {
            ProtectionState.Active -> R.string.child10_banner_active_a11y
            ProtectionState.Stopped -> R.string.child28_banner_stopped_a11y
            ProtectionState.DegradedSlow -> R.string.child28_banner_slow_a11y
            ProtectionState.Degraded -> R.string.child28_banner_weaker_a11y
            else -> R.string.child28_banner_thermal_a11y
        }
    )
    val restartA11y = stringResource(R.string.child28_banner_restart_a11y)

    Row(
        modifier
            .fillMaxWidth()
            .clip(BannerShape)
            .background(Sf.colors.raised)
            .border(1.dp, SfPalette.Line2, BannerShape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        StatusDot(
            when {
                stopped -> Sf.colors.serious
                active -> Sf.colors.ok
                else -> Sf.colors.attention
            },
            Modifier.padding(top = 6.dp)
        )
        Column(
            Modifier
                .weight(1f)
                .semantics(mergeDescendants = true) { contentDescription = spoken }
        ) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = Sf.colors.ink, softWrap = true)
            Spacer(Modifier.height(2.dp))
            Text(body, style = MaterialTheme.typography.bodySmall, color = Sf.colors.secondary, softWrap = true)
        }
        if (stopped) {
            Spacer(Modifier.width(2.dp))
            CapsuleButton(
                text = stringResource(R.string.child28_banner_restart),
                onClick = onRestart,
                height = 40.dp,
                modifier = Modifier.semantics { contentDescription = restartA11y }
            )
        }
    }
}

private val BannerShape = RoundedCornerShape(18.dp)
