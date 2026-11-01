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
import com.childsafety.engine.ui.components.GlassCard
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
import com.childsafety.engine.ui.theme.SfBrush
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
        if (state.role == DeviceRole.PARENT && !FamilySync.isPaired) {
            GlassCard(padding = androidx.compose.foundation.layout.PaddingValues(20.dp)) {
                IconTile(SfIcons.Phone, tint = SfPalette.Mint, size = 44.dp, iconSize = 22.dp)
                Spacer(Modifier.height(14.dp))
                Text(stringResource(R.string.pairing_connect_title), style = MaterialTheme.typography.headlineSmall, color = Color.White)
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.pairing_connect_body), style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp), color = Sf.text75)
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
                !permissions.usageAccess -> stringResource(R.string.today_usage_off)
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

        SectionHeader(stringResource(R.string.signals_title), large = true)
        GlassCard(shape = Sf.groupShape, fillAlpha = 0.10f, padding = androidx.compose.foundation.layout.PaddingValues(vertical = 4.dp)) {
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
        Spacer(Modifier.height(28.dp))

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
    GlassCard(padding = androidx.compose.foundation.layout.PaddingValues(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TimeRing(
                progress = if (limitMinutes > 0) usedMinutes / limitMinutes.toFloat() else 0f,
                size = 120.dp,
                modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = a11y }
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("%d:%02d".format(usedMinutes / 60, usedMinutes % 60), style = MaterialTheme.typography.displaySmall.copy(fontSize = 28.sp, lineHeight = 33.sp, letterSpacing = (-0.42).sp), color = Color.White)
                    Text(stringResource(R.string.tab_today).lowercase(), style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium), color = Sf.colors.secondary)
                }
            }
            Spacer(Modifier.width(18.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(name, style = MaterialTheme.typography.headlineSmall.copy(fontSize = 24.sp, lineHeight = 28.sp), color = Color.White)
                Text(detail, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 18.sp), color = Sf.text75)
                InfoChip(stringResource(R.string.chip_limit, limitText), SfIcons.Hourglass16, SfPalette.Mint)
                if (downtime != null && LocalConfiguration.current.screenWidthDp >= 420) {
                    // iOS shows the downtime chip too; on the 412 dp Android frame Figma drops it.
                    InfoChip(stringResource(R.string.chip_downtime, downtime), Icons.Outlined.Bedtime, SfPalette.Lilac)
                }
            }
        }
    }
}

@Composable
private fun RequestCard(request: TimeRequest, name: String, onOpen: () -> Unit) {
    GlassCard(
        modifier = Modifier.clickable(role = Role.Button, onClick = onOpen),
        shape = Sf.groupShape,
        tint = SfBrush.Request,
        padding = androidx.compose.foundation.layout.PaddingValues(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(SfIcons.Clock, tint = Color.White, background = Color.White.copy(alpha = 0.22f))
            Spacer(Modifier.width(12.dp))
            Column {
                Text(
                    stringResource(R.string.request_card_title, name, request.minutes),
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp, lineHeight = 21.sp, fontWeight = FontWeight.Bold),
                    color = Color.White
                )
                val time = if (System.currentTimeMillis() - request.requestedAt < 2 * 60_000L) stringResource(R.string.request_now)
                else formatSignalTime(request.requestedAt)
                Spacer(Modifier.height(2.dp))
                Text(
                    listOfNotNull(request.reason?.let { reasonLabel(it) }, time).joinToString(" · "),
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 14.sp, lineHeight = 17.sp),
                    color = Sf.text75
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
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
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        QuickTile(
            icon = SfIcons.Plus,
            label = stringResource(R.string.quick_plus15),
            tint = SfPalette.Mint,
            modifier = Modifier.weight(1f),
            onClick = { FamilyActions.quick(FamilyActions.Quick.PLUS_15) }
        )
        QuickTile(
            icon = if (paused) Icons.Outlined.PlayArrow else SfIcons.Pause,
            label = stringResource(if (paused) R.string.quick_pause_end else R.string.quick_pause_short),
            tint = SfPalette.Sunset,
            modifier = Modifier.weight(1f),
            active = paused,
            onClick = {
                FamilyActions.quick(if (paused) FamilyActions.Quick.PAUSE_END else FamilyActions.Quick.PAUSE_NOW)
            }
        )
        QuickTile(
            icon = if (bedtime) SfIcons.Sun else SfIcons.Moon,
            label = stringResource(if (bedtime) R.string.quick_bedtime_end else R.string.quick_bedtime),
            tint = SfPalette.Lilac,
            modifier = Modifier.weight(1f),
            active = bedtime,
            onClick = { FamilyActions.quick(if (bedtime) FamilyActions.Quick.BEDTIME_END else FamilyActions.Quick.BEDTIME_NOW) }
        )
    }
}

@Composable
fun SignalRow(signal: SafetySignal) {
    val color = severityColor(signal.severity)
    GroupRow(
        title = signalLabel(signal.category),
        subtitle = "${severityLabel(signal.severity)} · ${formatSignalTime(signal.atMillis)}",
        icon = signalIcon(signal.category),
        iconTint = color,
        trailing = { StatusDot(color, Modifier.padding(start = 8.dp)) }
    )
}
