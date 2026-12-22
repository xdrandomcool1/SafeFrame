package com.childsafety.engine.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.childsafety.engine.R
import com.childsafety.engine.family.DispatcherCloseReason
import com.childsafety.engine.family.DispatcherRules
import com.childsafety.engine.family.DispatcherSenderRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.sync.FamilyActions
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.ui.formatSignalTime
import com.childsafety.engine.ui.theme.Sf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How the dispatcher closed the case, as a full sentence. */
@StringRes
fun dispatcherCloseText(reason: DispatcherCloseReason?): Int = when (reason) {
    DispatcherCloseReason.SAFE -> R.string.dispatcher_closed_safe
    DispatcherCloseReason.FALSE_ALARM -> R.string.dispatcher_closed_false_alarm
    DispatcherCloseReason.HANDED_OVER -> R.string.dispatcher_closed_handed_over
    DispatcherCloseReason.UNREACHABLE -> R.string.dispatcher_closed_unreachable
    null -> R.string.dispatcher_closed
}

/**
 * 4.1.0 dispatcher demo: the chat with the (simulated) dispatcher on one incident, shared by the
 * child's card and the parent's band. Messages come from [FamilyState.dispatcherChat]; sending
 * goes through [FamilyActions.dispatcherChatReply] off the main thread (it touches the Keystore
 * identity). DEMO ONLY (docs/PAIRING_PROTOCOL.md §11).
 */
@Composable
fun DispatcherChatPanel(state: FamilyState, incidentId: String, myName: String, enabled: Boolean = true) {
    val me by produceState<String?>(null) {
        value = withContext(Dispatchers.IO) { runCatching { FamilySync.identity.deviceId }.getOrNull() }
    }
    val messages = state.dispatcherChat.filter { it.incidentId == incidentId }
    var draft by rememberSaveable(incidentId) { mutableStateOf("") }
    var failed by rememberSaveable(incidentId) { mutableStateOf(false) }
    var sending by rememberSaveable(incidentId) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val lines = messages.map { m ->
        val mine = me != null && m.senderId == me
        ChatLine(
            id = m.id,
            who = when {
                mine -> stringResource(R.string.dispatcher_chat_you)
                m.senderRole == DispatcherSenderRole.DISPATCHER -> m.senderName
                m.senderRole == DispatcherSenderRole.PARENT -> m.senderName.ifBlank { stringResource(R.string.dispatcher_chat_parent) }
                else -> m.senderName.ifBlank { stringResource(R.string.dispatcher_chat_child) }
            },
            time = formatSignalTime(m.atMillis),
            text = m.message,
            mine = mine,
            highlight = m.senderRole == DispatcherSenderRole.DISPATCHER
        )
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Sf.rowPadding, vertical = 10.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // An empty conversation needs no label: the field below says who it goes to.
        if (lines.isNotEmpty()) ChatThread(lines)
        else if (!enabled) Text(stringResource(R.string.dispatcher_chat_empty), style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary)
        if (enabled) {
            ChatComposer(
                value = draft,
                onValueChange = { draft = it.take(DispatcherRules.MAX_CHAT_CHARS); failed = false },
                hint = stringResource(R.string.dispatcher_chat_hint),
                sendLabel = stringResource(R.string.dispatcher_chat_send),
                busy = sending,
                onSend = send@{
                    val text = draft.trim()
                    if (text.isEmpty() || sending) return@send
                    sending = true
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            val sent = runCatching { FamilyActions.dispatcherChatReply(incidentId, text, myName) }.getOrDefault(false)
                            if (sent) runCatching { FamilySync.flushOnly() }
                            sent
                        }
                        sending = false
                        if (ok) draft = "" else failed = true
                    }
                }
            )
            if (failed) {
                Text(stringResource(R.string.dispatcher_chat_failed), style = MaterialTheme.typography.bodySmall, color = Sf.colors.serious)
            }
        }
    }
}
