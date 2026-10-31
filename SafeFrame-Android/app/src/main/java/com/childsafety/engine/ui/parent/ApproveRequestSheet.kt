package com.childsafety.engine.ui.parent

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.childsafety.engine.R
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.TimeRequest
import com.childsafety.engine.ui.child.MinuteStepper
import com.childsafety.engine.ui.child.reasonLabel
import com.childsafety.engine.ui.components.PrimaryButton
import com.childsafety.engine.ui.components.SecondaryButton
import com.childsafety.engine.ui.formatSignalTime
import com.childsafety.engine.ui.minutesPlural
import com.childsafety.engine.ui.theme.Sf

/** Parent answers a request: approve as asked, approve a different amount, or decline. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ApproveRequestSheet(request: TimeRequest, childName: String, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var granted by rememberSaveable(request.id) { mutableIntStateOf(request.minutes) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = Sf.colors.surface, shape = Sf.sheetShape) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(stringResource(R.string.approve_title, childName), style = MaterialTheme.typography.headlineSmall, color = Sf.colors.ink)
            val reason = request.reason?.let { reasonLabel(it) }
            Text(
                listOfNotNull(formatSignalTime(request.requestedAt), reason, stringResource(R.string.approve_asked, minutesPlural(request.minutes)))
                    .joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = Sf.colors.secondary
            )
            MinuteStepper(granted, prefix = "+") { granted = it }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (listOf(request.minutes, 10, 15, 30).distinct().sorted()).forEach { m ->
                    FilterChip(
                        selected = granted == m,
                        onClick = { granted = m },
                        label = { Text(minutesPlural(m)) },
                        shape = Sf.buttonShape,
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Sf.colors.accent,
                            selectedLabelColor = Sf.colors.onAccent,
                            labelColor = Sf.colors.ink
                        )
                    )
                }
            }
            PrimaryButton(stringResource(R.string.approve_cta, minutesPlural(granted)), {
                FamilyStore.answerRequest(request.id, approve = true, grantedMinutes = granted)
                onDismiss()
            })
            SecondaryButton(stringResource(R.string.request_deny), {
                FamilyStore.answerRequest(request.id, approve = false)
                onDismiss()
            }, color = Sf.colors.secondary)
        }
    }
}
