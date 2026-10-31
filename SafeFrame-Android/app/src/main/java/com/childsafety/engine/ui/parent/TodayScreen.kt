package com.childsafety.engine.ui.parent

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.PauseCircle
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.QueryStats
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.childsafety.engine.family.TimeRequest
import com.childsafety.engine.ui.child.reasonLabel
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.R
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.RequestStatus
import com.childsafety.engine.family.SafetySignal
import com.childsafety.engine.ui.AppActions
import com.childsafety.engine.ui.formatMinutes
import com.childsafety.engine.ui.formatSignalTime
import com.childsafety.engine.ui.minutesPlural
import com.childsafety.engine.ui.severityLabel
import com.childsafety.engine.ui.signalIcon
import com.childsafety.engine.ui.signalLabel
import com.childsafety.engine.ui.components.EmptyState
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.Page
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.components.StatusDot
import com.childsafety.engine.ui.components.SummaryCard
import com.childsafety.engine.ui.components.severityColor
import com.childsafety.engine.ui.theme.Sf

@Composable
fun TodayScreen(state: FamilyState, actions: AppActions) {
    val usage by actions.usage.collectAsStateWithLifecycle()
    val permissions by actions.permissions.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { actions.refresh() }
    val now = System.currentTimeMillis()
    var answering by remember { mutableStateOf<TimeRequest?>(null) }
    answering?.let { request ->
        ApproveRequestSheet(request, state.childName.ifBlank { stringResource(R.string.child_default_name) }) { answering = null }
    }

    Page(title = stringResource(R.string.tab_today)) {
        if (state.role == DeviceRole.PARENT) {
            InsetGroup(footer = stringResource(R.string.parent_device_footer)) {
                GroupRow(
                    title = stringResource(R.string.parent_device_title),
                    subtitle = stringResource(R.string.parent_device_body),
                    icon = Icons.Outlined.Info
                )
            }
            return@Page
        }

        val name = state.childName.ifBlank { stringResource(R.string.child_default_name) }
        val left = LimitPolicy.minutesLeft(state, usage.totalMinutes, now)
        val limit = state.limits.dailyLimitMinutes + LimitPolicy.bonusToday(state, now)
        SummaryCard(
            label = stringResource(R.string.today_usage_label, name),
            value = formatMinutes(usage.totalMinutes),
            detail = when {
                !permissions.usageAccess -> stringResource(R.string.today_usage_off)
                left == null -> stringResource(R.string.today_no_limit)
                left == 0 -> stringResource(R.string.today_limit_used)
                else -> stringResource(R.string.today_left, minutesPlural(left))
            },
            progress = if (left != null && limit > 0) usage.totalMinutes / limit.toFloat() else null
        )
        Spacer(Modifier.height(16.dp))

        val paused = state.pauseUntil > now
        val bedtime = state.bedtimeFrom > 0 && LimitPolicy.isDowntime(state, now)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            QuickAction(
                icon = Icons.Outlined.Add,
                label = stringResource(R.string.quick_plus15),
                modifier = Modifier.weight(1f),
                onClick = { FamilyStore.addBonusMinutes(15) }
            )
            QuickAction(
                icon = if (paused) Icons.Outlined.PlayCircle else Icons.Outlined.PauseCircle,
                label = stringResource(if (paused) R.string.quick_pause_end else R.string.quick_pause),
                modifier = Modifier.weight(1f),
                active = paused,
                onClick = {
                    FamilyStore.update { it.copy(pauseUntil = if (paused) 0 else System.currentTimeMillis() + 12 * 3_600_000L) }
                }
            )
            QuickAction(
                icon = if (bedtime) Icons.Outlined.WbSunny else Icons.Outlined.Bedtime,
                label = stringResource(if (bedtime) R.string.quick_bedtime_end else R.string.quick_bedtime),
                modifier = Modifier.weight(1f),
                active = bedtime,
                onClick = { FamilyStore.update { it.copy(bedtimeFrom = if (bedtime) 0 else System.currentTimeMillis()) } }
            )
        }
        Spacer(Modifier.height(Sf.groupGap))

        if (!permissions.usageAccess) {
            InsetGroup {
                GroupRow(
                    title = stringResource(R.string.perm_usage_title),
                    subtitle = stringResource(R.string.perm_usage_short),
                    icon = Icons.Outlined.QueryStats,
                    iconTint = Sf.colors.attention,
                    showChevron = true,
                    onClick = actions::openUsageAccessSettings
                )
            }
        }

        val pending = state.requests.filter { it.status == RequestStatus.PENDING }
        if (pending.isNotEmpty()) {
            InsetGroup(header = stringResource(R.string.requests_header), footer = stringResource(R.string.requests_footer)) {
                pending.forEachIndexed { i, request ->
                    if (i > 0) RowDivider()
                    GroupRow(
                        title = stringResource(R.string.request_title, name, minutesPlural(request.minutes)),
                        subtitle = listOfNotNull(formatSignalTime(request.requestedAt), request.reason?.let { reasonLabel(it) })
                            .joinToString(" · "),
                        onClick = { answering = request },
                        trailing = {
                            TextButton(onClick = { FamilyStore.answerRequest(request.id, approve = false) }) {
                                Text(stringResource(R.string.request_deny), color = Sf.colors.secondary)
                            }
                            TextButton(onClick = { FamilyStore.answerRequest(request.id, approve = true) }) {
                                Text(stringResource(R.string.request_approve), color = Sf.colors.accent)
                            }
                        }
                    )
                }
            }
        }

        InsetGroup(header = stringResource(R.string.signals_header), footer = stringResource(R.string.signals_footer)) {
            val recent = state.signals.take(5)
            if (recent.isEmpty()) {
                EmptyState(
                    icon = Icons.Outlined.NotificationsNone,
                    title = stringResource(R.string.signals_empty_title),
                    body = stringResource(R.string.signals_empty_body)
                )
            } else {
                recent.forEachIndexed { i, signal ->
                    if (i > 0) RowDivider()
                    SignalRow(signal)
                }
            }
        }

        if (usage.apps.isNotEmpty()) {
            InsetGroup(header = stringResource(R.string.top_apps_header)) {
                usage.apps.take(5).forEachIndexed { i, app ->
                    if (i > 0) RowDivider(inset = false)
                    GroupRow(title = app.label, value = formatMinutes(app.minutes))
                }
            }
        }
    }
}

@Composable
fun SignalRow(signal: SafetySignal) {
    val severity = severityLabel(signal.severity)
    GroupRow(
        title = signalLabel(signal.category),
        subtitle = "$severity · ${formatSignalTime(signal.atMillis)}",
        icon = signalIcon(signal.category),
        iconTint = severityColor(signal.severity),
        trailing = { StatusDot(severityColor(signal.severity)) }
    )
}

@Composable
private fun QuickAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false
) {
    Column(
        modifier
            .heightIn(min = 84.dp)
            .background(if (active) Sf.colors.accentSoft else Sf.colors.surface, Sf.groupShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 14.dp, horizontal = 8.dp)
            .semantics(mergeDescendants = true) { contentDescription = label },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(icon, contentDescription = null, tint = Sf.colors.accent, modifier = Modifier.size(26.dp))
        Text(label, style = MaterialTheme.typography.bodySmall, color = Sf.colors.ink, textAlign = TextAlign.Center)
    }
}
