package com.childsafety.engine.ui.parent

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.PersonRemove
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.R
import com.childsafety.engine.core.sync.Household
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.sync.ParentHousehold
import com.childsafety.engine.ui.components.GlassChip
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.components.SurfaceCard
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfIcons
import com.childsafety.engine.ui.theme.SfPalette
import kotlinx.coroutines.launch

/**
 * 2.18.0, several children (docs/PAIRING_PROTOCOL.md §3): whose data the parent tabs show. One
 * chip per child; the selected one is the sand pill. Hidden with one child, so a single-child
 * phone looks exactly as before. No motion beyond the chip's own colour change.
 */
@Composable
fun ChildSwitcher(state: FamilyState, modifier: Modifier = Modifier) {
    if (state.role != DeviceRole.PARENT) return
    val ids by FamilySync.familyIds.collectAsStateWithLifecycle()
    if (ids.size < 2) return
    val revision by FamilyStore.revision.collectAsStateWithLifecycle()
    val children = remember(ids, revision) { ParentHousehold.children() }
    val fallback = stringResource(R.string.child_default_name)
    val label = stringResource(R.string.kids18_switcher)
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).semantics { contentDescription = label },
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        children.forEachIndexed { i, c ->
            GlassChip(
                text = c.name.ifBlank { "$fallback ${i + 1}" },
                selected = c.selected,
                onClick = { if (!c.selected) ParentHousehold.select(c.familyId) }
            )
        }
    }
}

/**
 * 2.18.0: a family paired before 2.18.0 that holds two children. They share limits, settings and
 * the family key (each could read the other's position); the fix is on the second child's phone.
 */
@Composable
fun SharedFamilyCard(state: FamilyState) {
    if (state.role != DeviceRole.PARENT || state.familyChildren < 2) return
    SurfaceCard(padding = androidx.compose.foundation.layout.PaddingValues(18.dp)) {
        Row {
            androidx.compose.material3.Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = Sf.colors.attention)
            Spacer(Modifier.width(10.dp))
            Text(stringResource(R.string.kids18_shared_title, state.familyChildren), style = MaterialTheme.typography.titleMedium, color = Sf.colors.ink)
        }
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.kids18_shared_body), style = MaterialTheme.typography.bodyMedium, color = Sf.colors.secondary)
    }
}

/**
 * Settings, parent phone: add a child (the usual QR + PIN + emoji pairing, into a family of its
 * own) and remove the selected one.
 */
@Composable
fun ChildrenSection(state: FamilyState, onAddChild: () -> Unit) {
    if (state.role != DeviceRole.PARENT) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val ids by FamilySync.familyIds.collectAsStateWithLifecycle()
    var confirmRemove by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val full = ids.size >= Household.MAX_CHILDREN
    val name = state.childName.ifBlank { stringResource(R.string.child_default_name) }

    InsetGroup(header = stringResource(R.string.kids18_header), footer = stringResource(R.string.kids18_footer)) {
        GroupRow(
            title = stringResource(if (ids.isEmpty()) R.string.pairing_row else R.string.kids18_add),
            subtitle = when {
                ids.isEmpty() -> stringResource(R.string.pairing_row_off)
                full -> stringResource(R.string.kids18_full, Household.MAX_CHILDREN)
                else -> androidx.compose.ui.res.pluralStringResource(R.plurals.kids18_count, ids.size, ids.size)
            },
            icon = if (ids.isEmpty()) SfIcons.Phone else Icons.Outlined.Add,
            showChevron = !full,
            onClick = if (full) null else onAddChild
        )
        if (ids.isNotEmpty()) {
            RowDivider()
            GroupRow(
                title = stringResource(R.string.kids18_remove, name),
                subtitle = if (failed) stringResource(R.string.kids18_remove_failed) else null,
                icon = Icons.Outlined.PersonRemove,
                iconTint = Sf.colors.serious,
                titleColor = Sf.colors.serious,
                onClick = if (busy) null else ({ confirmRemove = true }),
                trailing = { if (busy) com.childsafety.engine.ui.components.SettlingDots(Modifier.padding(start = 8.dp)) }
            )
        }
    }

    if (confirmRemove) {
        val familyId = FamilySync.family?.familyId
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            containerColor = SfPalette.Sheet,
            title = { Text(stringResource(R.string.kids18_remove_title, name)) },
            text = { Text(stringResource(R.string.kids18_remove_body, name)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    if (familyId == null) return@TextButton
                    busy = true; failed = false
                    scope.launch {
                        failed = runCatching { ParentHousehold.removeChild(context, familyId) }.isFailure
                        busy = false
                    }
                }) { Text(stringResource(R.string.kids18_remove_confirm), color = Sf.colors.serious) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = false }) { Text(stringResource(R.string.action_cancel), color = Sf.colors.secondary) }
            }
        )
    }
}
