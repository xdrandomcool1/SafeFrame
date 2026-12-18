package com.childsafety.engine.ui.parent

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.childsafety.engine.R
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.SafetySignal
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.ui.components.EmptyState
import com.childsafety.engine.ui.components.GlassChip
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.Page
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.components.SurfaceCard
import com.childsafety.engine.ui.signalLabel
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfPalette

/**
 * 2.7.0: every signal of the last 30 days (older ones are forgotten), newest first, filtered by
 * topic. Still only topic, time and severity. "Előzmények törlése" empties this phone's list.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SignalsScreen(
    state: FamilyState,
    seenBefore: Long,
    onBack: () -> Unit,
    openSignalAt: Long? = null,
    onConsumedOpenSignal: () -> Unit = {}
) {
    var filter by rememberSaveable { mutableStateOf<SignalCategory?>(null) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    var deepLinkedSignal by remember { mutableStateOf<SafetySignal?>(null) }
    LaunchedEffect(openSignalAt, state.signals) {
        if (openSignalAt != null) {
            deepLinkedSignal = state.signals.firstOrNull { it.atMillis == openSignalAt }
            onConsumedOpenSignal()
        }
    }
    deepLinkedSignal?.let { signal ->
        SignalGuideDialog(signal) { deepLinkedSignal = null }
    }
    val present = SignalCategory.entries.filter { c -> state.signals.any { it.category == c } }

    Page(
        title = stringResource(R.string.signals_title),
        subtitle = stringResource(R.string.signals_history_sub),
        backLabel = stringResource(R.string.tab_today),
        onBack = onBack
    ) {
        if (present.size > 1) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                GlassChip(stringResource(R.string.signals_filter_all), selected = filter == null, onClick = { filter = null })
                present.forEach { c ->
                    GlassChip(signalLabel(c), selected = filter == c, onClick = { filter = if (filter == c) null else c })
                }
            }
            Spacer(Modifier.height(Sf.groupGap))
        }

        val shown = state.signals.filter { filter == null || it.category == filter }
        SurfaceCard(paper = true, padding = androidx.compose.foundation.layout.PaddingValues(vertical = 4.dp)) {
            if (shown.isEmpty()) {
                EmptyState(
                    icon = Icons.Outlined.NotificationsNone,
                    title = stringResource(R.string.signals_empty_title),
                    body = stringResource(R.string.signals_empty_body)
                )
            } else {
                shown.forEachIndexed { i, s ->
                    if (i > 0) RowDivider()
                    SignalRow(s, isNew = s.atMillis > seenBefore)
                }
            }
        }
        Spacer(Modifier.height(Sf.groupGap))

        if (state.signals.isNotEmpty()) {
            InsetGroup(footer = stringResource(R.string.signals_clear_footer)) {
                GroupRow(
                    title = stringResource(R.string.signals_clear),
                    icon = Icons.Outlined.DeleteOutline,
                    iconTint = Sf.colors.serious,
                    titleColor = Sf.colors.serious,
                    onClick = { confirmClear = true }
                )
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = SfPalette.Sheet,
            title = { Text(stringResource(R.string.signals_clear_title)) },
            text = { Text(stringResource(R.string.signals_clear_body)) },
            confirmButton = {
                TextButton(onClick = {
                    FamilyStore.update { it.copy(signals = emptyList()) }
                    confirmClear = false
                }) { Text(stringResource(R.string.action_delete), color = Sf.colors.serious) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.action_cancel), color = Sf.colors.secondary) }
            }
        )
    }
}
