package com.childsafety.engine.ui.parent

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.R
import com.childsafety.engine.family.DaySummary
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.SafetySignal
import com.childsafety.engine.ui.components.SectionHeader
import com.childsafety.engine.ui.components.SurfaceCard
import com.childsafety.engine.ui.components.pressScale
import com.childsafety.engine.ui.components.rememberCountUp
import com.childsafety.engine.ui.formatMinutes
import com.childsafety.engine.ui.formatSignalTime
import com.childsafety.engine.ui.signalLabel
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfPalette

/**
 * 2.10.0: today's signals, from local midnight on, newest first (the stored list is newest first).
 * Pure Kotlin apart from the calendar, so the count is the same everywhere it is shown.
 */
internal fun signalsSinceMidnight(state: FamilyState, now: Long): List<SafetySignal> {
    val midnight = DaySummary.startOfDay(now)
    return state.signals.filter { it.atMillis >= midnight }
}

/**
 * How often the protection covered something today, or null when this phone does not know it.
 *
 * On the parent phone the number comes from the heartbeat ([com.childsafety.engine.family.ChildStatus.coveredToday]);
 * an older child app does not send it, and then it is null – no guessed zero. On the child's own
 * phone (the parent view there) the local counter is the real one, and a genuine zero stays zero.
 */
internal fun coversToday(state: FamilyState, now: Long): Int? = when (state.role) {
    DeviceRole.PARENT -> state.child.coveredToday
    // The same rule the heartbeat uses, so the card and the parent's phone agree.
    DeviceRole.CHILD -> FamilyStore.coveredToday(state, now)
}

/** 2.19.0: the day in numbers, the one place both the card and the page take them from. */
internal fun daySummary(state: FamilyState, usedMinutes: Int, now: Long): DaySummary =
    DaySummary.of(state, usedMinutes, coversToday(state, now), now)

/**
 * 2.10.0: "Ma 3 jelzés érkezett: 1 magas kockázatú, 2 figyelmet érdemlő." – the severities that
 * actually occur, in order of weight. A severity with no signal is left out, not shown as zero.
 */
@Composable
internal fun severityCounts(day: DaySummary): String {
    val parts = ArrayList<String>(3)
    if (day.high > 0) parts += stringResource(R.string.today10_digest_high, day.high)
    if (day.medium > 0) parts += stringResource(R.string.today10_digest_medium, day.medium)
    if (day.low > 0) parts += stringResource(R.string.today10_digest_low, day.low)
    // Plural, so English does not say "1 signals" (the repo's other counts do the same).
    return pluralStringResource(R.plurals.today10_digest_counts, day.signals, day.signals, parts.joinToString(", "))
}

/**
 * 2.19.0 (replaces the 2.10.0 three-line digest): "Mai összefoglaló" on "Ma". Three figures –
 * covers, time requests, minutes left – and one line under them: the signals by severity and the
 * latest one, or, on a quiet day, that it was quiet. A tap opens [DaySummaryScreen].
 *
 * Honesty: a figure the phone does not know shows "nincs adat", never a zero; no limit shows
 * "nincs napi keret". Motion: the figures count up once (1.1 s) and the card sinks on press; under
 * "Remove animations" or battery saver they show their final values at once.
 */
@Composable
fun DaySummaryCard(state: FamilyState, usedMinutes: Int, now: Long, onOpen: () -> Unit) {
    val day = daySummary(state, usedMinutes, now)
    val unknown = stringResource(R.string.day19_tile_unknown)
    val noLimit = stringResource(R.string.day19_tile_no_limit)
    val coveredLabel = stringResource(R.string.day19_tile_covered)
    val requestsLabel = stringResource(R.string.day19_tile_requests)
    val leftLabel = stringResource(R.string.day19_tile_left)

    val line: String
    val detail: String?
    when {
        day.quiet -> {
            line = stringResource(R.string.day19_quiet_title)
            detail = stringResource(if (day.covered == null) R.string.day19_quiet_body_unknown else R.string.day19_quiet_body)
        }
        day.signals > 0 -> {
            line = severityCounts(day)
            detail = day.latestSignal?.let { stringResource(R.string.today10_digest_latest, signalLabel(it.category), formatSignalTime(it.atMillis)) }
        }
        day.waiting > 0 -> {
            line = stringResource(R.string.day19_waiting_line)
            detail = null
        }
        else -> {
            line = stringResource(R.string.today10_summary_none)
            detail = null
        }
    }

    val coveredValue = day.covered?.toString() ?: unknown
    val leftValue = day.minutesLeft?.let { formatMinutes(it) } ?: noLimit
    val description = stringResource(
        R.string.today10_digest_a11y,
        listOfNotNull(
            stringResource(R.string.day19_tile_a11y, coveredLabel, coveredValue),
            stringResource(R.string.day19_tile_a11y, requestsLabel, day.requests.toString()),
            stringResource(R.string.day19_tile_a11y, leftLabel, leftValue),
            line,
            detail
        ).joinToString(". ")
    )

    SectionHeader(
        stringResource(R.string.day19_header),
        trailing = {
            Text(
                stringResource(R.string.day19_details),
                style = Sf.label,
                color = Sf.colors.accent,
                modifier = Modifier
                    .clickable(role = Role.Button, onClick = onOpen)
                    .padding(horizontal = 4.dp, vertical = 4.dp)
            )
        }
    )
    val interaction = remember { MutableInteractionSource() }
    SurfaceCard(
        modifier = Modifier
            .pressScale(interaction, pressed = 0.98f)
            .clip(Sf.cardShape)
            .clickable(interaction, indication = null, role = Role.Button, onClick = onOpen)
            .semantics(mergeDescendants = true) { contentDescription = description },
        padding = PaddingValues(16.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            DayFigure(
                value = day.covered,
                fallback = unknown,
                label = coveredLabel,
                accent = if ((day.covered ?: 0) > 0) SfPalette.Terra else null,
                modifier = Modifier.weight(1f)
            )
            DayFigure(
                value = day.requests,
                fallback = unknown,
                label = requestsLabel,
                accent = if (day.waiting > 0) SfPalette.Attention else null,
                modifier = Modifier.weight(1f)
            )
            DayFigure(
                value = day.minutesLeft,
                fallback = "–",
                label = if (day.minutesLeft == null) noLimit else leftLabel,
                minutes = true,
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(14.dp))
        Column(Modifier.padding(horizontal = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // No maxLines anywhere: at 1.3x font scale every line wraps instead of clipping.
            Text(line, style = MaterialTheme.typography.titleMedium, color = Sf.colors.ink)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary)
        }
    }
    Spacer(Modifier.height(Sf.groupGap))
}

/**
 * One figure of the day card: an Anton numeral that counts up once over a small label, on the
 * soft well of [com.childsafety.engine.ui.components.StatTile]. [accent] is a thin bar under the
 * figure when the number wants a look (something covered, a request waiting) – always with the
 * label, never colour alone.
 */
@Composable
private fun DayFigure(
    value: Int?,
    fallback: String,
    label: String,
    modifier: Modifier = Modifier,
    accent: Color? = null,
    minutes: Boolean = false
) {
    Column(
        modifier
            .clip(RoundedCornerShape(18.dp))
            .background(SfPalette.Raised)
            .padding(horizontal = 12.dp, vertical = 12.dp)
    ) {
        if (value == null) {
            Text(fallback, style = MaterialTheme.typography.titleMedium, color = Sf.colors.secondary)
        } else {
            val shown = rememberCountUp(value)
            Text(
                if (minutes) formatMinutes(shown) else shown.toString(),
                style = if (minutes) MaterialTheme.typography.titleLarge else Sf.numeral.copy(fontSize = 34.sp, lineHeight = 38.sp),
                color = Sf.colors.ink
            )
        }
        if (accent != null) {
            Spacer(Modifier.height(4.dp))
            androidx.compose.foundation.layout.Box(
                Modifier
                    .size(width = 18.dp, height = 3.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(accent)
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(label, style = MaterialTheme.typography.bodySmall, color = Sf.colors.secondary)
    }
}
