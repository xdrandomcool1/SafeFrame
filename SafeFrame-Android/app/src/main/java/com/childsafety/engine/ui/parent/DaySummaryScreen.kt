package com.childsafety.engine.ui.parent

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
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.childsafety.engine.R
import com.childsafety.engine.family.FamilyState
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
import com.childsafety.engine.ui.theme.Sf

/**
 * 2.19.0: "Mai összefoglaló", the day card's own page. Protection (covers and signals), the time
 * requests by outcome, and screen time against today's limit – the same [daySummary] the card
 * shows, so the two can never disagree. Read-only: answering a request stays on "Ma".
 *
 * Every section has a calm empty state instead of a row of zeros, and a number the child's phone
 * does not report says so with the reason in the footer.
 */
@Composable
fun DaySummaryScreen(state: FamilyState, usedMinutes: Int, seenBefore: Long, onBack: () -> Unit) {
    val now = System.currentTimeMillis()
    val day = daySummary(state, usedMinutes, now)
    val today = signalsSinceMidnight(state, now)
    val notReported = stringResource(R.string.day19_tile_unknown)

    Page(
        title = stringResource(R.string.day19_title),
        subtitle = stringResource(R.string.day19_subtitle),
        backLabel = stringResource(R.string.tab_today),
        onBack = onBack
    ) {
        // Protection: how often something was covered. The black plate is the signature.
        InsetGroup(
            header = stringResource(R.string.day19_protection_header),
            footer = stringResource(if (day.covered == null) R.string.day19_covered_unknown_footer else R.string.day19_covered_footer)
        ) {
            GroupRow(
                title = stringResource(R.string.day19_covered_row),
                value = day.covered?.toString() ?: notReported,
                leading = { PlateMark() }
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
    }
}
