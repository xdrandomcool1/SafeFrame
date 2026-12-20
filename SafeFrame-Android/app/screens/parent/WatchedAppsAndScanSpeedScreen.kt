package com.childsafety.engine.ui.parent

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryAlert
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.R
import com.childsafety.engine.ai.ModelRuntime
import com.childsafety.engine.capture.ProtectionController
import com.childsafety.engine.dns.DnsConsent
import com.childsafety.engine.dns.DnsProvider
import com.childsafety.engine.dns.FamilyDnsService
import com.childsafety.engine.metrics.NativeEngineStatus
import com.childsafety.engine.metrics.StageTimes
import com.childsafety.engine.sync.FamilyActions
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
 *
 * 2.10.1: the family DNS filter lives here too, as its own switch. It is off by default and
 * independent of the AI protection: neither toggle touches the other.
 */
@Composable
fun ScreenProtectionScreen(
    actions: AppActions,
    onBack: () -> Unit,
    backLabel: String? = null,
    /** 2.17.0: false when a parent app manages the DNS choice; the child's phone then shows only its status and consent. */
    chooseDns: Boolean = true
) {
    val family by com.childsafety.engine.family.FamilyStore.state.collectAsStateWithLifecycle()
    val parent = family.protection
    val running by actions.screenProtectionRunning.collectAsStateWithLifecycle()
    val permissions by actions.permissions.collectAsStateWithLifecycle()
    val metrics by actions.metrics.collectAsStateWithLifecycle()

    Page(
        title = stringResource(R.string.screen_title),
        subtitle = stringResource(R.string.screen_subtitle),
        backLabel = backLabel ?: stringResource(R.string.tab_settings),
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

        FamilyDnsSection(
            current = parent.familyDns,
            isChild = family.role == com.childsafety.engine.family.DeviceRole.CHILD,
            showChoice = chooseDns,
            onChoose = { wire ->
                if (parent.familyDns != wire) {
                    FamilyActions.updateProtection(parent.copy(familyDns = wire))
                }
            }
        )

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
                GroupRow(
                    title = stringResource(R.string.screen_perf_temp),
                    value = if (metrics.batteryTempAvailable) "%.1f °C".format(metrics.batteryTempC) else "—"
                )
                RowDivider(inset = false)
                GroupRow(title = stringResource(R.string.screen_perf_cpu), value = "%.0f %%".format(metrics.cpuUsagePercent))
                // 2.7.0: the model's warm-up, the tiles the thermal guard allows, Android's heat state
                // (2.11.0: one model on every phone, so there is no "why this model" line any more).
                RowDivider(inset = false)
                GroupRow(
                    title = stringResource(R.string.screen_perf_warmup),
                    value = if (metrics.warmupMs >= 0) "${metrics.warmupMs} ms" else "—"
                )
                RowDivider(inset = false)
                GroupRow(
                    title = stringResource(R.string.screen_perf_native),
                    value = stringResource(nativeStatusLabel(NativeEngineStatus.current()))
                )
                RowDivider(inset = false)
                GroupRow(
                    title = stringResource(R.string.screen_perf_threads),
                    value = ModelRuntime.intraOpThreads.toString()
                )
                RowDivider(inset = false)
                GroupRow(
                    title = stringResource(R.string.screen_perf_stages),
                    subtitle = StageTimes.live.formatSegment().removePrefix("Szakasz p50/p90 ms: ")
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
                    value = (if (metrics.thermalStatusAvailable) stringResource(thermalLabel(metrics.thermalStatus)) else "—") +
                        if (metrics.powerSave) " · " + stringResource(R.string.screen_perf_power_save) else ""
                )
                val covered = com.childsafety.engine.family.FamilyStore.coveredToday(family, System.currentTimeMillis())
                RowDivider(inset = false)
                GroupRow(title = stringResource(R.string.screen_perf_covered), value = "$covered")
            }
        }
    }
}

/**
 * 2.10.1: the family DNS filter — Off, CleanBrowsing, AdGuard or Cloudflare, one plain sentence
 * each about what it blocks. Off is the default and a real choice, so it is a row like the others.
 *
 * The status below the picker reports what actually runs ([FamilyDnsService.runningFlow]), never
 * what was asked for: a revoked VPN consent shows as "waiting for permission" or as off, and the
 * consent can be given again from here. It is only shown on the child's phone, because that is the
 * only phone the filter runs on: the parent never gets a VPN consent prompt of their own.
 */
@Composable
internal fun FamilyDnsSection(current: String, isChild: Boolean, onChoose: (String) -> Unit, showChoice: Boolean = true) {
    val context = LocalContext.current
    val running by FamilyDnsService.runningFlow.collectAsStateWithLifecycle()
    // Applying on entry keeps the screen honest: a killed service, a reboot or a revoked consent
    // is caught up here instead of showing a stale "on". No-op on a parent phone.
    LaunchedEffect(current) { ProtectionController.applyDns(context) }
    // Asked on every recomposition, never cached: a consent withdrawn in the system settings has to
    // show up here without the parent having to reopen the screen.
    val needsConsent = isChild && DnsConsent.needsConsent(context)

    val options = listOf(
        Triple("", R.string.dns101_off_title, R.string.dns101_off_sub),
        Triple(DnsProvider.CLEANBROWSING.wire, R.string.dns101_cleanbrowsing_title, R.string.dns101_cleanbrowsing_sub),
        Triple(DnsProvider.ADGUARD.wire, R.string.dns101_adguard_title, R.string.dns101_adguard_sub),
        Triple(DnsProvider.CLOUDFLARE.wire, R.string.dns101_cloudflare_title, R.string.dns101_cloudflare_sub)
    )

    if (showChoice) InsetGroup(header = stringResource(R.string.dns101_section_header), footer = stringResource(R.string.dns101_section_footer)) {
        options.forEachIndexed { i, (wire, title, sub) ->
            if (i > 0) RowDivider(inset = false)
            GroupRow(
                title = stringResource(title),
                subtitle = stringResource(sub),
                onClick = { onChoose(wire) },
                trailing = {
                    RadioButton(
                        selected = current == wire,
                        onClick = null,
                        colors = RadioButtonDefaults.colors(selectedColor = Sf.colors.accent, unselectedColor = Sf.colors.secondary)
                    )
                }
            )
        }
    }

    // Only the child's phone runs the filter, so only it has a status and a consent to give.
    if (!isChild) return
    val chosen = DnsProvider.from(current) ?: return
    InsetGroup(header = if (showChoice) null else stringResource(R.string.dns101_section_header), footer = stringResource(R.string.dns101_consent_footer)) {
        GroupRow(
            title = stringResource(dnsProviderTitle(chosen)),
            subtitle = stringResource(
                when {
                    running -> R.string.dns101_status_running_sub
                    needsConsent -> R.string.dns101_status_waiting_sub
                    else -> R.string.dns101_status_not_running_sub
                }
            ),
            value = stringResource(
                when {
                    running -> R.string.state_on
                    needsConsent -> R.string.dns101_status_waiting
                    else -> R.string.dns101_status_not_running
                }
            ),
            icon = Icons.Outlined.Shield,
            iconTint = if (running) Sf.colors.ok else Sf.colors.attention
        )
    }
    if (needsConsent) {
        val cta = stringResource(R.string.dns101_consent_button)
        val ctaA11y = stringResource(R.string.dns101_consent_button_a11y)
        PrimaryButton(
            cta,
            { DnsConsent.ask(context) },
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = ctaA11y }
        )
        Spacer(Modifier.height(Sf.groupGap))
    }
}

private fun dnsProviderTitle(p: DnsProvider): Int = when (p) {
    DnsProvider.CLEANBROWSING -> R.string.dns101_cleanbrowsing_title
    DnsProvider.ADGUARD -> R.string.dns101_adguard_title
    DnsProvider.CLOUDFLARE -> R.string.dns101_cloudflare_title
}

private fun nativeStatusLabel(status: NativeEngineStatus): Int = when (status) {
    NativeEngineStatus.ACTIVE -> R.string.screen_perf_native_active
    NativeEngineStatus.CRASH_BREAKER -> R.string.screen_perf_native_crash
    NativeEngineStatus.UNAVAILABLE -> R.string.screen_perf_native_unavailable
    NativeEngineStatus.FALLBACK -> R.string.screen_perf_native_fallback
}

/** PowerManager.THERMAL_STATUS_*: 0 none, 1 light, 2 moderate, 3 severe, 4+ critical. */
private fun thermalLabel(status: Int): Int = when {
    status <= 0 -> R.string.thermal_none
    status == 1 -> R.string.thermal_light
    status == 2 -> R.string.thermal_moderate
    else -> R.string.thermal_severe
}
