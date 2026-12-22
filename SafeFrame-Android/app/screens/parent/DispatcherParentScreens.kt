package com.childsafety.engine.ui.parent

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.QrCodeScanner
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.childsafety.engine.BuildConfig
import com.childsafety.engine.R
import com.childsafety.engine.core.sync.DispatcherInvite
import com.childsafety.engine.core.sync.DispatcherInviteError
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.DispatcherRules
import com.childsafety.engine.family.DispatcherStatus
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.sync.ParentProfile
import com.childsafety.engine.ui.components.CapsuleButton
import com.childsafety.engine.ui.components.DispatcherChatPanel
import com.childsafety.engine.ui.components.ExpandRow
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.Page
import com.childsafety.engine.ui.components.PrimaryButton
import com.childsafety.engine.ui.components.SectionHeader
import com.childsafety.engine.ui.components.SfTextField
import com.childsafety.engine.ui.components.StatusDot
import com.childsafety.engine.ui.components.SurfaceCard
import com.childsafety.engine.ui.pairing.QrScanner
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfIcons
import com.childsafety.engine.ui.theme.SfPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 4.1.0 dispatcher demo, parent phone (docs/PAIRING_PROTOCOL.md §11, §11a, §11b). DEMO ONLY: the
 * dispatcher is simulated; no police or ambulance is contacted and no units are sent.
 *
 * - [DispatcherParentBands] on "Ma": the child's open dispatcher requests and the active SOS the
 *   dispatcher answered, each with the dispatcher's status and the chat.
 * - [DispatcherSettingsScreen] under Beállítások → Család: invite (QR or link) and remove.
 * - [DispatcherInviteHost]: a tapped `safeframe://dispatcher?…` link opens the confirmation.
 */

/** A tapped dispatcher link, waiting for the parent's confirmation (set by MainActivity). */
object PendingDispatcherInvite {
    private val _flow = MutableStateFlow<String?>(null)
    val flow: StateFlow<String?> = _flow
    var value: String?
        get() = _flow.value
        set(v) { _flow.value = v }
}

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
    val requests = state.dispatcherRequests.filter { it.isActive }
    val sos = state.sosIncidents.filter { it.incident.isActive && state.dispatcherStatuses[it.incident.id] != null }
    if (requests.isEmpty() && sos.isEmpty()) return
    val myName = parentChatName()
    // The SOS first, each case on a card of its own: two chats never share one frame.
    val cases = sos.map { it.incident.id to false } + requests.map { it.id to true }
    SectionHeader(stringResource(R.string.dispatcher_title))
    cases.forEachIndexed { index, (id, isRequest) ->
        val status = state.dispatcherStatuses[id]
        SurfaceCard(padding = PaddingValues(vertical = 4.dp)) {
            GroupRow(
                title = if (isRequest) stringResource(R.string.dispatcher_parent_request, childName)
                else stringResource(R.string.dispatcher_parent_sos),
                // The relay's own sentence is written to the child ("látja a helyzetedet").
                subtitle = when (status?.status) {
                    null -> stringResource(R.string.dispatcher_status_waiting)
                    DispatcherStatus.RESOLVED -> stringResource(R.string.dispatcher_status_resolved)
                    else -> stringResource(R.string.dispatcher_status_received)
                },
                icon = SfIcons.Pin,
                iconTint = if (isRequest) Sf.colors.accent else Sf.colors.serious
            )
            DispatcherChatPanel(state, id, myName, enabled = !DispatcherRules.isClosedStatus(status?.status))
        }
        if (index < cases.lastIndex) Spacer(Modifier.height(12.dp))
    }
    Text(
        stringResource(R.string.dispatcher_demo_note), style = MaterialTheme.typography.bodySmall, color = Sf.colors.muted,
        modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 22.dp)
    )
}

/** What the invite sheet is doing. */
private sealed class InviteStep {
    object Idle : InviteStep()
    object Scanning : InviteStep()
    data class Confirm(val invite: DispatcherInvite) : InviteStep()
    object Running : InviteStep()
    data class Done(val message: String) : InviteStep()
}

@Composable
private fun parseError(e: DispatcherInvite.ParseError): String = stringResource(
    when (e) {
        DispatcherInvite.ParseError.Expired -> R.string.dispatcher_invite_expired
        DispatcherInvite.ParseError.InsecureBaseUrl -> R.string.dispatcher_invite_insecure
        else -> R.string.dispatcher_invite_bad_link
    }
)

/** Beállítások → Család → Diszpécser (DEMÓ): invite with the dashboard's QR / link, or remove. */
@Composable
fun DispatcherSettingsScreen(state: FamilyState, childName: String, backLabel: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf<InviteStep>(InviteStep.Idle) }
    var link by rememberSaveable { mutableStateOf("") }
    var linkError by remember { mutableStateOf<DispatcherInvite.ParseError?>(null) }
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    var removeMessage by remember { mutableStateOf<String?>(null) }
    var hasCamera by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var cameraDenied by rememberSaveable { mutableStateOf(false) }
    var pasting by rememberSaveable { mutableStateOf(false) }
    val inSentence = nameInSentence(childName)
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasCamera = granted
        cameraDenied = !granted
        if (granted) step = InviteStep.Scanning
    }
    val invited = state.dispatcherMemberId != null
    val removedText = stringResource(R.string.dispatcher_removed)
    val removeFailedText = stringResource(R.string.dispatcher_remove_failed)

    fun take(text: String) {
        when (val p = DispatcherInvite.parse(text, System.currentTimeMillis(), allowLocalHttp = BuildConfig.DEBUG)) {
            is DispatcherInvite.Parsed.Ok -> { linkError = null; step = InviteStep.Confirm(p.invite) }
            is DispatcherInvite.Parsed.Failed -> { linkError = p.error; step = InviteStep.Idle }
        }
    }

    Page(title = stringResource(R.string.dispatcher_title), backLabel = backLabel, onBack = onBack, entrance = false) {
        // Whether a dispatcher is there and exactly what it can see, then the one thing to do.
        SurfaceCard(paper = true) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(if (invited) Sf.colors.ok else Sf.colors.muted)
                Spacer(Modifier.width(10.dp))
                Text(
                    stringResource(if (invited) R.string.dispatcher_state_on else R.string.dispatcher_state_off),
                    style = MaterialTheme.typography.titleLarge, color = Sf.colors.ink
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(if (invited) R.string.dispatcher_settings_on else R.string.dispatcher_settings_off, inSentence),
                style = MaterialTheme.typography.bodyLarge, color = Sf.colors.secondary
            )
            if (!invited && step != InviteStep.Scanning) {
                Spacer(Modifier.height(18.dp))
                PrimaryButton(
                    stringResource(R.string.dispatcher_invite_scan), icon = Icons.Outlined.QrCodeScanner,
                    onClick = { if (hasCamera) step = InviteStep.Scanning else cameraLauncher.launch(Manifest.permission.CAMERA) }
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        if (!invited) {
            if (step == InviteStep.Scanning) {
                QrScanner(Modifier.fillMaxWidth().height(320.dp).clip(RoundedCornerShape(28.dp))) { text ->
                    if (step == InviteStep.Scanning && DispatcherInvite.looksLikeInvite(text)) take(text)
                }
                Spacer(Modifier.height(14.dp))
            }
            if (cameraDenied && step == InviteStep.Idle) {
                Text(
                    stringResource(R.string.dispatcher_camera_needed),
                    style = MaterialTheme.typography.bodyMedium, color = Sf.colors.attention,
                    modifier = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 14.dp)
                )
            }
            InsetGroup(footer = stringResource(R.string.dispatcher_demo_note)) {
                ExpandRow(
                    title = stringResource(R.string.dispatcher_invite_paste), expanded = pasting,
                    onToggle = { pasting = !pasting }, icon = Icons.Outlined.Link
                )
                if (pasting || linkError != null) {
                    Column(Modifier.padding(start = Sf.rowPadding, end = Sf.rowPadding, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        SfTextField(
                            value = link,
                            onValueChange = { link = it; linkError = null },
                            hint = stringResource(R.string.dispatcher_invite_paste_hint),
                            maxLines = 3,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            modifier = Modifier.fillMaxWidth()
                        )
                        linkError?.let {
                            Text(parseError(it), style = MaterialTheme.typography.bodyMedium, color = Sf.colors.serious)
                        }
                        CapsuleButton(
                            text = stringResource(R.string.dispatcher_invite_use),
                            filled = true,
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { take(link) }
                        )
                    }
                }
            }
        } else {
            InsetGroup(footer = stringResource(R.string.dispatcher_demo_note)) {
                GroupRow(
                    title = stringResource(R.string.dispatcher_remove),
                    icon = Icons.Outlined.Delete,
                    iconTint = Sf.colors.serious,
                    titleColor = Sf.colors.serious,
                    onClick = { confirmRemove = true }
                )
            }
        }
        removeMessage?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary, modifier = Modifier.padding(8.dp))
        }
    }

    InviteDialogs(step, childName, onStep = { step = it }, onRun = { invite ->
        step = InviteStep.Running
        scope.launch { step = InviteStep.Done(runInvite(invite, childName, context)) }
    })

    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            containerColor = SfPalette.Sheet,
            text = { Text(stringResource(R.string.dispatcher_remove_confirm, inSentence), color = Sf.colors.ink) },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) { runCatching { FamilySync.removeDispatcher() }.getOrDefault(false) }
                        removeMessage = if (ok) removedText else removeFailedText
                    }
                }) { Text(stringResource(R.string.dispatcher_remove), color = Sf.colors.serious) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = false }) { Text(stringResource(android.R.string.cancel), color = Sf.colors.secondary) }
            }
        )
    }
}

/** Runs §11a off the main thread; returns the sentence to show. */
private suspend fun runInvite(invite: DispatcherInvite, childName: String, context: android.content.Context): String =
    withContext(Dispatchers.IO) {
        try {
            val name = FamilySync.inviteDispatcher(invite, childName)
            context.getString(R.string.dispatcher_invite_done, name)
        } catch (e: DispatcherInviteError) {
            when (e) {
                DispatcherInviteError.Expired -> context.getString(R.string.dispatcher_invite_expired)
                DispatcherInviteError.DispatcherExists -> context.getString(R.string.dispatcher_invite_exists)
                is DispatcherInviteError.Relay -> context.getString(R.string.dispatcher_invite_failed, e.code)
                is DispatcherInviteError.Join -> context.getString(R.string.dispatcher_invite_failed, e.code)
            }
        } catch (e: Exception) {
            context.getString(R.string.dispatcher_invite_failed, e.javaClass.simpleName)
        }
    }

@Composable
private fun InviteDialogs(step: InviteStep, childName: String, onStep: (InviteStep) -> Unit, onRun: (DispatcherInvite) -> Unit) {
    when (step) {
        is InviteStep.Confirm -> AlertDialog(
            onDismissRequest = { onStep(InviteStep.Idle) },
            containerColor = SfPalette.Sheet,
            title = { Text(stringResource(R.string.dispatcher_invite_confirm_title), color = Sf.colors.ink) },
            text = {
                val host = runCatching { java.net.URI(step.invite.baseUrl).host }.getOrNull() ?: step.invite.baseUrl
                Text(stringResource(R.string.dispatcher_invite_confirm_body, host, nameInSentence(childName)), color = Sf.colors.secondary)
            },
            confirmButton = {
                TextButton(onClick = { onRun(step.invite) }) { Text(stringResource(R.string.dispatcher_invite_use), color = Sf.colors.ink) }
            },
            dismissButton = {
                TextButton(onClick = { onStep(InviteStep.Idle) }) { Text(stringResource(android.R.string.cancel), color = Sf.colors.secondary) }
            }
        )
        InviteStep.Running -> AlertDialog(
            onDismissRequest = {},
            containerColor = SfPalette.Sheet,
            text = { Text(stringResource(R.string.dispatcher_invite_running), color = Sf.colors.ink) },
            confirmButton = {}
        )
        is InviteStep.Done -> AlertDialog(
            onDismissRequest = { onStep(InviteStep.Idle) },
            containerColor = SfPalette.Sheet,
            text = { Text(step.message, color = Sf.colors.ink) },
            confirmButton = {
                TextButton(onClick = { onStep(InviteStep.Idle) }) { Text(stringResource(android.R.string.ok), color = Sf.colors.ink) }
            }
        )
        else -> Unit
    }
}

/**
 * A tapped `safeframe://dispatcher?…` link: the parent confirms, then §11a runs for the selected
 * child. Placed once in the parent's navigation root.
 */
@Composable
fun DispatcherInviteHost(state: FamilyState) {
    val pending by PendingDispatcherInvite.flow.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var step by remember { mutableStateOf<InviteStep>(InviteStep.Idle) }
    var error by remember { mutableStateOf<DispatcherInvite.ParseError?>(null) }
    val childName = state.childName.ifBlank { stringResource(R.string.child_default_name) }
    val uri = pending
    if (uri != null && state.role == DeviceRole.PARENT && step == InviteStep.Idle && error == null) {
        when (val p = DispatcherInvite.parse(uri, System.currentTimeMillis(), allowLocalHttp = BuildConfig.DEBUG)) {
            is DispatcherInvite.Parsed.Ok -> step = InviteStep.Confirm(p.invite)
            is DispatcherInvite.Parsed.Failed -> error = p.error
        }
        PendingDispatcherInvite.value = null
    }
    error?.let { e ->
        AlertDialog(
            onDismissRequest = { error = null },
            containerColor = SfPalette.Sheet,
            text = { Text(parseError(e), color = Sf.colors.ink) },
            confirmButton = { TextButton(onClick = { error = null }) { Text(stringResource(android.R.string.ok), color = Sf.colors.ink) } }
        )
    }
    InviteDialogs(step, childName, onStep = { step = it }, onRun = { invite ->
        step = InviteStep.Running
        scope.launch { step = InviteStep.Done(runInvite(invite, childName, context)) }
    })
}
