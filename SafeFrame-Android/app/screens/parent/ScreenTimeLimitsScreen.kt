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
import androidx.compose.material.icons.outlined.Weekend
import androidx.compose.foundation.layout.padding
import com.childsafety.engine.family.Limits
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.childsafety.engine.family.AgePreset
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
fun LimitsScreen(state: FamilyState, actions: AppActions, onAddChild: () -> Unit = {}) {
    var pickingApps by rememberSaveable { mutableStateOf(false) }
    var aiOpen by rememberSaveable { mutableStateOf(false) }
    if (aiOpen && state.role == DeviceRole.PARENT) {
        BackHandler { aiOpen = false }
        AiProtectionScreen(
            state,
            backLabel = stringResource(R.string.tab_limits),
            onBack = { aiOpen = false },
            onAddChild = onAddChild,
            onChildSelected = actions::refresh
        )
        return
    }
    if (pickingApps) {
        BackHandler { pickingApps = false }
        AlwaysAllowedPicker(state, actions, onDone = { pickingApps = false }, backLabel = stringResource(R.string.tab_limits))
        return
    }
    val context = LocalContext.current
    val limits = state.limits

    Page(
        title = stringResource(R.string.tab_limits),
        trailing = if (state.role == DeviceRole.PARENT) ({
            ParentChildAvatarCorner(state, onAddChild = onAddChild, onSelected = actions::refresh)
        }) else null
    ) {
        // 2.17.0: whether the child's phone applied the last change. The permission rows that
        // used to be here live in the child phone's PIN area (ChildAdminScreen).
        ApplyStatusLine(state, RemoteArea.LIMITS)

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

        if (state.role == DeviceRole.PARENT) AgePresetSection(state)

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
                    StepButton(Icons.Outlined.Add, increase, enabled = limits.dailyLimitMinutes < Limits.MAX_LIMIT_MINUTES) {
                        FamilyActions.edit { it.copy(limits = it.limits.copy(dailyLimitMinutes = (it.limits.dailyLimitMinutes + 15).coerceAtMost(Limits.MAX_LIMIT_MINUTES))) }
                    }
                }
            )
            // 2.7.0: the usual amounts in one tap.
            RowDivider(inset = false)
            LimitPresets(limits.dailyLimitMinutes) { m -> FamilyActions.edit { it.copy(limits = it.limits.copy(dailyLimitMinutes = m)) } }
        }

        // 2.7.0: a different limit on Saturday and Sunday.
        InsetGroup(header = stringResource(R.string.limits_weekend_header), footer = stringResource(R.string.limits_weekend_footer)) {
            val separate = limits.weekendLimitMinutes != Limits.SAME_AS_WEEKDAY
            ToggleRow(
                title = stringResource(R.string.limits_weekend_toggle),
                icon = Icons.Outlined.Weekend,
                checked = separate,
                onCheckedChange = { on ->
                    FamilyActions.edit {
                        val weekend = if (on) (it.limits.dailyLimitMinutes + 60).coerceAtMost(Limits.MAX_LIMIT_MINUTES) else Limits.SAME_AS_WEEKDAY
                        it.copy(limits = it.limits.copy(weekendLimitMinutes = weekend))
                    }
                }
            )
            if (separate) {
                RowDivider()
                val w = limits.weekendLimitMinutes
                GroupRow(
                    title = stringResource(R.string.limits_weekend_title),
                    value = if (w == 0) stringResource(R.string.limits_none) else formatMinutes(w),
                    trailing = {
                        Spacer(Modifier.width(8.dp))
                        StepButton(Icons.Outlined.Remove, stringResource(R.string.a11y_decrease), enabled = w > 0) {
                            FamilyActions.edit { it.copy(limits = it.limits.copy(weekendLimitMinutes = (it.limits.weekendLimitMinutes - 15).coerceAtLeast(0))) }
                        }
                        Spacer(Modifier.width(6.dp))
                        StepButton(Icons.Outlined.Add, stringResource(R.string.a11y_increase), enabled = w < Limits.MAX_LIMIT_MINUTES) {
                            FamilyActions.edit { it.copy(limits = it.limits.copy(weekendLimitMinutes = (it.limits.weekendLimitMinutes + 15).coerceAtMost(Limits.MAX_LIMIT_MINUTES))) }
                        }
                    }
                )
                RowDivider(inset = false)
                LimitPresets(w) { m -> FamilyActions.edit { it.copy(limits = it.limits.copy(weekendLimitMinutes = m)) } }
            }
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
                // 2.7.0: Friday and Saturday nights can be free.
                RowDivider(inset = false)
                ToggleRow(
                    title = stringResource(R.string.limits_downtime_weekends),
                    subtitle = stringResource(R.string.limits_downtime_weekends_sub),
                    checked = limits.downtimeWeekends,
                    onCheckedChange = { on -> FamilyActions.edit { it.copy(limits = it.limits.copy(downtimeWeekends = on)) } }
                )
            }
        }

        // 2.10.1: school time. Weekdays only, an extra rule on top of the limit and the downtime.
        InsetGroup(header = stringResource(R.string.school101_header), footer = stringResource(R.string.school101_footer)) {
            ToggleRow(
                title = stringResource(R.string.school101_toggle),
                subtitle = stringResource(R.string.school101_toggle_sub),
                icon = Icons.Outlined.School,
                checked = limits.school.enabled,
                onCheckedChange = { on ->
                    FamilyActions.edit { it.copy(limits = it.limits.copy(school = it.limits.school.copy(enabled = on))) }
                }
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
            }
        }

        if (limits.school.enabled) {
            InsetGroup(
                header = stringResource(R.string.school101_categories_header),
                footer = stringResource(R.string.school101_categories_footer)
            ) {
                AppCategory.entries.forEachIndexed { i, category ->
                    if (i > 0) RowDivider(inset = false)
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

/** 2.7.0: 1, 1½, 2 and 3 hours as chips; the selected one matches the current limit. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun LimitPresets(current: Int, onPick: (Int) -> Unit) {
    androidx.compose.foundation.layout.FlowRow(
        modifier = Modifier.padding(horizontal = Sf.rowPadding, vertical = 12.dp),
        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)
    ) {
        listOf(60, 90, 120, 180).forEach { m ->
            com.childsafety.engine.ui.components.GlassChip(formatMinutes(m), selected = current == m, onClick = { onPick(m) })
        }
    }
}

/**
 * 2.10.1: a starting point by age. The row says the daily limit and the bedtime; the dialog lists
 * every value the preset will write before anything changes, and says what it leaves alone.
 */
@Composable
private fun AgePresetSection(state: FamilyState) {
    var confirm by remember { mutableStateOf<AgePreset?>(null) }
    InsetGroup(
        header = stringResource(R.string.school101_preset_header),
        footer = stringResource(R.string.school101_preset_footer)
    ) {
        AgePreset.entries.forEachIndexed { i, preset ->
            if (i > 0) RowDivider(inset = false)
            GroupRow(
                title = stringResource(presetTitle(preset)),
                subtitle = stringResource(
                    R.string.school101_preset_row_sub,
                    formatMinutes(preset.dailyMinutes),
                    formatClock(preset.bedtimeStart)
                ),
                showChevron = true,
                onClick = { confirm = preset }
            )
        }
    }

    val picked = confirm
    if (picked != null) {
        // Everything below is worked out before the dialog opens, so the parent sees the outcome first.
        val dailyLine = stringResource(R.string.school101_preset_change_daily, formatMinutes(picked.dailyMinutes))
        val bedtimeLine = stringResource(
            R.string.school101_preset_change_bedtime,
            formatClock(picked.bedtimeStart),
            formatClock(picked.bedtimeEnd)
        )
        // The preset keeps the parent's own school window and only switches it on.
        val schoolLine = stringResource(
            R.string.school101_preset_change_school,
            formatClock(state.limits.school.startMinute),
            formatClock(state.limits.school.endMinute)
        )
        val blockedNames = picked.blocked.sortedBy { it.ordinal }.map { appCategoryLabel(it) }.joinToString(", ")
        val blockedLine = if (picked.blocked.isEmpty()) stringResource(R.string.school101_preset_change_blocked_none)
        else stringResource(R.string.school101_preset_change_blocked, blockedNames)
        val protectionLine = stringResource(
            R.string.school101_preset_change_protection,
            stringResource(frequencyTitle(picked.frequency))
        )
        val changes = listOf(dailyLine, bedtimeLine, schoolLine, blockedLine, protectionLine)

        AlertDialog(
            onDismissRequest = { confirm = null },
            containerColor = SfPalette.Sheet,
            title = { Text(stringResource(presetTitle(picked))) },
            text = {
                androidx.compose.foundation.layout.Column(
                    verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)
                ) {
                    changes.forEach { line ->
                        Text(line, style = MaterialTheme.typography.bodyMedium, color = Sf.colors.ink)
                    }
                    Text(
                        stringResource(R.string.school101_preset_keeps),
                        style = MaterialTheme.typography.bodySmall,
                        color = Sf.colors.secondary
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    FamilyActions.edit { it.copy(limits = picked.applyTo(it.limits)) }
                    FamilyActions.updateProtection(picked.applyTo(state.protection))
                }) { Text(stringResource(R.string.school101_preset_apply), color = Sf.colors.accent) }
            },
            dismissButton = {
                TextButton(onClick = { confirm = null }) {
                    Text(stringResource(R.string.action_cancel), color = Sf.colors.secondary)
                }
            }
        )
    }
}

private fun presetTitle(p: AgePreset): Int = when (p) {
    AgePreset.AGE_6_9 -> R.string.school101_preset_6_9
    AgePreset.AGE_10_12 -> R.string.school101_preset_10_12
    AgePreset.AGE_13_15 -> R.string.school101_preset_13_15
    AgePreset.AGE_16_PLUS -> R.string.school101_preset_16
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

/**
 * Always-allowed apps. 2.17.0: on the parent's phone the list is the child's own apps (the
 * `app_list` it already sends), saved as `allowedApps` in the limits; a child app older than
 * 2.17.0 cannot take that list, so the picker says so instead of saving something that would be
 * ignored. On the child's phone (local fallback for an older parent app) it lists this phone's apps.
 */
@Composable
internal fun AlwaysAllowedPicker(state: FamilyState, actions: AppActions, onDone: () -> Unit, backLabel: String) {
    val remote = state.role == DeviceRole.PARENT
    var local by remember { mutableStateOf<List<AppUsage>?>(null) }
    if (!remote) LaunchedEffect(Unit) { local = actions.launchableApps() }
    val childTakesList = com.childsafety.engine.family.Caps.ALLOWED_APPS in state.childCaps

    Page(
        title = stringResource(R.string.limits_allowed_title),
        subtitle = stringResource(R.string.limits_allowed_footer),
        backLabel = backLabel,
        onBack = onDone
    ) {
        if (remote) ApplyStatusLine(state, RemoteArea.LIMITS)
        if (remote && !childTakesList) {
            InsetGroup {
                Text(
                    stringResource(R.string.rc17_allowed_needs_update),
                    style = MaterialTheme.typography.bodyLarge,
                    color = Sf.colors.ink,
                    modifier = Modifier.padding(Sf.rowPadding)
                )
            }
        } else AllowedList(state, remote, local)
    }
}

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.AllowedList(state: FamilyState, remote: Boolean, local: List<AppUsage>?) {
    val list: List<Pair<String, String>>? = if (remote) state.childApps.map { it.packageName to it.label }
    else local?.map { it.packageName to it.label }
    if (remote) {
        InsetGroup {
            GroupRow(
                title = stringResource(R.string.rc17_allowed_refresh),
                icon = Icons.Outlined.Apps,
                showChevron = true,
                onClick = { FamilyActions.requestAppList() }
            )
        }
    }
    InsetGroup {
        if (list == null) {
            GroupRow(title = stringResource(R.string.loading))
        } else if (list.isEmpty()) {
            GroupRow(title = stringResource(R.string.rc17_allowed_empty))
        } else {
            list.forEachIndexed { i, (pkg, label) ->
                if (i > 0) RowDivider(inset = false)
                val checked = pkg in state.limits.alwaysAllowed
                GroupRow(
                    title = label,
                    onClick = {
                        FamilyActions.edit {
                            val set = if (checked) it.limits.alwaysAllowed - pkg else it.limits.alwaysAllowed + pkg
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
