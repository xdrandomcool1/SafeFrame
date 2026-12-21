package com.childsafety.engine.ui.parent

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.R
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.SosChatKind
import com.childsafety.engine.family.SosIncidentState
import com.childsafety.engine.family.SosLocationShare
import com.childsafety.engine.family.SosPrimaryClaimStatus
import com.childsafety.engine.family.SosQuickReply
import com.childsafety.engine.family.SosResponse
import com.childsafety.engine.family.SosRules
import com.childsafety.engine.sync.FamilyActions
import com.childsafety.engine.sync.Sos2ParentLocationSharing
import com.childsafety.engine.sync.Sos2LocationShareRules
import com.childsafety.engine.sync.SyncNotifications
import com.childsafety.engine.ui.components.CapsuleButton
import com.childsafety.engine.ui.components.EmptyState
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.IconTile
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.Page
import com.childsafety.engine.ui.components.PrimaryButton
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.components.SectionHeader
import com.childsafety.engine.ui.components.StatusDot
import com.childsafety.engine.ui.components.SurfaceCard
import com.childsafety.engine.ui.formatSignalTime
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfIcons
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Sos2CardGap = 14.dp

// --- helpers ---

@Composable
private fun sos2ResponseLabel(r: SosResponse): String = stringResource(
    when (r) {
        SosResponse.SEEN -> R.string.sos2_response_seen
        SosResponse.CAN_GO -> R.string.sos2_response_can_go
        SosResponse.CANNOT_GO -> R.string.sos2_response_cannot_go
        SosResponse.GOING -> R.string.sos2_response_going
    }
)

@Composable
private fun sos2QuickReplyLabel(q: SosQuickReply): String = stringResource(
    when (q) {
        SosQuickReply.ON_MY_WAY -> R.string.sos2_chat_quick_on_my_way
        SosQuickReply.CALLING_YOU -> R.string.sos2_chat_quick_calling_you
        SosQuickReply.STAY_CALM -> R.string.sos2_chat_quick_stay_calm
        SosQuickReply.HELP_COMING -> R.string.sos2_chat_quick_help_coming
        SosQuickReply.OK_SEEN -> R.string.sos2_chat_quick_ok_seen
    }
)

/** "14:32" or "14:32, feb. 3." for older events, in the app language. */
@Composable
private fun sos2Time(atMillis: Long, now: Long): String {
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val sameDay = android.text.format.DateUtils.isToday(atMillis)
    val pattern = if (sameDay) "HH:mm" else stringResource(R.string.today_date_pattern)
    return SimpleDateFormat(pattern, locale).format(Date(atMillis))
}

/** Display name for a sender: alias when present, otherwise a generic parent/child label. */
@Composable
private fun sos2SenderName(senderId: String, alias: String?, isOwnDevice: Boolean): String = when {
    isOwnDevice -> stringResource(R.string.sos2_responses_you)
    !alias.isNullOrBlank() -> alias
    else -> stringResource(R.string.sos2_parent_generic)
}

// --- incident list ---

/**
 * 4.0 (SOS 2.0): every shared SOS incident of this family, active first then recently resolved.
 * Both parents see the same list; a tap opens [Sos2IncidentDetailScreen].
 */
@Composable
fun Sos2IncidentListScreen(
    state: FamilyState,
    onOpenIncident: (String) -> Unit,
    onBack: () -> Unit
) {
    val now = System.currentTimeMillis()
    val name = state.childName.ifBlank { stringResource(R.string.child_default_name) }
    val incidents = state.sosIncidents
    val active = incidents.filter { it.incident.isActive }
    val resolved = incidents.filter { !it.incident.isActive }

    Page(
        title = stringResource(R.string.sos2_list_title),
        eyebrow = name,
        backLabel = stringResource(R.string.tab_today),
        onBack = onBack
    ) {
        if (incidents.isEmpty()) {
            SurfaceCard(paper = true, padding = PaddingValues(20.dp)) {
                EmptyState(
                    icon = Icons.Outlined.NotificationsNone,
                    title = stringResource(R.string.sos2_list_empty_title),
                    body = stringResource(R.string.sos2_list_empty_body)
                )
            }
            return@Page
        }
        if (active.isNotEmpty()) {
            SectionHeader(stringResource(R.string.sos2_list_active), large = true)
            SurfaceCard(paper = true, padding = PaddingValues(vertical = 4.dp)) {
                active.forEachIndexed { i, inc ->
                    if (i > 0) RowDivider(inset = false)
                    Sos2IncidentRow(inc, now, name, onClick = { onOpenIncident(inc.incident.id) })
                }
            }
            Spacer(Modifier.height(Sos2CardGap))
        }
        if (resolved.isNotEmpty()) {
            SectionHeader(stringResource(R.string.sos2_list_resolved), large = true)
            SurfaceCard(paper = true, padding = PaddingValues(vertical = 4.dp)) {
                resolved.forEachIndexed { i, inc ->
                    if (i > 0) RowDivider(inset = false)
                    Sos2IncidentRow(inc, now, name, onClick = { onOpenIncident(inc.incident.id) })
                }
            }
        }
    }
}

@Composable
private fun Sos2IncidentRow(inc: SosIncidentState, now: Long, childName: String, onClick: () -> Unit) {
    val isActive = inc.incident.isActive
    val statusLabel = stringResource(if (isActive) R.string.sos2_list_active else R.string.sos2_list_resolved)
    val timeLabel = sos2Time(inc.incident.createdAt, now)
    val responseCount = inc.latestResponses().size
    val a11y = stringResource(R.string.sos2_a11y_incident_card, statusLabel, timeLabel)
    // Compose resource reads must stay in the composable body, not inside a
    // non-composable joinToString/map lambda.
    val responseSubtitle = if (responseCount > 0) {
        var text = ""
        for (r in inc.latestResponses().take(2)) {
            if (text.isNotEmpty()) text += " · "
            text += (r.senderAlias ?: stringResource(R.string.sos2_parent_generic)) +
                ": " + sos2ResponseLabel(r.response)
        }
        text
    } else stringResource(R.string.sos2_notif_no_response_yet)
    GroupRow(
        title = "${stringResource(R.string.sos2_detail_title)} · $timeLabel",
        modifier = Modifier.semantics { contentDescription = a11y },
        subtitle = responseSubtitle,
        icon = SfIcons.Phone,
        iconTint = if (isActive) Sf.colors.serious else Sf.colors.muted,
        showChevron = true,
        onClick = onClick,
        trailing = { StatusDot(if (isActive) Sf.colors.serious else Sf.colors.muted, Modifier.padding(start = 8.dp)) }
    )
}

// --- incident detail ---

/**
 * 4.0 (SOS 2.0): one shared SOS incident. Every parent sees the same state: all parents' latest
 * responses, primary-responder claims with visible competing claims (never silent last-write-wins;
 * the child explicitly approves the primary responder via the child-gated `sos_primary_accept` —
 * parents can only create PENDING claims, never hand off, take over, or accept one themselves),
 * quick-reply incident chat, resolve state, and map/location display with freshness and accuracy.
 * ETA is always an explicitly labelled estimate, never a guarantee.
 *
 * Parent → child location sharing is strictly opt-in per incident ([Sos2ParentLocationSharing]),
 * only while the incident is ACTIVE, latest-only, and stops immediately on resolve or opt-out.
 */
@Composable
fun Sos2IncidentDetailScreen(
    state: FamilyState,
    incidentId: String,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val now = System.currentTimeMillis()
    val incident = state.sosIncidents.firstOrNull { it.incident.id == incidentId }
    if (incident == null) {
        // The incident was pruned or never existed here: go back rather than show a guess.
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val isActive = incident.incident.isActive
    val name = state.childName.ifBlank { stringResource(R.string.child_default_name) }
    val myDeviceId = remember { familyMyDeviceId(context) }
    // The detail state belongs to the selected child. Keep the explicit family id with the
    // location UI so a multi-child parent can never opt in/start/stop in another child's scope.
    val familyId = com.childsafety.engine.sync.FamilySync.household().active

    // Location sharing lifecycle: reconcile on every recomposition of this screen.
    LaunchedEffect(isActive, incidentId) {
        Sos2ParentLocationSharing.syncWithIncidents(context)
    }

    Page(
        title = stringResource(R.string.sos2_detail_title),
        eyebrow = name,
        subtitle = if (isActive) {
            stringResource(R.string.sos2_detail_started, sos2Time(incident.incident.createdAt, now))
        } else {
            stringResource(R.string.sos2_detail_resolved, sos2Time(incident.incident.resolvedAt ?: incident.incident.createdAt, now))
        },
        backLabel = stringResource(R.string.sos2_list_title),
        onBack = onBack,
        trailing = {
            StatusDot(if (isActive) Sf.colors.serious else Sf.colors.ok)
        }
    ) {
        // --- status badge ---
        SurfaceCard(
            padding = PaddingValues(16.dp),
            paper = true
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(if (isActive) Sf.colors.serious else Sf.colors.ok)
                Spacer(Modifier.width(10.dp))
                Text(
                    stringResource(if (isActive) R.string.sos2_detail_active_badge else R.string.sos2_detail_resolved_badge),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = if (isActive) Sf.colors.serious else Sf.colors.ok
                )
            }
        }
        Spacer(Modifier.height(Sos2CardGap))

        if (isActive) {
            // --- my response ---
            Sos2MyResponseSection(incident, myDeviceId)
            Spacer(Modifier.height(Sos2CardGap))

            // --- primary responder ---
            Sos2PrimarySection(incident, myDeviceId)
            Spacer(Modifier.height(Sos2CardGap))

            // --- location sharing opt-in (parent → child) ---
            // No family id means no safe scope: do not render an opt-in that could fall back
            // to a different selected child.
            if (familyId != null) {
                Sos2LocationSharingSection(context, incident, familyId)
                Spacer(Modifier.height(Sos2CardGap))
            }
        }

        // --- all parents' latest responses ---
        Sos2ResponsesSection(incident, myDeviceId)
        Spacer(Modifier.height(Sos2CardGap))

        // --- this parent's own parent→child shares (never other parents' precise fixes) ---
        Sos2SharedLocationsSection(incident, myDeviceId, now)
        Spacer(Modifier.height(Sos2CardGap))

        // --- incident chat (quick replies); closing the incident erased it ---
        if (isActive) {
            Sos2ChatSection(incident, myDeviceId, now)
            Spacer(Modifier.height(Sos2CardGap))
        }
    }
}

/** This device's member id in the family, for "You" labels. Null when unknown. */
private fun familyMyDeviceId(context: Context): String? = runCatching {
    com.childsafety.engine.sync.FamilySync.identity.deviceId
}.getOrNull()

@Composable
private fun Sos2MyResponseSection(incident: SosIncidentState, myDeviceId: String?) {
    val myLatest = incident.responses.firstOrNull { it.senderId == myDeviceId }
    SectionHeader(stringResource(R.string.sos2_my_response_title))
    SurfaceCard(padding = PaddingValues(16.dp)) {
        if (myLatest != null) {
            Text(
                stringResource(R.string.sos2_my_response_current, sos2ResponseLabel(myLatest.response)),
                style = MaterialTheme.typography.bodyMedium,
                color = Sf.colors.secondary
            )
            Spacer(Modifier.height(12.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CapsuleButton(
                stringResource(R.string.sos2_action_seen),
                onClick = { FamilyActions.sosRespond(incident.incident.id, SosResponse.SEEN) },
                modifier = Modifier.weight(1f),
                filled = myLatest?.response == SosResponse.SEEN
            )
            CapsuleButton(
                stringResource(R.string.sos2_action_can_go),
                onClick = { FamilyActions.sosRespond(incident.incident.id, SosResponse.CAN_GO) },
                modifier = Modifier.weight(1f),
                filled = myLatest?.response == SosResponse.CAN_GO
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CapsuleButton(
                stringResource(R.string.sos2_action_cannot_go),
                onClick = { FamilyActions.sosRespond(incident.incident.id, SosResponse.CANNOT_GO) },
                modifier = Modifier.weight(1f),
                filled = myLatest?.response == SosResponse.CANNOT_GO
            )
            CapsuleButton(
                stringResource(R.string.sos2_action_going),
                onClick = { FamilyActions.sosRespond(incident.incident.id, SosResponse.GOING) },
                modifier = Modifier.weight(1f),
                filled = myLatest?.response == SosResponse.GOING,
                icon = SfIcons.Check
            )
        }
    }
}

@Composable
private fun Sos2PrimarySection(incident: SosIncidentState, myDeviceId: String?) {
    val accepted = incident.primaryClaims.firstOrNull { it.status == SosPrimaryClaimStatus.ACCEPTED }
    val competing = incident.competingClaims
    val myClaim = incident.primaryClaims.firstOrNull { it.claimantId == myDeviceId && it.status == SosPrimaryClaimStatus.PENDING }

    SectionHeader(stringResource(R.string.sos2_primary_title))
    SurfaceCard(padding = PaddingValues(16.dp)) {
        when {
            accepted != null -> {
                val who = sos2SenderName(accepted.claimantId, accepted.claimantAlias, accepted.claimantId == myDeviceId)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconTile(Icons.Outlined.Person, tint = Sf.colors.ok)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        stringResource(R.string.sos2_primary_is, who),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Sf.colors.ink
                    )
                }
            }
            competing.size > 1 -> {
                // Visible competing claims — never a silent last-write-wins.
                Text(
                    stringResource(R.string.sos2_primary_competing_title),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = Sf.colors.attention
                )
                Spacer(Modifier.height(6.dp))
                val names = competing.map { sos2SenderName(it.claimantId, it.claimantAlias, it.claimantId == myDeviceId) }
                Text(
                    stringResource(
                        R.string.sos2_primary_competing_body,
                        names.firstOrNull() ?: "",
                        names.getOrNull(1) ?: ""
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = Sf.colors.secondary
                )
                Spacer(Modifier.height(8.dp))
                competing.forEach { c ->
                    Text(
                        "• ${sos2SenderName(c.claimantId, c.claimantAlias, c.claimantId == myDeviceId)} (${sos2Time(c.claimedAt, System.currentTimeMillis())})",
                        style = MaterialTheme.typography.bodySmall,
                        color = Sf.colors.secondary
                    )
                }
            }
            competing.size == 1 -> {
                val c = competing.first()
                val who = sos2SenderName(c.claimantId, c.claimantAlias, c.claimantId == myDeviceId)
                Text(
                    if (c.claimantId == myDeviceId) stringResource(R.string.sos2_primary_pending)
                    else stringResource(R.string.sos2_primary_is, who),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Sf.colors.secondary
                )
            }
            else -> {
                Text(
                    stringResource(R.string.sos2_primary_none),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Sf.colors.secondary
                )
            }
        }
        // Claim button: only when there is no accepted responder yet and I have not claimed.
        if (accepted == null && myClaim == null) {
            Spacer(Modifier.height(12.dp))
            PrimaryButton(
                stringResource(R.string.sos2_primary_claim),
                onClick = { FamilyActions.sosClaimPrimary(incident.incident.id) }
            )
        }
    }
}

@Composable
private fun Sos2LocationSharingSection(context: Context, incident: SosIncidentState, familyId: String) {
    val incidentId = incident.incident.id
    var optedIn by remember(incidentId, familyId) {
        mutableStateOf(Sos2ParentLocationSharing.isOptedIn(context, incidentId, familyId))
    }
    var sharing by remember(incidentId, familyId) {
        mutableStateOf(Sos2ParentLocationSharing.isSharing(incidentId, familyId))
    }
    var permissionDenied by remember(incidentId, familyId) { mutableStateOf(false) }
    val mode = Sos2ParentLocationSharing.sharingMode(context)
    val hasPermission = Sos2ParentLocationSharing.hasForegroundPermission(context)

    // Review finding A/P1: explicit runtime permission launcher at the opt-in tap. The system
    // dialog is shown only after the parent taps the opt-in button and has read the rationale
    // above. Background location is NEVER requested here — foreground only.
    val permissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        val anyGranted = granted.values.any { it }
        permissionDenied = !anyGranted
        if (anyGranted && optedIn) {
            // Granted: start sharing now (the opt-in was already recorded).
            Sos2ParentLocationSharing.start(context, incidentId, familyId)
            sharing = Sos2ParentLocationSharing.isSharing(incidentId, familyId)
        }
    }

    // On resume: if already opted in AND permission granted AND not yet sharing, start.
    // This covers the case where the parent granted permission in system settings while away.
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner, optedIn, incidentId, familyId) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                val granted = Sos2ParentLocationSharing.hasForegroundPermission(context)
                if (granted) permissionDenied = false
                if (optedIn && granted && !Sos2ParentLocationSharing.isSharing(incidentId, familyId)) {
                    // Re-verify the incident in its own family before starting, not whichever
                    // child happens to be selected when the resume callback runs.
                    val household = com.childsafety.engine.sync.FamilySync.household()
                    val stillActive = if (familyId in household.familyIds) {
                        FamilyStore.stateOf(household.slotOf(familyId)).sosIncidents
                            .firstOrNull { it.incident.id == incidentId }?.incident?.isActive == true
                    } else false
                    if (stillActive) {
                        Sos2ParentLocationSharing.start(context, incidentId, familyId)
                        sharing = Sos2ParentLocationSharing.isSharing(incidentId, familyId)
                    }
                }
                sharing = Sos2ParentLocationSharing.isSharing(incidentId, familyId)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Never show "sharing active" when no fix can flow (no permission).
    val effectivelySharing = sharing && hasPermission

    SectionHeader(stringResource(R.string.sos2_location_title))
    SurfaceCard(padding = PaddingValues(16.dp)) {
        Text(
            stringResource(R.string.sos2_location_body),
            style = MaterialTheme.typography.bodySmall,
            color = Sf.colors.secondary
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.sos2_location_resolved_stops),
            style = MaterialTheme.typography.bodySmall,
            color = Sf.colors.muted
        )
        Spacer(Modifier.height(12.dp))

        when {
            permissionDenied && !hasPermission -> {
                // Explicit denial state: the parent said no, we say what that means honestly.
                Text(
                    stringResource(R.string.sos2_location_permission_denied),
                    style = MaterialTheme.typography.bodySmall,
                    color = Sf.colors.serious
                )
                Spacer(Modifier.height(8.dp))
            }
            !hasPermission -> {
                Text(
                    stringResource(R.string.sos2_location_permission_needed),
                    style = MaterialTheme.typography.bodySmall,
                    color = Sf.colors.attention
                )
                Spacer(Modifier.height(8.dp))
            }
            mode == Sos2LocationShareRules.SharingMode.FOREGROUND_ONLY -> {
                // Honest label: background sharing is not available, we do not claim it.
                Text(
                    stringResource(R.string.sos2_location_foreground_only),
                    style = MaterialTheme.typography.bodySmall,
                    color = Sf.colors.attention
                )
                Spacer(Modifier.height(8.dp))
            }
            else -> Unit
        }

        if (effectivelySharing) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(Sf.colors.ok)
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(R.string.sos2_location_sharing_active),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Sf.colors.ok
                )
            }
            Spacer(Modifier.height(12.dp))
        }

        PrimaryButton(
            stringResource(if (optedIn) R.string.sos2_location_opt_out else R.string.sos2_location_opt_in),
            onClick = {
                if (optedIn) {
                    Sos2ParentLocationSharing.recordOptOut(context, incidentId, familyId)
                    Sos2ParentLocationSharing.stop(context, incidentId, familyId)
                    optedIn = false
                    sharing = false
                } else {
                    // Explicit per-incident opt-in. Record first, then request permission.
                    Sos2ParentLocationSharing.recordOptIn(context, incidentId, familyId)
                    optedIn = true
                    if (Sos2ParentLocationSharing.hasForegroundPermission(context)) {
                        // Already granted (e.g. from the child-phone flow): start immediately.
                        Sos2ParentLocationSharing.start(context, incidentId, familyId)
                        sharing = Sos2ParentLocationSharing.isSharing(incidentId, familyId)
                    } else {
                        // Not granted yet: show the system permission dialog now. The grant
                        // callback starts sharing. Background location is never requested.
                        permissionLauncher.launch(
                            arrayOf(
                                android.Manifest.permission.ACCESS_FINE_LOCATION,
                                android.Manifest.permission.ACCESS_COARSE_LOCATION
                            )
                        )
                    }
                }
            }
        )
    }
}

@Composable
private fun Sos2ResponsesSection(incident: SosIncidentState, myDeviceId: String?) {
    val latest = incident.latestResponses()
    SectionHeader(stringResource(R.string.sos2_responses_title))
    SurfaceCard(paper = true, padding = PaddingValues(vertical = 4.dp)) {
        if (latest.isEmpty()) {
            Text(
                stringResource(R.string.sos2_responses_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = Sf.colors.muted,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
            )
        } else {
            latest.forEachIndexed { i, r ->
                if (i > 0) RowDivider(inset = false)
                GroupRow(
                    title = sos2SenderName(r.senderId, r.senderAlias, r.senderId == myDeviceId),
                    subtitle = sos2Time(r.atMillis, System.currentTimeMillis()),
                    value = sos2ResponseLabel(r.response),
                    icon = when (r.response) {
                        SosResponse.SEEN -> SfIcons.Eye
                        SosResponse.CAN_GO -> SfIcons.Check
                        SosResponse.CANNOT_GO -> SfIcons.Pause
                        SosResponse.GOING -> SfIcons.Phone
                    },
                    iconTint = when (r.response) {
                        SosResponse.CANNOT_GO -> Sf.colors.attention
                        SosResponse.GOING -> Sf.colors.ok
                        else -> Sf.colors.secondary
                    }
                )
            }
        }
    }
}

@Composable
private fun Sos2SharedLocationsSection(incident: SosIncidentState, myDeviceId: String?, now: Long) {
    // The wire direction is parent → child only. A parent surface may show its own optimistic
    // share, but must never render another parent's precise location even if local state ever
    // contains one (defense in depth behind the receiver-role gate).
    val shares = incident.locationShares.filter { it.senderId == myDeviceId && !it.isExpired(now) }
    SectionHeader(stringResource(R.string.sos2_location_shared_title))
    SurfaceCard(paper = true, padding = PaddingValues(vertical = 4.dp)) {
        if (shares.isEmpty()) {
            Text(
                stringResource(R.string.sos2_location_shared_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = Sf.colors.muted,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
            )
        } else {
            shares.forEachIndexed { i, share ->
                if (i > 0) RowDivider(inset = false)
                Sos2LocationShareRow(share, myDeviceId, now)
            }
        }
    }
}

@Composable
private fun Sos2LocationShareRow(share: SosLocationShare, myDeviceId: String?, now: Long) {
    val ageMs = now - share.atMillis
    val ageLabel = when {
        ageMs < 60_000L -> stringResource(R.string.sos2_location_freshness_now)
        ageMs < 3_600_000L -> stringResource(R.string.sos2_location_freshness_minutes, ageMs / 60_000L)
        else -> stringResource(R.string.sos2_location_expired)
    }
    val freshness = stringResource(R.string.sos2_location_freshness, ageLabel, share.accuracy.toInt())
    val expired = share.isExpired(now)
    GroupRow(
        title = sos2SenderName(share.senderId, null, share.senderId == myDeviceId),
        subtitle = if (expired) stringResource(R.string.sos2_location_expired) else freshness,
        icon = Icons.Outlined.LocationOn,
        iconTint = if (expired) Sf.colors.muted else Sf.colors.accent,
        value = String.format(Locale.US, "%.5f, %.5f", share.latitude, share.longitude)
    )
    // ETA must be an explicitly labelled estimate, never a guarantee. We do not compute one
    // here (no route data on this phone); when the UI later shows one it must carry
    // sos2_location_eta_label + sos2_location_eta_disclaimer.
}

@Composable
private fun Sos2ChatSection(incident: SosIncidentState, myDeviceId: String?, now: Long) {
    val family by FamilyStore.state.collectAsStateWithLifecycle()
    val freeTextAllowed = FamilyActions.sosFreeTextAllowed(family, incident.incident.createdBy, receivedAt = now)
    var freeText by rememberSaveable(incident.incident.id) { mutableStateOf("") }
    SectionHeader(stringResource(R.string.sos2_chat_title))
    SurfaceCard(paper = true, padding = PaddingValues(vertical = 4.dp)) {
        if (incident.chat.isEmpty()) {
            Text(
                stringResource(R.string.sos2_chat_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = Sf.colors.muted,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
            )
        } else {
            incident.chat.takeLast(20).forEachIndexed { i, msg ->
                if (i > 0) RowDivider(inset = false)
                val isOwn = msg.senderId == myDeviceId
                val text = if (msg.kind == SosChatKind.QUICK_REPLY) {
                    SosQuickReply.fromWire(msg.text)?.let { sos2QuickReplyLabel(it) } ?: msg.text
                } else msg.text
                GroupRow(
                    title = sos2SenderName(msg.senderId, msg.senderAlias, isOwn),
                    subtitle = text,
                    value = sos2Time(msg.atMillis, now)
                )
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    // Fixed quick replies always work; free text requires the remote child's capability.
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CapsuleButton(
            stringResource(R.string.sos2_chat_quick_on_my_way),
            onClick = { FamilyActions.sosChat(incident.incident.id, SosChatKind.QUICK_REPLY, SosQuickReply.ON_MY_WAY.wire) },
            modifier = Modifier.weight(1f)
        )
        CapsuleButton(
            stringResource(R.string.sos2_chat_quick_calling_you),
            onClick = { FamilyActions.sosChat(incident.incident.id, SosChatKind.QUICK_REPLY, SosQuickReply.CALLING_YOU.wire) },
            modifier = Modifier.weight(1f)
        )
    }
    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CapsuleButton(
            stringResource(R.string.sos2_chat_quick_stay_calm),
            onClick = { FamilyActions.sosChat(incident.incident.id, SosChatKind.QUICK_REPLY, SosQuickReply.STAY_CALM.wire) },
            modifier = Modifier.weight(1f)
        )
        CapsuleButton(
            stringResource(R.string.sos2_chat_quick_help_coming),
            onClick = { FamilyActions.sosChat(incident.incident.id, SosChatKind.QUICK_REPLY, SosQuickReply.HELP_COMING.wire) },
            modifier = Modifier.weight(1f)
        )
    }
    Spacer(Modifier.height(8.dp))
    CapsuleButton(
        stringResource(R.string.sos2_chat_quick_ok_seen),
        onClick = { FamilyActions.sosChat(incident.incident.id, SosChatKind.QUICK_REPLY, SosQuickReply.OK_SEEN.wire) },
        modifier = Modifier.fillMaxWidth()
    )
    if (freeTextAllowed) {
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = freeText,
            onValueChange = { if (it.length <= SosRules.MAX_FREE_TEXT_CHARS) freeText = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text(stringResource(R.string.sos2_child_free_text_hint)) }
        )
        Spacer(Modifier.height(8.dp))
        PrimaryButton(
            stringResource(R.string.sos2_child_free_text_send),
            enabled = freeText.isNotBlank(),
            onClick = {
                if (FamilyActions.sosChat(incident.incident.id, SosChatKind.FREE_TEXT, freeText)) {
                    freeText = ""
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
    }
}
