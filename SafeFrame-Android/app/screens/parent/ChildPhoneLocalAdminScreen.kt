package com.childsafety.engine.ui.parent

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.AdminPanelSettings
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PrivacyTip
import androidx.compose.material.icons.outlined.QueryStats
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Vibration
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.BuildConfig
import com.childsafety.engine.R
import com.childsafety.engine.family.Caps
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.sync.FamilyActions
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.ui.AppActions
import com.childsafety.engine.ui.child.TransparencyScreen
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.Page
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.components.ToggleRow
import com.childsafety.engine.ui.components.rememberReduceMotion
import com.childsafety.engine.ui.components.statusSwapTransform
import com.childsafety.engine.ui.pairing.ChildPairingScreen
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfIcons
import com.childsafety.engine.ui.theme.SfPalette

private enum class AdminPage { MAIN, SCREEN, PIN, PAIRING, TRANSPARENCY, PRIVACY, RELAY, LEDGER, INTEGRITY, ALLOWED }

/**
 * 2.17.0, child's phone: the PIN-protected area that replaced the parent tabs. The rules (limits,
 * protection, agreement, the child phone's settings) are set on the parent's phone; only what is
 * bound to this phone stays here, each for a reason (docs/changelogs/android/v2.17.0.md):
 * - Android permissions and system dialogs (usage access, overlay, notifications, battery,
 *   location, keyboard, uninstall protection, screen capture, the DNS filter's VPN consent);
 * - recovery: pairing, PIN change, wiping this phone (the parent's phone may be lost);
 * - this phone's own diagnostics, Decision Ledger and Integrity screens;
 * - one offline lever (+15 minutes), for when the parent's phone cannot reach this one;
 * - the moved settings, only while no parent app that manages them has said hello (older parent).
 * Leaving the app locks it again (AppRoot).
 */
@Composable
fun ChildAdminScreen(state: FamilyState, actions: AppActions, onLeave: () -> Unit) {
    var page by rememberSaveable { mutableStateOf(AdminPage.MAIN) }
    val back = { page = AdminPage.MAIN }
    val label = stringResource(R.string.parent_mode_title)
    val managed = Caps.parentManagesChild(state.parentCaps)
    if (page != AdminPage.MAIN) BackHandler(onBack = back)
    when (page) {
        AdminPage.SCREEN -> { ScreenProtectionScreen(actions, onBack = back, backLabel = label, chooseDns = !managed); return }
        AdminPage.PIN -> { ChangePinScreen(actions, onDone = back, backLabel = label); return }
        AdminPage.PAIRING -> { ChildPairingScreen(actions, onClose = back); return }
        AdminPage.TRANSPARENCY -> { TransparencyScreen(state, backLabel = label, onBack = back); return }
        AdminPage.PRIVACY -> { PrivacyScreen(onBack = back); return }
        AdminPage.RELAY -> { RelayTransparencyScreen(onBack = back); return }
        AdminPage.LEDGER -> { LedgerScreen(onClose = back); return }
        AdminPage.INTEGRITY -> { IntegrityScreen(onClose = back); return }
        AdminPage.ALLOWED -> { AlwaysAllowedPicker(state, actions, onDone = back, backLabel = label); return }
        AdminPage.MAIN -> Unit
    }

    val permissions by actions.permissions.collectAsStateWithLifecycle()
    val screenOn by actions.screenProtectionRunning.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { actions.refresh() }
    var confirmWipe by rememberSaveable { mutableStateOf(false) }
    var plusDone by rememberSaveable { mutableStateOf(false) }
    val ok = stringResource(R.string.rc17_dev_ok)
    val missing = stringResource(R.string.rc17_dev_missing)
    fun v(b: Boolean) = if (b) ok else missing

    Page(title = label, subtitle = stringResource(R.string.rc17_admin_subtitle)) {
        // Who manages this phone, and since when we have heard from them.
        InsetGroup {
            val seen = state.parentSeenAt.takeIf { it > 0 }?.let { relativeTime(it) }
            GroupRow(
                title = stringResource(if (managed) R.string.rc17_admin_managed else R.string.rc17_admin_managed_old),
                subtitle = when {
                    !FamilySync.isPaired -> stringResource(R.string.pairing_row_off)
                    seen != null -> stringResource(R.string.rc17_admin_seen, seen)
                    else -> stringResource(R.string.rc17_admin_managed_sub)
                },
                icon = SfIcons.Phone,
                iconTint = if (managed) Sf.colors.ok else Sf.colors.attention
            )
        }

        // Android permissions: only this phone can grant them.
        InsetGroup(header = stringResource(R.string.rc17_admin_perms_header), footer = stringResource(R.string.rc17_admin_perms_footer)) {
            GroupRow(
                title = stringResource(R.string.screen_title),
                subtitle = stringResource(R.string.settings_screen_sub),
                value = stringResource(if (screenOn) R.string.state_on else R.string.state_off),
                icon = Icons.Outlined.Shield,
                iconTint = if (state.protection.enabled && !screenOn) Sf.colors.attention else null,
                showChevron = true,
                onClick = { page = AdminPage.SCREEN }
            )
            RowDivider()
            GroupRow(
                title = stringResource(R.string.perm_usage_title), value = v(permissions.usageAccess), icon = Icons.Outlined.QueryStats,
                iconTint = if (!permissions.usageAccess) Sf.colors.attention else null, showChevron = true,
                onClick = actions::openUsageAccessSettings
            )
            RowDivider()
            GroupRow(
                title = stringResource(R.string.perm_overlay_title), value = v(permissions.overlay), icon = Icons.Outlined.Layers,
                iconTint = if (!permissions.overlay) Sf.colors.attention else null, showChevron = true,
                onClick = actions::openOverlaySettings
            )
            RowDivider()
            GroupRow(
                title = stringResource(R.string.perm_notifications_title), value = v(permissions.notifications), icon = Icons.Outlined.Notifications,
                iconTint = if (!permissions.notifications) Sf.colors.attention else null, showChevron = true,
                onClick = actions::requestNotifications
            )
            RowDivider()
            GroupRow(
                title = stringResource(R.string.settings_location),
                value = when {
                    permissions.locationAlways -> stringResource(R.string.settings_location_on)
                    permissions.location -> stringResource(R.string.settings_location_foreground)
                    else -> stringResource(R.string.state_off)
                },
                icon = SfIcons.Pin,
                showChevron = true,
                onClick = actions::requestLocation
            )
            RowDivider()
            // Device admin needs the system dialog to switch on; switching off is behind this PIN.
            ToggleRow(
                title = stringResource(R.string.protect_title),
                subtitle = stringResource(R.string.settings_protect_sub),
                icon = Icons.Outlined.AdminPanelSettings,
                checked = permissions.uninstallProtection,
                onCheckedChange = { on -> if (on) actions.requestUninstallProtection() else actions.disableUninstallProtection() }
            )
        }

        // The keyboard's rows together: enabled, the active one, and its own typing settings.
        InsetGroup(header = stringResource(R.string.rc17_admin_keyboard_header)) {
            GroupRow(
                title = stringResource(R.string.settings_keyboard), value = v(permissions.keyboardEnabled), icon = Icons.Outlined.Keyboard,
                iconTint = if (!permissions.keyboardEnabled) Sf.colors.attention else null, showChevron = true,
                onClick = actions::openKeyboardSettings
            )
            RowDivider()
            GroupRow(
                title = stringResource(R.string.perm_keyboard_default_title),
                subtitle = stringResource(R.string.onb2_why_keyboard_default),
                value = v(permissions.keyboardSelected),
                icon = Icons.Outlined.CheckCircle,
                iconTint = if (!permissions.keyboardSelected) Sf.colors.attention else Sf.colors.ok,
                showChevron = true,
                onClick = actions::openKeyboardPicker
            )
            RowDivider()
            // 2.15.0: the keyboard's own typing settings, local to this phone (also on the keyboard's gear).
            val ctx = LocalContext.current
            GroupRow(
                title = stringResource(R.string.settings_keyboard_prefs),
                subtitle = stringResource(R.string.settings_keyboard_prefs_sub),
                icon = SfIcons.Gear,
                showChevron = true,
                onClick = {
                    runCatching { ctx.startActivity(android.content.Intent(ctx, com.childsafety.engine.keyboard.KeyboardSettingsActivity::class.java)) }
                }
            )
        }

        // The one lever that must work without the parent's phone.
        InsetGroup(header = stringResource(R.string.rc17_admin_offline_header), footer = stringResource(R.string.rc17_admin_offline_footer)) {
            // The confirmation line unfolds in place once, so the tap's result is noticed (2.19 motion rule).
            val reduceMotion = rememberReduceMotion()
            AnimatedContent(
                targetState = plusDone,
                transitionSpec = { statusSwapTransform(reduceMotion) },
                label = "plus15Confirmation"
            ) { done ->
                GroupRow(
                    title = stringResource(R.string.rc17_admin_plus15),
                    subtitle = if (done) stringResource(R.string.rc17_admin_plus15_done) else null,
                    icon = SfIcons.Plus,
                    onClick = { FamilyActions.quick(FamilyActions.Quick.PLUS_15); plusDone = true }
                )
            }
        }

        // Per-app time stays on this phone (PRIVACY.md): it is shown here, never sent.
        val usage by actions.usage.collectAsStateWithLifecycle()
        if (usage.apps.isNotEmpty()) {
            InsetGroup(header = stringResource(R.string.rc17_admin_today_header), footer = stringResource(R.string.rc17_admin_today_footer)) {
                usage.apps.take(5).forEachIndexed { i, app ->
                    if (i > 0) RowDivider(inset = false)
                    GroupRow(title = app.label, value = com.childsafety.engine.ui.formatMinutes(app.minutes))
                }
            }
        }

        // An older parent app cannot set these remotely yet: they stay here until it can.
        if (!managed) {
            InsetGroup(header = stringResource(R.string.rc17_admin_fallback_header), footer = stringResource(R.string.rc17_admin_fallback_footer)) {
                ToggleRow(
                    title = stringResource(R.string.settings_nudges),
                    subtitle = stringResource(R.string.settings_nudges_sub),
                    icon = Icons.Outlined.Keyboard,
                    checked = state.keyboardNudges,
                    onCheckedChange = { on -> FamilyStore.update { it.copy(keyboardNudges = on, childSettings = it.childSettings.copy(keyboardNudges = on)) } }
                )
                RowDivider()
                ToggleRow(
                    title = stringResource(R.string.settings_haptics),
                    subtitle = stringResource(R.string.settings_haptics_sub),
                    icon = Icons.Outlined.Vibration,
                    checked = state.haptics,
                    onCheckedChange = { on -> FamilyStore.update { it.copy(haptics = on, childSettings = it.childSettings.copy(haptics = on)) } }
                )
                RowDivider()
                val context = LocalContext.current
                var showConfidence by remember { mutableStateOf(com.childsafety.engine.overlay.OverlayDebug.showConfidence(context)) }
                ToggleRow(
                    title = stringResource(R.string.settings_debug_confidence),
                    subtitle = stringResource(R.string.settings_debug_confidence_sub),
                    icon = Icons.Outlined.BugReport,
                    checked = showConfidence,
                    onCheckedChange = { on -> com.childsafety.engine.overlay.OverlayDebug.setShowConfidence(context, on); showConfidence = on }
                )
                RowDivider()
                GroupRow(
                    title = stringResource(R.string.settings_debug_detections),
                    subtitle = stringResource(R.string.settings_debug_detections_sub),
                    icon = Icons.Outlined.CloudUpload,
                    value = stringResource(R.string.transparency_detection_log_always)
                )
                RowDivider()
                GroupRow(
                    title = stringResource(R.string.limits_allowed_title),
                    icon = Icons.Outlined.Apps,
                    value = androidx.compose.ui.res.pluralStringResource(R.plurals.apps, state.limits.alwaysAllowed.size, state.limits.alwaysAllowed.size),
                    showChevron = true,
                    onClick = { page = AdminPage.ALLOWED }
                )
            }
        }

        // Recovery: works even when the parent's phone is lost.
        InsetGroup(header = stringResource(R.string.rc17_admin_device_header), footer = stringResource(R.string.rc17_admin_device_footer)) {
            GroupRow(
                title = stringResource(R.string.pairing_row),
                subtitle = stringResource(if (FamilySync.isPaired) R.string.pairing_row_on else R.string.pairing_row_off),
                icon = Icons.Outlined.Link,
                showChevron = true,
                onClick = { page = AdminPage.PAIRING }
            )
            RowDivider()
            GroupRow(title = stringResource(R.string.change_pin_title), icon = Icons.Outlined.Lock, showChevron = true, onClick = { page = AdminPage.PIN })
            RowDivider()
            GroupRow(
                title = stringResource(R.string.settings_wipe),
                icon = Icons.Outlined.DeleteOutline,
                iconTint = Sf.colors.serious,
                titleColor = Sf.colors.serious,
                onClick = { confirmWipe = true }
            )
        }

        DiagnosticsSection(state)

        InsetGroup(header = stringResource(R.string.comp10_header), footer = stringResource(R.string.comp10_footer)) {
            GroupRow(title = stringResource(R.string.comp10_ledger_row), subtitle = stringResource(R.string.comp10_ledger_sub), icon = Icons.Outlined.GridView, showChevron = true, onClick = { page = AdminPage.LEDGER })
            RowDivider()
            GroupRow(title = stringResource(R.string.comp10_integrity_row), subtitle = stringResource(R.string.comp10_integrity_sub), icon = Icons.Outlined.VerifiedUser, showChevron = true, onClick = { page = AdminPage.INTEGRITY })
        }

        InsetGroup(header = stringResource(R.string.settings_privacy_header)) {
            GroupRow(title = stringResource(R.string.tab_transparency_long), icon = Icons.Outlined.Visibility, showChevron = true, onClick = { page = AdminPage.TRANSPARENCY })
            RowDivider()
            GroupRow(title = stringResource(R.string.parent28_relay_row), icon = Icons.Outlined.CloudDone, showChevron = true, onClick = { page = AdminPage.RELAY })
            RowDivider()
            GroupRow(title = stringResource(R.string.rc17_admin_privacy_row), icon = Icons.Outlined.PrivacyTip, showChevron = true, onClick = { page = AdminPage.PRIVACY })
        }

        InsetGroup {
            GroupRow(title = stringResource(R.string.settings_leave_parent), icon = Icons.AutoMirrored.Outlined.Logout, onClick = onLeave)
        }

        Text(
            stringResource(R.string.settings_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
            style = MaterialTheme.typography.bodySmall,
            color = Sf.colors.secondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
        )
        // 2.18.1: the self-update right away instead of waiting for the next opening or background run.
        val updateContext = androidx.compose.ui.platform.LocalContext.current
        Text(
            stringResource(R.string.update_check),
            style = MaterialTheme.typography.bodySmall,
            color = Sf.colors.ink,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().clickable { com.childsafety.engine.update.AppUpdater.checkNow(updateContext) }.padding(vertical = 10.dp)
        )
    }

    if (confirmWipe) {
        AlertDialog(
            onDismissRequest = { confirmWipe = false },
            containerColor = SfPalette.Sheet,
            title = { Text(stringResource(R.string.wipe_title)) },
            text = { Text(stringResource(R.string.wipe_body)) },
            confirmButton = {
                TextButton(onClick = { confirmWipe = false; actions.wipeAllData() }) { Text(stringResource(R.string.wipe_confirm), color = Sf.colors.serious) }
            },
            dismissButton = {
                TextButton(onClick = { confirmWipe = false }) { Text(stringResource(R.string.action_cancel), color = Sf.colors.secondary) }
            }
        )
    }
}
