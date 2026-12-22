package com.childsafety.engine.ui.child

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.childsafety.engine.R
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.DispatcherRules
import com.childsafety.engine.family.DispatcherStatus
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.sync.FamilyActions
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.sync.SosSender
import com.childsafety.engine.ui.components.DispatcherChatPanel
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.SecondaryButton
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfIcons
import com.childsafety.engine.ui.theme.SfPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 4.1.0 dispatcher demo (§11b), child phone "Ma": when a parent invited the dispatcher into this
 * family, the child can appear on the dispatcher's map — a quiet request, NOT an SOS (no alarm on
 * the parents' phones) — then sees whether the dispatcher picked it up and chats with it until it
 * ends. During an active SOS the dispatcher already sees the SOS; then this card shows the SOS's
 * dispatcher chat instead of offering a request. Renders nothing without a dispatcher.
 * DEMO ONLY: no real emergency service is contacted.
 */
@Composable
fun DispatcherChildSection(state: FamilyState, modifier: Modifier = Modifier) {
    if (state.role != DeviceRole.CHILD) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val me by produceState<String?>(null) {
        value = withContext(Dispatchers.IO) { runCatching { FamilySync.identity.deviceId }.getOrNull() }
    }
    val request = DispatcherRules.activeRequestOf(state.dispatcherRequests, me)
    // An active SOS the dispatcher answered: its chat lives here too.
    val sosWithDispatcher = state.sosIncidents.firstOrNull {
        it.incident.isActive && state.dispatcherStatuses[it.incident.id] != null
    }
    if (state.dispatcherMemberId == null && request == null && sosWithDispatcher == null) return

    var confirmOpen by rememberSaveable { mutableStateOf(false) }
    var confirmEnd by rememberSaveable { mutableStateOf(false) }
    var failed by rememberSaveable { mutableStateOf(false) }
    var noLocation by rememberSaveable { mutableStateOf(false) }
    val myName = state.childName.ifBlank { stringResource(R.string.dispatcher_chat_child) }

    Column(modifier.fillMaxWidth()) {
        Spacer(Modifier.height(12.dp))
        val incidentId = request?.id ?: sosWithDispatcher?.incident?.id
        // Sand marks what matters now: the open request, unless an SOS card above already has it.
        val live = request != null && state.sosIncidents.none { it.incident.isActive }
        InsetGroup(header = stringResource(R.string.dispatcher_title), footer = stringResource(R.string.dispatcher_demo_note), paper = live) {
            if (incidentId == null) {
                GroupRow(
                    title = stringResource(R.string.dispatcher_child_show),
                    subtitle = stringResource(R.string.dispatcher_child_show_sub),
                    icon = SfIcons.Pin,
                    iconTint = Sf.colors.accent,
                    showChevron = true,
                    onClick = { failed = false; confirmOpen = true }
                )
                if (failed) {
                    Text(
                        stringResource(R.string.dispatcher_child_failed),
                        style = MaterialTheme.typography.bodySmall, color = Sf.colors.serious,
                        modifier = Modifier.padding(horizontal = Sf.rowPadding, vertical = 6.dp)
                    )
                }
            } else {
                val status = state.dispatcherStatuses[incidentId]
                val closed = DispatcherRules.isClosedStatus(status?.status)
                GroupRow(
                    title = when {
                        sosWithDispatcher != null && request == null -> stringResource(R.string.dispatcher_child_sos_active)
                        closed -> stringResource(R.string.dispatcher_child_closed)
                        status != null -> stringResource(R.string.dispatcher_child_seen)
                        else -> stringResource(R.string.dispatcher_child_waiting)
                    },
                    // The title already says what a plain "received" means; only news gets a second line.
                    subtitle = when {
                        noLocation -> stringResource(R.string.dispatcher_child_no_location)
                        status == null || status.status == DispatcherStatus.RECEIVED || closed -> null
                        else -> status.message
                    },
                    icon = if (status?.status == DispatcherStatus.RESOLVED) SfIcons.Check else SfIcons.Pin,
                    iconTint = if (status != null) Sf.colors.ok else Sf.colors.secondary
                )
                DispatcherChatPanel(state, incidentId, myName, enabled = !closed)
                if (request != null) {
                    SecondaryButton(
                        stringResource(R.string.dispatcher_child_end),
                        onClick = { confirmEnd = true },
                        color = Sf.colors.secondary
                    )
                }
            }
        }
    }

    if (confirmOpen) {
        AlertDialog(
            onDismissRequest = { confirmOpen = false },
            containerColor = SfPalette.Sheet,
            title = { Text(stringResource(R.string.dispatcher_child_confirm_title), color = Sf.colors.ink) },
            text = { Text(stringResource(R.string.dispatcher_child_confirm_body), color = Sf.colors.secondary) },
            confirmButton = {
                TextButton(onClick = {
                    confirmOpen = false
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            val fix = runCatching { SosSender.lastKnown(context) }.getOrNull()
                            val req = runCatching { FamilyActions.dispatcherRequestOpen(fix) }.getOrNull()
                            if (req != null) runCatching { FamilySync.flushOnly() }
                            FamilySync.syncNow()
                            req to (fix == null)
                        }
                        failed = result.first == null
                        noLocation = result.first != null && result.second
                    }
                }) { Text(stringResource(R.string.dispatcher_child_confirm_yes), color = Sf.colors.ink) }
            },
            dismissButton = {
                TextButton(onClick = { confirmOpen = false }) { Text(stringResource(android.R.string.cancel), color = Sf.colors.secondary) }
            }
        )
    }
    if (confirmEnd && request != null) {
        AlertDialog(
            onDismissRequest = { confirmEnd = false },
            containerColor = SfPalette.Sheet,
            text = { Text(stringResource(R.string.dispatcher_child_end_confirm), color = Sf.colors.ink) },
            confirmButton = {
                TextButton(onClick = {
                    confirmEnd = false
                    val id = request.id
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            if (runCatching { FamilyActions.dispatcherRequestClose(id) }.getOrDefault(false)) {
                                runCatching { FamilySync.flushOnly() }
                            }
                        }
                        noLocation = false
                    }
                }) { Text(stringResource(R.string.dispatcher_child_end), color = Sf.colors.ink) }
            },
            dismissButton = {
                TextButton(onClick = { confirmEnd = false }) { Text(stringResource(android.R.string.cancel), color = Sf.colors.secondary) }
            }
        )
    }
}
