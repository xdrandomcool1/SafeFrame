package com.childsafety.engine.ui.parent

import android.content.Intent
import com.childsafety.engine.ui.pairing.ParentPairingScreen
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.sync.FamilyActions
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryAlert
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.BatteryStd
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.QueryStats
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.ui.components.rememberReduceMotion
import com.childsafety.engine.ui.components.statusSwapTransform
import com.childsafety.engine.ui.components.subPageTransform
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.R
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.RequestStatus
import com.childsafety.engine.family.LimitPolicy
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
import com.childsafety.engine.ui.components.PrimaryButton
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

/** 2.19.0: the pages "Ma" opens over itself. 4.0: SOS 2.0 incident list / detail. */
enum class TodaySub { NONE, PAIRING, SIGNALS, DAY, SOS_INCIDENTS, SOS_INCIDENT }

/**
 * Parent "Ma" and the pages it opens (pairing, every signal, the day summary). 2.19.0: the swap is
 * animated ([subPageTransform]: the page comes in from the side, back reverses it; a cross-fade
 * under reduced motion) instead of a hard cut.
 */
@Composable
fun TodayScreen(state: FamilyState, actions: AppActions, onAddChild: (() -> Unit)? = null) {
    var sub by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(TodaySub.NONE) }
    var openSignalAt by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<Long?>(null) }
    // 4.0: the SOS 2.0 incident a deep link opened.
    var openSosIncidentId by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    val navTarget by com.childsafety.engine.ui.PendingNavigation.pending.collectAsStateWithLifecycle()
    LaunchedEffect(navTarget) {
        val target = navTarget ?: return@LaunchedEffect
        if (target.destination == com.childsafety.engine.ui.AppDestination.SIGNALS) {
            openSignalAt = target.signalAtMillis
            sub = TodaySub.SIGNALS
            com.childsafety.engine.ui.PendingNavigation.clear()
        }
        // 3.7.6: the evening digest and the week widget open the day summary.
        if (target.destination == com.childsafety.engine.ui.AppDestination.DAY_SUMMARY) {
            sub = TodaySub.DAY
            com.childsafety.engine.ui.PendingNavigation.clear()
        }
        // 4.0: SOS 2.0 incident deep links from notifications.
        if (target.destination == com.childsafety.engine.ui.AppDestination.SOS_INCIDENT) {
            openSosIncidentId = target.incidentId
            sub = if (target.incidentId != null) TodaySub.SOS_INCIDENT else TodaySub.SOS_INCIDENTS
            com.childsafety.engine.ui.PendingNavigation.clear()
        }
        if (target.destination == com.childsafety.engine.ui.AppDestination.SOS_INCIDENT_LIST) {
            sub = TodaySub.SOS_INCIDENTS
            com.childsafety.engine.ui.PendingNavigation.clear()
        }
    }
    // 3.7.7: a tapped pairing link (another child) opens the pairing page; ParentPairingScreen takes it.
    val linkedInvite by com.childsafety.engine.ui.pairing.PendingInvite.flow.collectAsStateWithLifecycle()
    LaunchedEffect(linkedInvite) {
        if (linkedInvite != null) sub = TodaySub.PAIRING
    }
    val usage by actions.usage.collectAsStateWithLifecycle()
    // 2.7.0: what was new when the parent opened "Ma"; the tab's dot goes away now, the pills stay.
    val seenBefore = remember { state.signalsSeenAt }
    LaunchedEffect(state.signals.firstOrNull()?.atMillis) {
        val newest = state.signals.maxOfOrNull { it.atMillis } ?: 0L
        if (newest > state.signalsSeenAt) FamilyStore.update { it.copy(signalsSeenAt = newest) }
    }
    val reduce = rememberReduceMotion()
    val close = { sub = TodaySub.NONE }
    androidx.compose.animation.AnimatedContent(
        targetState = sub,
        transitionSpec = { subPageTransform(reduce, forward = targetState != TodaySub.NONE) },
        label = "today-sub"
    ) { page ->
        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
            when (page) {
                TodaySub.PAIRING -> {
                    androidx.activity.compose.BackHandler { close() }
                    ParentPairingScreen(onClose = close)
                }
                TodaySub.SIGNALS -> {
                    androidx.activity.compose.BackHandler { close() }
                    SignalsScreen(
                        state = state,
                        seenBefore = seenBefore,
                        onBack = close,
                        openSignalAt = openSignalAt,
                        onConsumedOpenSignal = { openSignalAt = null }
                    )
                }
                TodaySub.DAY -> {
                    androidx.activity.compose.BackHandler { close() }
                    DaySummaryScreen(state, usage.totalMinutes, seenBefore, onBack = close)
                }
                // 4.0: SOS 2.0 incident list and detail.
                TodaySub.SOS_INCIDENTS -> {
                    androidx.activity.compose.BackHandler { close() }
                    Sos2IncidentListScreen(
                        state = state,
                        onOpenIncident = { id -> openSosIncidentId = id; sub = TodaySub.SOS_INCIDENT },
                        onBack = close
                    )
                }
                TodaySub.SOS_INCIDENT -> {
                    androidx.activity.compose.BackHandler {
                        if (openSosIncidentId != null) { sub = TodaySub.SOS_INCIDENTS } else close()
                    }
                    val id = openSosIncidentId
                    if (id != null) {
                        Sos2IncidentDetailScreen(
                            state = state,
                            incidentId = id,
                            onBack = { sub = TodaySub.SOS_INCIDENTS }
                        )
                    } else {
                        LaunchedEffect(Unit) { sub = TodaySub.SOS_INCIDENTS }
                    }
                }
                TodaySub.NONE -> TodayHome(
                    state = state,
                    actions = actions,
                    seenBefore = seenBefore,
                    onOpen = { sub = it },
                    onAddChild = onAddChild ?: { sub = TodaySub.PAIRING },
                    onOpenSosIncident = { id -> openSosIncidentId = id; sub = TodaySub.SOS_INCIDENT }
                )
            }
        }
    }
}

/** Parent "Ma" (Figma 10:15): protection first, the day's one number, then what happened. */
@Composable
private fun TodayHome(
    state: FamilyState,
    actions: AppActions,
    seenBefore: Long,
    onOpen: (TodaySub) -> Unit,
    onAddChild: () -> Unit,
    onOpenSosIncident: (String) -> Unit = {}
) {
    val usage by actions.usage.collectAsStateWithLifecycle()
    val permissions by actions.permissions.collectAsStateWithLifecycle()
    // 2.10.0: this phone's own capture state, so the protection card at the top is never a guess.
    val localProtectionRunning by actions.screenProtectionRunning.collectAsStateWithLifecycle()
    // 2.10.1: the guard's coverage prefs are read through this context (the child's own phone only).
    val coverageContext = LocalContext.current
    LaunchedEffect(Unit) { actions.refresh() }
    val now = System.currentTimeMillis()
    val name = state.childName.ifBlank { stringResource(R.string.child_default_name) }
    val needsPairing = state.role == DeviceRole.PARENT && !FamilySync.isPaired && !com.childsafety.engine.ui.DemoMode.active
    // 2.10.0: one calm sentence above everything: what today actually brought. Not on a phone that
    // has no child yet – there it would say "nothing happened" about a family it cannot see.
    val summary = if (needsPairing) null else todaySummary(signalsSinceMidnight(state, now).size)
    var answering by remember { mutableStateOf<TimeRequest?>(null) }
    var choosingPause by remember { mutableStateOf(false) }
    val reduce = rememberReduceMotion()
    val online = rememberOnline()
    answering?.let { request -> ApproveRequestSheet(request, name, usage.totalMinutes, state, actions) { answering = null } }
    if (choosingPause) PauseChooser(state, onDismiss = { choosingPause = false })

    Page(
        title = stringResource(R.string.tab_today),
        eyebrow = todayLabel(now),
        subtitle = summary,
        trailing = when {
            state.role == DeviceRole.PARENT && !needsPairing -> ({
                ParentChildAvatarCorner(
                    state = state,
                    onAddChild = onAddChild,
                    onSelected = { actions.refresh() }
                )
            })
            state.childName.isNotBlank() -> ({ Avatar(state.childName.take(1).uppercase()) })
            else -> null
        }
    ) {
        if (needsPairing) {
            SurfaceCard(padding = androidx.compose.foundation.layout.PaddingValues(20.dp)) {
                IconTile(SfIcons.Phone, size = 40.dp, iconSize = 20.dp)
                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.pairing_connect_title), style = MaterialTheme.typography.headlineSmall, color = Sf.colors.ink)
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.pairing_connect_body), style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary)
                Spacer(Modifier.height(16.dp))
                com.childsafety.engine.ui.components.PrimaryButton(stringResource(R.string.pairing_scan), onClick = { onOpen(TodaySub.PAIRING) })
            }
            return@Page
        }
        SharedFamilyCard(state)

        val left = LimitPolicy.minutesLeft(state, usage.totalMinutes, now)
        val limit = LimitPolicy.limitToday(state, now)
        val child = state.child
        // 2.10.1 (from the family line): today's protection coverage. Only the child's own phone has
        // the guard that counts it, and UsageGuardService.coveragePercent is null until a minute of
        // screen-on time, so a fresh phone shows no chip at all rather than a made-up 0 %. Read off
        // the composition thread (SharedPreferences), re-read when today's minutes change.
        var coveragePct by remember { mutableStateOf<Int?>(null) }
        LaunchedEffect(state.role, usage.totalMinutes) {
            coveragePct = if (state.role == DeviceRole.CHILD) {
                com.childsafety.engine.limits.UsageGuardService.coveragePercent(coverageContext)
            } else null
        }

        // 2.10.0: the protection comes first, above everything else. Running: the health row with
        // status, battery and covers today. Off or stopped: that state is the most prominent thing
        // on the screen, with the one action the parent has. "No answer yet" is a compact row – it
        // is not a fault, and it is never shown as "off".
        // 2.19.0: no internet on this phone: said once, above everything, and gone when it is back.
        if (state.role == DeviceRole.PARENT) OfflineNotice(online)

        val protection = protectionStatus(state, localProtectionRunning)
        // 2.19.0: a change (stopped -> running, off -> on) swaps in place instead of jumping.
        androidx.compose.animation.AnimatedContent(
            targetState = protection,
            transitionSpec = { statusSwapTransform(reduce) },
            label = "protection-status"
        ) { status ->
            Column {
                when (status) {
                    ProtectionStatus.OFF, ProtectionStatus.STOPPED -> ProtectionFirst(state, status, actions)
                    ProtectionStatus.UNKNOWN -> ProtectionUnknownRow()
                    ProtectionStatus.RUNNING -> if (state.role == DeviceRole.PARENT) ProtectionHealthRow(state) else ProtectionRunningRow()
                }
            }
        }
        if (state.role == DeviceRole.PARENT) ChildPhoneStatus(state, name, now, protectionShown = protection != ProtectionStatus.RUNNING)

        // The one number that matters: today's time against the limit.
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
            charging = child.charging == true,
            coveragePct = coveragePct
        )
        Spacer(Modifier.height(CardGap))

        // Waiting requests are time-sensitive, so they stay above the digest. 3.7.0: a time request
        // and a protection-pause ("Szünet") request are distinct and can both be open at once.
        val openRequests = state.requests.filter { it.isOpen(now) }
        androidx.compose.animation.AnimatedContent(
            targetState = openRequests,
            contentKey = { list -> list.map { it.id } },
            transitionSpec = { statusSwapTransform(reduce) },
            label = "time-request"
        ) { requests ->
            if (requests.isNotEmpty()) {
                Column {
                    requests.forEach { request ->
                        RequestCard(request, name, onOpen = { answering = request })
                        Spacer(Modifier.height(CardGap))
                    }
                }
            }
        }

        // 4.0 (SOS 2.0): active shared SOS incidents stay at the top, above everything else —
        // they are the most time-critical thing on this screen. A tap opens the incident detail.
        val activeIncidents = state.sosIncidents.filter { it.incident.isActive }
        if (state.role == DeviceRole.PARENT && activeIncidents.isNotEmpty()) {
            androidx.compose.animation.AnimatedContent(
                targetState = activeIncidents,
                contentKey = { list -> list.map { it.incident.id } },
                transitionSpec = { statusSwapTransform(reduce) },
                label = "sos2-incidents"
            ) { incidents ->
                Column {
                    incidents.forEach { inc ->
                        Sos2ActiveIncidentCard(inc, name, onOpen = { onOpenSosIncident(inc.incident.id) })
                        Spacer(Modifier.height(CardGap))
                    }
                }
            }
        }

        // 2.19.0: "Mai összefoglaló": covers, requests, minutes left, and a calm line on a quiet day.
        DaySummaryCard(state, usage.totalMinutes, now, onOpen = { onOpen(TodaySub.DAY) })

        QuickActions(state, now, onPause = { choosingPause = true })
        Spacer(Modifier.height(CardGap))

        if (state.role == DeviceRole.PARENT) RecentCheckIns(state, now)

        if (state.role == DeviceRole.PARENT && child.week.isNotEmpty()) {
            // 2.8.0 (idea 118): the last 7 days from the heartbeat; hidden when there is no week.
            // 2.10.0: the same seven bars as plain text in the share sheet.
            val context = LocalContext.current
            val chooserTitle = stringResource(R.string.today10_week_share_chooser)
            val subject = stringResource(R.string.today10_week_share_subject)
            WeeklyReportCard(state, child.week, now, onShare = {
                val text = weeklyReportText(state, child.week, now)
                if (text.isNotBlank()) {
                    // Plain text in the intent extra: nothing is written to disk, no permission.
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, subject)
                        putExtra(Intent.EXTRA_TEXT, text)
                    }
                    runCatching { context.startActivity(Intent.createChooser(send, chooserTitle)) }
                }
            })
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
                        .clickable(role = Role.Button) { onOpen(TodaySub.SIGNALS) }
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

/**
 * 2.10.0: the one sentence above everything. A quiet day is a feature, not an empty state, so it
 * says so plainly instead of hiding the line.
 */
@Composable
private fun todaySummary(count: Int): String = when {
    count == 0 -> stringResource(R.string.today10_summary_none)
    count == 1 -> stringResource(R.string.today10_summary_one)
    else -> stringResource(R.string.today10_summary_many, count)
}

/** 2.10.0: whether the protection runs, as the top of "Ma" shows it. */
private enum class ProtectionStatus { RUNNING, STOPPED, UNKNOWN, OFF }

/**
 * The status from what each phone really knows. On the child's own phone (the parent view there)
 * the local capture state decides; on the parent phone the parent's setting plus the heartbeat's
 * answer. A missing heartbeat answer is [ProtectionStatus.UNKNOWN], never "off".
 */
private fun protectionStatus(state: FamilyState, localRunning: Boolean): ProtectionStatus =
    if (state.role == DeviceRole.CHILD) {
        when {
            localRunning -> ProtectionStatus.RUNNING
            state.screenProtectionEnabled -> ProtectionStatus.STOPPED
            else -> ProtectionStatus.OFF
        }
    } else {
        when {
            !state.protection.enabled -> ProtectionStatus.OFF
            state.childProtectionRunning == true -> ProtectionStatus.RUNNING
            state.childProtectionRunning == false -> ProtectionStatus.STOPPED
            else -> ProtectionStatus.UNKNOWN
        }
    }

/** The copy of the protection card at the top of "Ma"; all strings resolved by the caller. */
private class ProtectionCopy(
    val title: String,
    val body: String,
    val color: Color,
    val actionLabel: String?,
    val onAction: (() -> Unit)?
)

/**
 * 2.10.0: the protection is off or stopped, so this is the most prominent card on "Ma": the status
 * word at card-title size, one plain sentence, and the one action the parent actually has.
 * Static only, no animation.
 */
 /** True only for an upgrade-era approved pause whose pre-pause limits were never snapshotted. */
internal fun resumeLimitsUnavailable(state: FamilyState): Boolean =
    state.protectionPauseBackup == null && !state.protection.enabled && state.limits.hasProtectionPauseShape() &&
        state.requests.any { it.isProtectionPause && it.status == RequestStatus.APPROVED }

@Composable
private fun ProtectionFirst(state: FamilyState, status: ProtectionStatus, actions: AppActions) {
    val local = state.role == DeviceRole.CHILD
    val limitsUnavailable = resumeLimitsUnavailable(state)
    val copy = when (status) {
        ProtectionStatus.OFF -> ProtectionCopy(
            title = stringResource(if (local) R.string.today10_protection_local_off_title else R.string.today10_protection_off_title),
            body = stringResource(
                if (limitsUnavailable) R.string.today10_protection_resume_no_backup_body
                else R.string.today10_protection_resume_all_body
            ),
            color = Sf.colors.attention,
            actionLabel = stringResource(
                if (limitsUnavailable) R.string.today10_protection_resume_no_backup
                else R.string.today10_protection_resume_all
            ),
            onAction = if (local) ({
                FamilyActions.resumeAllProtection()
                actions.startScreenProtection()
            }) else ({ FamilyActions.resumeAllProtection() })
        )
        ProtectionStatus.STOPPED -> if (local) ProtectionCopy(
            title = stringResource(R.string.today10_protection_local_off_title),
            body = stringResource(R.string.today10_protection_local_off_body),
            color = Sf.colors.attention,
            actionLabel = stringResource(R.string.today10_protection_local_start),
            onAction = { actions.startScreenProtection() }
        ) else ProtectionCopy(
            title = stringResource(R.string.today10_protection_stopped_title),
            body = stringResource(R.string.today10_protection_stopped_body),
            color = Sf.colors.attention,
            // The setting is already on; re-sending it is the only lever this phone has.
            actionLabel = stringResource(R.string.today10_protection_resend),
            onAction = { FamilyActions.updateProtection(state.protection) }
        )
        // Handled by ProtectionUnknownRow / the health row; not this card's case.
        ProtectionStatus.UNKNOWN, ProtectionStatus.RUNNING -> return
    }
    // One spoken sentence for the status: the word, then what it means. The button below stays its
    // own node, so TalkBack can still reach it.
    val description = "${copy.title}. ${copy.body}"
    SectionHeader(stringResource(R.string.parent28_health_header))
    SurfaceCard(padding = androidx.compose.foundation.layout.PaddingValues(20.dp)) {
        Column(
            Modifier.semantics(mergeDescendants = true) { contentDescription = description }
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(copy.color)
                Spacer(Modifier.width(10.dp))
                // Same size as the health card's status word, so "not running" is read first.
                Text(
                    copy.title,
                    style = MaterialTheme.typography.headlineSmall.copy(fontSize = 24.sp, lineHeight = 30.sp),
                    color = Sf.colors.ink
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(copy.body, style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary)
        }
        // Locals, so the null checks below are real smart casts and not a compile-time guess.
        val label = copy.actionLabel
        val action = copy.onAction
        if (label != null && action != null) {
            Spacer(Modifier.height(16.dp))
            PrimaryButton(label, onClick = action)
        }
    }
    Spacer(Modifier.height(CardGap))
}

/**
 * 2.10.0: on the child's own phone (the parent view there) the protection runs, so the top row
 * says so with the same shape as the parent phone's health row: status word, nothing invented.
 */
/** 3.7.6: "Megérkeztem" / "Elindultam" of the last 12 hours, at most three. Nothing without one. */
@Composable
private fun RecentCheckIns(state: FamilyState, now: Long) {
    val recent = com.childsafety.engine.family.CheckIns
        .recent(state.checkIns, now, com.childsafety.engine.widget.ParentWidgetFeedBuilder.CHECKIN_WINDOW_MS)
        .take(com.childsafety.engine.widget.ParentWidgetFeedBuilder.MAX_CHECKINS)
    if (recent.isEmpty()) return
    InsetGroup(header = stringResource(R.string.widget_parent_checkins)) {
        recent.forEachIndexed { i, c ->
            if (i > 0) RowDivider(inset = false)
            GroupRow(
                title = listOfNotNull(stringResource(com.childsafety.engine.sync.SyncNotifications.checkInRes(c.kind)), c.place).joinToString(" · "),
                value = formatSignalTime(c.atMillis)
            )
        }
    }
    Spacer(Modifier.height(CardGap))
}

@Composable
private fun ProtectionRunningRow() {
    val title = stringResource(R.string.parent28_health_row_title)
    val status = stringResource(R.string.parent28_health_running_local)
    InsetGroup {
        GroupRow(
            title = title,
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = "$title, $status" },
            subtitle = status,
            leading = { com.childsafety.engine.ui.components.PlateMark() },
            trailing = { StatusDot(Sf.colors.ok, Modifier.padding(start = 8.dp)) }
        )
    }
}

/**
 * 2.10.0: the protection is switched on but the child's phone has not reported yet. Not a fault,
 * so it is a quiet row rather than an alarm – and no button, because there is nothing to fix yet.
 */
@Composable
private fun ProtectionUnknownRow() {
    val title = stringResource(R.string.parent28_health_row_title)
    val body = stringResource(R.string.today10_protection_unknown_body)
    InsetGroup {
        GroupRow(
            title = title,
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = "$title, $body" },
            subtitle = body,
            leading = { com.childsafety.engine.ui.components.PlateMark() },
            trailing = { StatusDot(Sf.colors.muted, Modifier.padding(start = 8.dp)) }
        )
    }
}

@Composable
private fun HeroCard(
    name: String, usedMinutes: Int, limitMinutes: Int, detail: String, downtime: String?,
    battery: Int? = null, batteryLow: Boolean = false, charging: Boolean = false,
    /** 2.10.1: today's protection coverage (0..100), null when it is not known yet. */
    coveragePct: Int? = null
) {
    val used = formatMinutes(usedMinutes)
    val limitText = if (limitMinutes > 0) formatMinutes(limitMinutes) else stringResource(R.string.limits_none)
    val a11y = stringResource(R.string.ring_a11y, used, limitText)
    SurfaceCard(padding = androidx.compose.foundation.layout.PaddingValues(20.dp), sheen = true) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TimeRing(
                progress = if (limitMinutes > 0) usedMinutes / limitMinutes.toFloat() else 0f,
                size = 146.dp,
                modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = a11y }
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    // 2.16: the minutes count up as the ring sweeps in (one shot).
                    val shown = com.childsafety.engine.ui.components.rememberCountUp(usedMinutes)
                    Text("%d:%02d".format(shown / 60, shown % 60), style = Sf.numeral.copy(fontSize = 38.sp, lineHeight = 42.sp), color = Sf.colors.ink)
                    Text(stringResource(R.string.tab_today).lowercase(), style = MaterialTheme.typography.bodySmall, color = Sf.colors.muted)
                }
            }
            Spacer(Modifier.width(20.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(name, style = MaterialTheme.typography.headlineSmall, color = Sf.colors.ink)
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary)
                InfoChip(stringResource(R.string.chip_limit, limitText), SfIcons.Hourglass16)
                // 2.10.1: only when the guard has counted at least a minute of screen-on time.
                if (coveragePct != null) {
                    InfoChip(stringResource(R.string.extra101_coverage_chip, coveragePct), SfIcons.Eye)
                }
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
        val time = if (System.currentTimeMillis() - request.requestedAt < 2 * 60_000L) stringResource(R.string.request_now)
        else formatSignalTime(request.requestedAt)
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(
                if (request.isProtectionPause) SfIcons.Pause else SfIcons.Clock,
                tint = if (request.isProtectionPause) Sf.colors.serious else Sf.colors.accent
            )
            Spacer(Modifier.width(12.dp))
            Column {
                Text(
                    if (request.isProtectionPause) stringResource(R.string.pause_request_card_title, name)
                    else stringResource(R.string.request_card_title, name, request.minutes),
                    style = MaterialTheme.typography.titleMedium,
                    color = Sf.colors.ink
                )
                Spacer(Modifier.height(2.dp))
                if (request.isProtectionPause) {
                    Text(
                        stringResource(R.string.pause_request_turns_off_protection),
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = Sf.colors.serious
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(time, style = MaterialTheme.typography.bodySmall, color = Sf.colors.secondary)
                } else {
                    Text(
                        listOfNotNull(request.reason?.let { reasonLabel(it) }, time).joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = Sf.colors.secondary
                    )
                }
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
                stringResource(if (request.isProtectionPause) R.string.pause_request_approve_short else R.string.request_approve),
                onClick = {
                    // 3.7.11: approving "Leállítás" requires PIN verification inside ApproveRequestSheet.
                    if (request.isProtectionPause) onOpen()
                    else FamilyActions.answer(request.id, approve = true)
                },
                modifier = Modifier.weight(1f),
                filled = true,
                icon = SfIcons.Check
            )
        }
    }
}

/**
 * 4.0 (SOS 2.0): an active shared SOS incident on the parent's "Ma", above everything else.
 * Shows who has responded so far and opens the incident detail on tap.
 */
@Composable
private fun Sos2ActiveIncidentCard(inc: com.childsafety.engine.family.SosIncidentState, name: String, onOpen: () -> Unit) {
    val now = System.currentTimeMillis()
    val responses = inc.latestResponses()
    val competing = inc.competingClaims
    val a11y = stringResource(R.string.sos2_a11y_incident_card,
        stringResource(R.string.sos2_list_active),
        formatSignalTime(inc.incident.createdAt))
    // Keep resource reads in this composable body; joinToString's lambda is not composable.
    var responseSummary = ""
    for (r in responses.take(3)) {
        if (responseSummary.isNotEmpty()) responseSummary += " · "
        responseSummary += (r.senderAlias ?: stringResource(R.string.sos2_parent_generic)) + ": " +
            stringResource(
                when (r.response) {
                    com.childsafety.engine.family.SosResponse.SEEN -> R.string.sos2_response_seen
                    com.childsafety.engine.family.SosResponse.CAN_GO -> R.string.sos2_response_can_go
                    com.childsafety.engine.family.SosResponse.CANNOT_GO -> R.string.sos2_response_cannot_go
                    com.childsafety.engine.family.SosResponse.GOING -> R.string.sos2_response_going
                }
            )
    }
    SurfaceCard(
        modifier = Modifier
            .clickable(role = Role.Button, onClick = onOpen)
            .semantics { contentDescription = a11y },
        paper = true,
        padding = androidx.compose.foundation.layout.PaddingValues(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTile(SfIcons.Phone, tint = Sf.colors.serious)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.sos2_notif_title, name),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = Sf.colors.serious
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    formatSignalTime(inc.incident.createdAt),
                    style = MaterialTheme.typography.bodySmall,
                    color = Sf.colors.secondary
                )
            }
            StatusDot(Sf.colors.serious, Modifier.padding(start = 8.dp))
        }
        if (responses.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text(
                responseSummary,
                style = MaterialTheme.typography.bodySmall,
                color = Sf.colors.secondary
            )
        }
        if (competing.size > 1) {
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.sos2_notif_competing_claims, competing.size),
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                color = Sf.colors.attention
            )
        }
        Spacer(Modifier.height(12.dp))
        PrimaryButton(stringResource(R.string.sos2_list_open), onClick = onOpen)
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
    // 3.0.0: a tap opens what the signal means and what to do next (SignalGuide).
    var guideOpen by remember { mutableStateOf(false) }
    if (guideOpen) SignalGuideDialog(signal) { guideOpen = false }
    GroupRow(
        title = signalLabel(signal.category),
        onClick = { guideOpen = true },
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
 *
 * 2.10.0: [protectionShown] – the protection card at the top already says "not running", so the
 * same sentence is not repeated here. The other warnings stay.
 */
@Composable
private fun ChildPhoneStatus(state: FamilyState, name: String, now: Long, protectionShown: Boolean = false) {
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
    if (!protectionShown && state.protection.enabled && state.childProtectionRunning == false) rows += {
        GroupRow(
            title = stringResource(R.string.today_protection_stopped, name),
            subtitle = stringResource(R.string.today_protection_stopped_sub),
            leading = { com.childsafety.engine.ui.components.PlateMark() },
            trailing = { StatusDot(Sf.colors.attention, Modifier.padding(start = 8.dp)) }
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
