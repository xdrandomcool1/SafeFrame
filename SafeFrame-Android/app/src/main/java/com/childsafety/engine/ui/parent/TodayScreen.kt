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
import androidx.compose.material.icons.outlined.BatteryAlert
import androidx.compose.material.icons.outlined.BatteryChargingFull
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
    var allSignals by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var choosingPause by remember { mutableStateOf(false) }
    // 2.7.0: what was new when the parent opened "Ma"; the tab's dot goes away now, the pills stay.
    val seenBefore = remember { state.signalsSeenAt }
    LaunchedEffect(state.signals.firstOrNull()?.atMillis) {
        val newest = state.signals.maxOfOrNull { it.atMillis } ?: 0L
        if (newest > state.signalsSeenAt) FamilyStore.update { it.copy(signalsSeenAt = newest) }
    }
    if (pairing) {
        androidx.activity.compose.BackHandler { pairing = false }
        ParentPairingScreen(onClose = { pairing = false })
        return
    }
    if (allSignals) {
        androidx.activity.compose.BackHandler { allSignals = false }
        SignalsScreen(state, seenBefore, onBack = { allSignals = false })
        return
    }
    answering?.let { request -> ApproveRequestSheet(request, name, usage.totalMinutes, state) { answering = null } }
    if (choosingPause) PauseChooser(state, onDismiss = { choosingPause = false })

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
        val limit = LimitPolicy.limitToday(state, now)
        val child = state.child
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
            downtime = state.limits.downtime.takeIf { it.enabled }?.let { formatClock(it.startMinute) },
            battery = child.batteryPct.takeIf { state.role == DeviceRole.PARENT },
            batteryLow = child.batteryLow,
            charging = child.charging == true
        )
        Spacer(Modifier.height(CardGap))

        if (state.role == DeviceRole.PARENT) {
            ChildPhoneStatus(state, name, now)
        }

        state.requests.firstOrNull { it.isOpen(now) }?.let { request ->
            RequestCard(request, name, onOpen = { answering = request })
            Spacer(Modifier.height(CardGap))
        }

        QuickActions(state, now, onPause = { choosingPause = true })
        Spacer(Modifier.height(CardGap))

        if (state.role == DeviceRole.PARENT && child.week.size == 7) {
            WeekCard(state, child.week, now)
            Spacer(Modifier.height(Sf.groupGap))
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

        SectionHeader(
            stringResource(R.string.signals_title),
            large = true,
            trailing = if (state.signals.isNotEmpty()) ({
                Text(
                    stringResource(R.string.signals_all_count, state.signals.size),
                    style = Sf.label,
                    color = Sf.colors.accent,
                    modifier = Modifier
                        .clickable(role = Role.Button) { allSignals = true }
                        .padding(horizontal = 4.dp, vertical = 4.dp)
                )
            }) else null
        )
        SurfaceCard(paper = true, padding = androidx.compose.foundation.layout.PaddingValues(vertical = 4.dp)) {
            val recent = state.signals.take(5)
            if (recent.isEmpty()) {
                EmptyState(
                    icon = Icons.Outlined.NotificationsNone,
                    title = stringResource(R.string.signals_empty_title),
                    body = stringResource(R.string.signals_empty_body)
                )
            } else {
                recent.forEach { SignalRow(it, isNew = it.atMillis > seenBefore) }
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
private fun HeroCard(
    name: String, usedMinutes: Int, limitMinutes: Int, detail: String, downtime: String?,
    battery: Int? = null, batteryLow: Boolean = false, charging: Boolean = false
) {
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
                // 2.7.0: the child's battery from the heartbeat (5 % steps).
                if (battery != null) {
                    InfoChip(
                        stringResource(if (charging) R.string.chip_battery_charging else R.string.chip_battery, battery),
                        when {
                            charging -> Icons.Outlined.BatteryChargingFull
                            batteryLow -> Icons.Outlined.BatteryAlert
                            else -> Icons.Outlined.BatteryStd
                        }
                    )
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
private fun QuickActions(state: FamilyState, now: Long, onPause: () -> Unit) {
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
                // 2.7.0: starting a pause asks for how long; ending it is one tap.
                if (paused) FamilyActions.quick(FamilyActions.Quick.PAUSE_END) else onPause()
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
}

@Composable
fun SignalRow(signal: SafetySignal, isNew: Boolean = false) {
    val color = severityColor(signal.severity)
    GroupRow(
        title = signalLabel(signal.category),
        subtitle = "${severityLabel(signal.severity)} · ${formatSignalTime(signal.atMillis)}",
        icon = signalIcon(signal.category),
        // A covered image is shown as what it is: the black plate.
        leading = if (signal.category == com.childsafety.engine.family.SignalCategory.EXPLICIT_IMAGE) ({ com.childsafety.engine.ui.components.PlateMark() }) else null,
        trailing = {
            if (isNew) com.childsafety.engine.ui.components.NewPill(stringResource(R.string.signal_new), Modifier.padding(start = 8.dp))
            StatusDot(color, Modifier.padding(start = 8.dp))
        }
    )
}

/**
 * 2.7.0: the child's phone as the heartbeat reports it: when it last reported, whether the
 * screen protection runs and has usage access, how often it covered something today, and
 * whether its SafeFrame is older than this one. Quiet when everything is fine.
 */
@Composable
private fun ChildPhoneStatus(state: FamilyState, name: String, now: Long) {
    val child = state.child
    val rows = ArrayList<@Composable () -> Unit>()
    if (child.isStale(now)) rows += {
        GroupRow(
            title = stringResource(R.string.child_stale_title, name),
            subtitle = stringResource(R.string.child_stale_sub, android.text.format.DateUtils.getRelativeTimeSpanString(child.lastSeenAt, now, android.text.format.DateUtils.MINUTE_IN_MILLIS).toString()),
            icon = Icons.Outlined.Info,
            iconTint = Sf.colors.attention
        )
    }
    if (state.protection.enabled && state.childProtectionRunning == false) rows += {
        GroupRow(
            title = stringResource(R.string.today_protection_stopped, name),
            subtitle = stringResource(R.string.today_protection_stopped_sub),
            leading = { com.childsafety.engine.ui.components.PlateMark() },
            trailing = { StatusDot(Sf.colors.attention, Modifier.padding(start = 8.dp)) }
        )
    } else if (state.protection.enabled && child.coveredToday != null) rows += {
        val covered = child.coveredToday ?: 0
        GroupRow(
            title = stringResource(R.string.ai_title),
            subtitle = if (covered > 0) androidx.compose.ui.res.pluralStringResource(R.plurals.covered_today, covered, covered)
            else stringResource(R.string.today_protection_nothing),
            leading = { com.childsafety.engine.ui.components.PlateMark() },
            trailing = { StatusDot(if (state.childProtectionRunning == true) Sf.colors.ok else Sf.colors.muted, Modifier.padding(start = 8.dp)) }
        )
    }
    if (state.childUsageAccess == false) rows += {
        GroupRow(
            title = stringResource(R.string.today_no_usage_title, name),
            subtitle = stringResource(R.string.today_no_usage_sub),
            icon = Icons.Outlined.QueryStats,
            iconTint = Sf.colors.attention
        )
    }
    val childVersion = child.versionCode
    if (childVersion != null && childVersion < com.childsafety.engine.BuildConfig.VERSION_CODE) rows += {
        GroupRow(
            title = stringResource(R.string.today_child_outdated, name),
            subtitle = stringResource(R.string.today_child_outdated_sub, child.versionName ?: childVersion.toString()),
            icon = Icons.Outlined.Info,
            iconTint = Sf.colors.secondary
        )
    }
    if (rows.isEmpty()) return
    InsetGroup {
        rows.forEachIndexed { i, row ->
            if (i > 0) RowDivider()
            row()
        }
    }
}

/** 2.7.0: the last 7 days as bars, with the average and the busiest day. */
@Composable
private fun WeekCard(state: FamilyState, week: List<Int>, now: Long) {
    val locale = LocalConfiguration.current.locales[0]
    val symbols = java.text.DateFormatSymbols.getInstance(locale)
    val day = 24 * 3_600_000L
    val dates = (6 downTo 0).map { now - it * day }
    val labels = dates.map { d ->
        symbols.shortWeekdays[java.util.Calendar.getInstance().apply { timeInMillis = d }.get(java.util.Calendar.DAY_OF_WEEK)]
            .replaceFirstChar { it.titlecase(locale) }
    }
    val limits = dates.map { LimitPolicy.dailyLimitFor(state.limits, it) }
    val average = week.sum() / 7
    val busiest = week.indices.maxByOrNull { week[it] } ?: 6
    val busiestName = symbols.weekdays[java.util.Calendar.getInstance().apply { timeInMillis = dates[busiest] }.get(java.util.Calendar.DAY_OF_WEEK)]
    val spoken = week.indices.joinToString(", ") { "${labels[it]} ${week[it]}" }
    SectionHeader(stringResource(R.string.week_header))
    SurfaceCard(padding = androidx.compose.foundation.layout.PaddingValues(20.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(formatMinutes(average), style = MaterialTheme.typography.headlineSmall, color = Sf.colors.ink)
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.week_average), style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary, modifier = Modifier.padding(bottom = 4.dp))
        }
        Spacer(Modifier.height(16.dp))
        com.childsafety.engine.ui.components.WeekBars(
            week = week, limits = limits, dayLabels = labels,
            description = stringResource(R.string.week_a11y, spoken)
        )
        if (week[busiest] > 0) {
            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(R.string.week_busiest, busiestName, formatMinutes(week[busiest])),
                style = MaterialTheme.typography.bodySmall,
                color = Sf.colors.muted
            )
        }
    }
}

/** 2.7.0: how long "Szünet" lasts: 30 minutes, 1 or 2 hours, until the morning, or until switched off. */
@Composable
private fun PauseChooser(state: FamilyState, onDismiss: () -> Unit) {
    val now = System.currentTimeMillis()
    val morning = state.limits.downtime.endMinute.takeIf { state.limits.downtime.enabled } ?: (7 * 60)
    val untilMorning = run {
        val m = LimitPolicy.minuteOfDay(now)
        val minutes = if (m < morning) morning - m else 24 * 60 - m + morning
        minutes.coerceIn(5, FamilyActions.MAX_PAUSE_MINUTES)
    }
    val options = listOf(
        stringResource(R.string.pause_30) to 30,
        stringResource(R.string.pause_60) to 60,
        stringResource(R.string.pause_120) to 120,
        stringResource(R.string.pause_morning, formatClock(morning)) to untilMorning,
        stringResource(R.string.pause_open) to null
    )
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SfPalette.Sheet,
        title = { Text(stringResource(R.string.pause_title)) },
        text = {
            Column {
                options.forEachIndexed { i, (label, minutes) ->
                    if (i > 0) RowDivider(inset = false)
                    GroupRow(
                        title = label,
                        onClick = {
                            FamilyActions.quick(FamilyActions.Quick.PAUSE_NOW, minutes = minutes)
                            onDismiss()
                        }
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel), color = Sf.colors.secondary)
            }
        }
    )
}
