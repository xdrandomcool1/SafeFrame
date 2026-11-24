package com.childsafety.engine.ui.parent

import com.childsafety.engine.ui.theme.SfPalette
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.R
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.ScanFrequency
import com.childsafety.engine.family.ScreenProtection
import com.childsafety.engine.sync.FamilyActions
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.Page
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.components.ToggleRow
import com.childsafety.engine.ui.theme.Sf

/**
 * Parent phone: the AI screen protection on the child's phone. On/off, how often the model looks
 * at the screen, and which of the child's apps it watches. Every change goes to the child's phone
 * end-to-end encrypted (FamilyActions.updateProtection); the child's phone applies it.
 */
@Composable
fun AiProtectionScreen(state: FamilyState, backLabel: String, onBack: () -> Unit) {
    val p = state.protection
    fun change(transform: (ScreenProtection) -> ScreenProtection) = FamilyActions.updateProtection(transform(state.protection))
    val name = state.childName.ifBlank { stringResource(R.string.child_default_name) }

    Page(
        title = stringResource(R.string.ai_title),
        subtitle = stringResource(R.string.ai_subtitle),
        backLabel = backLabel,
        onBack = onBack
    ) {
        // The moment: what the protection does on the child's phone, next to whether it runs.
        val running = p.enabled && state.childProtectionRunning == true
        com.childsafety.engine.ui.components.SurfaceCard(paper = true, padding = androidx.compose.foundation.layout.PaddingValues(16.dp)) {
            androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                com.childsafety.engine.ui.components.ProtectionPreview(
                    label = stringResource(R.string.preview_covered),
                    description = stringResource(R.string.preview_a11y),
                    width = 132.dp
                )
                Spacer(Modifier.width(20.dp))
                androidx.compose.foundation.layout.Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.ai_status_label, name), style = androidx.compose.material3.MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary)
                    androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        com.childsafety.engine.ui.components.StatusDot(
                            when {
                                running -> Sf.colors.ok
                                p.enabled -> Sf.colors.attention
                                else -> Sf.colors.muted
                            }
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            stringResource(
                                when {
                                    !p.enabled -> R.string.state_off
                                    state.childProtectionRunning == true -> R.string.ai_status_running
                                    state.childProtectionRunning == false -> R.string.ai_status_waiting
                                    else -> R.string.ai_status_unknown
                                }
                            ),
                            style = androidx.compose.material3.MaterialTheme.typography.headlineSmall,
                            color = Sf.colors.ink
                        )
                    }
                    Text(
                        when {
                            !p.enabled -> stringResource(R.string.ai_status_off_detail)
                            running -> stringResource(R.string.ai_status_running_detail)
                            else -> stringResource(R.string.ai_status_waiting_detail, name)
                        },
                        style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                        color = Sf.colors.secondary
                    )
                    if (p.enabled) {
                        Text(
                            stringResource(frequencyTitle(p.frequency)) + " · " +
                                if (p.allApps) stringResource(R.string.ai_apps_all)
                                else pluralStringResource(R.plurals.apps, p.watchedApps.size, p.watchedApps.size),
                            style = Sf.figure.copy(fontSize = 12.sp, lineHeight = 16.sp),
                            color = Sf.colors.muted
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(Sf.groupGap))

        InsetGroup(footer = stringResource(R.string.ai_toggle_footer)) {
            ToggleRow(
                title = stringResource(R.string.ai_toggle),
                subtitle = stringResource(R.string.ai_toggle_sub),
                icon = Icons.Outlined.Shield,
                checked = p.enabled,
                onCheckedChange = { on -> change { it.copy(enabled = on) } }
            )
        }

        if (p.enabled) {
            InsetGroup(header = stringResource(R.string.ai_freq_header), footer = stringResource(R.string.ai_freq_footer)) {
                ScanFrequency.entries.forEachIndexed { i, f ->
                    if (i > 0) RowDivider(inset = false)
                    GroupRow(
                        title = stringResource(frequencyTitle(f)),
                        subtitle = stringResource(frequencySubtitle(f)),
                        onClick = { if (p.frequency != f) change { it.copy(frequency = f) } },
                        trailing = {
                            RadioButton(
                                selected = p.frequency == f,
                                onClick = null,
                                colors = RadioButtonDefaults.colors(selectedColor = Sf.colors.accent, unselectedColor = Sf.colors.secondary)
                            )
                        }
                    )
                }
            }

            AppsSection(state, p, ::change)
        }

        // Family DNS (2.6.0): its own switch, independent of the screen protection.
        InsetGroup(header = stringResource(R.string.dns_header), footer = stringResource(R.string.dns_footer)) {
            val options = listOf("" to R.string.dns_off) + com.childsafety.engine.dns.DnsProvider.entries.map { it.wire to dnsTitle(it) }
            options.forEachIndexed { i, (wire, title) ->
                if (i > 0) RowDivider(inset = false)
                val provider = com.childsafety.engine.dns.DnsProvider.from(wire)
                GroupRow(
                    title = stringResource(title),
                    subtitle = provider?.let { stringResource(if (it.safeSearch) R.string.dns_safesearch else R.string.dns_no_safesearch) },
                    onClick = { if (p.familyDns != wire) change { it.copy(familyDns = wire) } },
                    trailing = {
                        RadioButton(
                            selected = p.familyDns == wire || (wire == "" && provider == null && com.childsafety.engine.dns.DnsProvider.from(p.familyDns) == null),
                            onClick = null,
                            colors = RadioButtonDefaults.colors(selectedColor = Sf.colors.accent, unselectedColor = Sf.colors.secondary)
                        )
                    }
                )
            }
            if (com.childsafety.engine.dns.DnsProvider.from(p.familyDns) != null && state.childDnsRunning != null) {
                RowDivider(inset = false)
                GroupRow(
                    title = stringResource(if (state.childDnsRunning == true) R.string.dns_running else R.string.dns_not_running),
                    icon = Icons.Outlined.Shield,
                    iconTint = if (state.childDnsRunning == true) Sf.colors.ok else Sf.colors.attention
                )
            }
        }
    }
}

private fun dnsTitle(p: com.childsafety.engine.dns.DnsProvider): Int = when (p) {
    com.childsafety.engine.dns.DnsProvider.CLEANBROWSING -> R.string.dns_cleanbrowsing
    com.childsafety.engine.dns.DnsProvider.ADGUARD -> R.string.dns_adguard
    com.childsafety.engine.dns.DnsProvider.CLOUDFLARE -> R.string.dns_cloudflare
}

@Composable
private fun AppsSection(state: FamilyState, p: ScreenProtection, change: ((ScreenProtection) -> ScreenProtection) -> Unit) {
    InsetGroup(header = stringResource(R.string.ai_apps_header), footer = stringResource(R.string.ai_apps_footer)) {
        ToggleRow(
            title = stringResource(R.string.ai_apps_all),
            subtitle = stringResource(R.string.ai_apps_all_sub),
            icon = Icons.Outlined.Apps,
            checked = p.allApps,
            onCheckedChange = { on -> change { it.copy(allApps = on) } }
        )
        if (!p.allApps) {
            RowDivider(inset = false)
            GroupRow(
                title = stringResource(R.string.ai_apps_selected),
                value = pluralStringResource(R.plurals.apps, p.watchedApps.size, p.watchedApps.size)
            )
        }
    }

    if (p.allApps) return

    if (p.watchedApps.isEmpty()) {
        InsetGroup {
            GroupRow(
                title = stringResource(R.string.ai_apps_none_title),
                subtitle = stringResource(R.string.ai_apps_none_sub),
                icon = Icons.Outlined.WarningAmber,
                iconTint = Sf.colors.attention
            )
        }
    }

    val apps = state.childApps
    var query by rememberSaveable { mutableStateOf("") }
    if (apps.size > 8) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it.take(40) },
            singleLine = true,
            leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null, tint = Sf.colors.secondary) },
            placeholder = { Text(stringResource(R.string.ai_apps_search), color = Sf.colors.secondary) },
            shape = Sf.groupShape,
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Sf.colors.ink,
                unfocusedTextColor = Sf.colors.ink,
                focusedBorderColor = Sf.colors.accent,
                unfocusedBorderColor = SfPalette.Ink.copy(alpha = 0.16f),
                cursorColor = Sf.colors.accent,
                focusedContainerColor = SfPalette.Card,
                unfocusedContainerColor = SfPalette.Card
            ),
            modifier = Modifier.fillMaxWidth().padding(bottom = Sf.groupGap)
        )
    }

    InsetGroup(footer = stringResource(R.string.ai_apps_list_footer)) {
        if (apps.isEmpty()) {
            GroupRow(title = stringResource(R.string.ai_apps_empty), subtitle = stringResource(R.string.ai_apps_empty_sub))
        } else {
            val q = query.trim().lowercase()
            // Chosen apps first, so the parent sees the selection without scrolling.
            val shown = apps.filter { q.isEmpty() || it.label.lowercase().contains(q) }
                .sortedWith(compareBy({ it.packageName !in p.watchedApps }, { it.label.lowercase() }))
            if (shown.isEmpty()) GroupRow(title = stringResource(R.string.ai_apps_no_match))
            shown.forEachIndexed { i, app ->
                if (i > 0) RowDivider(inset = false)
                val checked = app.packageName in p.watchedApps
                GroupRow(
                    title = app.label,
                    onClick = {
                        change {
                            val set = if (app.packageName in it.watchedApps) it.watchedApps - app.packageName else it.watchedApps + app.packageName
                            it.copy(watchedApps = set)
                        }
                    },
                    trailing = {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = null,
                            colors = CheckboxDefaults.colors(checkedColor = Sf.colors.accent, checkmarkColor = Sf.colors.onAccent)
                        )
                    }
                )
            }
        }
        RowDivider(inset = false)
        GroupRow(
            title = stringResource(R.string.ai_apps_refresh),
            icon = Icons.Outlined.Refresh,
            onClick = FamilyActions::requestAppList
        )
    }
}

fun frequencyTitle(f: ScanFrequency): Int = when (f) {
    ScanFrequency.REALTIME -> R.string.ai_freq_realtime
    ScanFrequency.BALANCED -> R.string.ai_freq_balanced
    ScanFrequency.SAVER -> R.string.ai_freq_saver
    ScanFrequency.LOW -> R.string.ai_freq_low
}

fun frequencySubtitle(f: ScanFrequency): Int = when (f) {
    ScanFrequency.REALTIME -> R.string.ai_freq_realtime_sub
    ScanFrequency.BALANCED -> R.string.ai_freq_balanced_sub
    ScanFrequency.SAVER -> R.string.ai_freq_saver_sub
    ScanFrequency.LOW -> R.string.ai_freq_low_sub
}
