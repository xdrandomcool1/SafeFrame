package com.childsafety.engine.ui.parent

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.childsafety.engine.R
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.DispatcherCase
import com.childsafety.engine.family.DispatcherCaseRules
import com.childsafety.engine.family.DispatcherCaseStatus
import com.childsafety.engine.family.DispatcherSwitchState
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.sync.ParentProfile
import com.childsafety.engine.ui.components.DispatcherChatPanel
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.Page
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.components.SectionHeader
import com.childsafety.engine.ui.components.StatusDot
import com.childsafety.engine.ui.components.SurfaceCard
import com.childsafety.engine.ui.components.ToggleRow
import com.childsafety.engine.ui.components.dispatcherCloseText
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfIcons
import com.childsafety.engine.ui.theme.SfPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 4.3.0, parent phone: dispatcher cases (docs/PAIRING_PROTOCOL.md §12). DEMO ONLY: the dispatcher is
 * simulated; no police or ambulance is contacted.
 *
 * - [DispatcherParentBands] on "Ma": each SOS the dispatcher has, who handles it, the chat, and for a
 *   while how it ended.
 * - [DispatcherSettingsScreen] under Beállítások → Család: the one switch, per child.
 */

/** The parent's display name in the dispatcher chat (the local profile name, else "Szülő"). */
@Composable
private fun parentChatName(): String =
    ParentProfile.state.collectAsState().value.name.ifBlank { stringResource(R.string.dispatcher_chat_parent) }

/** The child's name inside a sentence: the placeholder "A gyerek" loses its capital there. */
@Composable
private fun nameInSentence(childName: String): String =
    if (childName == stringResource(R.string.child_default_name)) childName.replaceFirstChar { it.lowercase() } else childName

@Composable
fun DispatcherParentBands(state: FamilyState, childName: String) {
    if (state.role != DeviceRole.PARENT) return
    val cases = DispatcherCaseRules.visibleToParent(state.dispatcherCases, System.currentTimeMillis())
    if (cases.isEmpty()) return
    val myName = parentChatName()
    SectionHeader(stringResource(R.string.dispatcher_title))
    cases.forEachIndexed { index, case ->
        SurfaceCard(padding = PaddingValues(vertical = 4.dp)) {
            CaseRow(state, case, childName)
            if (case.isOpen || state.dispatcherChat.any { it.incidentId == case.incidentId }) {
                DispatcherChatPanel(state, case.incidentId, myName, enabled = case.isOpen)
            }
        }
        if (index < cases.lastIndex) Spacer(Modifier.height(12.dp))
    }
    Text(
        stringResource(R.string.dispatcher_demo_note), style = MaterialTheme.typography.bodySmall, color = Sf.colors.muted,
        modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 22.dp)
    )
}

@Composable
private fun CaseRow(state: FamilyState, case: DispatcherCase, childName: String) {
    val closed = case.status == DispatcherCaseStatus.CLOSED
    // The child ended the SOS, but the dispatcher still wants to know that all is well.
    val childEnded = state.sosIncidents.firstOrNull { it.incident.id == case.incidentId }?.incident?.isActive != true
    GroupRow(
        title = when {
            case.failure != null && !closed -> stringResource(R.string.dispatcher_parent_failed)
            closed -> stringResource(dispatcherCloseText(case.reason))
            case.status == DispatcherCaseStatus.TAKEN && case.organization != null ->
                stringResource(R.string.dispatcher_case_taken, case.organization!!)
            case.status != null -> stringResource(R.string.dispatcher_parent_received)
            else -> stringResource(R.string.dispatcher_parent_waiting)
        },
        subtitle = when {
            case.failure != null && !closed -> stringResource(R.string.dispatcher_parent_failed_sub)
            closed -> listOfNotNull(case.organization, case.note).joinToString(" · ").ifBlank { null }
            childEnded -> stringResource(R.string.dispatcher_parent_child_ended, childName)
            case.status == null -> stringResource(R.string.dispatcher_parent_waiting_sub)
            else -> null
        },
        icon = if (closed) SfIcons.Check else SfIcons.Pin,
        iconTint = when {
            closed -> Sf.colors.ok
            case.failure != null || childEnded -> Sf.colors.attention
            else -> Sf.colors.serious
        }
    )
}

/** Beállítások → Család → Diszpécser (DEMÓ): may this child's SOS reach the dispatcher? */
@Composable
fun DispatcherSettingsScreen(state: FamilyState, childName: String, backLabel: String, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var confirmOn by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val inSentence = nameInSentence(childName)
    val now = DispatcherCaseRules.switchState(state.dispatcherInfo, FamilySync.dispatcherTarget.deviceId, state.childCaps)
    val on = now == DispatcherSwitchState.ON || now == DispatcherSwitchState.ON_CHILD_TOO_OLD
    val usable = on || now == DispatcherSwitchState.OFF

    /** The relay decides; the switch moves only when it confirmed the change. */
    fun change(work: () -> Boolean) {
        busy = true
        failed = false
        scope.launch {
            failed = !withContext(Dispatchers.IO) { runCatching(work).getOrDefault(false) }
            busy = false
        }
    }

    Page(title = stringResource(R.string.dispatcher_title), backLabel = backLabel, onBack = onBack, entrance = false) {
        SurfaceCard(paper = true) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(
                    when (now) {
                        DispatcherSwitchState.ON -> Sf.colors.ok
                        DispatcherSwitchState.ON_CHILD_TOO_OLD, DispatcherSwitchState.APP_TOO_OLD -> Sf.colors.attention
                        else -> Sf.colors.muted
                    }
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    stringResource(
                        when (now) {
                            DispatcherSwitchState.ON -> R.string.dispatcher_state_on
                            DispatcherSwitchState.ON_CHILD_TOO_OLD -> R.string.dispatcher_state_child_old
                            DispatcherSwitchState.APP_TOO_OLD -> R.string.dispatcher_state_app_old
                            DispatcherSwitchState.OFF -> R.string.dispatcher_state_off
                            DispatcherSwitchState.UNAVAILABLE -> R.string.dispatcher_state_unavailable
                        }
                    ),
                    style = MaterialTheme.typography.titleLarge, color = Sf.colors.ink
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(
                    when (now) {
                        DispatcherSwitchState.ON -> R.string.dispatcher_settings_on
                        DispatcherSwitchState.ON_CHILD_TOO_OLD -> R.string.dispatcher_settings_child_old
                        DispatcherSwitchState.APP_TOO_OLD -> R.string.dispatcher_settings_app_old
                        DispatcherSwitchState.OFF -> R.string.dispatcher_settings_off
                        DispatcherSwitchState.UNAVAILABLE -> R.string.dispatcher_settings_unavailable
                    },
                    inSentence
                ),
                style = MaterialTheme.typography.bodyLarge, color = Sf.colors.secondary
            )
        }
        Spacer(Modifier.height(14.dp))
        InsetGroup(footer = stringResource(R.string.dispatcher_demo_note)) {
            ToggleRow(
                title = stringResource(R.string.dispatcher_switch),
                subtitle = if (busy) stringResource(R.string.dispatcher_switch_busy) else null,
                checked = on,
                onCheckedChange = { wanted -> if (wanted) confirmOn = true else change { FamilySync.setDispatcherSharing(false) } },
                icon = SfIcons.Pin,
                enabled = usable && !busy
            )
            // Left over from an app before 4.3.0, which handed over the whole family key.
            if (state.dispatcherMemberId != null && !on) {
                RowDivider()
                GroupRow(
                    title = stringResource(R.string.dispatcher_remove_old),
                    subtitle = stringResource(R.string.dispatcher_remove_old_sub),
                    icon = Icons.Outlined.Delete, iconTint = Sf.colors.serious, titleColor = Sf.colors.serious,
                    onClick = { if (!busy) change { FamilySync.removeInvitedDispatcher() } }
                )
            }
        }
        if (failed) {
            Text(
                stringResource(R.string.dispatcher_switch_failed), style = MaterialTheme.typography.bodyMedium, color = Sf.colors.serious,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
            )
        }
        Spacer(Modifier.height(14.dp))
        InsetGroup(header = stringResource(R.string.dispatcher_how_header)) {
            GroupRow(title = stringResource(R.string.dispatcher_how_gets), icon = SfIcons.Eye)
            RowDivider()
            GroupRow(title = stringResource(R.string.dispatcher_how_never), icon = Icons.Outlined.Lock)
            RowDivider()
            GroupRow(title = stringResource(R.string.dispatcher_how_after), icon = Icons.Outlined.Schedule)
        }
    }

    if (confirmOn) {
        AlertDialog(
            onDismissRequest = { confirmOn = false },
            containerColor = SfPalette.Sheet,
            title = { Text(stringResource(R.string.dispatcher_confirm_title), color = Sf.colors.ink) },
            text = { Text(stringResource(R.string.dispatcher_confirm_body, inSentence), color = Sf.colors.secondary) },
            confirmButton = {
                TextButton(onClick = { confirmOn = false; change { FamilySync.setDispatcherSharing(true) } }) {
                    Text(stringResource(R.string.dispatcher_confirm_yes), color = Sf.colors.ink)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmOn = false }) { Text(stringResource(android.R.string.cancel), color = Sf.colors.secondary) }
            }
        )
    }
}
