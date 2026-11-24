package com.childsafety.engine.ui.parent

import com.childsafety.engine.ui.pairing.ParentPairingScreen
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.sync.FamilyActions
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.BatteryStd
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.QueryStats
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.WbSunny
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.R
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.RequestStatus
import com.childsafety.engine.family.SafetySignal
import com.childsafety.engine.family.TimeRequest
import com.childsafety.engine.ui.AppActions
import com.childsafety.engine.ui.child.reasonLabel
import com.childsafety.engine.ui.components.Avatar
import com.childsafety.engine.ui.components.CapsuleButton
import com.childsafety.engine.ui.components.EmptyState
import com.childsafety.engine.ui.components.SurfaceCard
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.IconTile
import com.childsafety.engine.ui.components.InfoChip
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.Page
import com.childsafety.engine.ui.components.QuickTile
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.components.SectionHeader
import com.childsafety.engine.ui.components.StatusDot
import com.childsafety.engine.ui.components.TimeRing
import com.childsafety.engine.ui.components.severityColor
import com.childsafety.engine.ui.formatClock
import com.childsafety.engine.ui.formatMinutes
import com.childsafety.engine.ui.formatSignalTime
import com.childsafety.engine.ui.minutesPlural
import com.childsafety.engine.ui.severityLabel
import com.childsafety.engine.ui.signalIcon
import com.childsafety.engine.ui.signalLabel
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfPalette
import com.childsafety.engine.ui.theme.SfIcons
import java.text.SimpleDateFormat
import java.util.Date

private val CardGap = 14.dp

/** Parent "Ma" (Figma 10:15): time ring, pending request, quick actions, signals. */
@Composable
fun TodayScreen(state: FamilyState, actions: AppActions) {
    val usage by actions.usage.collectAsStateWithLifecycle()
    val permissions by actions.permissions.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { actions.refresh() }
    val now = System.currentTimeMillis()
    val name = state.childName.ifBlank { stringResource(R.string.child_default_name) }
    var answering by remember { mutableStateOf<TimeRequest?>(null) }
    var pairing by remember { mutableStateOf(false) }
    if (pairing) {
        androidx.activity.compose.BackHandler { pairing = false }
        ParentPairingScreen(onClose = { pairing = false })
        return
    }
    answering?.let { request -> ApproveRequestSheet(request, name, usage.totalMinutes, state) { answering = null } }

    Page(
        title = stringResource(R.string.tab_today),
        eyebrow = todayLabel(now),
        trailing = if (state.childName.isNotBlank()) ({ Avatar(state.childName.take(1).uppercase()) }) else null
    ) {
        if (state.role == DeviceRole.PARENT && !FamilySync.isPaired && !com.childsafety.engine.ui.DemoMode.active) {
            SurfaceCard(padding = androidx.compose.foundation.layout.PaddingValues(20.dp)) {
                IconTile(SfIcons.Phone, size = 40.dp, iconSize = 20.dp)
                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.pairing_connect_title), style = MaterialTheme.typography.headlineSmall, color = Sf.colors.ink)
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.pairing_connect_body), style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary)
                Spacer(Modifier.height(16.dp))
                com.childsafety.engine.ui.components.PrimaryButton(stringResource(R.string.pairing_scan), onClick = { pairing = true })
            }
            return@Page
        }

        val left = LimitPolicy.minutesLeft(state, usage.totalMinutes, now)
        val limit = state.limits.dailyLimitMinutes + LimitPolicy.bonusToday(state, now)
        HeroCard(
            name = name,
            usedMinutes = usage.totalMinutes,
            limitMinutes = limit,
            detail = when {
                // The parent phone shows the child's minutes (heartbeat); only the child phone needs usage access.
                state.role == DeviceRole.CHILD && !permissions.usageAccess -> stringResource(R.string.today_usage_off)
                left == null -> stringResource(R.string.today_no_limit)
                left == 0 -> stringResource(R.string.today_limit_used)
                else -> stringResource(R.string.today_left_short, minutesPlural(left))
            },
            downtime = state.limits.downtime.takeIf { it.enabled }?.let { formatClock(it.startMinute) }
        )
        Spacer(Modifier.height(CardGap))

        state.requests.firstOrNull { it.status == RequestStatus.PENDING }?.let { request ->
            RequestCard(request, name, onOpen = { answering = request })
            Spacer(Modifier.height(CardGap))
        }

        QuickActions(state, now)
        Spacer(Modifier.height(CardGap))

        // 2.6.0: the child's phone at a glance (heartbeat) and the week.
        if (state.role == DeviceRole.PARENT) {
            ChildPhoneStatus(state, now)
            WeekCard(state, now)
        }

        if (state.role == DeviceRole.CHILD && !permissions.usageAccess) {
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

        SectionHeader(stringResource(R.string.signals_title), large = true)
        SurfaceCard(paper = true, padding = androidx.compose.foundation.layout.PaddingValues(vertical = 4.dp)) {
            val recent = state.signals.take(5)
            if (recent.isEmpty()) {
                EmptyState(
                    icon = Icons.Outlined.NotificationsNone,
                    title = stringResource(R.string.signals_empty_title),
                    body = stringResource(R.string.signals_empty_body)
                )
            } else {
                recent.forEach { SignalRow(it) }
            }
        }
        Spacer(Modifier.height(Sf.groupGap))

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

/** "Péntek, okt. 31." in the app language. */
@Composable
private fun todayLabel(now: Long): String {
    val locale = LocalConfiguration.current.locales[0]
    val text = SimpleDateFormat(stringResource(R.string.today_date_pattern), locale).format(Date(now))
    return text.replaceFirstChar { it.titlecase(locale) }
}

@Composable
private fun HeroCard(name: String, usedMinutes: Int, limitMinutes: Int, detail: String, downtime: String?) {
    val used = formatMinutes(usedMinutes)
    val limitText = if (limitMinutes > 0) formatMinutes(limitMinutes) else stringResource(R.string.limits_none)
    val a11y = stringResource(R.string.ring_a11y, used, limitText)
    SurfaceCard(padding = androidx.compose.foundation.layout.PaddingValues(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TimeRing(
                progress = if (limitMinutes > 0) usedMinutes / limitMinutes.toFloat() else 0f,
                size = 136.dp,
                modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = a11y }
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("%d:%02d".format(usedMinutes / 60, usedMinutes % 60), style = MaterialTheme.typography.displaySmall.copy(fontSize = 28.sp, lineHeight = 32.sp), color = Sf.colors.ink)
                    Text(stringResource(R.string.tab_today).lowercase(), style = MaterialTheme.typography.bodySmall, color = Sf.colors.muted)
                }
            }
            Spacer(Modifier.width(20.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(name, style = MaterialTheme.typography.headlineSmall, color = Sf.colors.ink)
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary)
                InfoChip(stringResource(R.string.chip_limit, limitText), SfIcons.Hourglass16)
                if (downtime != null && LocalConfiguration.current.screenWidthDp >= 420) {
                    InfoChip(stringResource(R.string.chip_downtime, downtime), Icons.Outlined.Bedtime)
                }
            }
        }
    }
}

@Composable
private fun RequestCard(request: TimeRequest, name: String, onOpen: () -> Unit) {
    SurfaceCard(
        modifier = Modifier.clickable(role = Role.Button, onClick = onOpen),
        paper = true,
        padding = androidx.compose.foundation.layout.PaddingValues(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(SfIcons.Clock, tint = Sf.colors.accent)
            Spacer(Modifier.width(12.dp))
            Column {
                Text(
                    stringResource(R.string.request_card_title, name, request.minutes),
                    style = MaterialTheme.typography.titleMedium,
                    color = Sf.colors.ink
                )
                val time = if (System.currentTimeMillis() - request.requestedAt < 2 * 60_000L) stringResource(R.string.request_now)
                else formatSignalTime(request.requestedAt)
                Spacer(Modifier.height(2.dp))
                Text(
                    listOfNotNull(request.reason?.let { reasonLabel(it) }, time).joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Sf.colors.secondary
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CapsuleButton(
                stringResource(R.string.request_deny),
                onClick = { FamilyActions.answer(request.id, approve = false) },
                modifier = Modifier.weight(1f)
            )
            CapsuleButton(
                stringResource(R.string.request_approve),
                onClick = { FamilyActions.answer(request.id, approve = true) },
                modifier = Modifier.weight(1f),
                filled = true,
                icon = SfIcons.Check
            )
        }
    }
}

@Composable
private fun QuickActions(state: FamilyState, now: Long) {
    val paused = state.pauseUntil > now
    val bedtime = state.bedtimeFrom > 0 && LimitPolicy.isDowntime(state, now)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        QuickTile(
            icon = SfIcons.Plus,
            label = stringResource(R.string.quick_plus15),
            modifier = Modifier.weight(1f),
            onClick = { FamilyActions.quick(FamilyActions.Quick.PLUS_15) }
        )
        QuickTile(
            icon = if (paused) Icons.Outlined.PlayArrow else SfIcons.Pause,
            label = stringResource(if (paused) R.string.quick_pause_end else R.string.quick_pause_short),
            modifier = Modifier.weight(1f),
            active = paused,
            onClick = {
                FamilyActions.quick(if (paused) FamilyActions.Quick.PAUSE_END else FamilyActions.Quick.PAUSE_NOW)
            }
        )
        QuickTile(
            icon = if (bedtime) SfIcons.Sun else SfIcons.Moon,
            label = stringResource(if (bedtime) R.string.quick_bedtime_end else R.string.quick_bedtime),
            modifier = Modifier.weight(1f),
            active = bedtime,
            onClick = { FamilyActions.quick(if (bedtime) FamilyActions.Quick.BEDTIME_END else FamilyActions.Quick.BEDTIME_NOW) }
        )
    }
    // Timed pause (2.6.0, "Vacsoraidő"): ends by itself.
    if (!paused) {
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QuickTile(
                icon = SfIcons.Pause,
                label = stringResource(R.string.quick_pause_30),
                modifier = Modifier.weight(1f),
                onClick = { FamilyActions.pauseFor(30) }
            )
            QuickTile(
                icon = SfIcons.Pause,
                label = stringResource(R.string.quick_pause_60),
                modifier = Modifier.weight(1f),
                onClick = { FamilyActions.pauseFor(60) }
            )
        }
    } else {
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.quick_paused_until, formatClock(LimitPolicy.minuteOfDay(state.pauseUntil))),
            style = MaterialTheme.typography.bodySmall,
            color = Sf.colors.secondary,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
    }
}

/** Battery, protection coverage and last contact of the child's phone (2.6.0, from the heartbeat). */
@Composable
private fun ChildPhoneStatus(state: FamilyState, now: Long) {
    val battery = state.childBatteryPct
    val coverage = state.childCoveragePct
    if (battery == null && coverage == null && state.childSeenAt == 0L) return
    InsetGroup(header = stringResource(R.string.child_phone_header)) {
        var first = true
        if (battery != null) {
            GroupRow(
                title = stringResource(R.string.child_phone_battery),
                icon = Icons.Outlined.BatteryStd,
                iconTint = if (battery <= FamilyActions.LOW_BATTERY_PCT && state.childCharging != true) Sf.colors.attention else null,
                value = if (state.childCharging == true) stringResource(R.string.child_phone_battery_charging, battery) else "$battery%"
            )
            first = false
        }
        if (coverage != null && state.protection.enabled) {
            if (!first) RowDivider()
            GroupRow(
                title = stringResource(R.string.child_phone_coverage),
                subtitle = stringResource(R.string.child_phone_coverage_sub),
                leading = { com.childsafety.engine.ui.components.PlateMark() },
                iconTint = if (coverage < 90) Sf.colors.attention else null,
                value = "$coverage%"
            )
            first = false
        }
        if (state.childSeenAt > 0L) {
            if (!first) RowDivider()
            GroupRow(
                title = stringResource(R.string.child_phone_seen),
                icon = SfIcons.Clock,
                iconTint = if (now - state.childSeenAt > 2 * 3_600_000L) Sf.colors.attention else null,
                value = android.text.format.DateUtils.getRelativeTimeSpanString(state.childSeenAt, now, android.text.format.DateUtils.MINUTE_IN_MILLIS).toString()
            )
        }
    }
}

/** The last 7 days (2.6.0): average screen time, covered images, signals. Counts only. */
@Composable
private fun WeekCard(state: FamilyState, now: Long) {
    if (state.childWeek.isEmpty()) return
    val s = com.childsafety.engine.family.WeeklySummary.of(state.childWeek, state.signals, now)
    InsetGroup(header = stringResource(R.string.week_header), footer = stringResource(R.string.week_footer)) {
        GroupRow(title = stringResource(R.string.week_average), icon = SfIcons.Hourglass, value = formatMinutes(s.averageMinutes))
        RowDivider()
        GroupRow(title = stringResource(R.string.week_total), icon = Icons.Outlined.QueryStats, value = formatMinutes(s.totalMinutes))
        RowDivider()
        GroupRow(
            title = stringResource(R.string.week_covered),
            leading = { com.childsafety.engine.ui.components.PlateMark() },
            value = s.coveredImages.toString()
        )
        RowDivider()
        GroupRow(title = stringResource(R.string.week_signals), icon = Icons.Outlined.NotificationsNone, value = s.signals.values.sum().toString())
    }
}

@Composable
fun SignalRow(signal: SafetySignal) {
    val color = severityColor(signal.severity)
    GroupRow(
        title = signalLabel(signal.category),
        subtitle = "${severityLabel(signal.severity)} · ${formatSignalTime(signal.atMillis)}",
        icon = signalIcon(signal.category),
        // A covered image is shown as what it is: the black plate.
        leading = if (signal.category == com.childsafety.engine.family.SignalCategory.EXPLICIT_IMAGE) ({ com.childsafety.engine.ui.components.PlateMark() }) else null,
        trailing = { StatusDot(color, Modifier.padding(start = 8.dp)) }
    )
}
