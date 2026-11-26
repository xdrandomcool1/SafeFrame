package com.childsafety.engine.ui.parent

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.childsafety.engine.R
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.SafetySignal
import com.childsafety.engine.family.Severity
import com.childsafety.engine.ui.components.SectionHeader
import com.childsafety.engine.ui.components.SurfaceCard
import com.childsafety.engine.ui.formatSignalTime
import com.childsafety.engine.ui.signalLabel
import com.childsafety.engine.ui.theme.Sf
import java.util.Calendar

/**
 * 2.10.0: today's signals, from local midnight on, newest first (the stored list is newest first).
 * Pure Kotlin apart from [Calendar], so the count is the same everywhere it is shown.
 */
internal fun signalsSinceMidnight(state: FamilyState, now: Long): List<SafetySignal> {
    val midnight = Calendar.getInstance().apply {
        timeInMillis = now
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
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

/**
 * 2.10.0: "Ma 3 jelzés érkezett: 1 magas kockázatú, 2 figyelmet érdemlő." – the severities that
 * actually occur, in order of weight. A severity with no signal is left out, not shown as zero.
 */
@Composable
private fun severityCounts(today: List<SafetySignal>): String {
    val parts = ArrayList<String>(3)
    val high = today.count { it.severity == Severity.HIGH }
    val medium = today.count { it.severity == Severity.MEDIUM }
    val low = today.count { it.severity == Severity.LOW }
    if (high > 0) parts += stringResource(R.string.today10_digest_high, high)
    if (medium > 0) parts += stringResource(R.string.today10_digest_medium, medium)
    if (low > 0) parts += stringResource(R.string.today10_digest_low, low)
    // Plural, so English does not say "1 signals" (the repo's other counts do the same).
    return pluralStringResource(R.plurals.today10_digest_counts, today.size, today.size, parts.joinToString(", "))
}

/**
 * 2.10.0: "what happened today" in at most three lines – the signals by severity, the most recent
 * one, and how often the protection covered something. Every line comes from data that exists:
 * a number the heartbeat does not carry is left out instead of being shown as a fake zero, and the
 * card renders nothing at all when there is genuinely nothing to tell.
 *
 * "Time protected" has no source in [FamilyState] – the heartbeat carries no such counter – so that
 * line does not exist rather than being invented; the cover count is the honest stand-in.
 *
 * Static only (no animation), so the screen protection's change detector stays asleep.
 */
@Composable
fun DailyDigestCard(state: FamilyState, now: Long = System.currentTimeMillis()) {
    val today = signalsSinceMidnight(state, now)
    val covers = coversToday(state, now)
    // Nothing happened and nothing was covered: the sentence under the title already says so.
    if (today.isEmpty() && (covers == null || covers == 0)) return

    val counts = if (today.isEmpty()) null else severityCounts(today)
    val latest = today.maxByOrNull { it.atMillis }?.let { signal ->
        stringResource(R.string.today10_digest_latest, signalLabel(signal.category), formatSignalTime(signal.atMillis))
    }
    val covered = when {
        covers == null -> null
        covers > 0 -> pluralStringResource(R.plurals.today10_digest_covered, covers, covers)
        else -> stringResource(R.string.parent28_health_row_zero)
    }
    // One spoken sentence from the same numbers, like parent28_week_a11y in WeeklyReportCard.
    val spoken = listOfNotNull(counts, latest, covered).joinToString(" ")
    val description = stringResource(R.string.today10_digest_a11y, spoken)

    SectionHeader(stringResource(R.string.today10_digest_header))
    SurfaceCard(padding = PaddingValues(20.dp)) {
        Column(
            modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description },
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // No maxLines anywhere: at 1.3x font scale every line wraps instead of clipping.
            if (counts != null) {
                Text(counts, style = MaterialTheme.typography.titleMedium, color = Sf.colors.ink)
            }
            if (latest != null) {
                Text(latest, style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary)
            }
            if (covered != null) {
                Text(covered, style = MaterialTheme.typography.bodySmall, color = Sf.colors.muted)
            }
        }
    }
    Spacer(Modifier.height(Sf.groupGap))
}
