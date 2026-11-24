package com.childsafety.engine.ui.parent

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddLocationAlt
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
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
fun LocationScreen(state: FamilyState) {
    val context = LocalContext.current
    val name = state.childName.ifBlank { stringResource(R.string.child_default_name) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = System.currentTimeMillis() } }

    Page(title = stringResource(R.string.tab_location)) {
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

/** Saved places for arrive / leave notices (2.6.0): stored on this phone only. */
@Composable
private fun Places(state: FamilyState) {
    val loc = state.location
    var removing by remember { mutableStateOf<com.childsafety.engine.family.Place?>(null) }
    InsetGroup(header = stringResource(R.string.places_header), footer = stringResource(R.string.places_footer)) {
        state.places.forEachIndexed { i, p ->
            if (i > 0) RowDivider()
            GroupRow(
                title = p.name,
                icon = SfIcons.Pin,
                iconTint = if (p.id in state.insidePlaces) Sf.colors.ok else null,
                value = stringResource(if (p.id in state.insidePlaces) R.string.places_inside else R.string.places_outside),
                onClick = { removing = p }
            )
        }
        if (loc != null) {
            val home = stringResource(R.string.places_home)
            val school = stringResource(R.string.places_school)
            listOf(home, school).filter { n -> state.places.none { it.name == n } }.forEachIndexed { i, n ->
                if (state.places.isNotEmpty() || i > 0) RowDivider()
                GroupRow(
                    title = stringResource(R.string.places_save_here, n),
                    icon = Icons.Outlined.AddLocationAlt,
                    showChevron = true,
                    onClick = { com.childsafety.engine.sync.FamilyActions.addPlace(n, loc.latitude, loc.longitude) }
                )
            }
        } else if (state.places.isEmpty()) {
            GroupRow(title = stringResource(R.string.places_need_location))
        }
    }
    removing?.let { p ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(p.name) },
            text = { Text(stringResource(R.string.places_remove_body)) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    removing = null
                    com.childsafety.engine.sync.FamilyActions.removePlace(p.id)
                }) { Text(stringResource(R.string.places_remove)) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { removing = null }) { Text(stringResource(R.string.sos_cancel)) }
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
