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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import com.childsafety.engine.ui.components.SurfaceCard
import com.childsafety.engine.ui.components.TimeRing
import com.childsafety.engine.ui.theme.SfPalette
import com.childsafety.engine.ui.theme.SfIcons
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Schedule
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.R
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.RequestStatus
import com.childsafety.engine.sync.FamilyActions
import com.childsafety.engine.sync.SosSender
import com.childsafety.engine.ui.AppActions
import com.childsafety.engine.ui.components.CapsuleButton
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
    // 3.7.6: the launcher shortcuts "Időt kérek" / "SOS" open the sheet / the SOS confirmation here.
    var sosConfirmRequested by rememberSaveable { mutableStateOf(false) }
    // 4.0.8: "Mit takart ma?" — the one-tap demo behind the coveredToday counter.
    var showCoveredDemo by rememberSaveable { mutableStateOf(false) }
    val navTarget by com.childsafety.engine.ui.PendingNavigation.pending.collectAsStateWithLifecycle()
    LaunchedEffect(navTarget) {
        when (navTarget?.destination) {
            com.childsafety.engine.ui.AppDestination.CHILD_TIME_REQUEST -> {
                if (com.childsafety.engine.ui.AppShortcutPlan.opensTimeSheet(state, System.currentTimeMillis())) asking = true
                com.childsafety.engine.ui.PendingNavigation.clear()
            }
            com.childsafety.engine.ui.AppDestination.CHILD_SOS -> {
                sosConfirmRequested = true
                com.childsafety.engine.ui.PendingNavigation.clear()
            }
            else -> Unit
        }
    }
    // 2.8.0 (idea 96): the "why we ask" sheet before Android's own capture dialog.
    var guiding by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val now = System.currentTimeMillis()
    val left = LimitPolicy.minutesLeft(state, usage.totalMinutes, now)
    val limit = LimitPolicy.limitToday(state, now)
    // 2.7.0: the last 7 days, for the streak (read off the main thread, totals only).
    val week by androidx.compose.runtime.produceState(emptyList<Int>(), usage.totalMinutes / 15) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            com.childsafety.engine.family.UsageRepository(context).week(now)
        }
    }

    // The headline greets the child; the tab bar already says "Ma".
    Page(title = greeting(state.childName, now) ?: stringResource(R.string.tab_today), titleSize = 34) {
        val status = when {
            state.pauseUntil > now -> stringResource(R.string.child_paused)
            LimitPolicy.isDowntime(state, now) -> stringResource(R.string.child_downtime, formatClock(state.limits.downtime.endMinute))
            left == null -> stringResource(R.string.today_no_limit)
            left == 0 -> stringResource(R.string.today_limit_used)
            else -> null
        }
        val ringA11y = status ?: stringResource(R.string.child_ring_a11y, minutesPlural(left ?: 0))
        // 2.16: the day is the site's light moment: a sand card, the ring sweeping in, the minutes
        // counting up in the heavy condensed numerals.
        SurfaceCard(padding = PaddingValues(24.dp), paper = true, sheen = true) {
            TimeRing(
                progress = if (left != null && limit > 0) usage.totalMinutes / limit.toFloat() else 0f,
                size = 252.dp,
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .semantics(mergeDescendants = true) { contentDescription = ringA11y }
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (left != null && status == null) {
                        val shown = com.childsafety.engine.ui.components.rememberCountUp(left)
                        // Sized in dp: the ring does not grow with the font scale, so neither may the
                        // figure in it (at 1.3x the unit below ran into the arc).
                        val figure = with(androidx.compose.ui.platform.LocalDensity.current) { 88.dp.toSp() }
                        Text("$shown", style = Sf.numeral.copy(fontSize = figure, lineHeight = figure), color = Sf.colors.ink)
                        Text(
                            stringResource(R.string.child_minutes_left_unit),
                            style = with(androidx.compose.ui.platform.LocalDensity.current) {
                                MaterialTheme.typography.titleSmall.copy(fontSize = 16.dp.toSp(), lineHeight = 20.dp.toSp())
                            },
                            color = Sf.colors.secondary
                        )
                    } else {
                        // 2.8.0 (idea 104): three lines at 1.3x font scale still fit the 230 dp
                        // ring, so the status wraps inside it instead of running over the arc.
                        Text(
                            status ?: "",
                            style = MaterialTheme.typography.titleLarge,
                            color = Sf.colors.ink,
                            textAlign = TextAlign.Center,
                            maxLines = 3,
                            softWrap = true,
                            modifier = Modifier.padding(horizontal = 36.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            // One quiet line instead of two boxes: the ring above already is the picture of it.
            Text(
                if (limit == 0) stringResource(R.string.home_used_only, formatMinutes(usage.totalMinutes))
                else stringResource(R.string.home_used_of, formatMinutes(usage.totalMinutes), formatMinutes(limit)),
                style = MaterialTheme.typography.bodyMedium,
                color = Sf.colors.secondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
            // 2.7.0: how long until downtime, from two hours before; and the days kept within the limit.
            val untilDowntime = LimitPolicy.minutesUntilDowntime(state, now)
            val streak = LimitPolicy.streak(state.limits, week, now)
            if ((untilDowntime != null && untilDowntime <= 120) || streak >= 2) {
                Spacer(Modifier.height(14.dp))
                @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (untilDowntime != null && untilDowntime <= 120) {
                        com.childsafety.engine.ui.components.InfoChip(
                            stringResource(R.string.child_downtime_in, formatClock(state.limits.downtime.startMinute), formatMinutes(untilDowntime)),
                            SfIcons.Moon
                        )
                    }
                    if (streak >= 2) {
                        com.childsafety.engine.ui.components.InfoChip(
                            androidx.compose.ui.res.pluralStringResource(R.plurals.child_streak, streak, streak),
                            Icons.Outlined.CheckCircle
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(18.dp))

        val latestTime = state.requests.firstOrNull { !it.isProtectionPause }
        val latestPause = state.requests.firstOrNull { it.isProtectionPause }
        val pendingTime = latestTime != null && latestTime.isOpen(now)
        val pendingPause = latestPause != null && latestPause.isOpen(now)
        // The answer arriving while the child watches: a success buzz for "yes", a soft one for "no".
        val haptics = com.childsafety.engine.ui.rememberHaptics()
        var seenTime by remember { mutableStateOf(latestTime?.id to latestTime?.status) }
        LaunchedEffect(latestTime?.id, latestTime?.status) {
            val (id, prevStatus) = seenTime
            if (latestTime != null && id == latestTime.id && prevStatus == RequestStatus.PENDING) {
                if (latestTime.status == RequestStatus.APPROVED) haptics.success()
                if (latestTime.status == RequestStatus.DENIED) haptics.reject()
            }
            seenTime = latestTime?.id to latestTime?.status
        }
        var seenPause by remember { mutableStateOf(latestPause?.id to latestPause?.status) }
        LaunchedEffect(latestPause?.id, latestPause?.status) {
            val (id, prevStatus) = seenPause
            if (latestPause != null && id == latestPause.id && prevStatus == RequestStatus.PENDING) {
                if (latestPause.status == RequestStatus.APPROVED) haptics.success()
                if (latestPause.status == RequestStatus.DENIED) haptics.reject()
            }
            seenPause = latestPause?.id to latestPause?.status
        }
        // Show any open request (time and/or protection pause), or the newest finished one from the last 24 hours.
        val showPauseStatus = latestPause != null && (
            pendingPause || (now - latestPause.requestedAt < 24 * 3_600_000L &&
                (latestTime == null || latestPause.requestedAt >= latestTime.requestedAt))
            )
        val showTimeStatus = latestTime != null && (
            pendingTime || (now - latestTime.requestedAt < 24 * 3_600_000L &&
                (latestPause == null || latestTime.requestedAt > latestPause.requestedAt))
            )
        if (showPauseStatus && latestPause != null) {
            val expiredPause = latestPause.status == RequestStatus.EXPIRED || latestPause.isStale(now)
            InsetGroup {
                GroupRow(
                    title = when {
                        expiredPause -> stringResource(R.string.child_pause_request_expired)
                        latestPause.status == RequestStatus.APPROVED -> stringResource(R.string.child_pause_request_approved)
                        latestPause.status == RequestStatus.DENIED -> stringResource(R.string.child_pause_request_denied)
                        else -> stringResource(R.string.child_pause_request_pending)
                    },
                    subtitle = when {
                        expiredPause -> stringResource(R.string.child_request_expired_sub)
                        pendingPause -> pendingRequestSubtitle(
                            pairedString = R.string.child_pause_request_pending_paired,
                            sendingString = R.string.child_pause_request_pending_sending,
                            unpairedString = R.string.child_pause_request_pending_sub
                        )
                        // 3.7.6: the parent's short note with the answer.
                        else -> latestPause.parentNote?.let { stringResource(R.string.answer_note_prefix, it) }
                    },
                    icon = when {
                        expiredPause -> Icons.Outlined.Schedule
                        latestPause.status == RequestStatus.APPROVED -> Icons.Outlined.CheckCircle
                        latestPause.status == RequestStatus.DENIED -> Icons.Outlined.Close
                        else -> SfIcons.Pause
                    },
                    iconTint = if (latestPause.status == RequestStatus.APPROVED) Sf.colors.ok else Sf.colors.secondary,
                    modifier = Modifier.semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite }
                )
            }
        }
        if (showTimeStatus && latestTime != null) {
            // A request nobody answered for 2 hours is shown as expired, and the child may ask again.
            val expiredTime = latestTime.status == RequestStatus.EXPIRED || latestTime.isStale(now)
            InsetGroup {
                GroupRow(
                    title = when {
                        expiredTime -> stringResource(R.string.child_request_expired)
                        latestTime.status == RequestStatus.APPROVED -> stringResource(R.string.child_request_approved, minutesPlural(latestTime.grantedMinutes ?: latestTime.minutes))
                        latestTime.status == RequestStatus.DENIED -> stringResource(R.string.child_request_denied)
                        else -> stringResource(R.string.child_request_pending, minutesPlural(latestTime.minutes))
                    },
                    subtitle = when {
                        expiredTime -> stringResource(R.string.child_request_expired_sub)
                        pendingTime -> pendingRequestSubtitle(
                            pairedString = R.string.child_request_pending_paired,
                            sendingString = R.string.child_request_pending_sending,
                            unpairedString = R.string.child_request_pending_sub
                        )
                        else -> latestTime.parentNote?.let { stringResource(R.string.answer_note_prefix, it) }
                    },
                    icon = when {
                        expiredTime -> Icons.Outlined.Schedule
                        latestTime.status == RequestStatus.APPROVED -> Icons.Outlined.CheckCircle
                        latestTime.status == RequestStatus.DENIED -> Icons.Outlined.Close
                        else -> Icons.Outlined.Schedule
                    },
                    iconTint = if (latestTime.status == RequestStatus.APPROVED) Sf.colors.ok else Sf.colors.secondary,
                    modifier = Modifier.semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite }
                )
            }
        }
        // 4.0.3: with the screen protection already off there is nothing to stop, so no "Leállítás".
        val protectionWanted = state.protection.enabled || state.screenProtectionEnabled
        val canAskPause = !pendingPause && protectionWanted
        if (!pendingTime) {
            // 2.8.0 (idea 104): the pill says what it does, also to TalkBack. The description is
            // merged onto the button's own (clickable) node, so it is one stop, not two.
            val askMoreA11y = stringResource(R.string.child28_ask_more_a11y)
            PrimaryButton(
                stringResource(R.string.child_ask_more),
                { asking = true },
                icon = SfIcons.Clock,
                height = 64.dp,
                modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = askMoreA11y }
            )
            Spacer(Modifier.height(18.dp))
        }

        val protectionRunning by actions.screenProtectionRunning.collectAsStateWithLifecycle()
        // 2.8.0 (idea 101): the strip. 2.10.0: it also runs while everything is fine, to say in
        // plain words what the protection does, not only when it is weaker than the parent set it.
        val protectionState = rememberProtectionState(protectionWanted, state.screenProtectionEnabled)
        if (protectionState != ProtectionState.Healthy) {
            ProtectionStateBanner(protectionState, onRestart = { guiding = true })
            Spacer(Modifier.height(14.dp))
        }
        // 2.10.1: SOS. Right under the request button: findable without shouting,
        // the same frame and row as everything else, one calm sentence under the title.
        if (state.role == com.childsafety.engine.family.DeviceRole.CHILD) {
            SosBlock(openConfirm = sosConfirmRequested, onOpenConsumed = { sosConfirmRequested = false })
            // 4.0 SOS 2.0: the shared incident's live status under the SOS row — active/resolved
            // state, each parent's latest response, primary claims, latest location shares and the
            // incident chat. Hidden when there is no incident.
            Sos2ChildIncidentSection(state)
            // 4.3.0 (§12): the same SOS at the dispatcher, when a parent switched it on.
            DispatcherChildSection(state)
        }
        Spacer(Modifier.height(14.dp))
        when {
            // The strip above carries the restart, so the card would only repeat it.
            protectionState == ProtectionState.Stopped -> Unit
            state.protection.enabled && !protectionRunning -> {
                // 2.8.0 (idea 96): explain first, then Android's dialog (two taps from here).
                InsetGroup {
                    GroupRow(
                        title = stringResource(R.string.child_protection_title),
                        subtitle = stringResource(R.string.child_protection_sub),
                        leading = { com.childsafety.engine.ui.components.PlateMark() },
                        showChevron = true,
                        onClick = { guiding = true }
                    )
                }
            }
            state.protection.enabled -> {
                // 2.8.0 (idea 100): the day's count only. Never what was under the plate.
                val covered = FamilyStore.coveredToday(state, now)
                InsetGroup {
                    GroupRow(
                        title = stringResource(R.string.child_protection_running),
                        subtitle = if (covered > 0) pluralStringResource(R.plurals.child28_covered_count, covered, covered)
                        else stringResource(R.string.child28_covered_zero),
                        leading = { com.childsafety.engine.ui.components.PlateMark() },
                        trailing = { com.childsafety.engine.ui.components.StatusDot(Sf.colors.ok, Modifier.padding(start = 8.dp)) },
                        // 4.0.8: a tap on the count opens the "Mit takart ma?" demo sheet.
                        showChevron = true,
                        onClick = { showCoveredDemo = true },
                        modifier = Modifier.semantics {
                            contentDescription = context.getString(R.string.child28_covered_demo_a11y)
                        }
                    )
                }
            }
        }


        // The two rare actions share one quiet line at the foot of the page.
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // 3.7.0: "Szünetet kérek" asks the parent to turn AI screen protection off (distinct from extra time).
            if (canAskPause) {
                val pauseA11y = stringResource(R.string.child28_pause_a11y)
                CapsuleButton(
                    text = stringResource(R.string.child28_pause_ask),
                    onClick = { FamilyActions.requestProtectionPause() },
                    modifier = Modifier
                        .weight(1f)
                        .semantics(mergeDescendants = true) { contentDescription = pauseA11y },
                    icon = SfIcons.Pause
                )
            }
            CapsuleButton(
                text = stringResource(R.string.parent_mode_title),
                onClick = onOpenParentMode,
                modifier = Modifier.weight(1f),
                icon = Icons.Outlined.Lock
            )
        }
    }

    if (asking) {
        RequestTimeSheet(onDismiss = { asking = false })
    }
    // 2.8.0 (idea 96): only this tap starts Android's capture dialog.
    if (guiding) {
        InstallGuideSheet(
            onStart = { guiding = false; actions.startScreenProtection() },
            onDismiss = { guiding = false }
        )
    }
    // 4.0.8: "Mit takart ma?" — the one-tap demo behind the coveredToday counter.
    if (showCoveredDemo) {
        com.childsafety.engine.ui.components.CoveredTodayDemoSheet(
            coveredCount = FamilyStore.coveredToday(state, now),
            onDismiss = { showCoveredDemo = false }
        )
    }
}

/** 2.7.0: "Jó reggelt, Bence" by the time of day; the name alone when it is not set. */
@Composable
fun greeting(name: String, now: Long): String? {
    val hour = LimitPolicy.minuteOfDay(now) / 60
    val res = when (hour) {
        in 5..9 -> R.string.greeting_morning
        in 10..17 -> R.string.greeting_day
        in 18..21 -> R.string.greeting_evening
        else -> R.string.greeting_night
    }
    val hello = stringResource(res)
    return if (name.isBlank()) hello else "$hello, $name"
}

/**
 * 4.0.8: which "pending request" subtitle is honest right now. "A szüleid értesítést kaptak"
 * only when the outbox is empty (the relay acked the request) and access is not lost;
 * while envelopes are still queued or the relay refused this phone, "A kérés úton van…".
 */
@Composable
private fun pendingRequestSubtitle(pairedString: Int, sendingString: Int, unpairedString: Int): String {
    val sync = com.childsafety.engine.sync.FamilySync
    if (!sync.isPaired) return stringResource(unpairedString)
    val stillQueued = sync.pendingOutboxCount() > 0 || sync.isAccessLost()
    return stringResource(if (stillQueued) sendingString else pairedString)
}

/** 4.0.8: honest SOS delivery states — the row never claims delivery before the relay acked. */
private enum class SosSendState { IDLE, SENDING, QUEUED, DELIVERED }

/**
 * 2.10.1: the SOS row on the child's "Ma" screen. Calm on purpose: the same glass frame and row as
 * every other card, a phone glyph in the ordinary secondary tint, no red and nothing moving. It is
 * still one tap away at any time, above the help line, so it is found by looking for it.
 *
 * A tap opens a confirmation first: an SOS sent by accident rings the parent's phone and moves
 * their map, which is worse than one tap of delay. "Mégse" is the second button and the body says
 * plainly that nothing leaves the phone until "Küldés".
 *
 * Sending goes through [SosSender], which takes the freshest position the phone already has (no
 * waiting for a fix) and starts a sync right away; since 4.0 that send is the SOS 2.0 dual-send
 * ([FamilyActions.sosCreateIncident]): the legacy location + SOS signal go out first, exactly as
 * before, then the shared `sos_incident` that [Sos2ChildIncidentSection] follows below this row.
 *
 * 4.0.8: the row then walks through three honest states — "Küldés…" while [SosSender.send] runs,
 * "Úton van…" while the envelope sits in the outbox (offline: "Úton van… (offline)"), and
 * "Kézbesítve" only once the outbox is empty, meaning the relay accepted it. The state clears
 * itself after a few seconds so a second SOS is still one tap.
 */
@Composable
private fun SosBlock(openConfirm: Boolean = false, onOpenConsumed: () -> Unit = {}) {
    val context = LocalContext.current
    var confirming by rememberSaveable { mutableStateOf(false) }
    var sendState by rememberSaveable { mutableStateOf(SosSendState.IDLE) }
    // 3.7.6: the "SOS" launcher shortcut lands here and only opens the same confirmation.
    LaunchedEffect(openConfirm) {
        if (openConfirm) {
            confirming = true
            onOpenConsumed()
        }
    }
    // 4.0.8: while the SOS is queued in the outbox, poll until the relay acks it (outbox empty)
    // or the state times out. "Delivered" then shows for a few seconds and clears itself.
    LaunchedEffect(sendState) {
        when (sendState) {
            SosSendState.QUEUED -> {
                val deadline = System.currentTimeMillis() + SOS_SENT_MS
                while (System.currentTimeMillis() < deadline) {
                    kotlinx.coroutines.delay(SOS_POLL_MS)
                    val sync = com.childsafety.engine.sync.FamilySync
                    if (sync.pendingOutboxCount() == 0 && !sync.isAccessLost()) {
                        sendState = SosSendState.DELIVERED
                        break
                    }
                }
                if (sendState == SosSendState.QUEUED) sendState = SosSendState.IDLE
            }
            SosSendState.DELIVERED -> {
                kotlinx.coroutines.delay(SOS_SENT_MS)
                sendState = SosSendState.IDLE
            }
            else -> Unit
        }
    }
    val sync = com.childsafety.engine.sync.FamilySync
    val subtitle = when (sendState) {
        SosSendState.IDLE -> stringResource(R.string.sos101_sub)
        SosSendState.SENDING -> stringResource(R.string.sos101_sending_sub)
        SosSendState.QUEUED -> stringResource(
            if (sync.isAccessLost()) R.string.sos101_queued_offline_sub else R.string.sos101_queued_sub
        )
        SosSendState.DELIVERED -> stringResource(R.string.sos101_delivered_sub)
    }
    val icon = when (sendState) {
        SosSendState.DELIVERED -> Icons.Outlined.CheckCircle
        SosSendState.SENDING, SosSendState.QUEUED -> Icons.Outlined.Schedule
        SosSendState.IDLE -> SfIcons.Phone
    }
    val iconTint = when (sendState) {
        SosSendState.DELIVERED -> Sf.colors.ok
        SosSendState.SENDING, SosSendState.QUEUED -> Sf.colors.secondary
        SosSendState.IDLE -> Sf.colors.secondary
    }
    SurfaceCard(padding = PaddingValues(vertical = 4.dp)) {
        GroupRow(
            title = stringResource(R.string.sos101_title),
            subtitle = subtitle,
            icon = icon,
            iconTint = iconTint,
            showChevron = sendState == SosSendState.IDLE,
            onClick = { if (sendState == SosSendState.IDLE) confirming = true },
            modifier = Modifier.semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite }
        )
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            containerColor = SfPalette.Sheet,
            title = { Text(stringResource(R.string.sos101_confirm_title), color = Sf.colors.ink) },
            text = {
                val body = stringResource(R.string.sos101_confirm_body)
                Text(
                    if (rememberDispatcherOn()) body + "\n\n" + stringResource(R.string.dispatcher_child_sos_note) else body,
                    color = Sf.colors.secondary
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirming = false
                    sendState = SosSendState.SENDING
                    // A plain thread, not a coroutine: the first send opens the Keystore and talks
                    // to the relay, and leaving this screen must never cancel an SOS halfway.
                    val app = context.applicationContext
                    Thread({
                        SosSender.send(app)
                        // 4.0.8: after send() returns, flushOnly() has already run — an empty
                        // outbox means the relay accepted the envelope; otherwise it is queued.
                        val delivered = com.childsafety.engine.sync.FamilySync.pendingOutboxCount() == 0
                        sendState = if (delivered) SosSendState.DELIVERED else SosSendState.QUEUED
                    }, "SafeFrame-Sos").start()
                }) { Text(stringResource(R.string.sos101_send), color = Sf.colors.ink) }
            },
            dismissButton = {
                TextButton(onClick = { confirming = false }) {
                    Text(stringResource(R.string.sos101_cancel), color = Sf.colors.secondary)
                }
            }
        )
    }
}

/** How long "Kézbesítve" / "Úton van…" stays on the SOS row before it clears itself. */
private const val SOS_SENT_MS = 8_000L
/** 4.0.8: how often the queued SOS state polls the outbox for the relay ack. */
private const val SOS_POLL_MS = 2_000L

/**
 * 2.8.0 (idea 99): the last mask as numbers only, for the transparency screen. Nothing fills
 * this yet: the engine keeps the last detections inside the cascade and nothing exposes them to
 * the UI, so [TransparencyScreen] shows the section only when a caller passes one. When the
 * engine grows a "last mask" reader, that is the only place that has to change.
 */
data class LastMaskInfo(
    /** The body part's name, already localised by the caller. */
    val categoryLabel: String,
    /** Box in percent of the screen, 0–100. */
    val leftPct: Int,
    val topPct: Int,
    val rightPct: Int,
    val bottomPct: Int,
    /** The model's score, 0–1. */
    val score: Float
)

/**
 * What SafeFrame watches, what it never sees, and what the parent gets. Always open to the child.
 * [lastMask] is null everywhere today: see [LastMaskInfo].
 *
 * 2.10.0: the page opens with [MaskExplanationBlock], the plain answer to "why was something
 * covered?" — the child's first question after a mask, and the one the screen used to answer
 * only with numbers. Its button opens [AskForPassSheet], which reuses the existing time-request
 * flow; nothing here talks to the relay beyond that.
 */
@Composable
fun TransparencyScreen(
    state: FamilyState,
    backLabel: String? = null,
    onBack: (() -> Unit)? = null,
    lastMask: LastMaskInfo? = null
) {
    var askingPass by rememberSaveable { mutableStateOf(false) }
    Page(
        title = stringResource(R.string.tab_transparency_long),
        subtitle = stringResource(R.string.transparency_subtitle),
        backLabel = backLabel,
        onBack = onBack
    ) {
        // 2.10.0: the explanation is the child's. A parent's own phone (role PARENT) shows the
        // same transparency page from Settings without it, so nobody can send a request as the
        // child from there.
        if (state.role == com.childsafety.engine.family.DeviceRole.CHILD) {
            MaskExplanationBlock(onAskForPass = { askingPass = true })
        }
        InsetGroup(header = stringResource(R.string.watch_header)) {
            stringArrayResource(R.array.watch_items).forEachIndexed { i, item ->
                if (i > 0) RowDivider()
                GroupRow(title = item, icon = Icons.Outlined.CheckCircle, iconTint = Sf.colors.ok)
            }
        }
        // 2.8.0 (idea 99): the last mask as numbers only. Hidden while no caller supplies one.
        if (lastMask != null) {
            InsetGroup(
                header = stringResource(R.string.child28_lastmask_header),
                footer = stringResource(R.string.child28_lastmask_note)
            ) {
                GroupRow(
                    title = stringResource(R.string.child28_lastmask_category, lastMask.categoryLabel),
                    leading = { com.childsafety.engine.ui.components.PlateMark() }
                )
                RowDivider(inset = false)
                GroupRow(
                    title = stringResource(
                        R.string.child28_lastmask_box,
                        lastMask.topPct, lastMask.bottomPct, lastMask.leftPct, lastMask.rightPct
                    )
                )
                RowDivider(inset = false)
                GroupRow(
                    title = stringResource(R.string.child28_lastmask_score, (lastMask.score * 100).toInt().coerceIn(0, 100))
                )
            }
        }
        InsetGroup(header = stringResource(R.string.parent_sees_header), footer = stringResource(R.string.parent_sees_footer)) {
            stringArrayResource(R.array.parent_sees_items).forEachIndexed { i, item ->
                if (i > 0) RowDivider(inset = false)
                GroupRow(title = item)
            }
        }
        // 4.3.0: said here, in quiet times, because an open SOS is no moment for explanations.
        if (dispatcherOn(state)) {
            InsetGroup(header = stringResource(R.string.dispatcher_title), footer = stringResource(R.string.dispatcher_demo_note)) {
                GroupRow(title = stringResource(R.string.dispatcher_child_sees), icon = SfIcons.Pin)
                RowDivider()
                GroupRow(title = stringResource(R.string.dispatcher_child_sees_after), icon = Icons.Outlined.Schedule)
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
            // Always-on telemetry stays visible to the child; there is no hidden switch.
            GroupRow(
                title = stringResource(R.string.transparency_detection_log),
                subtitle = stringResource(R.string.transparency_detection_log_sub),
                value = stringResource(R.string.transparency_detection_log_always)
            )
        }
        // 2.7.0: the parent's screen protection settings, as the child's phone applies them.
        val p = state.protection
        InsetGroup(header = stringResource(R.string.transparency_protection_header), footer = stringResource(R.string.transparency_protection_footer)) {
            GroupRow(
                title = stringResource(R.string.ai_title),
                value = stringResource(if (p.enabled) R.string.state_on else R.string.state_off),
                leading = { com.childsafety.engine.ui.components.PlateMark() }
            )
            if (p.enabled) {
                RowDivider(inset = false)
                GroupRow(
                    title = stringResource(R.string.ai_apps_header),
                    value = if (p.allApps) stringResource(R.string.ai_apps_all)
                    else androidx.compose.ui.res.pluralStringResource(R.plurals.apps, p.watchedApps.size, p.watchedApps.size)
                )
                RowDivider(inset = false)
                GroupRow(
                    title = stringResource(R.string.ai_freq_header),
                    value = stringResource(com.childsafety.engine.ui.parent.frequencyTitle(p.frequency))
                )
            }
        }
    }
    if (askingPass) {
        // 2.10.0: the same request path as RequestTimeSheet, reached from the explanation.
        AskForPassSheet(
            onDismiss = { askingPass = false },
            onRequest = { askingPass = false }
        )
    }
}

/**
 * 2.10.0: "Ez nem büntetés" — the no-shame explanation of a mask, at the top of the transparency
 * screen. It explains the mechanism (the phone looked at the picture and covered something), not
 * the judgement: it never says the child did something wrong, it states that no image is kept or
 * sent, and it offers the one next step there is, asking the parent for a little time through
 * [AskForPassSheet]. Static: no animation, no counters, nothing that reads as a verdict.
 *
 * Everything is a plain sentence at 13 sp or above, wrapping freely, so nothing clips at 1.3x
 * font scale; each point is one merged TalkBack stop.
 */
@Composable
fun MaskExplanationBlock(onAskForPass: () -> Unit) {
    val ctaA11y = stringResource(R.string.child10_explain_cta_a11y)
    val title = stringResource(R.string.child10_explain_title)
    val intro = stringResource(R.string.child10_explain_intro)
    com.childsafety.engine.ui.components.SectionHeader(stringResource(R.string.child10_explain_header))
    SurfaceCard(padding = PaddingValues(20.dp)) {
        // The heading and the opening line are one TalkBack stop: they are one thought.
        Row(
            Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) { contentDescription = "$title. $intro" },
            verticalAlignment = Alignment.Top
        ) {
            com.childsafety.engine.ui.components.PlateMark()
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleLarge,
                    color = Sf.colors.ink,
                    softWrap = true
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    intro,
                    style = MaterialTheme.typography.bodyLarge,
                    color = Sf.colors.secondary,
                    softWrap = true
                )
            }
        }
        Spacer(Modifier.height(18.dp))
        ExplanationPoint(
            icon = SfIcons.Eye,
            title = stringResource(R.string.child10_explain_what_title),
            body = stringResource(R.string.child10_explain_what_body)
        )
        Spacer(Modifier.height(14.dp))
        ExplanationPoint(
            icon = Icons.Outlined.Close,
            title = stringResource(R.string.child10_explain_never_title),
            body = stringResource(R.string.child10_explain_never_body)
        )
        Spacer(Modifier.height(14.dp))
        ExplanationPoint(
            icon = SfIcons.Clock,
            title = stringResource(R.string.child10_explain_next_title),
            body = stringResource(R.string.child10_explain_next_body)
        )
        Spacer(Modifier.height(20.dp))
        PrimaryButton(
            stringResource(R.string.child10_explain_cta),
            onAskForPass,
            icon = SfIcons.Clock,
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = ctaA11y }
        )
    }
    Spacer(Modifier.height(Sf.groupGap))
}

/** One fact of the explanation: an icon well, a title and a body, read as one TalkBack stop. */
@Composable
private fun ExplanationPoint(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, body: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) { contentDescription = "$title. $body" },
        verticalAlignment = Alignment.Top
    ) {
        com.childsafety.engine.ui.components.IconTile(icon)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = Sf.colors.ink,
                softWrap = true
            )
            Spacer(Modifier.height(2.dp))
            Text(body, style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary, softWrap = true)
        }
    }
}
