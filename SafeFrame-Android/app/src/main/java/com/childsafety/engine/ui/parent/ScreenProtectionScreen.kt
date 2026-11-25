package com.childsafety.engine.ui.parent

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryAlert
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.R
import com.childsafety.engine.ui.AppActions
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.Page
import com.childsafety.engine.ui.components.PrimaryButton
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.components.SecondaryButton
import com.childsafety.engine.ui.components.SummaryCard
import com.childsafety.engine.ui.theme.Sf

/**
 * Optional on-device screen masking (MediaProjection + NudeNet). The engine and its
 * performance rules are unchanged (GEMINI.md §3); this is only its control surface.
 */
@Composable
fun ScreenProtectionScreen(actions: AppActions, onBack: () -> Unit) {
    val family by com.childsafety.engine.family.FamilyStore.state.collectAsStateWithLifecycle()
    val parent = family.protection
    val running by actions.screenProtectionRunning.collectAsStateWithLifecycle()
    val permissions by actions.permissions.collectAsStateWithLifecycle()
    val metrics by actions.metrics.collectAsStateWithLifecycle()

    Page(
        title = stringResource(R.string.screen_title),
        subtitle = stringResource(R.string.screen_subtitle),
        backLabel = stringResource(R.string.tab_settings),
        onBack = onBack
    ) {
        SummaryCard(
            label = stringResource(R.string.screen_status),
            value = stringResource(if (running) R.string.state_on else R.string.state_off),
            detail = stringResource(if (running) R.string.screen_on_detail else R.string.screen_off_detail)
        )
        Spacer(Modifier.height(16.dp))
        if (running) {
            SecondaryButton(stringResource(R.string.screen_stop), actions::stopScreenProtection, color = Sf.colors.serious)
        } else {
            PrimaryButton(stringResource(R.string.screen_start), actions::startScreenProtection, enabled = permissions.overlay)
        }
        Spacer(Modifier.height(Sf.groupGap))

        if (!permissions.overlay || !permissions.batteryUnrestricted) {
            InsetGroup(header = stringResource(R.string.limits_needs_header)) {
                if (!permissions.overlay) {
                    GroupRow(
                        title = stringResource(R.string.perm_overlay_title),
                        subtitle = stringResource(R.string.screen_overlay_why),
                        icon = Icons.Outlined.Layers,
                        iconTint = Sf.colors.attention,
                        showChevron = true,
                        onClick = actions::openOverlaySettings
                    )
                }
                if (!permissions.overlay && !permissions.batteryUnrestricted) RowDivider()
                if (!permissions.batteryUnrestricted) {
                    GroupRow(
                        title = stringResource(R.string.screen_battery_title),
                        subtitle = stringResource(R.string.screen_battery_why),
                        icon = Icons.Outlined.BatteryAlert,
                        iconTint = Sf.colors.attention,
                        showChevron = true,
                        onClick = actions::requestBatteryExemption
                    )
                }
            }
        }

        InsetGroup(header = stringResource(R.string.screen_parent_setting), footer = stringResource(R.string.screen_parent_footer)) {
            if (!parent.enabled) {
                GroupRow(title = stringResource(R.string.screen_parent_off))
            } else {
                GroupRow(
                    title = stringResource(R.string.ai_freq_header),
                    value = stringResource(frequencyTitle(parent.frequency))
                )
                RowDivider(inset = false)
                GroupRow(
                    title = stringResource(R.string.ai_apps_header),
                    value = if (parent.allApps) stringResource(R.string.ai_apps_all)
                    else androidx.compose.ui.res.pluralStringResource(R.plurals.apps, parent.watchedApps.size, parent.watchedApps.size)
                )
            }
        }

        InsetGroup(header = stringResource(R.string.screen_how_header), footer = stringResource(R.string.screen_how_footer)) {
            GroupRow(title = stringResource(R.string.screen_how_1))
            RowDivider(inset = false)
            GroupRow(title = stringResource(R.string.screen_how_2))
            RowDivider(inset = false)
            GroupRow(title = stringResource(R.string.screen_how_3))
        }

        if (running) {
            InsetGroup(header = stringResource(R.string.screen_perf_header)) {
                GroupRow(title = stringResource(R.string.screen_perf_model), value = metrics.activeModel.ifBlank { "—" })
                RowDivider(inset = false)
                GroupRow(title = stringResource(R.string.screen_perf_latency), value = "%.0f ms".format(metrics.avgInferenceLatencyMs))
                RowDivider(inset = false)
                GroupRow(title = stringResource(R.string.screen_perf_fps), value = "%.1f / %d".format(metrics.currentFps, metrics.targetFps))
                RowDivider(inset = false)
                GroupRow(title = stringResource(R.string.screen_perf_temp), value = "%.1f °C".format(metrics.batteryTempC))
                RowDivider(inset = false)
                GroupRow(title = stringResource(R.string.screen_perf_cpu), value = "%.0f %%".format(metrics.cpuUsagePercent))
                // 2.7.0: why this model, its warm-up, the tiles the thermal guard allows, Android's heat state.
                RowDivider(inset = false)
                GroupRow(
                    title = stringResource(R.string.screen_perf_warmup),
                    subtitle = modelChoiceLabel(metrics.modelChoice),
                    value = if (metrics.warmupMs >= 0) "${metrics.warmupMs} ms" else "—"
                )
                RowDivider(inset = false)
                GroupRow(
                    title = stringResource(R.string.screen_perf_tiles),
                    subtitle = if (metrics.tilesAllowed < 2) stringResource(R.string.screen_perf_tiles_guard) else null,
                    value = "${metrics.tilesUsed} / ${metrics.tilesAllowed}" + if (metrics.latencyP90Ms >= 0) " · p90 ${metrics.latencyP90Ms} ms" else ""
                )
                RowDivider(inset = false)
                GroupRow(
                    title = stringResource(R.string.screen_perf_thermal),
                    value = stringResource(thermalLabel(metrics.thermalStatus)) +
                        if (metrics.powerSave) " · " + stringResource(R.string.screen_perf_power_save) else ""
                )
                val covered = com.childsafety.engine.family.FamilyStore.coveredToday(family, System.currentTimeMillis())
                RowDivider(inset = false)
                GroupRow(title = stringResource(R.string.screen_perf_covered), value = "$covered")
            }
        }
    }
}

@Composable
private fun modelChoiceLabel(choice: String): String? = when (choice) {
    "INT8" -> stringResource(R.string.screen_perf_choice_int8)
    "FP32_FASTER" -> stringResource(R.string.screen_perf_choice_fp32_faster)
    "FP32_FALLBACK" -> stringResource(R.string.screen_perf_choice_fp32_fallback)
    else -> null
}

/** PowerManager.THERMAL_STATUS_*: 0 none, 1 light, 2 moderate, 3 severe, 4+ critical. */
private fun thermalLabel(status: Int): Int = when {
    status <= 0 -> R.string.thermal_none
    status == 1 -> R.string.thermal_light
    status == 2 -> R.string.thermal_moderate
    else -> R.string.thermal_severe
}
