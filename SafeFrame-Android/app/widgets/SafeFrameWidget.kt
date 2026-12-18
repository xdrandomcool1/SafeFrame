package com.childsafety.engine.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.LinearProgressIndicator
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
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
import com.childsafety.engine.MainActivity
import com.childsafety.engine.R
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.RequestStatus
import com.childsafety.engine.family.UsageRepository
import com.childsafety.engine.sync.FamilyActions
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.sync.ParentUsage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Home-screen widget (Figma Android 13:3): 2×2 time left, 4×1 strip, 4×2 with the pending
 * request and the parent's quick actions. Updated locally after each sync and each minute of
 * use; nothing is fetched for it.
 */
class SafeFrameWidget : GlanceAppWidget() {

    override val sizeMode = SizeMode.Responsive(setOf(SMALL, STRIP, MEDIUM))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val data = withContext(Dispatchers.IO) { load(context.applicationContext) }
        provideContent { GlanceTheme { Content(context, data) } }
    }

    private data class Data(
        val state: FamilyState,
        val used: Int,
        val left: Int?,
        val limit: Int,
        val paired: Boolean,
        val now: Long
    )

    private fun load(app: Context): Data {
        FamilyStore.init(app)
        FamilySync.init(app)
        val s = FamilyStore.state.value
        val now = System.currentTimeMillis()
        val used = if (s.role == DeviceRole.PARENT) ParentUsage.load(app)
        else UsageRepository(app).let { if (it.hasAccess()) it.today(now).totalMinutes else 0 }
        return Data(s, used, LimitPolicy.minutesLeft(s, used, now), LimitPolicy.limitToday(s, now), FamilySync.isPaired, now)
    }

    @Composable
    private fun Content(context: Context, d: Data) {
        val size = LocalSize.current
        val name = d.state.childName.ifBlank { context.getString(R.string.child_default_name) }
        val isParent = d.state.role == DeviceRole.PARENT
        Column(
            GlanceModifier.fillMaxSize().background(Midnight).cornerRadius(20.dp).padding(16.dp)
                .clickable(actionStartActivity<MainActivity>()),
            verticalAlignment = Alignment.Vertical.CenterVertically
        ) {
            if (!d.state.onboarded || (isParent && !d.paired)) {
                Text(context.getString(R.string.app_name), style = TextStyle(color = White, fontSize = 16.sp, fontWeight = FontWeight.Medium))
                Text(context.getString(R.string.tile_unpaired), style = TextStyle(color = Secondary, fontSize = 13.sp))
                return@Column
            }
            val big = fmt(context, d.left ?: d.used)
            val caption = when {
                d.state.pauseUntil > d.now -> context.getString(R.string.tile_pause)
                d.left == null -> context.getString(R.string.widget_used_today)
                d.left == 0 -> context.getString(R.string.guard_time_up)
                else -> context.getString(R.string.widget_left_today)
            }
            if (size.height < MEDIUM.height && size.width >= STRIP.width) {
                // 4×1 strip: name · time left · bar
                Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Vertical.CenterVertically) {
                    Column(GlanceModifier.defaultWeight()) {
                        Text(if (isParent) name else caption, style = TextStyle(color = Secondary, fontSize = 13.sp))
                        Text(big, style = TextStyle(color = White, fontSize = 22.sp, fontWeight = FontWeight.Medium))
                    }
                    if (isParent) QuickButton(context.getString(R.string.tile_plus15), FamilyActions.Quick.PLUS_15)
                }
                Bar(d)
                return@Column
            }
            Text(if (isParent) name else context.getString(R.string.app_name), style = TextStyle(color = Secondary, fontSize = 13.sp))
            Text(big, style = TextStyle(color = White, fontSize = 30.sp, fontWeight = FontWeight.Medium))
            Text(caption, style = TextStyle(color = Mint, fontSize = 13.sp))
            Spacer(GlanceModifier.height(8.dp))
            Bar(d)
            if (size.width >= MEDIUM.width && size.height >= MEDIUM.height) {
                val pending = d.state.requests.firstOrNull { it.isOpen(d.now) }
                Spacer(GlanceModifier.height(10.dp))
                if (isParent) {
                    pending?.let {
                        val line = if (it.isProtectionPause) context.getString(R.string.widget_pause_request_parent, name)
                        else context.getString(R.string.notif_request_title, name) + " · +" + it.minutes
                        Text(line, style = TextStyle(color = White, fontSize = 13.sp))
                        Spacer(GlanceModifier.height(6.dp))
                    }
                    Row {
                        QuickButton(context.getString(R.string.tile_plus15), FamilyActions.Quick.PLUS_15)
                        Spacer(GlanceModifier.width(8.dp))
                        if (d.state.pauseUntil > d.now) QuickButton(context.getString(R.string.widget_pause_end), FamilyActions.Quick.PAUSE_END)
                        else QuickButton(context.getString(R.string.tile_pause), FamilyActions.Quick.PAUSE_NOW)
                    }
                } else if (pending != null) {
                    val line = if (pending.isProtectionPause) context.getString(R.string.widget_pause_request_pending)
                    else context.getString(R.string.widget_request_pending, pending.minutes)
                    Text(line, style = TextStyle(color = White, fontSize = 13.sp))
                }
            }
        }
    }

    @Composable
    private fun Bar(d: Data) {
        if (d.left == null || d.limit <= 0) return
        LinearProgressIndicator(
            progress = (d.used.toFloat() / d.limit).coerceIn(0f, 1f),
            modifier = GlanceModifier.fillMaxWidth().height(6.dp),
            color = if (d.left == 0) Sunset else Mint,
            backgroundColor = Track
        )
    }

    @Composable
    private fun QuickButton(text: String, action: FamilyActions.Quick) {
        Box(
            GlanceModifier.background(Glass).cornerRadius(12.dp).padding(horizontal = 12.dp, vertical = 8.dp)
                .clickable(actionRunCallback<QuickActionCallback>(actionParametersOf(QuickActionCallback.KEY to action.name)))
        ) {
            Text(text, style = TextStyle(color = White, fontSize = 13.sp, fontWeight = FontWeight.Medium))
        }
    }

    private fun fmt(context: Context, minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        return when {
            h == 0 -> context.getString(R.string.duration_m, m)
            m == 0 -> context.getString(R.string.duration_h, h)
            else -> context.getString(R.string.duration_hm, h, m)
        }
    }

    companion object {
        private val SMALL = DpSize(110.dp, 110.dp)
        private val STRIP = DpSize(250.dp, 50.dp)
        private val MEDIUM = DpSize(250.dp, 110.dp)

        private fun c(day: Long, night: Long) = ColorProvider(Color(day), Color(night))
        // Same tokens as app/screens/theme/ForestColorAndFontTheme.kt, light by day and dark by night.
        // 2.16: the site's palette (paper by day, forest by night); the names are kept for the callers.
private val Midnight = c(0xFFF8F6EE, 0xFF0E1310)
        private val Glass = c(0xFFEFE8DA, 0xFF222C25)
        private val Track = c(0xFFE3DACA, 0xFF2B372F)
        private val White = c(0xFF2E3A2F, 0xFFF1EDE3)
        private val Secondary = c(0xFF4A574A, 0xFFBDBAB0)
        private val Mint = c(0xFF3F5034, 0xFFA3B58F)
        private val Sunset = c(0xFF8A5A12, 0xFFE2B56A)

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private var pending: Job? = null

        /**
         * 3.7.3: Redraws every active widget immediately (no 800 ms debounce) and pushes to the
         * watch. Called after sync rounds that changed state and after interactive widget actions
         * so approved time requests, bonus minutes, and alerts show up without lag.
         */
        suspend fun updateAllNow(context: Context) {
            val app = context.applicationContext
            pending?.cancel()
            FamilyStore.init(app)
            val s = FamilyStore.state.value
            val isParent = s.onboarded && s.role == DeviceRole.PARENT
            com.childsafety.engine.ui.LauncherIcon.syncWidgets(app, isParent)
            runCatching { SafeFrameWidget().updateAll(app) }
            if (isParent) {
                runCatching { ParentAlertsWidget().updateAll(app) }
            } else {
                runCatching { ChildSosWidget().updateAll(app) }
                runCatching { ChildTimeRequestWidget().updateAll(app) }
            }
            com.childsafety.engine.wear.WatchBridge.push(app)
        }

        /** Coalesces bursts (e.g. rapid UI pauses) into one redraw of all widgets and the watch. */
        fun requestUpdate(context: Context) {
            val app = context.applicationContext
            pending?.cancel()
            pending = scope.launch {
                delay(400)
                updateAllNow(app)
            }
        }
    }
}

/** "+15" / "Szünet" on the parent's widget: the same encrypted quick_action as the tiles. */
class QuickActionCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext
        FamilyStore.init(app)
        FamilySync.init(app)
        if (FamilyStore.state.value.role != DeviceRole.PARENT || !FamilySync.isPaired) return
        val action = FamilyActions.Quick.entries.firstOrNull { it.name == parameters[KEY] } ?: return
        FamilyActions.quick(action)
        SafeFrameWidget.updateAllNow(app)
    }

    companion object {
        val KEY = ActionParameters.Key<String>("action")
    }
}

class SafeFrameWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = SafeFrameWidget()
}
