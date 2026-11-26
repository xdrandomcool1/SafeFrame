package com.childsafety.engine.ui.parent

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import com.childsafety.engine.ui.components.CapsuleButton
import com.childsafety.engine.ui.components.SectionHeader
import com.childsafety.engine.ui.components.SurfaceCard
import com.childsafety.engine.ui.components.WeekBars
import com.childsafety.engine.ui.formatMinutes
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfIcons
import java.text.DateFormatSymbols
import java.util.Calendar
import java.util.Locale

/**
 * 2.8.0 (idea 118): the last 7 days from the child's heartbeat ([com.childsafety.engine.family.ChildStatus.week],
 * minutes per day, oldest first, today last) as a compact card on "Ma": seven static bars, the
 * total, the daily average and the busiest day. No animation (the screen protection's change
 * detector must not wake up). Hidden entirely when the heartbeat has no week.
 *
 * 2.10.0: [onShare] adds a "Megosztás" pill that hands the same seven bars to the app the parent
 * picks, as plain text ([weeklyReportText]). With [onShare] == null the card looks exactly as
 * before – no button. Nothing is written to disk and no permission is needed.
 */
@Composable
fun WeeklyReportCard(
    state: FamilyState,
    week: List<Int>,
    now: Long = System.currentTimeMillis(),
    onShare: (() -> Unit)? = null
) {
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
        if (onShare != null) {
            Spacer(Modifier.height(16.dp))
            // The label is the button's own text, so TalkBack reads "Megosztás" – nothing extra.
            CapsuleButton(
                text = stringResource(R.string.today10_week_share),
                onClick = onShare,
                modifier = Modifier.fillMaxWidth(),
                icon = SfIcons.Send
            )
        }
    }
    Spacer(Modifier.height(Sf.groupGap))
}

/**
 * 2.10.0: the same seven bars as plain text for `Intent.ACTION_SEND` (text/plain), so a parent can
 * paste the week into a message. Deliberately pure Kotlin/JVM – no Context, no Composable, no
 * Android API – so it can be unit-tested as it is.
 *
 * The words are picked from [Locale.getDefault] (Hungarian for `hu`, English otherwise) because a
 * pure function cannot read string resources; day names come from the same locale, the same way
 * the card renders them. Returns an empty string when there is no week to report.
 */
fun weeklyReportText(state: FamilyState, week: List<Int>, now: Long): String {
    if (week.isEmpty()) return ""
    val locale = Locale.getDefault()
    val hungarian = locale.language == "hu"
    val symbols = DateFormatSymbols.getInstance(locale)
    val day = 24 * 3_600_000L
    val dates = (week.size - 1 downTo 0).map { now - it * day }
    val labels = dates.map { d ->
        symbols.shortWeekdays[Calendar.getInstance().apply { timeInMillis = d }.get(Calendar.DAY_OF_WEEK)]
            .replaceFirstChar { it.titlecase(locale) }
    }
    val total = week.sum()
    val average = total / week.size
    val header = if (hungarian) "SafeFrame – heti jelentés" else "SafeFrame – weekly report"
    val name = state.childName.trim()
    val days = week.indices.joinToString(" · ") { i -> "${labels[i]} ${plainMinutes(week[i], hungarian)}" }
    val sums = if (hungarian) {
        "Összesen ${plainMinutes(total, true)}, átlag ${plainMinutes(average, true)} naponta."
    } else {
        "Total ${plainMinutes(total, false)}, average ${plainMinutes(average, false)} per day."
    }
    return listOf(if (name.isEmpty()) header else "$header: $name", days, sums).joinToString("\n")
}

/**
 * Minutes exactly as [com.childsafety.engine.ui.formatMinutes] says them (the `duration_m`,
 * `duration_h` and `duration_hm` strings), without a Context: "45 perc", "2 óra", "2 ó 15 p" /
 * "45 min", "2 h", "2 h 15 min".
 */
private fun plainMinutes(minutes: Int, hungarian: Boolean): String {
    val h = minutes / 60
    val m = minutes % 60
    return when {
        h == 0 -> if (hungarian) "$m perc" else "$m min"
        m == 0 -> if (hungarian) "$h óra" else "$h h"
        else -> if (hungarian) "$h ó $m p" else "$h h $m min"
    }
}
