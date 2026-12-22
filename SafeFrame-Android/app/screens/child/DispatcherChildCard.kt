package com.childsafety.engine.ui.child

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.R
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.DispatcherCaseRules
import com.childsafety.engine.family.DispatcherCaseStatus
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.sync.FamilyActions
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.ui.components.DispatcherChatPanel
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.SecondaryButton
import com.childsafety.engine.ui.components.dispatcherCloseText
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfIcons

/** Would an SOS from this phone reach the dispatcher now? */
internal fun dispatcherOn(state: FamilyState): Boolean =
    state.role == DeviceRole.CHILD && DispatcherCaseRules.opensCase(state.dispatcherInfo, FamilySync.dispatcherTarget.deviceId)

@Composable
internal fun rememberDispatcherOn(): Boolean {
    val state = FamilyStore.state.collectAsStateWithLifecycle()
    return dispatcherOn(state.value)
}

/**
 * 4.3.0 (docs/PAIRING_PROTOCOL.md §12), child phone "Ma": the dispatcher's side of the open SOS, under
 * the SOS card: did it arrive, who took it, the chat, how it ended. DEMO ONLY.
 *
 * Shown only while the child's own SOS is open. When the child ends it, this disappears at once and
 * the phone posts nothing about it, although the dispatcher still looks after the case: whoever made
 * the child end the SOS may be holding the phone. Like every SOS surface on the child's phone it
 * lives in the app only, never in a notification.
 */
@Composable
fun DispatcherChildSection(state: FamilyState, modifier: Modifier = Modifier) {
    if (state.role != DeviceRole.CHILD) return
    val case = state.dispatcherCases.firstOrNull { c ->
        DispatcherCaseRules.visibleToChild(c) && state.sosIncidents.any { it.incident.id == c.incidentId && it.incident.isActive }
    } ?: return
    val app = LocalContext.current.applicationContext
    val closed = case.status == DispatcherCaseStatus.CLOSED
    val myName = state.childName.ifBlank { stringResource(R.string.dispatcher_chat_child) }

    Column(modifier.fillMaxWidth()) {
        Spacer(Modifier.height(12.dp))
        InsetGroup(header = stringResource(R.string.dispatcher_title), footer = stringResource(R.string.dispatcher_demo_note)) {
            GroupRow(
                title = when {
                    case.failure != null && !closed -> stringResource(R.string.dispatcher_child_failed)
                    closed -> stringResource(dispatcherCloseText(case.reason))
                    case.status == DispatcherCaseStatus.TAKEN && case.organization != null ->
                        stringResource(R.string.dispatcher_case_taken, case.organization!!)
                    case.status != null -> stringResource(R.string.dispatcher_child_seen)
                    else -> stringResource(R.string.dispatcher_child_waiting)
                },
                subtitle = when {
                    case.failure != null && !closed -> stringResource(R.string.dispatcher_child_failed_sub)
                    closed -> case.note
                    else -> null
                },
                icon = if (closed) SfIcons.Check else SfIcons.Pin,
                iconTint = when {
                    case.failure != null && !closed -> Sf.colors.attention
                    case.status != null -> Sf.colors.ok
                    else -> Sf.colors.secondary
                },
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
            if (case.isOpen || state.dispatcherChat.any { it.incidentId == case.incidentId }) {
                DispatcherChatPanel(state, case.incidentId, myName, enabled = case.isOpen)
            }
            if (closed) {
                // The dispatcher is done; the child's own SOS is still open until the child ends it.
                SecondaryButton(
                    stringResource(R.string.dispatcher_child_close_too),
                    onClick = {
                        if (FamilyActions.sosResolve(case.incidentId)) {
                            FamilySync.init(app)
                            Thread({ runCatching { FamilySync.flushOnly() } }, "SafeFrame-SosClose").start()
                        }
                    },
                    color = Sf.colors.ink
                )
            }
        }
    }
}
