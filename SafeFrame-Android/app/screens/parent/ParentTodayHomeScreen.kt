package com.childsafety.engine.ui.parent

import com.childsafety.engine.ui.pairing.ParentPairingScreen
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.sync.FamilyActions
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.NotificationsNone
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.ui.components.rememberNowTick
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

/** 2.19.0: the pages "Ma" opens over itself. 4.0: + the SOS 2.0 incident list / detail. */
enum class TodaySub { NONE, PAIRING, SIGNALS, DAY, SOS_INCIDENTS, SOS_INCIDENT }

/**
 * Parent "Ma" and the pages it opens (pairing, every signal, the day summary). 2.19.0: the swap is
 * animated ([subPageTransform]: the page comes in from the side, back reverses it; a cross-fade
 * under reduced motion) instead of a hard cut.
 *
 * 4.0.0: [onOpenLocation] lets the SOS attention card open the map tab ("Térkép").
 */
@Composable
fun TodayScreen(
    state: FamilyState,
    actions: AppActions,
    onAddChild: (() -> Unit)? = null,
    onOpenLocation: () -> Unit = {}
) {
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
                    DaySummaryScreen(state, usage, seenBefore, onBack = close)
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
                    onOpenLocation = onOpenLocation,
                    onOpenSosIncident = { id -> openSosIncidentId = id; sub = TodaySub.SOS_INCIDENT }
                )
            }
        }
    }
}

/**
 * Parent "Ma", 4.0.0 simplification: attention first (active SOS, open requests, protection and
 * offline warnings), the day hero (time left, day summary at its foot), the quick actions right
 * under it, one protection row, and the recent-signals preview (3) with the all-signals route. The weekly report, check-ins and top apps moved to the day-summary page; nothing else
 * repeated the remaining time, so the duplicate summary card is gone from this scroll.
 */
@Composable
private fun TodayHome(
    state: FamilyState,
    actions: AppActions,
    seenBefore: Long,
    onOpen: (TodaySub) -> Unit,
    onAddChild: () -> Unit,
    onOpenLocation: () -> Unit,
    /** 4.0 SOS 2.0: opens the shared-incident detail for [String] incident id. */
    onOpenSosIncident: (String) -> Unit = {}
) {
    val usage by actions.usage.collectAsStateWithLifecycle()
    val permissions by actions.permissions.collectAsStateWithLifecycle()
    // 2.10.0: this phone's own capture state, so the protection card at the top is never a guess.
    val localProtectionRunning by actions.screenProtectionRunning.collectAsStateWithLifecycle()
    // 2.10.1: the guard's coverage prefs are read through this context (the child's own phone only).
    val coverageContext = LocalContext.current
    LaunchedEffect(Unit) { actions.refresh() }
    // 4.0.8: a per-minute wall-clock tick (RESUMED-gated, rememberNowTick) so the "most" labels,
    // the expired requests and the stale-heartbeat row stay fresh without any other state change.
    val now by rememberNowTick()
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

    // 4.0.2: an active SOS is the first attention item. The map focus prefers the signal's own
    // persisted fix (SafetySignal.location, parsed from the SOS signal body); the position current
    // when the SOS was observed is only the fallback, so the map never silently swaps to a newer fix.
    val activeSos = remember(state.signals, now) { LocationFocusLogic.activeSosSignal(state.signals, now) }
    LaunchedEffect(activeSos?.atMillis) {
        if (activeSos != null) SosMapFocus.captureIfNew(activeSos.atMillis, activeSos.location ?: state.location)
    }
    // 4.0 SOS 2.0: active shared incidents are attention items too (their own cards below).
    val activeIncidents = remember(state.sosIncidents) { state.sosIncidents.filter { it.incident.isActive } }

    val protection = protectionStatus(state, localProtectionRunning)
    val openRequests = state.requests.filter { it.isOpen(now) }
    // The "all quiet" sentence only when nothing above it says otherwise.
    val needsAttention = activeSos != null || activeIncidents.isNotEmpty() || openRequests.isNotEmpty() ||
        protection == ProtectionStatus.OFF || protection == ProtectionStatus.STOPPED || state.child.isStale(now) || !online

    // The headline is the child, not the tab's name: the tab bar already says "Ma".
    Page(
        title = if (needsPairing) stringResource(R.string.tab_today) else name,
        eyebrow = todayLabel(now),
        subtitle = summary.takeUnless { needsAttention },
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
            SurfaceCard(padding = PaddingValues(20.dp)) {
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

        // --- Attention first: what needs the parent now. ---
        // 4.0 SOS 2.0: active shared incidents stay at the very top — the most time-critical
        // thing on this screen. A tap opens the incident detail.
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
        // 4.1.0 dispatcher demo: the child's quiet requests and the SOS the dispatcher answered,
        // each with the dispatcher's status and chat (not an alarm).
        DispatcherParentBands(state, name)

        // 4.0.2: the legacy SOS map attention card shows only when no SOS 2.0 incident covers the
        // same SOS (the child dual-sends signal + sos_incident) — never duplicated; 4.0.3: a
        // closed incident covers it too, so a closed SOS leaves "Ma".
        if (activeSos != null && TodayHomeModel.legacySosBannerNeeded(activeSos, state.sosIncidents)) {
            SurfaceCard(
                modifier = Modifier.clickable(role = Role.Button, onClick = onOpenLocation),
                paper = true,
                padding = PaddingValues(16.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconTile(SfIcons.Phone, tint = Sf.colors.serious)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.sos101_notif_title, name),
                            style = MaterialTheme.typography.titleMedium,
                            color = Sf.colors.ink
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            stringResource(R.string.today_sos_open_map),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Sf.colors.secondary
                        )
                    }
                }
            }
            Spacer(Modifier.height(CardGap))
        }

        // Waiting requests are time-sensitive, so they stay at the top. 3.7.0: a time request
        // and a protection-pause ("Szünet") request are distinct and can both be open at once.
        androidx.compose.animation.AnimatedContent(
            targetState = openRequests,
            contentKey = { list -> list.map { it.id } },
            transitionSpec = { statusSwapTransform(reduce) },
            label = "time-request"
        ) { requests ->
            if (requests.isNotEmpty()) {
                Column {
                    requests.forEach { request ->
                        RequestCard(request, name, now, onOpen = { answering = request })
                        Spacer(Modifier.height(CardGap))
                    }
                }
            }
        }

        // 2.19.0: no internet on this phone: said once, above everything, and gone when it is back.
        if (state.role == DeviceRole.PARENT) OfflineNotice(online)

        // 2.10.0: the protection is off or stopped, so this is the most prominent card on "Ma":
        // the status word, one plain sentence, and the one action the parent actually has.
        // Shown here exactly once; the running/unknown status row below does not repeat it.
        if (protection == ProtectionStatus.OFF || protection == ProtectionStatus.STOPPED) {
            androidx.compose.animation.AnimatedContent(
                targetState = protection,
                transitionSpec = { statusSwapTransform(reduce) },
                label = "protection-status"
            ) { status ->
                ProtectionFirst(state, status, actions)
            }
        }

        // 2.7.0: the child's phone as the heartbeat reports it (stale, no usage access, outdated).
        if (state.role == DeviceRole.PARENT) {
            ChildPhoneStatus(state, name, now, protectionShown = protection != ProtectionStatus.RUNNING)
        }

        // --- The one number that matters: the time left today. Sand while the day is calm; when
        // something above needs an answer, that card holds the light and the day steps back. ---
        val noReport = state.role == DeviceRole.PARENT && child.lastSeenAt == 0L && usage.totalMinutes == 0
        // A child phone without usage access counts nothing: its 0 is not "the whole day is left".
        val usageOff = if (state.role == DeviceRole.CHILD) !permissions.usageAccess else state.childUsageAccess == false
        HeroCard(
            usedMinutes = usage.totalMinutes.takeUnless { noReport || usageOff },
            limitMinutes = limit,
            leftMinutes = left,
            // The parent phone shows the child's minutes (heartbeat); only the child phone needs usage access.
            unknownText = stringResource(if (usageOff) R.string.today_usage_off else R.string.home_no_data),
            paper = openRequests.isEmpty() && activeIncidents.isEmpty() && activeSos == null,
            battery = child.batteryPct.takeIf { state.role == DeviceRole.PARENT },
            batteryLow = child.batteryLow,
            charging = child.charging == true,
            coveragePct = coveragePct,
            onOpenDay = { onOpen(TodaySub.DAY) }
        )
        Spacer(Modifier.height(CardGap))

        // --- What the parent can do about it, right under the number. ---
        QuickActions(state, now, onPause = { choosingPause = true })
        Spacer(Modifier.height(CardGap))

        // --- One protection row (running or not yet reported); off / stopped is the card above. ---
        if (protection == ProtectionStatus.RUNNING || protection == ProtectionStatus.UNKNOWN) {
            androidx.compose.animation.AnimatedContent(
                targetState = protection,
                transitionSpec = { statusSwapTransform(reduce) },
                label = "protection-status"
            ) { status ->
                when (status) {
                    ProtectionStatus.RUNNING ->
                        if (state.role == DeviceRole.PARENT) ProtectionHealthRow(state) else ProtectionRunningRow()
                    ProtectionStatus.UNKNOWN -> ProtectionUnknownRow()
                    else -> Unit
                }
            }
        }

        // --- Recent signals preview (3), the full list one tap away. ---
        val recent = TodayHomeModel.signalsPreview(state.signals)
        InsetGroup(header = stringResource(R.string.signals_title)) {
            if (recent.isEmpty()) {
                GroupRow(
                    title = stringResource(R.string.signals_empty_title),
                    icon = Icons.Outlined.NotificationsNone,
                    iconTint = Sf.colors.secondary
                )
            } else {
                recent.forEach { SignalRow(it, isNew = it.atMillis > seenBefore) }
                RowDivider(inset = false)
                GroupRow(
                    title = stringResource(R.string.signals_all_count, state.signals.size),
                    titleColor = Sf.colors.accent,
                    showChevron = true,
                    onClick = { onOpen(TodaySub.SIGNALS) }
                )
            }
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
    SurfaceCard(padding = PaddingValues(20.dp)) {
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
@Composable
private fun ProtectionRunningRow() {
    val title = stringResource(R.string.home_protection_on_local)
    InsetGroup {
        GroupRow(
            title = title,
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = title },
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
    val title = stringResource(R.string.home_protection_waiting)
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

/**
 * The day at a glance: the minutes left in the heavy numerals, the ring with the used time beside
 * them, and the way into the day summary at the foot. [usedMinutes] is null while this phone has no
 * real number; then a dash and [unknownText] stand there, never a 0.
 */
@Composable
private fun HeroCard(
    usedMinutes: Int?,
    limitMinutes: Int,
    /** Null without a daily limit. */
    leftMinutes: Int?,
    unknownText: String,
    paper: Boolean,
    battery: Int?,
    batteryLow: Boolean,
    charging: Boolean,
    /** 2.10.1: today's protection coverage (0..100), null when it is not known yet. */
    coveragePct: Int?,
    onOpenDay: () -> Unit
) {
    val limitText = if (limitMinutes > 0) formatMinutes(limitMinutes) else stringResource(R.string.limits_none)
    val caption = when {
        usedMinutes == null -> unknownText
        leftMinutes == null -> stringResource(R.string.home_used_unit)
        leftMinutes == 0 -> stringResource(R.string.today_limit_used)
        else -> stringResource(R.string.child_minutes_left_unit)
    }
    val spoken = if (usedMinutes == null) unknownText else listOfNotNull(
        leftMinutes?.takeIf { it > 0 }?.let { stringResource(R.string.today_left_short, minutesPlural(it)) } ?: caption,
        stringResource(R.string.ring_a11y, formatMinutes(usedMinutes), limitText)
    ).joinToString(". ")
    SurfaceCard(padding = PaddingValues(0.dp), paper = paper, sheen = true) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 16.dp, top = 16.dp, bottom = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Column(Modifier.semantics(mergeDescendants = true) { contentDescription = spoken }) {
                    // Without a limit there is no "left"; the used time is the number then.
                    val number = leftMinutes ?: usedMinutes
                    val figure = Sf.numeral.copy(fontSize = 84.sp, lineHeight = 90.sp)
                    if (usedMinutes == null || number == null) {
                        Text("–", style = figure, color = Sf.colors.muted)
                    } else {
                        // One shot: the minutes count up as the ring sweeps in.
                        val shown = com.childsafety.engine.ui.components.rememberCountUp(number)
                        Text(
                            if (leftMinutes != null) shown.toString() else "%d:%02d".format(shown / 60, shown % 60),
                            style = if (number >= 600) figure.copy(fontSize = 68.sp) else figure,
                            color = if (leftMinutes == 0) Sf.colors.serious else Sf.colors.ink,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    Text(caption, style = MaterialTheme.typography.titleMedium, color = Sf.colors.secondary)
                }
                if (coveragePct != null || battery != null) Spacer(Modifier.height(12.dp))
                // One contextual fact: the child's battery on the parent phone, the coverage on the child's.
                if (coveragePct != null) {
                    InfoChip(stringResource(R.string.extra101_coverage_chip, coveragePct), SfIcons.Eye)
                } else if (battery != null) {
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
            if (usedMinutes != null && leftMinutes != null) {
                Spacer(Modifier.width(12.dp))
                TimeRing(
                    progress = if (limitMinutes > 0) usedMinutes / limitMinutes.toFloat() else 0f,
                    size = 142.dp,
                    // Spoken with the number on the left.
                    modifier = Modifier.clearAndSetSemantics { }
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("%d:%02d".format(usedMinutes / 60, usedMinutes % 60), style = MaterialTheme.typography.titleLarge, color = Sf.colors.ink)
                        Text(stringResource(R.string.home_ring_of, limitText), style = MaterialTheme.typography.bodySmall, color = Sf.colors.secondary)
                    }
                }
            }
        }
        RowDivider(inset = false)
        GroupRow(
            title = stringResource(R.string.day19_title),
            showChevron = true,
            onClick = onOpenDay
        )
    }
}

@Composable
private fun RequestCard(request: TimeRequest, name: String, now: Long, onOpen: () -> Unit) {
    SurfaceCard(
        modifier = Modifier.clickable(role = Role.Button, onClick = onOpen),
        paper = true,
        padding = PaddingValues(16.dp)
    ) {
        // 4.0.8: the caller's ticking "now" (rememberNowTick), so "most" flips to the clock time
        // after two minutes even when nothing else on the page changes.
        val time = if (now - request.requestedAt < 2 * 60_000L) stringResource(R.string.request_now)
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
 * 4.0 SOS 2.0: one active shared incident on "Ma" — responses so far, competing-claim warning,
 * and the way into the incident detail. Kept verbatim from the SOS 2.0 baseline.
 */
@Composable
private fun Sos2ActiveIncidentCard(inc: com.childsafety.engine.family.SosIncidentState, name: String, onOpen: () -> Unit) {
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
        padding = PaddingValues(16.dp)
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
