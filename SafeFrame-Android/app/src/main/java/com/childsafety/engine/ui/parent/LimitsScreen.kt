package com.childsafety.engine.ui.parent

import com.childsafety.engine.ui.theme.SfPalette
import com.childsafety.engine.sync.FamilyActions
import android.app.TimePickerDialog
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.QueryStats
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.R
import com.childsafety.engine.family.AppCategory
import com.childsafety.engine.family.AppUsage
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.ui.AppActions
import com.childsafety.engine.ui.appCategoryLabel
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.Page
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.components.ToggleRow
import com.childsafety.engine.ui.formatClock
import com.childsafety.engine.ui.formatMinutes
import com.childsafety.engine.ui.theme.Sf

@Composable
fun LimitsScreen(state: FamilyState, actions: AppActions) {
    var pickingApps by rememberSaveable { mutableStateOf(false) }
    var aiOpen by rememberSaveable { mutableStateOf(false) }
    if (aiOpen && state.role == DeviceRole.PARENT) {
        BackHandler { aiOpen = false }
        AiProtectionScreen(state, backLabel = stringResource(R.string.tab_limits), onBack = { aiOpen = false })
        return
    }
    if (pickingApps) {
        BackHandler { pickingApps = false }
        AlwaysAllowedPicker(state, actions, onDone = { pickingApps = false })
        return
    }
    val permissions by actions.permissions.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val limits = state.limits

    Page(title = stringResource(R.string.tab_limits)) {
        if (state.role == DeviceRole.CHILD && (!permissions.usageAccess || !permissions.overlay)) {
            InsetGroup(
                header = stringResource(R.string.limits_needs_header),
                footer = stringResource(R.string.limits_needs_footer)
            ) {
                if (!permissions.usageAccess) {
                    GroupRow(
                        title = stringResource(R.string.perm_usage_title),
                        icon = Icons.Outlined.QueryStats,
                        iconTint = Sf.colors.attention,
                        showChevron = true,
                        onClick = actions::openUsageAccessSettings
                    )
                }
                if (!permissions.usageAccess && !permissions.overlay) RowDivider()
                if (!permissions.overlay) {
                    GroupRow(
                        title = stringResource(R.string.perm_overlay_title),
                        icon = Icons.Outlined.Layers,
                        iconTint = Sf.colors.attention,
                        showChevron = true,
                        onClick = actions::openOverlaySettings
                    )
                }
            }
        }

        if (state.role == DeviceRole.PARENT) {
            val p = state.protection
            InsetGroup(header = stringResource(R.string.ai_limits_header), footer = stringResource(R.string.ai_limits_footer)) {
                GroupRow(
                    title = stringResource(R.string.ai_title),
                    subtitle = if (!p.enabled) null else listOf(
                        stringResource(frequencyTitle(p.frequency)),
                        if (p.allApps) stringResource(R.string.ai_apps_all)
                        else pluralStringResource(R.plurals.apps, p.watchedApps.size, p.watchedApps.size)
                    ).joinToString(" · "),
                    value = stringResource(if (p.enabled) R.string.state_on else R.string.state_off),
                    leading = { com.childsafety.engine.ui.components.PlateMark() },
                    showChevron = true,
                    onClick = { aiOpen = true }
                )
            }
        }

        if (state.role == DeviceRole.PARENT) AgePresets(state)

        InsetGroup(header = stringResource(R.string.limits_daily_header), footer = stringResource(R.string.limits_daily_footer)) {
            val valueText = if (limits.dailyLimitMinutes == 0) stringResource(R.string.limits_none) else formatMinutes(limits.dailyLimitMinutes)
            val decrease = stringResource(R.string.a11y_decrease)
            val increase = stringResource(R.string.a11y_increase)
            GroupRow(
                title = stringResource(R.string.limits_daily_title),
                icon = Icons.Outlined.Timer,
                value = valueText,
                trailing = {
                    Spacer(Modifier.width(8.dp))
                    StepButton(Icons.Outlined.Remove, decrease, enabled = limits.dailyLimitMinutes > 0) {
                        FamilyActions.edit { it.copy(limits = it.limits.copy(dailyLimitMinutes = (it.limits.dailyLimitMinutes - 15).coerceAtLeast(0))) }
                    }
                    Spacer(Modifier.width(6.dp))
                    StepButton(Icons.Outlined.Add, increase, enabled = limits.dailyLimitMinutes < 12 * 60) {
                        FamilyActions.edit { it.copy(limits = it.limits.copy(dailyLimitMinutes = it.limits.dailyLimitMinutes + 15)) }
                    }
                }
            )
        }

        InsetGroup(header = stringResource(R.string.limits_downtime_header), footer = stringResource(R.string.limits_downtime_footer)) {
            ToggleRow(
                title = stringResource(R.string.limits_downtime_title),
                icon = Icons.Outlined.Bedtime,
                checked = limits.downtime.enabled,
                onCheckedChange = { on -> FamilyActions.edit { it.copy(limits = it.limits.copy(downtime = it.limits.downtime.copy(enabled = on))) } }
            )
            if (limits.downtime.enabled) {
                RowDivider()
                GroupRow(
                    title = stringResource(R.string.limits_downtime_from),
                    value = formatClock(limits.downtime.startMinute),
                    showChevron = true,
                    onClick = {
                        TimePickerDialog(context, { _, h, m ->
                            FamilyActions.edit { it.copy(limits = it.limits.copy(downtime = it.limits.downtime.copy(startMinute = h * 60 + m))) }
                        }, limits.downtime.startMinute / 60, limits.downtime.startMinute % 60, true).show()
                    }
                )
                RowDivider()
                GroupRow(
                    title = stringResource(R.string.limits_downtime_to),
                    value = formatClock(limits.downtime.endMinute),
                    showChevron = true,
                    onClick = {
                        TimePickerDialog(context, { _, h, m ->
                            FamilyActions.edit { it.copy(limits = it.limits.copy(downtime = it.limits.downtime.copy(endMinute = h * 60 + m))) }
                        }, limits.downtime.endMinute / 60, limits.downtime.endMinute % 60, true).show()
                    }
                )
            }
        }

        // School time (2.6.0): weekdays only, games / social / video paused.
        InsetGroup(header = stringResource(R.string.limits_school_header), footer = stringResource(R.string.limits_school_footer)) {
            ToggleRow(
                title = stringResource(R.string.limits_school_title),
                icon = Icons.Outlined.School,
                checked = limits.school.enabled,
                onCheckedChange = { on -> FamilyActions.edit { it.copy(limits = it.limits.copy(school = it.limits.school.copy(enabled = on))) } }
            )
            if (limits.school.enabled) {
                RowDivider()
                GroupRow(
                    title = stringResource(R.string.limits_downtime_from),
                    value = formatClock(limits.school.startMinute),
                    showChevron = true,
                    onClick = {
                        TimePickerDialog(context, { _, h, m ->
                            FamilyActions.edit { it.copy(limits = it.limits.copy(school = it.limits.school.copy(startMinute = h * 60 + m))) }
                        }, limits.school.startMinute / 60, limits.school.startMinute % 60, true).show()
                    }
                )
                RowDivider()
                GroupRow(
                    title = stringResource(R.string.limits_downtime_to),
                    value = formatClock(limits.school.endMinute),
                    showChevron = true,
                    onClick = {
                        TimePickerDialog(context, { _, h, m ->
                            FamilyActions.edit { it.copy(limits = it.limits.copy(school = it.limits.school.copy(endMinute = h * 60 + m))) }
                        }, limits.school.endMinute / 60, limits.school.endMinute % 60, true).show()
                    }
                )
                listOf(AppCategory.GAME, AppCategory.SOCIAL, AppCategory.VIDEO).forEach { category ->
                    RowDivider(inset = false)
                    ToggleRow(
                        title = appCategoryLabel(category),
                        checked = category in limits.schoolBlocked,
                        onCheckedChange = { on ->
                            FamilyActions.edit {
                                val set = if (on) it.limits.schoolBlocked + category else it.limits.schoolBlocked - category
                                it.copy(limits = it.limits.copy(schoolBlocked = set))
                            }
                        }
                    )
                }
            }
        }

        InsetGroup(footer = stringResource(R.string.limits_allowed_footer)) {
            GroupRow(
                title = stringResource(R.string.limits_allowed_title),
                icon = Icons.Outlined.Apps,
                value = pluralStringResource(R.plurals.apps, limits.alwaysAllowed.size, limits.alwaysAllowed.size),
                showChevron = true,
                onClick = { pickingApps = true }
            )
        }

        InsetGroup(header = stringResource(R.string.limits_categories_header), footer = stringResource(R.string.limits_categories_footer)) {
            AppCategory.entries.forEachIndexed { i, category ->
                if (i > 0) RowDivider(inset = false)
                ToggleRow(
                    title = appCategoryLabel(category),
                    checked = category in limits.blockedCategories,
                    onCheckedChange = { on ->
                        FamilyActions.edit {
                            val set = if (on) it.limits.blockedCategories + category else it.limits.blockedCategories - category
                            it.copy(limits = it.limits.copy(blockedCategories = set))
                        }
                    }
                )
            }
        }
    }
}

/** One tap: daily limit, bedtime, school time and the AI protection for an age (2.6.0). */
@Composable
private fun AgePresets(state: FamilyState) {
    var confirm by remember { mutableStateOf<com.childsafety.engine.family.AgePreset?>(null) }
    InsetGroup(header = stringResource(R.string.preset_header), footer = stringResource(R.string.preset_footer)) {
        com.childsafety.engine.family.AgePreset.entries.forEachIndexed { i, preset ->
            if (i > 0) RowDivider(inset = false)
            GroupRow(
                title = stringResource(presetTitle(preset)),
                subtitle = stringResource(
                    R.string.preset_sub, formatMinutes(preset.dailyMinutes), formatClock(preset.bedtimeStart)
                ),
                showChevron = true,
                onClick = { confirm = preset }
            )
        }
    }
    confirm?.let { preset ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(stringResource(presetTitle(preset))) },
            text = { Text(stringResource(R.string.preset_confirm_body)) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    confirm = null
                    FamilyActions.edit { it.copy(limits = preset.applyTo(it.limits)) }
                    FamilyActions.updateProtection(preset.applyTo(state.protection))
                }) { Text(stringResource(R.string.preset_apply)) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.sos_cancel)) }
            }
        )
    }
}

private fun presetTitle(p: com.childsafety.engine.family.AgePreset): Int = when (p) {
    com.childsafety.engine.family.AgePreset.AGE_6_9 -> R.string.preset_6_9
    com.childsafety.engine.family.AgePreset.AGE_10_12 -> R.string.preset_10_12
    com.childsafety.engine.family.AgePreset.AGE_13_15 -> R.string.preset_13_15
    com.childsafety.engine.family.AgePreset.AGE_16_PLUS -> R.string.preset_16
}

@Composable
private fun StepButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    FilledTonalIconButton(
        onClick = onClick,
        enabled = enabled,
        colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = SfPalette.Raised, contentColor = Sf.colors.ink),
        modifier = Modifier.semantics { contentDescription = label }
    ) {
        Icon(icon, contentDescription = null)
    }
}

@Composable
private fun AlwaysAllowedPicker(state: FamilyState, actions: AppActions, onDone: () -> Unit) {
    var apps by remember { mutableStateOf<List<AppUsage>?>(null) }
    LaunchedEffect(Unit) { apps = actions.launchableApps() }

    Page(
        title = stringResource(R.string.limits_allowed_title),
        subtitle = stringResource(R.string.limits_allowed_footer),
        backLabel = stringResource(R.string.tab_limits),
        onBack = onDone
    ) {
        InsetGroup {
            val list = apps
            if (list == null) {
                GroupRow(title = stringResource(R.string.loading))
            } else {
                list.forEachIndexed { i, app ->
                    if (i > 0) RowDivider(inset = false)
                    val checked = app.packageName in state.limits.alwaysAllowed
                    GroupRow(
                        title = app.label,
                        onClick = {
                            FamilyActions.edit {
                                val set = if (checked) it.limits.alwaysAllowed - app.packageName else it.limits.alwaysAllowed + app.packageName
                                it.copy(limits = it.limits.copy(alwaysAllowed = set))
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
        }
    }
}
