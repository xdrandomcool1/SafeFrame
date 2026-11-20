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
import com.childsafety.engine.ui.components.GlassCard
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
            GlassCard(padding = PaddingValues(20.dp)) {
                IconTile(SfIcons.Pin, tint = SfPalette.Lilac, size = 44.dp, iconSize = 22.dp)
                Spacer(Modifier.height(14.dp))
                Text(stringResource(R.string.location_empty_title), style = MaterialTheme.typography.headlineSmall, color = Color.White)
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.location_empty_body), style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp), color = Sf.text75)
            }
        } else {
            val stale = now - loc.atMillis > 15 * 60_000L
            ChildMap(loc, name)
            Spacer(Modifier.height(Sf.groupGap + 8.dp))
            GlassCard(padding = PaddingValues(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconTile(SfIcons.Pin, tint = SfPalette.Mint, size = 44.dp, iconSize = 22.dp)
                    Spacer(Modifier.width(14.dp))
                    androidx.compose.foundation.layout.Column {
                        Text(name, style = MaterialTheme.typography.titleMedium, color = Color.White)
                        Text(motionLabel(loc.motion), style = MaterialTheme.typography.bodyMedium, color = Sf.text75)
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        loc.kmh?.toString() ?: "–",
                        style = MaterialTheme.typography.displayMedium.copy(fontSize = 52.sp, fontWeight = FontWeight.SemiBold),
                        color = Color.White
                    )
                    Text("km/h", style = MaterialTheme.typography.titleMedium, color = Sf.text75, modifier = Modifier.padding(bottom = 10.dp))
                }
            }
            Spacer(Modifier.height(Sf.groupGap + 8.dp))
            InsetGroup {
                GroupRow(
                    stringResource(R.string.location_updated),
                    icon = SfIcons.Clock, iconTint = if (stale) SfPalette.Sunset else SfPalette.Lilac,
                    subtitle = if (stale) stringResource(R.string.location_stale) else null,
                    value = DateUtils.getRelativeTimeSpanString(loc.atMillis, now, DateUtils.MINUTE_IN_MILLIS).toString()
                )
                RowDivider()
                GroupRow(stringResource(R.string.location_accuracy), icon = SfIcons.Pin, iconTint = SfPalette.Lilac, value = "±${Math.round(loc.accuracy)} m")
                RowDivider()
                GroupRow(
                    stringResource(R.string.location_coordinates), icon = SfIcons.Send, iconTint = SfPalette.Mint,
                    value = String.format(Locale.US, "%.5f, %.5f", loc.latitude, loc.longitude)
                )
            }
            PrimaryButton(stringResource(R.string.location_open_maps), onClick = {
                val uri = Uri.parse(String.format(Locale.US, "geo:%.6f,%.6f?q=%.6f,%.6f(%s)", loc.latitude, loc.longitude, loc.latitude, loc.longitude, Uri.encode(name)))
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
            })
        }
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.location_footer), style = MaterialTheme.typography.bodySmall, color = Sf.colors.secondary, modifier = Modifier.padding(horizontal = 4.dp))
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
