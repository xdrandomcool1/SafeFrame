package com.childsafety.engine.ui.child

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.childsafety.engine.R
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.SosChatKind
import com.childsafety.engine.family.SosQuickReply
import com.childsafety.engine.family.SosResponse
import com.childsafety.engine.family.SosRules
import com.childsafety.engine.sync.FamilyActions
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.ui.components.CapsuleButton
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.components.SectionHeader
import com.childsafety.engine.ui.components.rememberResumed
import com.childsafety.engine.ui.formatSignalTime
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfIcons
import com.childsafety.engine.ui.theme.SfPalette

/**
 * 4.0 SOS 2.0, child phone: the live status surface of the shared SOS incident, shown on the
 * child's "Ma" screen directly under the SOS row ([ChildHomeAndStatusScreens.kt]) whenever an
 * incident exists — the newest active one, else the newest still-retained resolved one. With no
 * incident it renders nothing (the SOS row itself is the honest empty state).
 *
 * What it shows, all mapped by [Sos2ChildFormat] from the shared protocol state
 * ([FamilyState.sosIncidents]) — never invented:
 * - active/resolved state with the send/resolve time;
 * - each parent's latest response (SEEN / CAN_GO / CANNOT_GO / GOING);
 * - the accepted primary responder and every competing PENDING claim together — a conflict stays
 *   visible, no claim silently overwrites another. On the child's own active incident
 *   ([Sos2IncidentView.canAcceptClaims]) each pending claim offers an explicit approve button
 *   (labelled with the claimant's cleaned alias, never a raw device id) behind a confirmation
 *   that explains the choice; acceptance goes only through [FamilyActions.sosAcceptPrimary],
 *   which fail-closes on role, own incident, active state and PENDING status — a false return is
 *   shown as an honest failure, never fabricated as success;
 * - the latest unexpired parent location share per parent with timestamp and accuracy, no history;
 *   a resolved incident shows none (resolve stops location);
 * - the incident-scoped chat plus quick replies and free text when this build announces
 *   `sos2_free_text` ([Sos2ChildFormat.freeTextAllowed]); older builds stay blocked.
 *
 * Honesty rules: a parent without a cleaned alias is shown as "no name", never a fabricated one;
 * an expired share says it expired instead of lingering; when the phone is not paired the surface
 * says responses may still arrive later. Resolve goes only through [FamilyActions.sosResolve]
 * (which stops location and chat acceptance for everyone) after a confirmation that says so.
 *
 * Privacy: this surface is in-app only. It posts no notification and no lockscreen content, so
 * message content never appears outside the unlocked app.
 *
 * Motion: no new animation — the shared cards/rows bring the design system's entrance, which
 * already falls back under "Remove animations" / battery saver; the only clock ([rememberSos2Now])
 * advances solely while the screen is RESUMED and only while a live location share is on screen.
 * Status changes are announced with a polite live region; every control carries a content
 * description and keeps the 48 dp minimum touch target.
 */
@Composable
fun Sos2ChildIncidentSection(state: FamilyState, modifier: Modifier = Modifier) {
    if (state.role != DeviceRole.CHILD) return
    val context = LocalContext.current

    // Expiry honesty: a share that expires while the child watches must leave the screen. The
    // clock ticks only while RESUMED and only when a live share is actually shown.
    val probeNow = System.currentTimeMillis()
    val probe = Sos2ChildFormat.focusIncident(state.sosIncidents, probeNow)
    val ticking = probe != null && probe.incident.isActive &&
        probe.locationShares.any { !it.isExpired(probeNow) }
    val now = rememberSos2Now(ticking)

// This phone's authenticated device id, read off the main thread once (the identity getter can
    // do Keystore work on a cold start). Null until it arrives — no accept buttons, fail closed.
    var ownDeviceId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        ownDeviceId = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { FamilySync.identity.deviceId }.getOrNull()
        }
    }

    val focus = Sos2ChildFormat.focusIncident(state.sosIncidents, now) ?: return
    val view = Sos2ChildFormat.view(
        focus, now, state.parentCaps, state.childCaps, ownDeviceId, state.role, state.sosFreeTextChildIds,
        state.sosFreeTextHeartbeatAt
    )

    val unknownName = stringResource(R.string.sos2_child_unknown_parent)
    val displayName: (String?) -> String = { it ?: unknownName }

    // "Elküldve" on a quick reply is a moment, not a state: it clears itself.
    var sentReply by remember { mutableStateOf<SosQuickReply?>(null) }
    LaunchedEffect(sentReply) {
        if (sentReply != null) {
            kotlinx.coroutines.delay(4_000L)
            sentReply = null
        }
    }
    var confirmResolve by rememberSaveable { mutableStateOf(false) }
    var freeText by rememberSaveable(view.incidentId) { mutableStateOf("") }
    // Primary-claim acceptance: the claim being confirmed, and an honest failure note when the
    // fail-closed API refuses (role / own incident / active / PENDING re-check).
    var acceptTarget by remember { mutableStateOf<Sos2ClaimRow?>(null) }
    var acceptFailed by remember { mutableStateOf(false) }
    LaunchedEffect(acceptFailed) {
        if (acceptFailed) {
            kotlinx.coroutines.delay(6_000L)
            acceptFailed = false
        }
    }

    // The send APIs update the local shared state synchronously (the UI recomposes at once) and
    // enqueue a sync; the background thread additionally flushes immediately, exactly like the
    // SOS send itself, so leaving this screen never cancels a message halfway.
    val pushNow: () -> Unit = {
        val app = context.applicationContext
        Thread({
            runCatching { FamilySync.flushOnly() }
            FamilySync.syncNow()
        }, "SafeFrame-Sos2Push").start()
    }
    val myAlias: String? = state.childName.ifBlank { null }
    val onQuickReply: (SosQuickReply) -> Unit = { reply ->
        if (FamilyActions.sosChat(view.incidentId, SosChatKind.QUICK_REPLY, reply.wire, alias = myAlias)) {
            sentReply = reply
            pushNow()
        }
    }
    val onFreeTextSend: () -> Unit = {
        if (FamilyActions.sosChat(view.incidentId, SosChatKind.FREE_TEXT, freeText, alias = myAlias)) {
            freeText = ""
            pushNow()
        }
    }

    Column(modifier.fillMaxWidth()) {
        SectionHeader(stringResource(R.string.sos2_child_section_header))

        // --- status, each parent's latest response and (while active) the conversation: one card (4.0.3) ---
        InsetGroup {
            GroupRow(
                title = stringResource(if (view.active) R.string.sos2_child_active_title else R.string.sos2_child_resolved_title),
                subtitle = stringResource(if (view.active) R.string.sos2_child_active_sub else R.string.sos2_child_resolved_sub),
                icon = if (view.active) SfIcons.Phone else Icons.Outlined.CheckCircle,
                iconTint = if (view.active) SfPalette.Attention else Sf.colors.ok,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
            RowDivider()
            GroupRow(
                title = stringResource(
                    if (view.active) R.string.sos2_child_created_at else R.string.sos2_child_resolved_at,
                    formatSignalTime(if (view.active) view.createdAt else (view.resolvedAt ?: view.createdAt))
                ),
                icon = SfIcons.Clock,
                iconTint = Sf.colors.secondary
            )
            // --- offline honesty ---
            if (!FamilySync.isPaired) {
                RowDivider()
                GroupRow(
                    title = stringResource(R.string.sos2_child_offline_note),
                    icon = Icons.Outlined.Schedule,
                    iconTint = Sf.colors.secondary,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
            RowDivider(inset = false)
            GroupSubLabel(stringResource(R.string.sos2_child_responses_header))
            if (view.responses.isEmpty()) {
                GroupRow(
                    title = stringResource(R.string.sos2_child_responses_empty),
                    icon = SfIcons.Clock,
                    iconTint = Sf.colors.secondary
                )
            } else {
                view.responses.forEachIndexed { i, r ->
                    if (i > 0) RowDivider()
                    val label = sos2ResponseLabel(r.response)
                    GroupRow(
                        title = displayName(r.displayName),
                        subtitle = "$label · ${formatSignalTime(r.atMillis)}",
                        icon = sos2ResponseIcon(r.response),
                        iconTint = sos2ResponseTint(r.response),
                        modifier = Modifier.semantics(mergeDescendants = true) {
                            contentDescription = "${displayName(r.displayName)}. $label"
                        }
                    )
                }
            }
            // 4.0.3: the conversation is part of the same card while the SOS is active;
            // closing the incident erases it.
            if (view.canChat) {
                RowDivider(inset = false)
                GroupSubLabel(stringResource(R.string.sos2_child_chat_header))
                if (view.chat.isEmpty()) {
                    GroupRow(
                        title = stringResource(R.string.sos2_child_chat_empty),
                        icon = SfIcons.Chat,
                        iconTint = Sf.colors.secondary
                    )
                } else {
                    view.chat.forEachIndexed { i, m ->
                        if (i > 0) RowDivider()
                        val body = if (m.kind == SosChatKind.QUICK_REPLY) {
                            SosQuickReply.fromWire(m.text)?.let { sos2QuickReplyLabel(it) } ?: m.text
                        } else {
                            m.text
                        }
                        GroupRow(
                            title = displayName(m.displayName),
                            subtitle = "$body · ${formatSignalTime(m.atMillis)}",
                            icon = SfIcons.Chat,
                            iconTint = Sf.colors.secondary,
                            modifier = Modifier.semantics(mergeDescendants = true) {
                                contentDescription = "${displayName(m.displayName)}. $body"
                            }
                        )
                    }
                }
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(
                    modifier = Modifier.padding(horizontal = Sf.rowPadding, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Sos2ChildFormat.CHILD_QUICK_REPLIES.forEach { reply ->
                        val sent = sentReply == reply
                        val label = sos2QuickReplyLabel(reply)
                        val a11y = stringResource(R.string.sos2_child_qr_a11y, label)
                        CapsuleButton(
                            text = if (sent) stringResource(R.string.sos2_child_qr_sent) else label,
                            onClick = { onQuickReply(reply) },
                            filled = sent,
                            icon = if (sent) SfIcons.Check else null,
                            modifier = Modifier.semantics(mergeDescendants = true) {
                                contentDescription = a11y
                            }
                        )
                    }
                }
                // Free text only behind the child capability; the send API re-checks it.
                if (view.freeTextAllowed) {
                    RowDivider()
                    Row(
                        Modifier.padding(horizontal = Sf.rowPadding, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = freeText,
                            onValueChange = { if (it.length <= SosRules.MAX_FREE_TEXT_CHARS) freeText = it },
                            modifier = Modifier.weight(1f),
                            placeholder = { Text(stringResource(R.string.sos2_child_free_text_hint)) },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge
                        )
                        Spacer(Modifier.width(8.dp))
                        CapsuleButton(
                            text = stringResource(R.string.sos2_child_free_text_send),
                            onClick = onFreeTextSend,
                            filled = true,
                            icon = SfIcons.Send
                        )
                    }
                }
            }
        }

        // --- primary responder: accepted + every competing claim, conflicts visible ---
        if (view.acceptedClaim != null || view.competingClaims.isNotEmpty()) {
            val conflict = view.competingClaims.isNotEmpty() &&
                (view.acceptedClaim != null || view.competingClaims.size > 1)
            InsetGroup(
                header = stringResource(R.string.sos2_child_primary_header),
                footer = if (conflict) stringResource(R.string.sos2_child_primary_conflict_footer) else null
            ) {
                view.acceptedClaim?.let { c ->
                    val acceptedSub = stringResource(R.string.sos2_child_primary_accepted_sub)
                    val who = displayName(c.displayName)
                    GroupRow(
                        title = who,
                        subtitle = acceptedSub,
                        icon = SfIcons.Check,
                        iconTint = Sf.colors.ok,
                        modifier = Modifier.semantics(mergeDescendants = true) {
                            contentDescription = "$who. $acceptedSub"
                        }
                    )
                }
                view.competingClaims.forEachIndexed { i, c ->
                    if (i > 0 || view.acceptedClaim != null) RowDivider()
                    val pendingSub = stringResource(R.string.sos2_child_primary_pending_sub)
                    val who = displayName(c.displayName)
                    GroupRow(
                        title = who,
                        subtitle = pendingSub,
                        icon = SfIcons.Hourglass,
                        iconTint = SfPalette.Attention,
                        modifier = Modifier.semantics(mergeDescendants = true) {
                            contentDescription = "$who. $pendingSub"
                        }
                    )
                    // Explicit acceptance on the child's own active incident, labelled with the
                    // claimant's cleaned alias — never a raw device id.
                    if (view.canAcceptClaims) {
                        val acceptLabel = stringResource(R.string.sos2_child_accept_claim, who)
                        val acceptA11y = stringResource(R.string.sos2_child_accept_a11y, who)
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = Sf.rowPadding, vertical = 6.dp),
                            horizontalArrangement = Arrangement.End
                        ) {
                            CapsuleButton(
                                text = acceptLabel,
                                onClick = { acceptTarget = c },
                                icon = SfIcons.Check,
                                modifier = Modifier.semantics(mergeDescendants = true) {
                                    contentDescription = acceptA11y
                                }
                            )
                        }
                    }
                }
            }
        }

        // An acceptance the fail-closed API refused is said honestly, never shown as success.
        if (acceptFailed) {
            InsetGroup {
                GroupRow(
                    title = stringResource(R.string.sos2_child_accept_failed),
                    icon = Icons.Outlined.Close,
                    iconTint = Sf.colors.serious,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
        }

        // --- latest unexpired parent location shares, no history ---
        if (view.hadLocationShares) {
            InsetGroup(
                header = stringResource(R.string.sos2_child_location_header),
                footer = stringResource(R.string.sos2_child_location_footer)
            ) {
                if (view.locationShares.isEmpty()) {
                    GroupRow(
                        title = stringResource(R.string.sos2_child_location_expired),
                        icon = SfIcons.Pin,
                        iconTint = Sf.colors.secondary
                    )
                } else {
                    view.locationShares.forEachIndexed { i, s ->
                        if (i > 0) RowDivider()
                        val accuracy = s.accuracyText ?: stringResource(R.string.sos2_child_location_accuracy_unknown)
                        val timeText = formatSignalTime(s.atMillis)
                        val who = displayName(s.displayName)
                        GroupRow(
                            title = who,
                            subtitle = stringResource(R.string.sos2_child_location_row_sub, timeText, accuracy),
                            icon = SfIcons.Pin,
                            iconTint = Sf.colors.ok,
                            modifier = Modifier.semantics(mergeDescendants = true) {
                                contentDescription = "$who. $timeText. $accuracy"
                            }
                        )
                    }
                }
            }
        }

        // --- resolve, through the protocol API only, after a plain-language confirmation ---
        if (view.canResolve) {
            val resolveLabel = stringResource(R.string.sos2_child_resolve_button)
            CapsuleButton(
                text = resolveLabel,
                onClick = { confirmResolve = true },
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) { contentDescription = resolveLabel },
                icon = SfIcons.Check,
                height = 48.dp
            )
            Spacer(Modifier.height(Sf.groupGap))
        }
    }

    // Primary-claim acceptance confirmation: chooses the primary responder, withdraws the
    // other pending claims, and is visible to the whole family.
    val acceptTargetClaim = acceptTarget
    if (acceptTargetClaim != null) {
        val who = displayName(acceptTargetClaim.displayName)
        AlertDialog(
            onDismissRequest = { acceptTarget = null },
            containerColor = SfPalette.Sheet,
            title = { Text(stringResource(R.string.sos2_child_accept_confirm_title, who), color = Sf.colors.ink) },
            text = { Text(stringResource(R.string.sos2_child_accept_confirm_body, who), color = Sf.colors.secondary) },
            confirmButton = {
                TextButton(onClick = {
                    acceptTarget = null
                    // Fail-closed API: false sends nothing and changes nothing locally — say so.
                    if (FamilyActions.sosAcceptPrimary(view.incidentId, acceptTargetClaim.claimId)) {
                        pushNow()
                    } else {
                        acceptFailed = true
                    }
                }) { Text(stringResource(R.string.sos2_child_accept_confirm_yes), color = Sf.colors.ink) }
            },
            dismissButton = {
                TextButton(onClick = { acceptTarget = null }) {
                    Text(stringResource(R.string.sos2_child_accept_confirm_no), color = Sf.colors.secondary)
                }
            }
        )
    }

    if (confirmResolve) {
        AlertDialog(
            onDismissRequest = { confirmResolve = false },
            containerColor = SfPalette.Sheet,
            title = { Text(stringResource(R.string.sos2_child_resolve_confirm_title), color = Sf.colors.ink) },
            text = { Text(stringResource(R.string.sos2_child_resolve_confirm_body), color = Sf.colors.secondary) },
            confirmButton = {
                TextButton(onClick = {
                    confirmResolve = false
                    if (FamilyActions.sosResolve(view.incidentId)) pushNow()
                }) { Text(stringResource(R.string.sos2_child_resolve_confirm_yes), color = Sf.colors.ink) }
            },
            dismissButton = {
                TextButton(onClick = { confirmResolve = false }) {
                    Text(stringResource(R.string.sos2_child_resolve_confirm_no), color = Sf.colors.secondary)
                }
            }
        )
    }
}

/**
 * The wall clock for expiry display. Advances every 30 s, but only while [enabled] (a live
 * location share is on screen) and only while the screen is RESUMED — an ambient clock never runs
 * in the background, per the design system's motion rule.
 */
@Composable
private fun rememberSos2Now(enabled: Boolean): Long {
    val resumed by rememberResumed()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(enabled, resumed) {
        if (!enabled || !resumed) return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(30_000L)
            now = System.currentTimeMillis()
        }
    }
    return now
}

/** The localised label of a parent's response. */
@Composable
private fun sos2ResponseLabel(r: SosResponse): String = stringResource(
    when (r) {
        SosResponse.SEEN -> R.string.sos2_child_response_seen
        SosResponse.CAN_GO -> R.string.sos2_child_response_can_go
        SosResponse.CANNOT_GO -> R.string.sos2_child_response_cannot_go
        SosResponse.GOING -> R.string.sos2_child_response_going
    }
)

@Composable
private fun sos2ResponseIcon(r: SosResponse) = when (r) {
    SosResponse.SEEN -> SfIcons.Eye
    SosResponse.CAN_GO -> Icons.Outlined.CheckCircle
    SosResponse.CANNOT_GO -> Icons.Outlined.Close
    SosResponse.GOING -> SfIcons.Send
}

@Composable
private fun sos2ResponseTint(r: SosResponse) = when (r) {
    SosResponse.SEEN -> Sf.colors.secondary
    SosResponse.CAN_GO -> Sf.colors.ok
    SosResponse.CANNOT_GO -> Sf.colors.serious
    SosResponse.GOING -> Sf.colors.ok
}

/** The localised label of a quick reply (wire name fixed by the protocol). */
@Composable
private fun sos2QuickReplyLabel(reply: SosQuickReply): String = stringResource(
    when (reply) {
        SosQuickReply.ON_MY_WAY -> R.string.sos2_child_qr_on_my_way
        SosQuickReply.CALLING_YOU -> R.string.sos2_child_qr_calling_you
        SosQuickReply.STAY_CALM -> R.string.sos2_child_qr_stay_calm
        SosQuickReply.HELP_COMING -> R.string.sos2_child_qr_help_coming
        SosQuickReply.OK_SEEN -> R.string.sos2_child_qr_ok_seen
    }
)

/** A small label that starts a part inside one grouped card (4.0.3: the SOS card's parts). */
@Composable
private fun GroupSubLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = Sf.colors.secondary,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = Sf.rowPadding, end = Sf.rowPadding, top = 12.dp, bottom = 2.dp)
            .semantics { heading() }
    )
}
