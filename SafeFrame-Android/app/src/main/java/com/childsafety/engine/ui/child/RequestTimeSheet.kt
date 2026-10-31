package com.childsafety.engine.ui.child

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.R
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.RequestReason
import com.childsafety.engine.family.TimeRequest
import com.childsafety.engine.ui.components.PrimaryButton
import com.childsafety.engine.ui.minutesPlural
import com.childsafety.engine.ui.theme.Sf

private val QUICK_MINUTES = listOf(10, 15, 30, 45, 60)

/**
 * "Mennyi időt kérsz?" — the child picks any amount (5–120 min, 5-min steps) with the
 * stepper, the slider or a quick chip, and optionally one reason from a fixed list.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RequestTimeSheet(onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var minutes by rememberSaveable { mutableIntStateOf(15) }
    var reason by rememberSaveable { mutableStateOf<RequestReason?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Sf.colors.surface,
        shape = Sf.sheetShape
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            Text(stringResource(R.string.child_ask_title), style = MaterialTheme.typography.headlineSmall, color = Sf.colors.ink)
            MinuteStepper(minutes) { minutes = it }
            Slider(
                value = minutes.toFloat(),
                onValueChange = { minutes = (Math.round(it / TimeRequest.STEP_MINUTES) * TimeRequest.STEP_MINUTES).coerceIn(TimeRequest.MIN_MINUTES, TimeRequest.MAX_MINUTES) },
                valueRange = TimeRequest.MIN_MINUTES.toFloat()..TimeRequest.MAX_MINUTES.toFloat(),
                steps = (TimeRequest.MAX_MINUTES - TimeRequest.MIN_MINUTES) / TimeRequest.STEP_MINUTES - 1,
                colors = SliderDefaults.colors(
                    thumbColor = Sf.colors.accent,
                    activeTrackColor = Sf.colors.accent,
                    inactiveTrackColor = Sf.colors.separator,
                    activeTickColor = Sf.colors.accent,
                    inactiveTickColor = Sf.colors.separator
                )
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QUICK_MINUTES.forEach { m ->
                    FilterChip(
                        selected = minutes == m,
                        onClick = { minutes = m },
                        label = { Text(minutesPlural(m)) },
                        shape = Sf.buttonShape,
                        colors = chipColors()
                    )
                }
            }
            Text(stringResource(R.string.ask_reason_title), style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                RequestReason.entries.forEach { r ->
                    FilterChip(
                        selected = reason == r,
                        onClick = { reason = if (reason == r) null else r },
                        label = { Text(reasonLabel(r)) },
                        shape = Sf.buttonShape,
                        colors = chipColors()
                    )
                }
            }
            PrimaryButton(
                text = stringResource(R.string.ask_send, minutesPlural(minutes)),
                onClick = {
                    FamilyStore.requestMoreTime(minutes, reason)
                    onDismiss()
                }
            )
            Text(
                stringResource(R.string.child_ask_body),
                style = MaterialTheme.typography.bodySmall,
                color = Sf.colors.secondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/** − [ 25 perc ] + in 5-minute steps; shared by the child sheet and the parent's approval sheet. */
@Composable
fun MinuteStepper(minutes: Int, prefix: String = "", onChange: (Int) -> Unit) {
    val less = stringResource(R.string.a11y_less_minutes)
    val more = stringResource(R.string.a11y_more_minutes)
    val spoken = minutesPlural(minutes)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        StepIcon(Icons.Outlined.Remove, less, minutes > TimeRequest.MIN_MINUTES) {
            onChange((minutes - TimeRequest.STEP_MINUTES).coerceAtLeast(TimeRequest.MIN_MINUTES))
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.semantics(mergeDescendants = true) {
                contentDescription = spoken
                liveRegion = LiveRegionMode.Polite
            }
        ) {
            Text("$prefix$minutes", fontSize = 72.sp, lineHeight = 76.sp, style = MaterialTheme.typography.displaySmall, color = Sf.colors.ink)
            Text(stringResource(R.string.unit_minutes), style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary)
        }
        StepIcon(Icons.Outlined.Add, more, minutes < TimeRequest.MAX_MINUTES) {
            onChange((minutes + TimeRequest.STEP_MINUTES).coerceAtMost(TimeRequest.MAX_MINUTES))
        }
    }
}

@Composable
private fun StepIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    FilledTonalIconButton(
        onClick = onClick,
        enabled = enabled,
        colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = Sf.colors.accentSoft, contentColor = Sf.colors.accent),
        modifier = Modifier
            .size(60.dp)
            .semantics { contentDescription = label }
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(28.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun chipColors() = FilterChipDefaults.filterChipColors(
    selectedContainerColor = Sf.colors.accent,
    selectedLabelColor = Sf.colors.onAccent,
    selectedLeadingIconColor = Sf.colors.onAccent,
    labelColor = Sf.colors.ink
)

@Composable
fun reasonLabel(reason: RequestReason): String = stringResource(
    when (reason) {
        RequestReason.HOMEWORK -> R.string.reason_homework
        RequestReason.FINISH_GAME -> R.string.reason_finish_game
        RequestReason.TALKING -> R.string.reason_talking
        RequestReason.MUSIC_SPORT -> R.string.reason_music_sport
    }
)
