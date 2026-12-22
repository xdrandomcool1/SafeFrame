package com.childsafety.engine.ui.parent

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryAlert
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.QueryStats
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Vibration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.childsafety.engine.R
import com.childsafety.engine.family.ApplyState
import com.childsafety.engine.family.Caps
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.sync.FamilyActions
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.Page
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.components.StatusDot
import com.childsafety.engine.ui.components.ToggleRow
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfIcons

/** 2.17.0: the three things a parent phone sets remotely and can see confirmed. */
enum class RemoteArea { LIMITS, PROTECTION, SETTINGS }

/**
 * The child's phone sends heartbeats but no report: its app is older than 2.17.0. (A 2.17 child
 * always reports, so "heartbeat without report" is a reliable sign.)
 */
fun childIsOlder(s: FamilyState): Boolean = s.childApplied == null && s.child.versionCode != null

/** What the parent's screen says about one remote area (family/RemoteControl.kt [ApplyState]). */
fun applyStateOf(s: FamilyState, area: RemoteArea): ApplyState {
    val applied = s.childApplied
    return when (area) {
        RemoteArea.LIMITS -> ApplyState.of(s.sent.limits, applied?.limits, applied != null)
        RemoteArea.PROTECTION -> ApplyState.of(s.sent.protection, applied?.protection, applied != null)
        RemoteArea.SETTINGS -> ApplyState.of(
            s.sent.settings, applied?.settings, applied != null,
            childUnderstands = !childIsOlder(s) && (applied == null || Caps.CHILD_SETTINGS in s.childCaps)
        )
    }
}

/**
 * One quiet line under a page title: applied, waiting for the child's phone (with when it was
 * last seen, so "offline" is visible), or why it cannot be confirmed. Nothing is shown before the
 * first edit from this phone.
 */
/** "épp most" under a minute (DateUtils would say "0 perce"), otherwise the platform's relative time. */
@Composable
internal fun relativeTime(at: Long, now: Long = System.currentTimeMillis()): String =
    if (now - at < 60_000L) stringResource(R.string.rc17_just_now)
    else android.text.format.DateUtils.getRelativeTimeSpanString(at, now, android.text.format.DateUtils.MINUTE_IN_MILLIS).toString()

@Composable
fun ApplyStatusLine(
    s: FamilyState,
    area: RemoteArea,
    modifier: Modifier = Modifier,
    /**
     * Keeps two lines of room from the start and shows a hint before the first change. Without it the
     * line appears on the first tap and pushes the +/- buttons out from under the finger.
     */
    reserve: Boolean = false
) {
    val state = applyStateOf(s, area)
    if (s.sentFor(area) <= 0L && state != ApplyState.UNSUPPORTED) {
        if (reserve) Row(
            modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, bottom = 14.dp).heightIn(min = 44.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(stringResource(R.string.apply_hint), style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary)
        }
        return
    }
    val now = System.currentTimeMillis()
    val seen = s.child.lastSeenAt.takeIf { it > 0 }?.let { relativeTime(it, now) }
    val (color, text) = when (state) {
        ApplyState.APPLIED -> Sf.colors.ok to stringResource(R.string.rc17_apply_applied)
        ApplyState.PENDING -> Sf.colors.attention to (
            if (seen != null) stringResource(R.string.rc17_apply_pending_seen, seen) else stringResource(R.string.rc17_apply_pending)
            )
        ApplyState.UNCONFIRMED -> Sf.colors.muted to stringResource(R.string.rc17_apply_unconfirmed)
        ApplyState.UNSUPPORTED -> Sf.colors.serious to stringResource(R.string.rc17_apply_unsupported)
    }
    Row(
        modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, bottom = 14.dp).heightIn(min = if (reserve) 44.dp else 0.dp).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically
    ) {
        StatusDot(color)
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary)
    }
}

private fun FamilyState.sentFor(area: RemoteArea): Long = when (area) {
    RemoteArea.LIMITS -> sent.limits
    RemoteArea.PROTECTION -> sent.protection
    RemoteArea.SETTINGS -> sent.settings
}

/**
 * 2.17.0, parent phone: "A gyerek telefonja". The switches that used to live in the child's parent
 * mode, set from here, plus an honest checklist of what only the child's phone can switch on
 * (Android permissions and system dialogs), from its last heartbeat.
 */
@Composable
fun ChildPhoneScreen(state: FamilyState, onBack: () -> Unit) {
    val c = state.childSettings
    val older = childIsOlder(state)
    fun change(next: com.childsafety.engine.family.ChildSettings) {
        if (!next.sameValues(c)) FamilyActions.updateChildSettings(next)
    }
    Page(
        title = stringResource(R.string.rc17_child_phone_title),
        subtitle = stringResource(R.string.rc17_child_phone_subtitle),
        backLabel = stringResource(R.string.tab_settings),
        onBack = onBack
    ) {
        ApplyStatusLine(state, RemoteArea.SETTINGS)

        InsetGroup(header = stringResource(R.string.rc17_settings_header), footer = stringResource(R.string.rc17_settings_footer)) {
            ToggleRow(
                title = stringResource(R.string.settings_nudges),
                subtitle = stringResource(R.string.settings_nudges_sub),
                icon = Icons.Outlined.Keyboard,
                checked = c.keyboardNudges,
                enabled = !older,
                onCheckedChange = { v -> change(c.copy(keyboardNudges = v)) }
            )
            RowDivider()
            ToggleRow(
                title = stringResource(R.string.rc17_child_haptics),
                subtitle = stringResource(R.string.settings_haptics_sub),
                icon = Icons.Outlined.Vibration,
                checked = c.haptics,
                enabled = !older,
                onCheckedChange = { v -> change(c.copy(haptics = v)) }
            )
        }

        InsetGroup(header = stringResource(R.string.rc17_debug_header), footer = stringResource(R.string.rc17_debug_footer)) {
            ToggleRow(
                title = stringResource(R.string.settings_debug_confidence),
                subtitle = stringResource(R.string.rc17_plate_debug_sub),
                icon = Icons.Outlined.BugReport,
                checked = c.plateDebug,
                enabled = !older,
                onCheckedChange = { v -> change(c.copy(plateDebug = v)) }
            )
            RowDivider()
            val d = state.childDevice
            GroupRow(
                title = stringResource(R.string.settings_debug_detections),
                subtitle = stringResource(R.string.settings_debug_detections_sub),
                value = when {
                    d.detectionLogFailing == true -> stringResource(R.string.rc17_detlog_failing)
                    d.detectionLogSentAt != null -> stringResource(
                        R.string.rc17_detlog_last,
                        java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(d.detectionLogSentAt ?: 0L))
                    )
                    else -> stringResource(R.string.settings_debug_detections_waiting)
                },
                icon = Icons.Outlined.QueryStats
            )
        }

        DeviceChecklist(state)

        InsetGroup {
            GroupRow(
                title = stringResource(R.string.rc17_version_row),
                value = state.child.versionName ?: stringResource(R.string.rc17_dev_unknown),
                icon = SfIcons.Phone
            )
        }
    }
}

/** What the child's phone reported about its own setup; "not reported" is never shown as off. */
@Composable
private fun DeviceChecklist(state: FamilyState) {
    val d = state.childDevice
    val ok = stringResource(R.string.rc17_dev_ok)
    val missing = stringResource(R.string.rc17_dev_missing)
    val unknown = stringResource(R.string.rc17_dev_unknown)
    fun label(v: Boolean?) = when (v) { true -> ok; false -> missing; null -> unknown }
    @Composable fun tint(v: Boolean?): Color? = if (v == false) Sf.colors.attention else null
    InsetGroup(header = stringResource(R.string.rc17_device_header), footer = stringResource(R.string.rc17_device_footer)) {
        GroupRow(title = stringResource(R.string.perm_usage_title), value = label(state.childUsageAccess), icon = Icons.Outlined.QueryStats, iconTint = tint(state.childUsageAccess))
        RowDivider()
        GroupRow(title = stringResource(R.string.perm_overlay_title), value = label(d.overlay), icon = Icons.Outlined.Layers, iconTint = tint(d.overlay))
        RowDivider()
        GroupRow(title = stringResource(R.string.perm_notifications_title), value = label(d.notifications), icon = Icons.Outlined.Notifications, iconTint = tint(d.notifications))
        RowDivider()
        GroupRow(title = stringResource(R.string.perm_keyboard_title), value = label(d.keyboardEnabled), icon = Icons.Outlined.Keyboard, iconTint = tint(d.keyboardEnabled))
        RowDivider()
        GroupRow(
            title = stringResource(R.string.settings_location),
            value = when (d.location) {
                "always" -> stringResource(R.string.settings_location_on)
                "foreground" -> stringResource(R.string.settings_location_foreground)
                "off" -> stringResource(R.string.state_off)
                else -> unknown
            },
            icon = SfIcons.Pin,
            iconTint = if (d.location == "off") Sf.colors.attention else null
        )
        RowDivider()
        GroupRow(title = stringResource(R.string.protect_title), value = label(d.uninstallProtection), icon = Icons.Outlined.Security, iconTint = tint(d.uninstallProtection))
        RowDivider()
        GroupRow(title = stringResource(R.string.screen_battery_title), value = label(d.batteryUnrestricted), icon = Icons.Outlined.BatteryAlert, iconTint = tint(d.batteryUnrestricted))
        RowDivider()
        GroupRow(
            title = stringResource(R.string.rc17_screen_capture),
            value = when (state.childProtectionRunning) {
                true -> stringResource(R.string.ai_status_running)
                false -> if (state.protection.enabled) stringResource(R.string.rc17_needs_start) else stringResource(R.string.state_off)
                null -> unknown
            },
            icon = Icons.Outlined.Shield,
            iconTint = if (state.protection.enabled && state.childProtectionRunning == false) Sf.colors.attention else null
        )
        if (state.protection.familyDns.isNotBlank()) {
            RowDivider()
            GroupRow(
                title = stringResource(R.string.dns101_section_header),
                value = when (d.dns) {
                    "running" -> stringResource(R.string.state_on)
                    "consent" -> stringResource(R.string.dns101_status_waiting)
                    "off" -> stringResource(R.string.dns101_status_not_running)
                    else -> unknown
                },
                icon = Icons.Outlined.SmartToy,
                iconTint = if (d.dns == "consent" || d.dns == "off") Sf.colors.attention else null
            )
        }
    }
    val todo = d.needsAttention(protectionWanted = state.protection.enabled, dnsWanted = state.protection.familyDns.isNotBlank())
    if (todo.isNotEmpty()) {
        Text(
            stringResource(R.string.rc17_fix_on_child),
            style = MaterialTheme.typography.bodyMedium,
            color = Sf.colors.attention,
            modifier = Modifier.padding(horizontal = 10.dp).padding(bottom = Sf.groupGap)
        )
    }
    Spacer(Modifier.height(4.dp))
}
