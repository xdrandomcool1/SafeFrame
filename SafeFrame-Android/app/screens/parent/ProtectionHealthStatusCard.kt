package com.childsafety.engine.ui.parent

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.R
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.metrics.EngineMetricsSnapshot
import com.childsafety.engine.metrics.PerformanceMonitor
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.PlateMark
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.components.SectionHeader
import com.childsafety.engine.ui.components.StatusDot
import com.childsafety.engine.ui.components.SurfaceCard
import com.childsafety.engine.ui.theme.Sf

/**
 * 2.8.0 (idea 111): does the protection actually work? The card shows what the child's phone
 * really reports (the 2.7.0 heartbeat, [com.childsafety.engine.family.ChildStatus]) and says
 * "nincs adat" for every field the heartbeat does not carry yet – no guessed numbers.
 *
 * On the parent phone `PerformanceMonitor` describes the parent's own phone, so it is not used
 * there. In the parent view on the child's phone (role CHILD) it does describe the child's phone,
 * so the card shows those local numbers, labelled as local.
 */
@Composable
fun ProtectionHealthCard(state: FamilyState, now: Long = System.currentTimeMillis()) {
    val local = state.role == DeviceRole.CHILD
    val metrics by PerformanceMonitor.metrics.collectAsStateWithLifecycle()
    val noData = stringResource(R.string.parent28_no_data)
    val status = healthStatus(state, local && metrics.isRunning)
    val known = if (local) localKnownCount(metrics) else remoteKnownCount(state)

    SectionHeader(stringResource(R.string.parent28_health_header))
    SurfaceCard(padding = PaddingValues(vertical = 8.dp)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(status.color)
                Spacer(Modifier.width(10.dp))
                Text(
                    stringResource(status.label),
                    style = MaterialTheme.typography.headlineSmall.copy(fontSize = 24.sp, lineHeight = 30.sp),
                    color = Sf.colors.ink
                )
            }
            healthSentence(state, local, metrics)?.let { sentence ->
                Spacer(Modifier.height(8.dp))
                Text(sentence, style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary)
            }
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(
                    if (local && known > 0) R.string.parent28_health_local_footer
                    else R.string.parent28_health_missing_footer
                ),
                style = MaterialTheme.typography.bodySmall,
                color = Sf.colors.muted
            )
        }

        // Every number the parent asked for, in one place; anything the heartbeat does not carry
        // says "nincs adat" instead of a guess (ideas 111, 112, 115).
        if (local) {
            HealthLine(stringResource(R.string.parent28_health_model), metrics.activeModel.ifBlank { noData })
            RowDivider(inset = false)
            HealthLine(
                stringResource(R.string.parent28_health_tiles),
                if (metrics.tilesAllowed > 0) "${metrics.tilesUsed} / ${metrics.tilesAllowed}" else noData
            )
            RowDivider(inset = false)
            HealthLine(stringResource(R.string.parent28_health_temp), tempText(metrics.batteryTempC, noData))
            RowDivider(inset = false)
            HealthLine(
                stringResource(R.string.parent28_health_p90),
                if (metrics.latencyP90Ms >= 0) "${metrics.latencyP90Ms} ms" else noData
            )
            RowDivider(inset = false)
            HealthLine(stringResource(R.string.parent28_health_last_frame), noData)
            RowDivider(inset = false)
            HealthLine(
                stringResource(R.string.parent28_health_heat),
                stringResource(if (metrics.tilesAllowed == 1) R.string.parent28_health_heat_on else R.string.parent28_health_heat_off)
            )
        } else {
            val child = state.child
            HealthLine(
                stringResource(R.string.parent28_health_last_signal),
                if (child.lastSeenAt > 0) DateUtils.getRelativeTimeSpanString(
                    child.lastSeenAt, now, DateUtils.MINUTE_IN_MILLIS
                ).toString() else noData
            )
            RowDivider(inset = false)
            // The heartbeat carries none of these yet; each one says so rather than inventing a value.
            HealthLine(stringResource(R.string.parent28_health_last_frame), noData)
            RowDivider(inset = false)
            HealthLine(stringResource(R.string.parent28_health_model), noData)
            RowDivider(inset = false)
            HealthLine(stringResource(R.string.parent28_health_tiles), noData)
            RowDivider(inset = false)
            HealthLine(stringResource(R.string.parent28_health_temp), noData)
            RowDivider(inset = false)
            HealthLine(stringResource(R.string.parent28_health_p90), noData)
            RowDivider(inset = false)
            HealthLine(stringResource(R.string.parent28_health_heat), noData)
            RowDivider(inset = false)
            HealthLine(
                stringResource(R.string.parent28_health_battery),
                child.batteryPct?.let {
                    if (child.charging == true) stringResource(R.string.parent28_health_battery_charging, it) else "$it%"
                } ?: noData
            )
            RowDivider(inset = false)
            HealthLine(
                stringResource(R.string.parent28_health_covered),
                child.coveredToday?.let { stringResource(R.string.parent28_health_covered_value, it) } ?: noData
            )
            RowDivider(inset = false)
            HealthLine(stringResource(R.string.parent28_health_app), child.versionName ?: noData)
        }
    }
    Spacer(Modifier.height(Sf.groupGap))
}

/**
 * 2.8.0 (idea 111): the same health at a glance, one row on "Ma": the status word, the battery and
 * how often the protection covered something today. Nothing invented when the heartbeat is empty.
 */
@Composable
fun ProtectionHealthRow(state: FamilyState) {
    if (state.role != DeviceRole.PARENT) return
    val status = healthStatus(state, localRunning = false)
    val child = state.child
    // Locals, not the nullable properties: ChildStatus lives in another module, so no smart cast.
    val battery = child.batteryPct
    val covered = child.coveredToday
    // Only what the heartbeat actually has, joined: status, battery, covers today.
    val parts = ArrayList<String>(3)
    parts += stringResource(status.label)
    if (battery != null) parts += stringResource(R.string.chip_battery, battery)
    if (covered != null) {
        parts += if (covered > 0) androidx.compose.ui.res.pluralStringResource(R.plurals.covered_today, covered, covered)
        else stringResource(R.string.parent28_health_row_zero)
    }
    val subtitle = parts.joinToString(" · ")
    InsetGroup {
        GroupRow(
            title = stringResource(R.string.parent28_health_row_title),
            subtitle = subtitle,
            leading = { PlateMark() },
            trailing = { StatusDot(status.color, Modifier.padding(start = 8.dp)) }
        )
    }
}

/**
 * 2.8.0 (idea 112): "why did it not mask" in the app. The counts behind the reasons live behind
 * the relay's `GET /debug/detections/summary`, which the parent phone does not call (no new
 * networking, and the heartbeat carries no such breakdown yet). The section therefore takes the
 * counts as a nullable parameter: [counts] == null shows "nincs adat" for every reason and says
 * why, never invented numbers.
 *
 * [coveredToday] is the one count that does exist (the heartbeat's `coveredToday`), so it is shown
 * as what it is – how many times the protection covered something today – not as a reason.
 * Wire the reasons up once a source exists (a heartbeat field, or a sync round reading the summary).
 */
@Composable
fun WhyNotMaskedSection(counts: MaskReasonCounts? = null, coveredToday: Int? = null) {
    val noData = stringResource(R.string.parent28_no_data)
    InsetGroup(
        header = stringResource(R.string.parent28_why_header),
        footer = if (counts == null) stringResource(R.string.parent28_why_footer) else null
    ) {
        if (coveredToday != null) {
            HealthLine(
                stringResource(R.string.parent28_health_covered),
                stringResource(R.string.parent28_health_covered_value, coveredToday)
            )
            RowDivider(inset = false)
        }
        val rows = listOf(
            R.string.parent28_why_masked to counts?.masked,
            R.string.parent28_why_below to counts?.below,
            R.string.parent28_why_skin to counts?.skin,
            R.string.parent28_why_size to counts?.size,
            R.string.parent28_why_shape to counts?.shape,
            R.string.parent28_why_wait to counts?.wait
        )
        rows.forEachIndexed { i, (label, value) ->
            if (i > 0) RowDivider(inset = false)
            HealthLine(stringResource(label), value?.toString() ?: noData)
        }
    }
}

/** The counts behind "why did it not mask"; each is null when the source does not report it. */
data class MaskReasonCounts(
    val masked: Int? = null,
    val below: Int? = null,
    val skin: Int? = null,
    val size: Int? = null,
    val shape: Int? = null,
    val wait: Int? = null
)

private data class HealthStatus(val label: Int, val color: Color)

@Composable
private fun healthStatus(state: FamilyState, localRunning: Boolean): HealthStatus {
    if (state.role == DeviceRole.CHILD) {
        return when {
            localRunning -> HealthStatus(R.string.parent28_health_running_local, Sf.colors.ok)
            state.protection.enabled -> HealthStatus(R.string.parent28_health_running_local_off, Sf.colors.attention)
            else -> HealthStatus(R.string.parent28_health_running_local_off, Sf.colors.muted)
        }
    }
    return when {
        !state.protection.enabled -> HealthStatus(R.string.parent28_health_running_off, Sf.colors.muted)
        state.childProtectionRunning == true -> HealthStatus(R.string.parent28_health_running_on, Sf.colors.ok)
        state.childProtectionRunning == false -> HealthStatus(R.string.parent28_health_running_off, Sf.colors.attention)
        else -> HealthStatus(R.string.parent28_health_running_unknown, Sf.colors.muted)
    }
}

/**
 * 2.8.0 (idea 115): a plain sentence from what the heartbeat has (battery, charging). A heat line
 * appears only when a heat number exists – today the heartbeat has none, so none is shown.
 */
@Composable
private fun healthSentence(state: FamilyState, local: Boolean, metrics: EngineMetricsSnapshot): String? {
    if (local) {
        if (!metrics.isRunning || metrics.batteryTempC <= 0f) return null
        return if (metrics.tilesAllowed == 1 && metrics.latencyP90Ms >= 0) {
            stringResource(R.string.parent28_health_guard_sentence, metrics.batteryTempC.toInt(), metrics.latencyP90Ms)
        } else null
    }
    val battery = state.child.batteryPct ?: return null
    return if (state.child.charging == true) stringResource(R.string.parent28_health_heat_sentence_charging, battery)
    else stringResource(R.string.parent28_health_heat_sentence, battery)
}

private fun localKnownCount(metrics: EngineMetricsSnapshot): Int = listOf(
    metrics.activeModel.isNotBlank(), metrics.tilesAllowed > 0,
    metrics.batteryTempC > 0f, metrics.latencyP90Ms >= 0
).count { it }

private fun remoteKnownCount(state: FamilyState): Int = listOf(
    state.child.batteryPct != null, state.child.coveredToday != null, state.child.versionName != null
).count { it }

private fun tempText(celsius: Float, noData: String): String =
    if (celsius > 0f) "%.1f °C".format(celsius) else noData

/** Label on the left (mono), value on the right; both wrap, so 1.3x text never clips. */
@Composable
private fun HealthLine(label: String, value: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Sf.rowPadding, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            label,
            style = Sf.label.copy(fontSize = 12.sp, lineHeight = 17.sp),
            color = Sf.colors.secondary,
            modifier = Modifier.weight(1f)
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyLarge,
            color = Sf.colors.ink,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f)
        )
    }
}
