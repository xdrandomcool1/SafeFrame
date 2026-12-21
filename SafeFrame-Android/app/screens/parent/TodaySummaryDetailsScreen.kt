package com.childsafety.engine.ui.parent

import android.content.Intent
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.MoreTime
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.TimerOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.childsafety.engine.R
import com.childsafety.engine.ui.components.CoveredTodayDemoSheet
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.TodayUsage
import com.childsafety.engine.ui.components.EmptyState
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.Page
import com.childsafety.engine.ui.components.PlateMark
import com.childsafety.engine.ui.components.ProgressBar
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.components.SectionHeader
import com.childsafety.engine.ui.components.SurfaceCard
import com.childsafety.engine.ui.formatMinutes
import com.childsafety.engine.ui.formatSignalTime
import com.childsafety.engine.ui.theme.Sf

/**
 * 2.19.0: "Mai összefoglaló", the day card's own page. Protection (covers and signals), the time
 * requests by outcome, and screen time against today's limit – the same [daySummary] the card
 * shows, so the two can never disagree. Read-only: answering a request stays on "Ma".
 *
 * 4.0.0: this page is also the home of what the simplified "Ma" scroll no longer repeats: the
 * recent check-ins, the shareable weekly report and the day's top apps. No information is lost;
 * it is one tap away from the hero. Sub-page: no entrance choreography ([Page.entrance] false).
 *
 * Every section has a calm empty state instead of a row of zeros, and a number the child's phone
 * does not report says so with the reason in the footer.
 */
@Composable
fun DaySummaryScreen(state: FamilyState, usage: TodayUsage, seenBefore: Long, onBack: () -> Unit) {
    val now = System.currentTimeMillis()
    val day = daySummary(state, usage.totalMinutes, now)
    val today = signalsSinceMidnight(state, now)
    val notReported = stringResource(R.string.day19_tile_unknown)
    // 4.0.8: "Mit takart ma?" — the one-tap demo behind the covered count.
    var showCoveredDemo by rememberSaveable { mutableStateOf(false) }

    Page(
        title = stringResource(R.string.day19_title),
        subtitle = stringResource(R.string.day19_subtitle),
        backLabel = stringResource(R.string.tab_today),
        onBack = onBack,
        entrance = false
    ) {
        // Protection: how often something was covered. The black plate is the signature.
        InsetGroup(
            header = stringResource(R.string.day19_protection_header),
            footer = stringResource(if (day.covered == null) R.string.day19_covered_unknown_footer else R.string.day19_covered_footer)
        ) {
            GroupRow(
                title = stringResource(R.string.day19_covered_row),
                value = day.covered?.toString() ?: notReported,
                leading = { PlateMark() },
                // 4.0.8: a tap on the covered count opens the "Mit takart ma?" demo sheet.
                showChevron = true,
                onClick = { showCoveredDemo = true }
            )
        }

        SectionHeader(stringResource(R.string.day19_signals_header))
        SurfaceCard(paper = true, padding = PaddingValues(vertical = 4.dp)) {
            if (today.isEmpty()) {
                EmptyState(
                    icon = Icons.Outlined.NotificationsNone,
                    title = stringResource(R.string.day19_signals_empty_title),
                    body = stringResource(R.string.day19_signals_empty_body)
                )
            } else {
                Text(
                    severityCounts(day),
                    style = MaterialTheme.typography.titleSmall,
                    color = Sf.colors.secondary,
                    modifier = Modifier.padding(start = Sf.rowPadding, end = Sf.rowPadding, top = 14.dp, bottom = 6.dp)
                )
                today.forEachIndexed { i, s ->
                    if (i > 0) RowDivider()
                    SignalRow(s, isNew = s.atMillis > seenBefore)
                }
            }
        }
        Spacer(Modifier.height(Sf.groupGap))

        // Time requests by outcome; only the outcomes that happened are listed.
        if (day.requests == 0) {
            SectionHeader(stringResource(R.string.day19_requests_header))
            SurfaceCard(padding = PaddingValues(vertical = 4.dp)) {
                EmptyState(
                    icon = Icons.Outlined.MoreTime,
                    title = stringResource(R.string.day19_requests_empty_title),
                    body = stringResource(R.string.day19_requests_empty_body)
                )
            }
            Spacer(Modifier.height(Sf.groupGap))
        } else {
            InsetGroup(header = stringResource(R.string.day19_requests_header)) {
                val rows = ArrayList<@Composable () -> Unit>(5)
                if (day.waiting > 0) rows += {
                    GroupRow(stringResource(R.string.day19_req_waiting), icon = Icons.Outlined.Schedule, iconTint = Sf.colors.attention, value = day.waiting.toString())
                }
                if (day.approved > 0) rows += {
                    GroupRow(stringResource(R.string.day19_req_approved), icon = Icons.Outlined.Check, iconTint = Sf.colors.ok, value = day.approved.toString())
                }
                if (day.denied > 0) rows += {
                    GroupRow(stringResource(R.string.day19_req_denied), icon = Icons.Outlined.Close, value = day.denied.toString())
                }
                if (day.expired > 0) rows += {
                    GroupRow(stringResource(R.string.day19_req_expired), icon = Icons.Outlined.TimerOff, value = day.expired.toString())
                }
                if (day.grantedMinutes > 0) rows += {
                    GroupRow(stringResource(R.string.day19_req_granted), icon = Icons.Outlined.MoreTime, value = "+" + formatMinutes(day.grantedMinutes))
                }
                rows.forEachIndexed { i, row ->
                    if (i > 0) RowDivider()
                    row()
                }
            }
        }

        // Screen time against today's limit (with the extra minutes given today).
        SectionHeader(stringResource(R.string.day19_time_header))
        SurfaceCard(padding = PaddingValues(vertical = 4.dp)) {
            GroupRow(stringResource(R.string.day19_time_used), icon = Icons.Outlined.HourglassEmpty, value = formatMinutes(day.usedMinutes))
            if (day.limitMinutes > 0) {
                RowDivider()
                GroupRow(stringResource(R.string.day19_time_limit), value = formatMinutes(day.limitMinutes))
                RowDivider()
                GroupRow(stringResource(R.string.day19_time_left), value = formatMinutes(day.minutesLeft ?: 0))
                Spacer(Modifier.height(6.dp))
                ProgressBar(day.usedMinutes.toFloat() / day.limitMinutes, Modifier.padding(horizontal = Sf.rowPadding))
                Spacer(Modifier.height(10.dp))
            } else {
                Text(
                    stringResource(R.string.day19_time_no_limit),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Sf.colors.secondary,
                    modifier = Modifier.padding(horizontal = Sf.rowPadding, vertical = 10.dp)
                )
            }
        }
        Spacer(Modifier.height(Sf.groupGap))

        // 4.0.0: moved here from the "Ma" scroll – the recent check-ins (parent phone).
        if (state.role == DeviceRole.PARENT) RecentCheckIns(state, now)

        // 4.0.0: moved here from the "Ma" scroll – the last 7 days from the heartbeat, shareable
        // as plain text (nothing is written to disk, no permission).
        if (state.role == DeviceRole.PARENT && state.child.week.isNotEmpty()) {
            val context = LocalContext.current
            val chooserTitle = stringResource(R.string.today10_week_share_chooser)
            val subject = stringResource(R.string.today10_week_share_subject)
            WeeklyReportCard(state, state.child.week, now, onShare = {
                val text = weeklyReportText(state, state.child.week, now)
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
            Spacer(Modifier.height(Sf.groupGap))
        }

        // 4.0.0: moved here from the "Ma" scroll – the day's top apps.
        if (usage.apps.isNotEmpty()) {
            InsetGroup(header = stringResource(R.string.top_apps_header)) {
                usage.apps.take(5).forEachIndexed { i, app ->
                    if (i > 0) RowDivider(inset = false)
                    GroupRow(title = app.label, value = formatMinutes(app.minutes))
                }
            }
            Spacer(Modifier.height(Sf.groupGap))
        }
    }

    // 4.0.8: "Mit takart ma?" — the one-tap demo behind the covered count.
    if (showCoveredDemo) {
        CoveredTodayDemoSheet(
            coveredCount = day.covered ?: 0,
            onDismiss = { showCoveredDemo = false }
        )
    }
}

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
    Spacer(Modifier.height(Sf.groupGap))
}
