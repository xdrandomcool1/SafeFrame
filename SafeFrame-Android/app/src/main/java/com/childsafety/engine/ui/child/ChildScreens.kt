package com.childsafety.engine.ui.child

import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.remember
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import com.childsafety.engine.ui.components.SurfaceCard
import com.childsafety.engine.ui.components.SecondaryButton
import com.childsafety.engine.ui.components.StatTile
import com.childsafety.engine.ui.components.TimeRing
import com.childsafety.engine.ui.theme.SfPalette
import com.childsafety.engine.ui.theme.SfIcons
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Sos
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.R
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.RequestStatus
import com.childsafety.engine.ui.AppActions
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.Page
import com.childsafety.engine.ui.components.PrimaryButton
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.formatClock
import com.childsafety.engine.ui.formatMinutes
import com.childsafety.engine.ui.minutesPlural
import com.childsafety.engine.ui.theme.Sf

/** Child "Ma" (Figma 10:116): big time-left ring, two stats, "Több időt kérek", Kék Vonal. */
@Composable
fun ChildTodayScreen(state: FamilyState, actions: AppActions, onOpenParentMode: () -> Unit) {
    val usage by actions.usage.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { actions.refresh() }
    var asking by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val now = System.currentTimeMillis()
    val left = LimitPolicy.minutesLeft(state, usage.totalMinutes, now)
    val limit = state.limits.dailyLimitMinutes + LimitPolicy.bonusToday(state, now)

    Page(title = stringResource(R.string.tab_today), eyebrow = state.childName.ifBlank { null }) {
        val status = when {
            state.pauseUntil > now -> stringResource(R.string.child_paused)
            LimitPolicy.isDowntime(state, now) -> stringResource(R.string.child_downtime, formatClock(state.limits.downtime.endMinute))
            left == null -> stringResource(R.string.today_no_limit)
            left == 0 -> stringResource(R.string.today_limit_used)
            else -> null
        }
        val ringA11y = status ?: stringResource(R.string.child_ring_a11y, minutesPlural(left ?: 0))
        SurfaceCard(padding = PaddingValues(24.dp)) {
            TimeRing(
                progress = if (left != null && limit > 0) usage.totalMinutes / limit.toFloat() else 0f,
                size = 230.dp,
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .semantics(mergeDescendants = true) { contentDescription = ringA11y }
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (left != null && status == null) {
                        Text("$left", style = MaterialTheme.typography.displayLarge.copy(fontSize = 64.sp, lineHeight = 68.sp, fontWeight = FontWeight.Medium, letterSpacing = (-1).sp), color = Sf.colors.ink)
                        Text(stringResource(R.string.child_minutes_left_unit), style = MaterialTheme.typography.bodyLarge.copy(fontSize = 13.sp, lineHeight = 15.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), color = Sf.colors.secondary)
                    } else {
                        Text(
                            status ?: "",
                            style = MaterialTheme.typography.titleMedium,
                            color = Sf.colors.ink,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 36.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatTile(stringResource(R.string.child_used_label), formatMinutes(usage.totalMinutes), Modifier.weight(1f))
                StatTile(
                    stringResource(R.string.child_limit_label),
                    if (state.limits.dailyLimitMinutes == 0) stringResource(R.string.limits_none) else formatMinutes(limit),
                    Modifier.weight(1f)
                )
            }
        }
        Spacer(Modifier.height(18.dp))

        val latest = state.requests.firstOrNull()
        val pending = latest?.status == RequestStatus.PENDING
        // The answer arriving while the child watches: a success buzz for "yes", a soft one for "no".
        val haptics = com.childsafety.engine.ui.rememberHaptics()
        var seen by remember { mutableStateOf(latest?.id to latest?.status) }
        LaunchedEffect(latest?.id, latest?.status) {
            val (id, status) = seen
            if (latest != null && id == latest.id && status == RequestStatus.PENDING) {
                if (latest.status == RequestStatus.APPROVED) haptics.success()
                if (latest.status == RequestStatus.DENIED) haptics.reject()
            }
            seen = latest?.id to latest?.status
        }
        if (latest != null && now - latest.requestedAt < 24 * 3_600_000L) {
            InsetGroup {
                GroupRow(
                    title = when (latest.status) {
                        RequestStatus.PENDING -> stringResource(R.string.child_request_pending, minutesPlural(latest.minutes))
                        RequestStatus.APPROVED -> stringResource(R.string.child_request_approved, minutesPlural(latest.grantedMinutes ?: latest.minutes))
                        RequestStatus.DENIED -> stringResource(R.string.child_request_denied)
                    },
                    subtitle = if (pending) stringResource(
                        if (com.childsafety.engine.sync.FamilySync.isPaired) R.string.child_request_pending_paired
                        else R.string.child_request_pending_sub
                    ) else null,
                    icon = when (latest.status) {
                        RequestStatus.PENDING -> Icons.Outlined.Schedule
                        RequestStatus.APPROVED -> Icons.Outlined.CheckCircle
                        RequestStatus.DENIED -> Icons.Outlined.Close
                    },
                    iconTint = when (latest.status) {
                        RequestStatus.APPROVED -> Sf.colors.ok
                        RequestStatus.PENDING -> Sf.colors.secondary
                        RequestStatus.DENIED -> Sf.colors.secondary
                    }
                )
            }
        }
        if (!pending) {
            PrimaryButton(stringResource(R.string.child_ask_more), { asking = true }, icon = SfIcons.Clock, height = 64.dp)
            Spacer(Modifier.height(18.dp))
        }

        val protectionRunning by actions.screenProtectionRunning.collectAsStateWithLifecycle()
        if (state.protection.enabled && !protectionRunning) {
            InsetGroup {
                GroupRow(
                    title = stringResource(R.string.child_protection_title),
                    subtitle = stringResource(R.string.child_protection_sub),
                    leading = { com.childsafety.engine.ui.components.PlateMark() },
                    showChevron = true,
                    onClick = actions::startScreenProtection
                )
            }
        }

        SurfaceCard(padding = PaddingValues(vertical = 4.dp)) {
            GroupRow(
                title = stringResource(R.string.help_line_title),
                subtitle = stringResource(R.string.help_line_sub_short),
                icon = SfIcons.Phone,
                showChevron = true,
                onClick = {
                    context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:116111")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            )
        }
        Spacer(Modifier.height(18.dp))

        // SOS to the parent's phone (2.6.0), with the position when there is one. Asks once first.
        if (com.childsafety.engine.sync.FamilySync.isPaired) {
            var confirmSos by remember { mutableStateOf(false) }
            var sosSent by remember { mutableStateOf(false) }
            SurfaceCard(padding = PaddingValues(vertical = 4.dp)) {
                GroupRow(
                    title = stringResource(if (sosSent) R.string.sos_sent else R.string.sos_title),
                    subtitle = stringResource(R.string.sos_sub),
                    icon = Icons.Outlined.Sos,
                    iconTint = Sf.colors.attention,
                    showChevron = !sosSent,
                    onClick = { if (!sosSent) confirmSos = true }
                )
            }
            if (confirmSos) {
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { confirmSos = false },
                    title = { Text(stringResource(R.string.sos_confirm_title)) },
                    text = { Text(stringResource(R.string.sos_confirm_body)) },
                    confirmButton = {
                        androidx.compose.material3.TextButton(onClick = {
                            confirmSos = false
                            sosSent = true
                            com.childsafety.engine.sync.SosSender.send(context)
                        }) { Text(stringResource(R.string.sos_confirm_send)) }
                    },
                    dismissButton = {
                        androidx.compose.material3.TextButton(onClick = { confirmSos = false }) { Text(stringResource(R.string.sos_cancel)) }
                    }
                )
            }
            Spacer(Modifier.height(18.dp))
        }

        // Not in the Figma frame (it has no way back to the parent view): kept as a quiet link.
        SecondaryButton(stringResource(R.string.parent_mode_title), onOpenParentMode, color = Sf.colors.secondary)
    }

    if (asking) {
        RequestTimeSheet(onDismiss = { asking = false })
    }
}

/** What SafeFrame watches, what it never sees, and what the parent gets. Always open to the child. */
@Composable
fun TransparencyScreen(state: FamilyState, backLabel: String? = null, onBack: (() -> Unit)? = null) {
    Page(
        title = stringResource(R.string.tab_transparency_long),
        subtitle = stringResource(R.string.transparency_subtitle),
        backLabel = backLabel,
        onBack = onBack
    ) {
        InsetGroup(header = stringResource(R.string.watch_header)) {
            stringArrayResource(R.array.watch_items).forEachIndexed { i, item ->
                if (i > 0) RowDivider()
                GroupRow(title = item, icon = Icons.Outlined.CheckCircle, iconTint = Sf.colors.ok)
            }
        }
        InsetGroup(header = stringResource(R.string.parent_sees_header), footer = stringResource(R.string.parent_sees_footer)) {
            stringArrayResource(R.array.parent_sees_items).forEachIndexed { i, item ->
                if (i > 0) RowDivider(inset = false)
                GroupRow(title = item)
            }
        }
        InsetGroup(header = stringResource(R.string.never_header), footer = stringResource(R.string.never_footer)) {
            stringArrayResource(R.array.never_items).forEachIndexed { i, item ->
                if (i > 0) RowDivider()
                GroupRow(title = item, icon = Icons.Outlined.Close, iconTint = Sf.colors.secondary)
            }
        }
        InsetGroup(header = stringResource(R.string.transparency_limits_header)) {
            val limits = state.limits
            GroupRow(
                title = stringResource(R.string.limits_daily_title),
                value = if (limits.dailyLimitMinutes == 0) stringResource(R.string.limits_none) else formatMinutes(limits.dailyLimitMinutes)
            )
            RowDivider(inset = false)
            GroupRow(
                title = stringResource(R.string.limits_downtime_title),
                value = if (limits.downtime.enabled) "${formatClock(limits.downtime.startMinute)}–${formatClock(limits.downtime.endMinute)}"
                else stringResource(R.string.state_off)
            )
            RowDivider(inset = false)
            GroupRow(
                title = stringResource(R.string.settings_nudges),
                value = stringResource(if (state.keyboardNudges) R.string.state_on else R.string.state_off)
            )
            RowDivider(inset = false)
            // Honest about the debug detection log: the child sees when it is on.
            val context = androidx.compose.ui.platform.LocalContext.current
            GroupRow(
                title = stringResource(R.string.transparency_detection_log),
                subtitle = stringResource(R.string.transparency_detection_log_sub),
                value = stringResource(
                    if (com.childsafety.engine.telemetry.DetectionLog.isEnabled(context)) R.string.state_on else R.string.state_off
                )
            )
        }
    }
}
