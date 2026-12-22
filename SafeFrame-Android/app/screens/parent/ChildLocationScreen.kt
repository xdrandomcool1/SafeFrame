package com.childsafety.engine.ui.parent

import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.R
import com.childsafety.engine.family.ChildLocation
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.Place
import com.childsafety.engine.sync.FamilyActions
import com.childsafety.engine.sync.SosAlertController
import com.childsafety.engine.sync.SosAlertPlayer
import com.childsafety.engine.ui.components.CapsuleButton
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.IconTile
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.Page
import com.childsafety.engine.ui.components.PrimaryButton
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.components.SurfaceCard
import com.childsafety.engine.ui.formatSignalTime
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfIcons
import com.childsafety.engine.ui.theme.SfPalette
import kotlinx.coroutines.delay
import java.util.Locale

/** 4.0.0: the hero map height on "Térkép" (was a 300 dp card inside a scrolling page). */
private val MapHeroHeight = 380.dp

/**
 * "Térkép", 4.0.0: map-centric and much simpler – a large hero map with an overlay pill (child
 * name, motion, speed), one compact bottom card (freshness with the stale warning, accuracy,
 * current saved-place state), one primary "Útvonal" action, and the saved-places management
 * behind one collapsed row. The huge km/h card, the raw coordinates row and the second external
 * maps button are gone.
 *
 * If an SOS is active, the map stays focused on the position current when the SOS was observed
 * ([SosMapFocus]) and a persistent stop action appears while the 5-second alarm sounds, wired to
 * the existing [SosAlertController.stop] path – the notification and widget stop actions are
 * untouched.
 */
@Composable
fun LocationScreen(state: FamilyState, onAddChild: () -> Unit = {}, onChildSelected: () -> Unit = {}) {
    val context = LocalContext.current
    val name = state.childName.ifBlank { stringResource(R.string.child_default_name) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    // 4.0.8: the 30 s freshness clock only ticks while the screen is RESUMED (GEMINI.md §7:
    // ambient clocks run only while resumed). When the screen is in the background the relative
    // time text is frozen, which is fine – it refreshes on return.
    val resumed by com.childsafety.engine.ui.components.rememberResumed()
    LaunchedEffect(resumed) {
        if (!resumed) return@LaunchedEffect
        while (true) { delay(30_000); now = System.currentTimeMillis() }
    }

    val loc = state.location
    val activeSos = remember(state.signals, now) { LocationFocusLogic.activeSosSignal(state.signals, now) }
    // 4.0.2: capture prefers the SOS signal's own persisted fix; the position current at observation
    // is only the fallback for old signals. A newer fix never replaces the capture.
    LaunchedEffect(activeSos?.atMillis) {
        if (activeSos != null) SosMapFocus.captureIfNew(activeSos.atMillis, activeSos.location ?: loc)
    }
    val sosFocus = SosMapFocus.focus?.takeIf { it.signalAtMillis == activeSos?.atMillis }
    val mapLoc = LocationFocusLogic.mapFocusLocation(loc, activeSos, sosFocus)
    val sosFocused = activeSos != null && (activeSos.location != null || sosFocus?.location != null)

    // The stop action exists only while the 5-second alarm can actually be stopped. Poll for a
    // bounded 10 s window after this screen observes the SOS, never for the whole 30 min focus.
    var sosPlaying by remember { mutableStateOf(SosAlertPlayer.isPlaying) }
    LaunchedEffect(activeSos?.atMillis) {
        if (activeSos == null) {
            sosPlaying = false
        } else {
            val deadline = System.currentTimeMillis() + 10_000L
            while (System.currentTimeMillis() < deadline) {
                sosPlaying = SosAlertPlayer.isPlaying
                delay(250)
            }
            sosPlaying = SosAlertPlayer.isPlaying
        }
    }

    Page(
        title = stringResource(R.string.tab_location),
        trailing = if (state.role == com.childsafety.engine.family.DeviceRole.PARENT) ({
            ParentChildAvatarCorner(state, onAddChild = onAddChild, onSelected = onChildSelected)
        }) else null
    ) {
        if (mapLoc == null) {
            SurfaceCard(padding = PaddingValues(20.dp)) {
                IconTile(SfIcons.Pin, size = 40.dp, iconSize = 20.dp)
                Spacer(Modifier.height(14.dp))
                Text(stringResource(R.string.location_empty_title), style = MaterialTheme.typography.headlineSmall, color = Sf.colors.ink)
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.location_empty_body), style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp), color = Sf.text75)
            }
        } else {
            val stale = LocationFocusLogic.isStale(mapLoc, now)
            // --- The hero map with the overlay pill: name · motion · speed. ---
            Box {
                // mapLoc already is the SOS focus when one exists (signal fix > capture > current).
                ChildMap(mapLoc, name, height = MapHeroHeight)
                MapOverlayPill(name, mapLoc, Modifier.align(Alignment.TopStart).padding(12.dp))
            }
            Spacer(Modifier.height(Sf.groupGap))

            // --- One compact bottom card: freshness, accuracy, current saved-place state. ---
            SurfaceCard(padding = PaddingValues(vertical = 4.dp)) {
                if (sosFocused) {
                    GroupRow(
                        title = stringResource(R.string.sos101_signal),
                        subtitle = activeSos?.let { formatSignalTime(it.atMillis) },
                        icon = SfIcons.Phone,
                        iconTint = Sf.colors.serious
                    )
                    RowDivider()
                }
                GroupRow(
                    title = stringResource(R.string.location_updated),
                    icon = SfIcons.Clock,
                    iconTint = if (stale) Sf.colors.attention else null,
                    subtitle = if (stale) stringResource(R.string.location_stale) else null,
                    value = DateUtils.getRelativeTimeSpanString(mapLoc.atMillis, now, DateUtils.MINUTE_IN_MILLIS).toString()
                )
                RowDivider()
                GroupRow(
                    title = stringResource(R.string.location_accuracy),
                    icon = SfIcons.Pin,
                    value = "±${Math.round(mapLoc.accuracy)} m"
                )
                val placeName = LocationFocusLogic.currentPlaceName(state)
                if (placeName != null || state.places.isNotEmpty()) {
                    RowDivider()
                    GroupRow(
                        title = placeName ?: stringResource(R.string.places101_header),
                        icon = SfIcons.Pin,
                        iconTint = if (placeName != null) Sf.colors.ok else null,
                        value = stringResource(if (placeName != null) R.string.places101_inside else R.string.places101_outside)
                    )
                }
            }
            Spacer(Modifier.height(Sf.groupGap))

            // --- One primary action: directions to the shown position (same geo: intent as before). ---
            PrimaryButton(stringResource(R.string.sos101_action_directions), onClick = {
                val uri = Uri.parse(
                    String.format(
                        Locale.US, "geo:%.6f,%.6f?q=%.6f,%.6f(%s)",
                        mapLoc.latitude, mapLoc.longitude, mapLoc.latitude, mapLoc.longitude, Uri.encode(name)
                    )
                )
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
            })
            Spacer(Modifier.height(Sf.groupGap))
        }

        // --- Persistent SOS stop action while the alarm sounds (existing controller path). ---
        if (sosPlaying) {
            CapsuleButton(
                stringResource(R.string.sos101_action_stop),
                onClick = { SosAlertController.stop(context) },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(Sf.groupGap))
        }

        // --- Saved places behind one collapsed row. Adding always uses the exact point shown. ---
        Places(state, mapLoc, allowAdd = !sosFocused)
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.location_footer),
            style = MaterialTheme.typography.bodySmall,
            color = Sf.colors.secondary,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
    }
}

/** 4.0.0: the pill over the hero map – child name, motion and speed in one line. */
@Composable
private fun MapOverlayPill(name: String, loc: ChildLocation, modifier: Modifier = Modifier) {
    val text = listOfNotNull(name, motionLabel(loc.motion), loc.kmh?.let { "$it km/h" }).joinToString(" · ")
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = Sf.colors.ink,
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(SfPalette.Page.copy(alpha = 0.88f))
            .padding(horizontal = 14.dp, vertical = 8.dp)
    )
}

/**
 * Saved places for the arrive / leave notices (2.10.1). A place is kept in this phone's own
 * FamilyStore: it is never sent to the child's phone or to the relay, and the child's phone does
 * not know that places exist. Saving uses the position the screen already shows, no new fix.
 *
 * 4.0.0: the whole management UI sits behind one collapsed row.
 */
@Composable
private fun Places(state: FamilyState, loc: ChildLocation?, allowAdd: Boolean) {
    var open by rememberSaveable { mutableStateOf(false) }
    var addingAt by remember { mutableStateOf<ChildLocation?>(null) }
    var removing by remember { mutableStateOf<Place?>(null) }

    InsetGroup(footer = if (open) stringResource(R.string.places101_footer) else null) {
        GroupRow(
            title = stringResource(R.string.places101_header),
            icon = SfIcons.Pin,
            value = if (state.places.isEmpty()) null else state.places.size.toString(),
            showChevron = true,
            onClick = { open = !open }
        )
        if (open) {
            RowDivider()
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
            } else if (!allowAdd) {
                // An old SOS fix is for viewing only; never turn it into a new geofence.
                if (rows > 0) RowDivider()
                GroupRow(title = stringResource(R.string.places101_sos_focus), icon = SfIcons.Pin)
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
                        onClick = { addingAt = loc }
                    )
                }
            }
        }
    }

    addingAt?.let { at ->
        var name by remember(at) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { addingAt = null },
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
                        // Save the exact fix captured when the dialog opened, even if a newer fix
                        // arrived while the parent was typing the name.
                        FamilyActions.addPlace(name, at.latitude, at.longitude)
                        addingAt = null
                    }
                ) { Text(stringResource(R.string.action_save), color = Sf.colors.accent) }
            },
            dismissButton = {
                TextButton(onClick = { addingAt = null }) { Text(stringResource(R.string.action_cancel), color = Sf.colors.secondary) }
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
