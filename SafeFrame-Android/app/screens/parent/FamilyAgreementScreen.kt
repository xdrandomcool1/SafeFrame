package com.childsafety.engine.ui.parent

import com.childsafety.engine.sync.FamilyActions
import com.childsafety.engine.ui.theme.SfPalette
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.Page
import com.childsafety.engine.ui.components.PrimaryButton
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.theme.Sf

/**
 * "Digitális megállapodás": the parent writes the rules, both confirm. Any edit clears both
 * confirmations so nobody is held to rules they did not see.
 */
@Composable
fun AgreementScreen(state: FamilyState, asParent: Boolean) {
    val agreement = state.agreement
    var editing by rememberSaveable { mutableStateOf<Int?>(null) } // -1 = new rule
    val context = LocalContext.current
    fun dateOf(millis: Long) = DateUtils.formatDateTime(context, millis, DateUtils.FORMAT_SHOW_DATE)

    Page(
        title = stringResource(R.string.tab_agreement),
        subtitle = stringResource(if (asParent) R.string.agreement_subtitle_parent else R.string.agreement_subtitle_child)
    ) {
        InsetGroup(
            header = stringResource(R.string.agreement_rules_header),
            footer = if (asParent) stringResource(R.string.agreement_rules_footer) else null
        ) {
            agreement.rules.forEachIndexed { i, rule ->
                if (i > 0) RowDivider(inset = false)
                GroupRow(
                    title = "${i + 1}. $rule",
                    onClick = if (asParent) ({ editing = i }) else null
                )
            }
            if (asParent && agreement.rules.size < com.childsafety.engine.family.Agreement.MAX_RULES) {
                if (agreement.rules.isNotEmpty()) RowDivider(inset = false)
                GroupRow(
                    title = stringResource(R.string.agreement_add),
                    icon = Icons.Outlined.Add,
                    titleColor = Sf.colors.accent,
                    onClick = { editing = -1 }
                )
            }
        }

        InsetGroup(header = stringResource(R.string.agreement_status_header)) {
            ConfirmRow(stringResource(R.string.agreement_parent), agreement.parentConfirmedAt?.let(::dateOf))
            RowDivider()
            ConfirmRow(stringResource(R.string.agreement_child), agreement.childConfirmedAt?.let(::dateOf))
        }

        val mine = if (asParent) agreement.parentConfirmedAt else agreement.childConfirmedAt
        if (mine == null && agreement.rules.isNotEmpty()) {
            PrimaryButton(
                text = stringResource(if (asParent) R.string.agreement_confirm_parent else R.string.agreement_confirm_child),
                onClick = {
                    val now = System.currentTimeMillis()
                    FamilyActions.edit {
                        it.copy(
                            agreement = if (asParent) it.agreement.copy(parentConfirmedAt = now)
                            else it.agreement.copy(childConfirmedAt = now)
                        )
                    }
                }
            )
            Spacer(Modifier.height(12.dp))
        }
        if (agreement.isConfirmedByBoth) {
            Text(
                stringResource(R.string.agreement_both_done),
                style = MaterialTheme.typography.bodyMedium,
                color = Sf.colors.secondary
            )
        }
    }

    editing?.let { index ->
        RuleEditor(
            initial = agreement.rules.getOrNull(index) ?: "",
            canDelete = index >= 0,
            existing = agreement.rules,
            onSave = { text ->
                FamilyActions.edit {
                    val rules = it.agreement.rules.toMutableList()
                    if (index >= 0) rules[index] = text else rules.add(text)
                    it.copy(agreement = it.agreement.copy(rules = rules, parentConfirmedAt = null, childConfirmedAt = null))
                }
                editing = null
            },
            onDelete = {
                FamilyActions.edit {
                    val rules = it.agreement.rules.toMutableList().apply { removeAt(index) }
                    it.copy(agreement = it.agreement.copy(rules = rules, parentConfirmedAt = null, childConfirmedAt = null))
                }
                editing = null
            },
            onDismiss = { editing = null }
        )
    }
}

@Composable
private fun ConfirmRow(who: String, date: String?) {
    GroupRow(
        title = who,
        subtitle = if (date != null) stringResource(R.string.agreement_confirmed_on, date) else stringResource(R.string.agreement_not_yet),
        icon = if (date != null) Icons.Outlined.CheckCircle else Icons.Outlined.Schedule,
        iconTint = if (date != null) Sf.colors.ok else Sf.colors.secondary
    )
}

@Composable
private fun RuleEditor(
    initial: String,
    canDelete: Boolean,
    existing: List<String>,
    onSave: (String) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit
) {
    var text by rememberSaveable { mutableStateOf(initial) }
    val max = com.childsafety.engine.family.Agreement.MAX_RULE_CHARS
    // 2.7.0: ready-made rules for a new one, minus those already in the agreement.
    val suggestions = androidx.compose.ui.res.stringArrayResource(R.array.agreement_suggestions)
        .filter { s -> existing.none { it.equals(s, ignoreCase = true) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SfPalette.Sheet,
        title = { Text(stringResource(if (canDelete) R.string.agreement_edit else R.string.agreement_add)) },
        text = {
            androidx.compose.foundation.layout.Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(max) },
                    placeholder = { Text(stringResource(R.string.agreement_placeholder)) },
                    supportingText = { Text("${text.length} / $max", style = MaterialTheme.typography.labelSmall) },
                    minLines = 2
                )
                if (!canDelete && suggestions.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.agreement_suggestions_title), style = MaterialTheme.typography.labelMedium, color = Sf.colors.secondary)
                    Spacer(Modifier.height(8.dp))
                    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
                    androidx.compose.foundation.layout.FlowRow(
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)
                    ) {
                        suggestions.take(4).forEach { s ->
                            com.childsafety.engine.ui.components.GlassChip(s, selected = text == s, onClick = { text = s })
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(text.trim()) }, enabled = text.isNotBlank()) {
                Text(stringResource(R.string.action_save), color = Sf.colors.accent)
            }
        },
        dismissButton = {
            if (canDelete) {
                TextButton(onClick = onDelete) { Text(stringResource(R.string.action_delete), color = Sf.colors.serious) }
            } else {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel), color = Sf.colors.secondary) }
            }
        }
    )
}
