package com.childsafety.engine.ui.parent

import com.childsafety.engine.ui.theme.SfIcons
import com.childsafety.engine.ui.pairing.ParentPairingScreen
import com.childsafety.engine.ui.pairing.ChildPairingScreen
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.ui.theme.SfPalette
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DoNotDisturbOn
import androidx.compose.material.icons.outlined.NotificationImportant
import androidx.compose.material.icons.outlined.Vibration
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PrivacyTip
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.TipsAndUpdates
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.BuildConfig
import com.childsafety.engine.R
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.ui.AppActions
import com.childsafety.engine.ui.child.TransparencyScreen
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.Page
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.components.ToggleRow
import com.childsafety.engine.ui.theme.Sf

private enum class SettingsPage { MAIN, SCREEN, PIN, PRIVACY, TRANSPARENCY, PAIRING, CODE }

@Composable
fun SettingsScreen(state: FamilyState, actions: AppActions, onLeaveParentMode: (() -> Unit)?) {
    var page by rememberSaveable { mutableStateOf(SettingsPage.MAIN) }
    var restoreCode by remember { mutableStateOf("") } // never into saved state
    val back = { page = SettingsPage.MAIN }
    val settingsLabel = stringResource(R.string.tab_settings)
    if (page != SettingsPage.MAIN) BackHandler(onBack = back)
    when (page) {
        SettingsPage.SCREEN -> { ScreenProtectionScreen(actions, onBack = back); return }
        SettingsPage.PIN -> { ChangePinScreen(actions, onDone = back, backLabel = settingsLabel); return }
        SettingsPage.PRIVACY -> { PrivacyScreen(onBack = back); return }
        SettingsPage.TRANSPARENCY -> { TransparencyScreen(state, backLabel = settingsLabel, onBack = back); return }
        SettingsPage.PAIRING -> {
            if (state.role == DeviceRole.CHILD) ChildPairingScreen(actions, onClose = back) else ParentPairingScreen(onClose = back)
            return
        }
        SettingsPage.CODE -> { BackupCodeScreen(restoreCode, onDone = { restoreCode = ""; back() }); return }
        SettingsPage.MAIN -> Unit
    }

    val permissions by actions.permissions.collectAsStateWithLifecycle()
    val screenOn by actions.screenProtectionRunning.collectAsStateWithLifecycle()
    var editName by rememberSaveable { mutableStateOf(false) }
    var confirmWipe by rememberSaveable { mutableStateOf(false) }
    val on = stringResource(R.string.state_on)
    val off = stringResource(R.string.state_off)

    Page(title = settingsLabel) {
        InsetGroup {
            GroupRow(
                title = stringResource(R.string.settings_child_name),
                value = state.childName.ifBlank { "—" },
                icon = Icons.Outlined.Edit,
                showChevron = true,
                onClick = { editName = true }
            )
            RowDivider()
            GroupRow(
                title = stringResource(R.string.settings_device),
                value = stringResource(if (state.role == DeviceRole.CHILD) R.string.role_child_short else R.string.role_parent_short),
                icon = Icons.Outlined.TipsAndUpdates
            )
        }

        InsetGroup {
            GroupRow(
                title = stringResource(R.string.pairing_row),
                subtitle = stringResource(if (FamilySync.isPaired) R.string.pairing_row_on else R.string.pairing_row_off),
                icon = SfIcons.Phone,
                showChevron = true,
                onClick = { page = SettingsPage.PAIRING }
            )
        }

        if (state.role == DeviceRole.CHILD) {
            InsetGroup(header = stringResource(R.string.settings_protection_header), footer = stringResource(R.string.settings_keyboard_footer)) {
                GroupRow(
                    title = stringResource(R.string.settings_keyboard),
                    value = if (permissions.keyboardEnabled) on else off,
                    icon = Icons.Outlined.Keyboard,
                    showChevron = true,
                    onClick = actions::openKeyboardSettings
                )
                RowDivider()
                ToggleRow(
                    title = stringResource(R.string.settings_nudges),
                    subtitle = stringResource(R.string.settings_nudges_sub),
                    checked = state.keyboardNudges,
                    onCheckedChange = { v -> FamilyStore.update { it.copy(keyboardNudges = v) } }
                )
                RowDivider(inset = false)
                GroupRow(
                    title = stringResource(R.string.screen_title),
                    subtitle = stringResource(R.string.settings_screen_sub),
                    value = if (screenOn) on else off,
                    icon = Icons.Outlined.Shield,
                    showChevron = true,
                    onClick = { page = SettingsPage.SCREEN }
                )
                RowDivider(inset = false)
                // Debug: the black plates show how sure the model was (this phone only).
                val context = androidx.compose.ui.platform.LocalContext.current
                var showConfidence by remember { mutableStateOf(com.childsafety.engine.overlay.OverlayDebug.showConfidence(context)) }
                ToggleRow(
                    title = stringResource(R.string.settings_debug_confidence),
                    subtitle = stringResource(R.string.settings_debug_confidence_sub),
                    checked = showConfidence,
                    onCheckedChange = { v ->
                        com.childsafety.engine.overlay.OverlayDebug.setShowConfidence(context, v)
                        showConfidence = v
                    }
                )
                RowDivider(inset = false)
                // Debug: scores (numbers only) to our relay for tuning the threshold.
                var sendDetections by remember { mutableStateOf(com.childsafety.engine.telemetry.DetectionLog.isEnabled(context)) }
                ToggleRow(
                    title = stringResource(R.string.settings_debug_detections),
                    subtitle = if (!sendDetections) stringResource(R.string.settings_debug_detections_sub) else {
                        val st by com.childsafety.engine.telemetry.DetectionLog.status.collectAsStateWithLifecycle()
                        when {
                            st.failing -> stringResource(R.string.settings_debug_detections_failing, st.pending)
                            st.lastSentAt > 0L -> stringResource(
                                R.string.settings_debug_detections_status, st.sent,
                                java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(st.lastSentAt))
                            )
                            else -> stringResource(R.string.settings_debug_detections_waiting)
                        }
                    },
                    checked = sendDetections,
                    onCheckedChange = { v ->
                        com.childsafety.engine.telemetry.DetectionLog.setEnabled(context, v)
                        sendDetections = v
                    }
                )
                RowDivider(inset = false)
                GroupRow(
                    title = stringResource(R.string.settings_location),
                    value = when {
                        permissions.locationAlways -> stringResource(R.string.settings_location_on)
                        permissions.location -> stringResource(R.string.settings_location_foreground)
                        else -> off
                    },
                    icon = SfIcons.Pin,
                    showChevron = true,
                    onClick = actions::requestLocation
                )
                RowDivider(inset = false)
                // Only reachable in the parent view (PIN), so turning it off here is allowed.
                ToggleRow(
                    title = stringResource(R.string.protect_title),
                    subtitle = stringResource(R.string.settings_protect_sub),
                    checked = permissions.uninstallProtection,
                    onCheckedChange = { on -> if (on) actions.requestUninstallProtection() else actions.disableUninstallProtection() }
                )
            }
        }

        // 2.7.0: when signals may ring on the parent's phone. High-risk ones always do.
        if (state.role == DeviceRole.PARENT) {
            InsetGroup(header = stringResource(R.string.settings_notify_header), footer = stringResource(R.string.settings_notify_footer)) {
                ToggleRow(
                    title = stringResource(R.string.settings_quiet_hours),
                    subtitle = stringResource(R.string.settings_quiet_hours_sub),
                    icon = Icons.Outlined.DoNotDisturbOn,
                    checked = state.notify.quietHours,
                    onCheckedChange = { v -> FamilyStore.update { it.copy(notify = it.notify.copy(quietHours = v)) } }
                )
                RowDivider()
                ToggleRow(
                    title = stringResource(R.string.settings_only_high),
                    subtitle = stringResource(R.string.settings_only_high_sub),
                    icon = Icons.Outlined.NotificationImportant,
                    checked = state.notify.onlyHigh,
                    onCheckedChange = { v -> FamilyStore.update { it.copy(notify = it.notify.copy(onlyHigh = v)) } }
                )
            }
        }

        InsetGroup {
            ToggleRow(
                title = stringResource(R.string.settings_haptics),
                subtitle = stringResource(R.string.settings_haptics_sub),
                icon = Icons.Outlined.Vibration,
                checked = state.haptics,
                onCheckedChange = { v -> FamilyStore.update { it.copy(haptics = v) } }
            )
        }

        if (state.role == DeviceRole.PARENT) AccountSection(onShowCode = { restoreCode = it; page = SettingsPage.CODE })

        DiagnosticsSection(state)

        InsetGroup(header = stringResource(R.string.settings_access_header), footer = stringResource(R.string.settings_access_footer)) {
            GroupRow(
                title = stringResource(R.string.change_pin_title),
                icon = Icons.Outlined.Lock,
                showChevron = true,
                onClick = { page = SettingsPage.PIN }
            )
        }

        InsetGroup(header = stringResource(R.string.settings_privacy_header)) {
            GroupRow(
                title = stringResource(R.string.tab_transparency_long),
                icon = Icons.Outlined.Visibility,
                showChevron = true,
                onClick = { page = SettingsPage.TRANSPARENCY }
            )
            RowDivider()
            GroupRow(
                title = stringResource(R.string.privacy_title),
                icon = Icons.Outlined.PrivacyTip,
                showChevron = true,
                onClick = { page = SettingsPage.PRIVACY }
            )
            RowDivider()
            GroupRow(
                title = stringResource(R.string.settings_wipe),
                icon = Icons.Outlined.DeleteOutline,
                iconTint = Sf.colors.serious,
                titleColor = Sf.colors.serious,
                onClick = { confirmWipe = true }
            )
        }

        if (onLeaveParentMode != null) {
            InsetGroup {
                GroupRow(
                    title = stringResource(R.string.settings_leave_parent),
                    icon = Icons.AutoMirrored.Outlined.Logout,
                    onClick = onLeaveParentMode
                )
            }
        }

        Text(
            stringResource(R.string.settings_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
            style = MaterialTheme.typography.bodySmall,
            color = Sf.colors.secondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
        )
    }

    if (editName) {
        var name by rememberSaveable { mutableStateOf(state.childName) }
        AlertDialog(
            onDismissRequest = { editName = false },
            containerColor = SfPalette.Sheet,
            title = { Text(stringResource(R.string.settings_child_name)) },
            text = { OutlinedTextField(value = name, onValueChange = { name = it.take(30) }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = { FamilyStore.update { it.copy(childName = com.childsafety.engine.family.cleanChildName(name)) }; editName = false }) {
                    Text(stringResource(R.string.action_save), color = Sf.colors.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { editName = false }) { Text(stringResource(R.string.action_cancel), color = Sf.colors.secondary) }
            }
        )
    }

    if (confirmWipe) {
        AlertDialog(
            onDismissRequest = { confirmWipe = false },
            containerColor = SfPalette.Sheet,
            title = { Text(stringResource(R.string.wipe_title)) },
            text = { Text(stringResource(R.string.wipe_body)) },
            confirmButton = {
                TextButton(onClick = { confirmWipe = false; actions.wipeAllData() }) {
                    Text(stringResource(R.string.wipe_confirm), color = Sf.colors.serious)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmWipe = false }) { Text(stringResource(R.string.action_cancel), color = Sf.colors.secondary) }
            }
        )
    }
}

@Composable
fun PrivacyScreen(onBack: () -> Unit) {
    Page(
        title = stringResource(R.string.privacy_title),
        subtitle = stringResource(R.string.privacy_subtitle),
        backLabel = stringResource(R.string.tab_settings),
        onBack = onBack
    ) {
        val titles = androidx.compose.ui.res.stringArrayResource(R.array.privacy_titles)
        val bodies = androidx.compose.ui.res.stringArrayResource(R.array.privacy_bodies)
        titles.forEachIndexed { i, title ->
            InsetGroup(header = title) {
                Text(
                    bodies.getOrElse(i) { "" },
                    style = MaterialTheme.typography.bodyLarge,
                    color = Sf.colors.ink,
                    modifier = Modifier.padding(Sf.rowPadding)
                )
            }
        }
    }
}
