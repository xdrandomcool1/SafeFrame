package com.childsafety.engine.ui.child

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.childsafety.engine.ui.components.SummaryCard
import com.childsafety.engine.ui.formatClock
import com.childsafety.engine.ui.formatMinutes
import com.childsafety.engine.ui.minutesPlural
import com.childsafety.engine.ui.theme.Sf

@Composable
fun ChildTodayScreen(state: FamilyState, actions: AppActions, onOpenParentMode: () -> Unit) {
    val usage by actions.usage.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { actions.refresh() }
    var asking by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val now = System.currentTimeMillis()
    val left = LimitPolicy.minutesLeft(state, usage.totalMinutes, now)
    val limit = state.limits.dailyLimitMinutes + LimitPolicy.bonusToday(state, now)
    val greeting = if (state.childName.isBlank()) stringResource(R.string.tab_today)
    else stringResource(R.string.child_greeting, state.childName)

    Page(title = greeting) {
        SummaryCard(
            label = stringResource(R.string.child_used_label),
            value = formatMinutes(usage.totalMinutes),
            detail = when {
                state.pauseUntil > now -> stringResource(R.string.child_paused)
                LimitPolicy.isDowntime(state, now) -> stringResource(R.string.child_downtime, formatClock(state.limits.downtime.endMinute))
                left == null -> stringResource(R.string.today_no_limit)
                left == 0 -> stringResource(R.string.today_limit_used)
                else -> stringResource(R.string.child_left, minutesPlural(left))
            },
            progress = if (left != null && limit > 0) usage.totalMinutes / limit.toFloat() else null
        )
        Spacer(Modifier.height(16.dp))

        val latest = state.requests.firstOrNull()
        val pending = latest?.status == RequestStatus.PENDING
        if (latest != null && now - latest.requestedAt < 24 * 3_600_000L) {
            InsetGroup {
                GroupRow(
                    title = when (latest.status) {
                        RequestStatus.PENDING -> stringResource(R.string.child_request_pending, minutesPlural(latest.minutes))
                        RequestStatus.APPROVED -> stringResource(R.string.child_request_approved, minutesPlural(latest.minutes))
                        RequestStatus.DENIED -> stringResource(R.string.child_request_denied)
                    },
                    subtitle = if (pending) stringResource(R.string.child_request_pending_sub) else null,
                    icon = when (latest.status) {
                        RequestStatus.PENDING -> Icons.Outlined.Schedule
                        RequestStatus.APPROVED -> Icons.Outlined.CheckCircle
                        RequestStatus.DENIED -> Icons.Outlined.Close
                    },
                    iconTint = when (latest.status) {
                        RequestStatus.APPROVED -> Sf.colors.ok
                        else -> Sf.colors.secondary
                    }
                )
            }
        }
        if (!pending) {
            PrimaryButton(stringResource(R.string.child_ask_more), { asking = true })
            Spacer(Modifier.height(Sf.groupGap))
        }

        InsetGroup(header = stringResource(R.string.help_header), footer = stringResource(R.string.help_footer)) {
            GroupRow(
                title = stringResource(R.string.help_line_title),
                subtitle = stringResource(R.string.help_line_sub),
                icon = Icons.Outlined.Call,
                showChevron = true,
                onClick = {
                    context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:116111")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            )
        }

        InsetGroup {
            GroupRow(
                title = stringResource(R.string.parent_mode_title),
                icon = Icons.Outlined.Lock,
                showChevron = true,
                onClick = onOpenParentMode
            )
        }
    }

    if (asking) {
        AlertDialog(
            onDismissRequest = { asking = false },
            containerColor = Sf.colors.surface,
            title = { Text(stringResource(R.string.child_ask_title)) },
            text = { Text(stringResource(R.string.child_ask_body)) },
            confirmButton = {
                TextButton(onClick = { FamilyStore.requestMoreTime(30); asking = false }) {
                    Text(minutesPlural(30), color = Sf.colors.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { FamilyStore.requestMoreTime(15); asking = false }) {
                    Text(minutesPlural(15), color = Sf.colors.accent)
                }
            }
        )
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
        }
    }
}
