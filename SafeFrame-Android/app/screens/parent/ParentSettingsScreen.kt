package com.childsafety.engine.ui.parent

import com.childsafety.engine.ui.theme.SfIcons
import com.childsafety.engine.ui.pairing.ParentPairingScreen
import com.childsafety.engine.ui.pairing.ChildPairingScreen
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.ui.theme.SfPalette
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DoNotDisturbOn
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.NotificationImportant
import androidx.compose.material.icons.outlined.QueryStats
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Vibration
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PrivacyTip
import androidx.compose.material.icons.outlined.TipsAndUpdates
import androidx.compose.material.icons.outlined.Today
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import com.childsafety.engine.ui.components.PlateMark
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.components.ToggleRow
import com.childsafety.engine.ui.formatMinutes
import com.childsafety.engine.ui.theme.Sf

private enum class SettingsPage {
    MAIN, CHILD_PHONE, PIN, PRIVACY, TRANSPARENCY, PAIRING, CODE, RELAY,
    /** 4.0.0: the old top-level LIMITS tab and its two pickers, now under "Szabályok". */
    LIMITS, AI_PROTECTION, ALLOWED_APPS,
    /** 4.1.0 dispatcher demo: invite / remove the (simulated) dispatcher for the selected child. */
    DISPATCHER
}

/**
 * 4.0.0: Settings regrouped by intent – **Szabályok** (Korlátok, AI-védelem, Mindig engedélyezett;
 * the old LIMITS tab lives here now), **Család** (name, children, pairing, one child-phone
 * entrance), **Értesítések**, **Fiók és PIN**, **Adatvédelem**, and a collapsed **Haladó** group
 * for rarely used ones; "Minden adat törlése" is its own last row (4.0.3). Every existing action and FamilyActions call is preserved; this is
 * regrouping, not feature removal.
 */
@Composable
fun SettingsScreen(
    state: FamilyState,
    actions: AppActions,
    onLeaveParentMode: (() -> Unit)?,
    onAddChild: (() -> Unit)? = null
) {
    var page by rememberSaveable { mutableStateOf(SettingsPage.MAIN) }
    var restoreCode by remember { mutableStateOf("") } // never into saved state
    val back = { page = SettingsPage.MAIN }
    val settingsLabel = stringResource(R.string.tab_settings)
    val openAddChild = onAddChild ?: { page = SettingsPage.PAIRING }
    if (page != SettingsPage.MAIN) BackHandler(onBack = back)
    when (page) {
        SettingsPage.CHILD_PHONE -> { ChildPhoneScreen(state, onBack = back); return }
        SettingsPage.PIN -> { ChangePinScreen(actions, onDone = back, backLabel = settingsLabel); return }
        SettingsPage.PRIVACY -> { PrivacyScreen(onBack = back); return }
        SettingsPage.TRANSPARENCY -> { TransparencyScreen(state, backLabel = settingsLabel, onBack = back); return }
        SettingsPage.PAIRING -> {
            if (state.role == DeviceRole.CHILD) ChildPairingScreen(actions, onClose = back) else ParentPairingScreen(onClose = back)
            return
        }
        SettingsPage.CODE -> { BackupCodeScreen(restoreCode, onDone = { restoreCode = ""; back() }); return }
        SettingsPage.RELAY -> { RelayTransparencyScreen(onBack = back); return }
        SettingsPage.LIMITS -> {
            LimitsScreen(state, actions, onAddChild = openAddChild, backLabel = settingsLabel, onBack = back)
            return
        }
        SettingsPage.AI_PROTECTION -> {
            AiProtectionScreen(
                state,
                backLabel = settingsLabel,
                onBack = back,
                onAddChild = openAddChild,
                onChildSelected = actions::refresh
            )
            return
        }
        SettingsPage.ALLOWED_APPS -> {
            AlwaysAllowedPicker(state, actions, onDone = back, backLabel = settingsLabel)
            return
        }
        SettingsPage.DISPATCHER -> {
            DispatcherSettingsScreen(
                state, state.childName.ifBlank { stringResource(R.string.child_default_name) },
                backLabel = settingsLabel, onBack = back
            )
            return
        }
        SettingsPage.MAIN -> Unit
    }

    var editName by rememberSaveable { mutableStateOf(false) }
    var confirmWipe by rememberSaveable { mutableStateOf(false) }
    var advancedOpen by rememberSaveable { mutableStateOf(false) }
    // 2.8.0 (idea 116): the daily digest choice, stored on this phone ("sf_daily_digest").
    val digestContext = androidx.compose.ui.platform.LocalContext.current
    var digest by remember { mutableStateOf(DigestStore.isEnabled(digestContext)) }
    val isParent = state.role == DeviceRole.PARENT

    Page(
        title = settingsLabel,
        trailing = if (isParent) ({
            ParentChildAvatarCorner(state, onAddChild = openAddChild, onSelected = actions::refresh)
        }) else null
    ) {
        // --- Szabályok: limits, AI protection and always-allowed apps (parent phone). ---
        if (isParent) {
            InsetGroup(header = stringResource(R.string.settings_rules_header)) {
                GroupRow(
                    title = stringResource(R.string.tab_limits),
                    icon = Icons.Outlined.Timer,
                    value = if (state.limits.dailyLimitMinutes == 0) stringResource(R.string.limits_none)
                    else formatMinutes(state.limits.dailyLimitMinutes),
                    showChevron = true,
                    onClick = { page = SettingsPage.LIMITS }
                )
                RowDivider()
                val p = state.protection
                GroupRow(
                    title = stringResource(R.string.ai_title),
                    value = stringResource(if (p.enabled) R.string.state_on else R.string.state_off),
                    leading = { PlateMark() },
                    showChevron = true,
                    onClick = { page = SettingsPage.AI_PROTECTION }
                )
                RowDivider()
                GroupRow(
                    title = stringResource(R.string.limits_allowed_title),
                    icon = Icons.Outlined.Apps,
                    value = pluralStringResource(R.plurals.apps, state.limits.alwaysAllowed.size, state.limits.alwaysAllowed.size),
                    showChevron = true,
                    onClick = { page = SettingsPage.ALLOWED_APPS }
                )
            }
        }

        // --- Család: the child's name, the children, pairing, one child-phone entrance. ---
        InsetGroup(header = stringResource(R.string.settings_family_header)) {
            GroupRow(
                title = stringResource(R.string.settings_child_name),
                value = state.childName.ifBlank { "—" },
                icon = Icons.Outlined.Edit,
                showChevron = true,
                onClick = { editName = true }
            )
            if (!isParent) {
                RowDivider()
                GroupRow(
                    title = stringResource(R.string.pairing_row),
                    subtitle = stringResource(if (FamilySync.isPaired) R.string.pairing_row_on else R.string.pairing_row_off),
                    icon = SfIcons.Phone,
                    showChevron = true,
                    onClick = { page = SettingsPage.PAIRING }
                )
            }
        }
        // 4.1.0 dispatcher demo: the selected child's dispatcher (invite / remove).
        if (isParent && FamilySync.isPaired) {
            InsetGroup {
                GroupRow(
                    title = stringResource(R.string.dispatcher_settings_row),
                    icon = SfIcons.Pin,
                    value = stringResource(if (state.dispatcherMemberId != null) R.string.state_on else R.string.state_off),
                    showChevron = true,
                    onClick = { page = SettingsPage.DISPATCHER }
                )
            }
        }
        // 2.18.0: add another child (its own family) or remove the selected one.
        if (isParent) ChildrenSection(state, onAddChild = openAddChild)

        // 2.17.0: the one clear entrance to the child's phone (permissions checklist, switches).
        if (isParent) {
            InsetGroup(footer = stringResource(R.string.rc17_child_phone_footer)) {
                val todo = state.childDevice.needsAttention(state.protection.enabled, state.protection.familyDns.isNotBlank())
                GroupRow(
                    title = stringResource(R.string.rc17_child_phone_row),
                    subtitle = stringResource(R.string.rc17_child_phone_row_sub),
                    icon = SfIcons.Phone,
                    iconTint = if (todo.isNotEmpty()) Sf.colors.attention else null,
                    value = if (todo.isNotEmpty()) todo.size.toString() else null,
                    showChevron = true,
                    onClick = { page = SettingsPage.CHILD_PHONE }
                )
            }
        }

        // --- Értesítések: when signals may ring on the parent's phone. High-risk ones always do. ---
        if (isParent) {
            val quietContext = androidx.compose.ui.platform.LocalContext.current
            // 2.8.0 (idea 117): the local "sf_quiet_hours" pref is the source of truth. On the first
            // run it adopts the 2.7.0 preference instead of overwriting it; afterwards it wins.
            androidx.compose.runtime.LaunchedEffect(Unit) {
                val stored = QuietHoursStore.read(quietContext)
                if (stored == null) {
                    QuietHoursStore.setEnabled(quietContext, state.notify.quietHours)
                } else if (stored != state.notify.quietHours) {
                    FamilyStore.update { it.copy(notify = it.notify.copy(quietHours = stored)) }
                }
            }
            InsetGroup(header = stringResource(R.string.settings_notify_header), footer = stringResource(R.string.sd_notify_footer)) {
                // 2.8.0 (idea 117): 22:00–07:00, stored on this phone ("sf_quiet_hours") and
                // mirrored into the notification preference so the existing delivery honours it.
                ToggleRow(
                    title = stringResource(R.string.parent28_quiet_hours),
                    subtitle = stringResource(R.string.sd_quiet_hours_sub),
                    icon = Icons.Outlined.DoNotDisturbOn,
                    checked = state.notify.quietHours,
                    onCheckedChange = { v ->
                        QuietHoursStore.setEnabled(quietContext, v)
                        FamilyStore.update { it.copy(notify = it.notify.copy(quietHours = v)) }
                    }
                )
                RowDivider()
                ToggleRow(
                    title = stringResource(R.string.settings_only_high),
                    subtitle = stringResource(R.string.settings_only_high_sub),
                    icon = Icons.Outlined.NotificationImportant,
                    checked = state.notify.onlyHigh,
                    onCheckedChange = { v -> FamilyStore.update { it.copy(notify = it.notify.copy(onlyHigh = v)) } }
                )
                RowDivider()
                // 2.8.0 (idea 116): the daily digest. Stored on this phone; 3.7.6: ParentDigests
                // posts it at 20:00 while it is on.
                ToggleRow(
                    title = stringResource(R.string.parent28_digest),
                    subtitle = stringResource(R.string.sd_digest_sub),
                    icon = Icons.Outlined.Today,
                    checked = digest,
                    onCheckedChange = { v ->
                        digest = v
                        DigestStore.setEnabled(digestContext, v)
                        com.childsafety.engine.sync.ParentDigests.onDigestToggled(digestContext, v)
                    }
                )
            }
        }

        // --- Fiók és PIN: the Google restore account and the family PIN. ---
        if (isParent) AccountSection(onShowCode = { restoreCode = it; page = SettingsPage.CODE })
        InsetGroup(header = stringResource(R.string.settings_account_pin_header), footer = stringResource(R.string.settings_access_footer)) {
            GroupRow(
                title = stringResource(R.string.change_pin_title),
                icon = Icons.Outlined.Lock,
                showChevron = true,
                onClick = { page = SettingsPage.PIN }
            )
        }

        // --- Adatvédelem: what SafeFrame sees, what the relay keeps, the privacy text. ---
        InsetGroup(header = stringResource(R.string.settings_privacy_header)) {
            GroupRow(
                title = stringResource(R.string.tab_transparency_long),
                icon = Icons.Outlined.Visibility,
                showChevron = true,
                onClick = { page = SettingsPage.TRANSPARENCY }
            )
            RowDivider()
            // 2.8.0 (idea 130): what the relay keeps, in numbers, with where it can be switched off.
            GroupRow(
                title = stringResource(R.string.parent28_relay_row),
                icon = Icons.Outlined.CloudDone,
                showChevron = true,
                onClick = { page = SettingsPage.RELAY }
            )
            RowDivider()
            GroupRow(
                title = stringResource(R.string.privacy_title),
                icon = Icons.Outlined.PrivacyTip,
                showChevron = true,
                onClick = { page = SettingsPage.PRIVACY }
            )
        }

        // --- Haladó: rarely used settings, collapsed until opened. ---
        InsetGroup {
            GroupRow(
                title = stringResource(R.string.settings_advanced_header),
                subtitle = stringResource(R.string.settings_advanced_sub),
                icon = Icons.Outlined.Science,
                showChevron = true,
                onClick = { advancedOpen = !advancedOpen }
            )
            if (advancedOpen) {
                RowDivider()
                GroupRow(
                    title = stringResource(R.string.settings_device),
                    value = stringResource(if (state.role == DeviceRole.CHILD) R.string.role_child_short else R.string.role_parent_short),
                    icon = Icons.Outlined.TipsAndUpdates
                )
                RowDivider()
                ToggleRow(
                    title = stringResource(R.string.settings_haptics),
                    subtitle = stringResource(R.string.settings_haptics_sub),
                    icon = Icons.Outlined.Vibration,
                    checked = state.haptics,
                    onCheckedChange = { v -> FamilyStore.update { it.copy(haptics = v) } }
                )
                if (onLeaveParentMode != null) {
                    RowDivider()
                    GroupRow(
                        title = stringResource(R.string.settings_leave_parent),
                        icon = Icons.AutoMirrored.Outlined.Logout,
                        onClick = onLeaveParentMode
                    )
                }
            }
        }

        // 4.0.3: always in sight, last on the page (it was inside the collapsed "Haladó" group).
        InsetGroup {
            GroupRow(
                title = stringResource(R.string.settings_wipe),
                subtitle = stringResource(R.string.settings_wipe_sub),
                icon = Icons.Outlined.DeleteOutline,
                iconTint = Sf.colors.serious,
                titleColor = Sf.colors.serious,
                onClick = { confirmWipe = true }
            )
        }

        // 2.16: the site's finale: the wordmark assembles as it scrolls into view.
        com.childsafety.engine.ui.components.ScrollWordmark(Modifier.fillMaxWidth().padding(top = 18.dp))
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

    if (editName) {
        var name by rememberSaveable { mutableStateOf(state.childName) }
        AlertDialog(
            onDismissRequest = { editName = false },
            containerColor = SfPalette.Sheet,
            title = { Text(stringResource(R.string.settings_child_name)) },
            text = { OutlinedTextField(value = name, onValueChange = { name = it.take(30) }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    // 2.17.0: a parent's rename goes to the child's phone at once (inside limits_update).
                    if (state.role == DeviceRole.PARENT) com.childsafety.engine.sync.FamilyActions.renameChild(name)
                    else FamilyStore.update { it.copy(childName = com.childsafety.engine.family.cleanChildName(name)) }
                    editName = false
                }) {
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
            text = { Text(stringResource(if (isParent) R.string.wipe_body_parent else R.string.wipe_body)) },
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
        onBack = onBack,
        entrance = false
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

/**
 * 2.8.0 (idea 130): what the relay stores, in numbers only. Read-only on purpose: the detection
 * log is switched off where it lives (the child's phone), and there is no delete button here that
 * would have to call the relay.
 */
@Composable
fun RelayTransparencyScreen(onBack: () -> Unit) {
    Page(
        title = stringResource(R.string.parent28_relay_title),
        subtitle = stringResource(R.string.parent28_relay_subtitle),
        backLabel = stringResource(R.string.tab_settings),
        onBack = onBack,
        entrance = false
    ) {
        InsetGroup(header = stringResource(R.string.parent28_relay_env_header), footer = stringResource(R.string.parent28_relay_env_sub)) {
            GroupRow(
                title = stringResource(R.string.parent28_relay_env),
                value = stringResource(R.string.parent28_relay_env_value),
                icon = Icons.Outlined.Lock
            )
        }
        InsetGroup(header = stringResource(R.string.parent28_relay_det_header), footer = stringResource(R.string.parent28_relay_det_sub)) {
            GroupRow(
                title = stringResource(R.string.parent28_relay_det),
                value = stringResource(R.string.parent28_relay_det_value),
                icon = Icons.Outlined.QueryStats
            )
        }
        InsetGroup(header = stringResource(R.string.parent28_relay_keys_header), footer = stringResource(R.string.parent28_relay_keys_sub)) {
            GroupRow(
                title = stringResource(R.string.parent28_relay_keys),
                value = stringResource(R.string.parent28_relay_keys_value),
                icon = Icons.Outlined.Key
            )
        }
        InsetGroup(header = stringResource(R.string.parent28_relay_none_header), footer = stringResource(R.string.parent28_relay_footer)) {
            Text(
                stringResource(R.string.parent28_relay_none_body),
                style = MaterialTheme.typography.bodyLarge,
                color = Sf.colors.ink,
                modifier = Modifier.padding(Sf.rowPadding)
            )
        }
        InsetGroup(header = stringResource(R.string.parent28_relay_off_header)) {
            Text(
                stringResource(R.string.parent28_relay_off_body),
                style = MaterialTheme.typography.bodyLarge,
                color = Sf.colors.ink,
                modifier = Modifier.padding(Sf.rowPadding)
            )
        }
    }
}

/**
 * 2.8.0 (idea 117): "Csendes órák" (22:00–07:00) stored on the parent phone in
 * SharedPreferences "sf_quiet_hours". The notification code is not ours; the row also mirrors the
 * choice into [com.childsafety.engine.family.NotifyPrefs.quietHours], which is what delivery reads.
 */
object QuietHoursStore {
    const val PREFS = "sf_quiet_hours"
    private const val KEY_ENABLED = "enabled"
    const val START_MINUTE = 22 * 60
    const val END_MINUTE = 7 * 60

    /** The stored choice, or null when this phone never stored one (then the 2.7.0 pref applies). */
    fun read(context: android.content.Context): Boolean? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
        return if (prefs.contains(KEY_ENABLED)) prefs.getBoolean(KEY_ENABLED, false) else null
    }

    fun setEnabled(context: android.content.Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, enabled).apply()
    }
}

/**
 * 2.8.0 (idea 116): "Napi összefoglaló" (daily digest), stored on the parent phone in
 * SharedPreferences "sf_daily_digest". 3.7.6: ParentDigests posts it at 20:00 when it is on.
 */
object DigestStore {
    const val PREFS = "sf_daily_digest"
    private const val KEY_ENABLED = "enabled"

    fun isEnabled(context: android.content.Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: android.content.Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, enabled).apply()
    }
}
