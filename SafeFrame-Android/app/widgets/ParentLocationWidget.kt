package com.childsafety.engine.widget

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.childsafety.engine.R
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.sync.SyncNotifications
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 3.7.6, parent phone: "Hol van?" on the home screen. 2×2: the child's name, the saved place it is
 * in ("Iskola", "Otthon") or "Úton" / "Máshol", since when, the battery and how fresh the position
 * is; a position older than 30 minutes is dimmed and says its age. 4×2: the same over a small
 * OpenStreetMap snapshot ([ParentLocationMap]; no map without cached tiles). A tap opens the
 * "Hol van?" tab for that child. Which child: the widget's own choice
 * ([ParentWidgetConfigActivity]), else the first child in household order.
 *
 * Static drawing only: nothing animates, nothing loops.
 */
class ParentLocationWidget : GlanceAppWidget() {

    override val sizeMode = SizeMode.Responsive(setOf(SMALL, WIDE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val app = context.applicationContext
        val appWidgetId = runCatching { GlanceAppWidgetManager(app).getAppWidgetId(id) }.getOrDefault(WidgetChildChoiceStore.INVALID_ID)
        withContext(Dispatchers.IO) {
            FamilyStore.init(app)
            FamilySync.init(app)
            if (FamilyStore.state.value.role == DeviceRole.PARENT) {
                runCatching { ParentWidgetRefresh.updateStays(app) }
                runCatching { ParentLocationMap.preload(app) }
            }
        }
        provideContent {
            val storeRev by FamilyStore.revision.collectAsState()
            val paired by FamilySync.paired.collectAsState()
            val familyIds by FamilySync.familyIds.collectAsState()
            val tick by WidgetRefreshBus.tick.collectAsState()
            val data = remember(storeRev, paired, familyIds, tick) { load(app, appWidgetId) }
            GlanceTheme { Content(context, data) }
        }
    }

    private data class Data(
        val parentReady: Boolean,
        val familyId: String?,
        val name: String,
        val model: LocationWidgetModel,
        val map: Bitmap?,
        val now: Long
    )

    private fun load(app: Context, appWidgetId: Int): Data {
        val now = System.currentTimeMillis()
        val s = FamilyStore.state.value
        val ready = s.onboarded && s.role == DeviceRole.PARENT && FamilySync.isPaired
        val child = ParentWidgetChildren.pick(
            ParentWidgetChildren.target(app, appWidgetId, allowAll = false, default = WidgetChildDefault.FIRST)
        )
        val model = LocationWidgetLogic.build(child.state, ParentWidgetPrefs.stay(app, child.familyId), now)
        return Data(
            parentReady = ready,
            familyId = child.familyId,
            name = child.state.childName.ifBlank { app.getString(R.string.child_default_name) },
            model = model,
            map = ParentLocationMap.bitmap(child.familyId, child.state.location),
            now = now
        )
    }

    @Composable
    private fun Content(context: Context, d: Data) {
        val open = actionStartActivity(ParentWidgetLinks.intent(context, SyncNotifications.DEST_LOCATION, d.familyId))
        if (!d.parentReady) {
            Column(
                GlanceModifier.fillMaxSize().background(Surface).cornerRadius(22.dp).padding(14.dp).clickable(open),
                verticalAlignment = Alignment.Vertical.CenterVertically
            ) {
                Text(context.getString(R.string.pwidget_location_label), style = TextStyle(color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold), maxLines = 2)
                Spacer(GlanceModifier.height(4.dp))
                Text(context.getString(R.string.widget_parent_only), style = TextStyle(color = Muted, fontSize = 12.sp))
            }
            return
        }
        val wide = LocalSize.current.width >= WIDE.width
        val map = d.map
        if (wide && map != null) {
            Box(GlanceModifier.fillMaxSize().cornerRadius(22.dp).background(Surface).clickable(open)) {
                Image(
                    provider = ImageProvider(map),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = GlanceModifier.fillMaxSize()
                )
                if (d.model.stale) Box(GlanceModifier.fillMaxSize().background(StaleVeil)) {}
                Column(GlanceModifier.fillMaxSize().padding(10.dp)) {
                    Row(GlanceModifier.fillMaxWidth()) {
                        Spacer(GlanceModifier.defaultWeight())
                        BatteryChip(context, d.model, onMap = true)
                    }
                    Spacer(GlanceModifier.defaultWeight())
                    Column(GlanceModifier.background(Panel).cornerRadius(16.dp).padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Text(d.name, style = TextStyle(color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Medium), maxLines = 1)
                        PlaceLines(context, d, big = 18)
                    }
                }
            }
            return
        }
        Column(GlanceModifier.fillMaxSize().background(Surface).cornerRadius(22.dp).padding(14.dp).clickable(open)) {
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Vertical.CenterVertically) {
                Text(
                    d.name,
                    style = TextStyle(color = Muted, fontSize = 13.sp, fontWeight = FontWeight.Medium),
                    modifier = GlanceModifier.defaultWeight(),
                    maxLines = 1
                )
                BatteryChip(context, d.model, onMap = false)
            }
            Spacer(GlanceModifier.height(6.dp))
            PlaceLines(context, d, big = if (wide) 22 else 20)
        }
    }

    @Composable
    private fun PlaceLines(context: Context, d: Data, big: Int) {
        val m = d.model
        val title = when (m.status) {
            LocationStatus.NONE -> context.getString(R.string.pwidget_no_location)
            LocationStatus.AT_PLACE -> m.placeName ?: context.getString(R.string.pwidget_elsewhere)
            LocationStatus.ON_THE_WAY -> context.getString(R.string.pwidget_on_the_way)
            LocationStatus.ELSEWHERE -> context.getString(R.string.pwidget_elsewhere)
        }
        val titleColor = if (m.stale || m.status == LocationStatus.NONE) Muted else Ink
        Text(
            title,
            style = TextStyle(color = titleColor, fontSize = (if (m.status == LocationStatus.NONE) 15 else big).sp, fontWeight = FontWeight.Bold),
            maxLines = 2
        )
        if (m.status == LocationStatus.NONE) {
            Spacer(GlanceModifier.height(2.dp))
            Text(context.getString(R.string.pwidget_no_location_sub), style = TextStyle(color = Muted, fontSize = 11.sp), maxLines = 2)
            return
        }
        val since = m.since
        if (since != null && !m.stale) {
            Text(ParentWidgetText.since(context, since, d.now), style = TextStyle(color = Mint, fontSize = 12.sp, fontWeight = FontWeight.Medium), maxLines = 1)
        }
        val age = m.age ?: return
        Spacer(GlanceModifier.height(2.dp))
        val fresh = when {
            m.stale -> context.getString(R.string.pwidget_stale, ParentWidgetText.age(context, age))
            age == RelativeAge.JustNow -> context.getString(R.string.pwidget_updated_now)
            else -> context.getString(R.string.pwidget_updated, ParentWidgetText.age(context, age))
        }
        Text(
            fresh,
            style = TextStyle(color = if (m.stale) Sunset else Muted, fontSize = 11.sp, fontWeight = if (m.stale) FontWeight.Medium else FontWeight.Normal),
            maxLines = 1
        )
    }

    @Composable
    private fun BatteryChip(context: Context, m: LocationWidgetModel, onMap: Boolean) {
        val pct = m.batteryPct ?: return
        val text = if (m.charging == true) context.getString(R.string.pwidget_battery_charging, pct)
        else context.getString(R.string.pwidget_battery, pct)
        Box(
            GlanceModifier.background(if (onMap) Panel else Chip).cornerRadius(10.dp).padding(horizontal = 8.dp, vertical = 3.dp)
        ) {
            Text(
                text,
                style = TextStyle(color = if (m.batteryLow) Sunset else Ink, fontSize = 11.sp, fontWeight = FontWeight.Bold),
                maxLines = 1
            )
        }
    }

    companion object {
        private val SMALL = DpSize(110.dp, 110.dp)
        private val WIDE = DpSize(250.dp, 110.dp)

        private fun c(day: Long, night: Long) = ColorProvider(Color(day), Color(night))
        // The tokens of the other widgets (ForestColorAndFontTheme): paper by day, forest by night.
        private val Surface = c(0xFFF8F6EE, 0xFF0E1310)
        private val Chip = c(0xFFEFE8DA, 0xFF222C25)
        private val Panel = c(0xEEF8F6EE, 0xE60E1310)
        private val StaleVeil = c(0x66F8F6EE, 0x660E1310)
        private val Ink = c(0xFF2E3A2F, 0xFFF1EDE3)
        private val Muted = c(0xFF4A574A, 0xFFBDBAB0)
        private val Mint = c(0xFF3F5034, 0xFFA3B58F)
        private val Sunset = c(0xFF8A5A12, 0xFFE2B56A)
    }
}

class ParentLocationWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ParentLocationWidget()

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        ParentWidgetPrefs.choices(context).remove(appWidgetIds)
    }
}
