package com.childsafety.engine.ui.parent

import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.R
import com.childsafety.engine.family.ChildLocation
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.Place
import com.childsafety.engine.sync.FamilyActions
import com.childsafety.engine.ui.components.SurfaceCard
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.IconTile
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.Page
import com.childsafety.engine.ui.components.PrimaryButton
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfIcons
import com.childsafety.engine.ui.theme.SfPalette
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * "Hol van?": the child's last shared position and speed (counterpart of the iOS LocationView).
 * The map is OpenStreetMap inside the app (ChildMap); "Megnyitás térképen" hands the point to the
 * phone's own maps app.
 */
@Composable
fun LocationScreen(state: FamilyState, onAddChild: () -> Unit = {}, onChildSelected: () -> Unit = {}) {
    val context = LocalContext.current
    val name = state.childName.ifBlank { stringResource(R.string.child_default_name) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = System.currentTimeMillis() } }

    Page(
        title = stringResource(R.string.tab_location),
        trailing = if (state.role == com.childsafety.engine.family.DeviceRole.PARENT) ({
            ParentChildAvatarCorner(state, onAddChild = onAddChild, onSelected = onChildSelected)
        }) else null
    ) {
        val loc = state.location
        if (loc == null) {
            SurfaceCard(padding = PaddingValues(20.dp)) {
                IconTile(SfIcons.Pin, size = 40.dp, iconSize = 20.dp)
                Spacer(Modifier.height(14.dp))
                Text(stringResource(R.string.location_empty_title), style = MaterialTheme.typography.headlineSmall, color = Sf.colors.ink)
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.location_empty_body), style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp), color = Sf.text75)
            }
        } else {
            val stale = now - loc.atMillis > 15 * 60_000L
            ChildMap(loc, name)
            Spacer(Modifier.height(Sf.groupGap + 8.dp))
            SurfaceCard(padding = PaddingValues(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconTile(SfIcons.Pin, size = 40.dp, iconSize = 20.dp)
                    Spacer(Modifier.width(14.dp))
                    androidx.compose.foundation.layout.Column {
                        Text(name, style = MaterialTheme.typography.titleMedium, color = Sf.colors.ink)
                        Text(motionLabel(loc.motion), style = MaterialTheme.typography.bodyMedium, color = Sf.text75)
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        loc.kmh?.toString() ?: "–",
                        style = MaterialTheme.typography.displayMedium.copy(fontSize = 48.sp, lineHeight = 52.sp, fontWeight = FontWeight.Medium),
                        color = Sf.colors.ink
                    )
                    Text("km/h", style = MaterialTheme.typography.titleMedium, color = Sf.text75, modifier = Modifier.padding(bottom = 10.dp))
                }
            }
            Spacer(Modifier.height(Sf.groupGap + 8.dp))
            InsetGroup {
                GroupRow(
                    stringResource(R.string.location_updated),
                    icon = SfIcons.Clock, iconTint = if (stale) Sf.colors.attention else null,
                    subtitle = if (stale) stringResource(R.string.location_stale) else null,
                    value = DateUtils.getRelativeTimeSpanString(loc.atMillis, now, DateUtils.MINUTE_IN_MILLIS).toString()
                )
                RowDivider()
                GroupRow(stringResource(R.string.location_accuracy), icon = SfIcons.Pin, value = "±${Math.round(loc.accuracy)} m")
                RowDivider()
                GroupRow(
                    stringResource(R.string.location_coordinates), icon = SfIcons.Send,
                    value = String.format(Locale.US, "%.5f, %.5f", loc.latitude, loc.longitude)
                )
            }
            PrimaryButton(stringResource(R.string.location_open_maps), onClick = {
                val uri = Uri.parse(String.format(Locale.US, "geo:%.6f,%.6f?q=%.6f,%.6f(%s)", loc.latitude, loc.longitude, loc.latitude, loc.longitude, Uri.encode(name)))
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
            })
        }
        Spacer(Modifier.height(Sf.groupGap))
        Places(state)
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.location_footer), style = MaterialTheme.typography.bodySmall, color = Sf.colors.secondary, modifier = Modifier.padding(horizontal = 4.dp))
    }
}

/**
 * Saved places for the arrive / leave notices (2.10.1). A place is kept in this phone's own
 * FamilyStore: it is never sent to the child's phone or to the relay, and the child's phone does
 * not know that places exist. Saving uses the position the screen already shows, no new fix.
 */
@Composable
private fun Places(state: FamilyState) {
    val loc = state.location
    var adding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<Place?>(null) }

    InsetGroup(header = stringResource(R.string.places101_header), footer = stringResource(R.string.places101_footer)) {
        var rows = 0
        state.places.forEach { p ->
            if (rows++ > 0) RowDivider()
            val here = p.id in state.insidePlaces
            GroupRow(
                title = p.name,
                icon = SfIcons.Pin,
                iconTint = if (here) Sf.colors.ok else null,
                value = stringResource(if (here) R.string.places101_inside else R.string.places101_outside),
                onClick = { removing = p }
            )
        }
        if (loc == null) {
            // Nothing to save yet: the map has no position, so say so instead of offering rows.
            if (state.places.isEmpty()) GroupRow(title = stringResource(R.string.places101_need_location))
        } else {
            val home = stringResource(R.string.places101_home)
            val school = stringResource(R.string.places101_school)
            listOf(home, school).filter { n -> state.places.none { it.name == n } }.forEach { n ->
                if (rows++ > 0) RowDivider()
                GroupRow(
                    title = stringResource(R.string.places101_save_here, n),
                    icon = SfIcons.Plus,
                    showChevron = true,
                    onClick = { FamilyActions.addPlace(n, loc.latitude, loc.longitude) }
                )
            }
            if (state.places.size < FamilyActions.MAX_PLACES) {
                if (rows > 0) RowDivider()
                GroupRow(
                    title = stringResource(R.string.places101_save_custom),
                    icon = SfIcons.Plus,
                    showChevron = true,
                    onClick = { adding = true }
                )
            }
        }
    }

    if (adding && loc != null) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { adding = false },
            containerColor = SfPalette.Sheet,
            title = { Text(stringResource(R.string.places101_name_title)) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(FamilyActions.MAX_PLACE_NAME_CHARS) },
                    placeholder = { Text(stringResource(R.string.places101_name_placeholder)) },
                    supportingText = {
                        Text(
                            stringResource(R.string.places101_name_counter, name.length, FamilyActions.MAX_PLACE_NAME_CHARS),
                            style = MaterialTheme.typography.labelSmall
                        )
                    },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(
                    enabled = FamilyActions.cleanPlaceName(name).isNotEmpty(),
                    onClick = {
                        FamilyActions.addPlace(name, loc.latitude, loc.longitude)
                        adding = false
                    }
                ) { Text(stringResource(R.string.action_save), color = Sf.colors.accent) }
            },
            dismissButton = {
                TextButton(onClick = { adding = false }) { Text(stringResource(R.string.action_cancel), color = Sf.colors.secondary) }
            }
        )
    }

    removing?.let { p ->
        AlertDialog(
            onDismissRequest = { removing = null },
            containerColor = SfPalette.Sheet,
            title = { Text(p.name) },
            text = { Text(stringResource(R.string.places101_remove_body)) },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    FamilyActions.removePlace(p.id)
                }) { Text(stringResource(R.string.action_delete), color = Sf.colors.serious) }
            },
            dismissButton = {
                TextButton(onClick = { removing = null }) { Text(stringResource(R.string.action_cancel), color = Sf.colors.secondary) }
            }
        )
    }
}

@Composable
private fun motionLabel(m: ChildLocation.Motion): String = stringResource(
    when (m) {
        ChildLocation.Motion.STILL -> R.string.location_motion_still
        ChildLocation.Motion.WALKING -> R.string.location_motion_walking
        ChildLocation.Motion.CYCLING -> R.string.location_motion_cycling
        ChildLocation.Motion.VEHICLE -> R.string.location_motion_vehicle
        ChildLocation.Motion.UNKNOWN -> R.string.location_motion_unknown
    }
)
