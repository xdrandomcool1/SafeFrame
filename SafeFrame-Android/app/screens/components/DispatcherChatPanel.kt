package com.childsafety.engine.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.childsafety.engine.R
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

    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Sf.rowPadding, vertical = 10.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(stringResource(R.string.dispatcher_chat_title), style = MaterialTheme.typography.labelLarge, color = Sf.colors.secondary)
        if (messages.isEmpty()) {
            Text(stringResource(R.string.dispatcher_chat_empty), style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary)
        }
        messages.forEach { m ->
            val mine = me != null && m.senderId == me
            val who = when {
                mine -> stringResource(R.string.dispatcher_chat_you)
                m.senderRole == DispatcherSenderRole.DISPATCHER -> m.senderName
                m.senderRole == DispatcherSenderRole.PARENT -> m.senderName.ifBlank { stringResource(R.string.dispatcher_chat_parent) }
                else -> m.senderName.ifBlank { stringResource(R.string.dispatcher_chat_child) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start) {
                Column(
                    Modifier
                        .widthIn(max = 300.dp)
                        .background(
                            if (m.senderRole == DispatcherSenderRole.DISPATCHER) Sf.colors.accent.copy(alpha = 0.16f)
                            else Sf.colors.separator.copy(alpha = 0.45f),
                            RoundedCornerShape(14.dp)
                        )
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text("$who · ${formatSignalTime(m.atMillis)}", style = MaterialTheme.typography.labelSmall, color = Sf.colors.secondary)
                    Text(m.message, style = MaterialTheme.typography.bodyMedium, color = Sf.colors.ink)
                }
            }
        }
        if (enabled) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it.take(DispatcherRules.MAX_CHAT_CHARS); failed = false },
                    placeholder = { Text(stringResource(R.string.dispatcher_chat_hint)) },
                    singleLine = false,
                    maxLines = 3,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                CapsuleButton(
                    text = stringResource(R.string.dispatcher_chat_send),
                    filled = true,
                    onClick = {
                        val text = draft.trim()
                        if (text.isEmpty() || sending) return@CapsuleButton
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
            }
            if (failed) {
                Text(stringResource(R.string.dispatcher_chat_failed), style = MaterialTheme.typography.bodySmall, color = Sf.colors.serious)
            }
        }
    }
}
