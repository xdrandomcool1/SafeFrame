package com.childsafety.engine.ui.parent

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.childsafety.engine.R
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.ui.components.SectionHeader
import com.childsafety.engine.ui.components.SurfaceCard
import com.childsafety.engine.ui.components.WeekBars
import com.childsafety.engine.ui.formatMinutes
import com.childsafety.engine.ui.theme.Sf
import java.text.DateFormatSymbols
import java.util.Calendar

/**
 * 2.8.0 (idea 118): the last 7 days from the child's heartbeat ([com.childsafety.engine.family.ChildStatus.week],
 * minutes per day, oldest first, today last) as a compact card on "Ma": seven static bars, the
 * total, the daily average and the busiest day. No animation (the screen protection's change
 * detector must not wake up). Hidden entirely when the heartbeat has no week.
 */
@Composable
fun WeeklyReportCard(state: FamilyState, week: List<Int>, now: Long = System.currentTimeMillis()) {
    if (week.isEmpty()) return
    val locale = LocalConfiguration.current.locales[0]
    val symbols = DateFormatSymbols.getInstance(locale)
    val day = 24 * 3_600_000L
    val dates = (week.size - 1 downTo 0).map { now - it * day }
    val labels = dates.map { d ->
        symbols.shortWeekdays[Calendar.getInstance().apply { timeInMillis = d }.get(Calendar.DAY_OF_WEEK)]
            .replaceFirstChar { it.titlecase(locale) }
    }
    val limits = dates.map { LimitPolicy.dailyLimitFor(state.limits, it) }
    val total = week.sum()
    val average = total / week.size
    val busiest = week.indices.maxByOrNull { week[it] } ?: week.lastIndex
    val busiestName = symbols.weekdays[Calendar.getInstance().apply { timeInMillis = dates[busiest] }.get(Calendar.DAY_OF_WEEK)]
    val spokenDays = week.indices.map { stringResource(R.string.parent28_week_day_a11y, labels[it], week[it]) }
        .joinToString(", ")
    val totalText = formatMinutes(total)
    val averageText = formatMinutes(average)
    val description = stringResource(R.string.parent28_week_a11y, spokenDays, totalText, averageText)

    SectionHeader(stringResource(R.string.parent28_week_header))
    SurfaceCard(padding = PaddingValues(20.dp)) {
        // Two lines, not one: at 1.3x font scale a single row of four labels would clip.
        Row(verticalAlignment = Alignment.Bottom) {
            Text(totalText, style = MaterialTheme.typography.headlineSmall, color = Sf.colors.ink)
            Spacer(Modifier.width(8.dp))
            Text(
                stringResource(R.string.parent28_week_total),
                style = MaterialTheme.typography.bodyMedium,
                color = Sf.colors.secondary,
                modifier = Modifier.padding(bottom = 4.dp)
            )
        }
        Spacer(Modifier.height(2.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Text(averageText, style = MaterialTheme.typography.titleMedium, color = Sf.colors.ink)
            Spacer(Modifier.width(8.dp))
            Text(
                stringResource(R.string.parent28_week_average),
                style = MaterialTheme.typography.bodyMedium,
                color = Sf.colors.secondary
            )
        }
        Spacer(Modifier.height(16.dp))
        WeekBars(week = week, limits = limits, dayLabels = labels, description = description)
        if (week.getOrElse(busiest) { 0 } > 0) {
            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(R.string.parent28_week_busiest, busiestName, formatMinutes(week[busiest])),
                style = MaterialTheme.typography.bodySmall,
                color = Sf.colors.muted
            )
        }
    }
    Spacer(Modifier.height(Sf.groupGap))
}
