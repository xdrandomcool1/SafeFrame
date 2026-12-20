package com.childsafety.engine.ui.parent

import com.childsafety.engine.ui.theme.SfPalette
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.childsafety.engine.R
import com.childsafety.engine.family.ChildLocation
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import java.io.File

/**
 * The child's position on an in-app map (OpenStreetMap through osmdroid, no API key). Only the
 * parent's phone loads map tiles; tiles are cached in the app's own cache folder.
 *
 * 4.0.0: [focus] is the SOS focus position – when set, the map centers and draws it instead of
 * [loc], so opening the map from an SOS never silently swaps to a newer fix. The map recenters
 * only when the shown point actually changes, so a user pan is not undone by every heartbeat.
 */
@Composable
fun ChildMap(
    loc: ChildLocation,
    name: String,
    modifier: Modifier = Modifier,
    focus: ChildLocation? = null,
    height: Dp = 300.dp
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val map = remember {
        Configuration.getInstance().apply {
            userAgentValue = context.packageName
            osmdroidBasePath = File(context.cacheDir, "osmdroid")
            osmdroidTileCache = File(context.cacheDir, "osmdroid/tiles")
        }
        MapView(context).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            zoomController.setVisibility(org.osmdroid.views.CustomZoomButtonsController.Visibility.NEVER)
            controller.setZoom(16.0)
            // Dragging the map pans it instead of scrolling the page around it.
            setOnTouchListener { v, _ -> v.parent?.requestDisallowInterceptTouchEvent(true); false }
        }
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_RESUME -> map.onResume()
                Lifecycle.Event.ON_PAUSE -> map.onPause()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        map.onResume()
        onDispose {
            lifecycle.removeObserver(observer)
            map.onPause()
            map.onDetach()
        }
    }
    // The last point the controller was centered on; null until the first update.
    var lastCenter by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    AndroidView(
        factory = { map },
        update = { view ->
            val shown = focus ?: loc
            val point = GeoPoint(shown.latitude, shown.longitude)
            view.overlays.clear()
            view.overlays.add(Polygon(view).apply {
                points = Polygon.pointsAsCircle(point, shown.accuracy.coerceAtLeast(10.0))
                fillPaint.color = AndroidColor.argb(56, 143, 176, 255)
                outlinePaint.color = AndroidColor.argb(140, 143, 176, 255)
                outlinePaint.strokeWidth = 2f
            })
            view.overlays.add(Marker(view).apply {
                position = point
                title = name
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                ContextCompat.getDrawable(context, R.drawable.sf_map_pin)?.let { icon = it }
            })
            val center = shown.latitude to shown.longitude
            if (lastCenter != center) {
                view.controller.setCenter(point)
                lastCenter = center
            }
            view.invalidate()
        },
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(28.dp))
            .border(1.dp, SfPalette.Ink.copy(alpha = 0.16f), RoundedCornerShape(28.dp))
    )
}
