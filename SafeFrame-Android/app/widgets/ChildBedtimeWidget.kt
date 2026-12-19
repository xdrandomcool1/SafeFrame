package com.childsafety.engine.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.glance.LocalSize
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.childsafety.engine.MainActivity
import com.childsafety.engine.R
import com.childsafety.engine.family.BedtimeCountdown
import com.childsafety.engine.family.BedtimeView
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.TimeLeftTone
import com.childsafety.engine.sync.FamilySync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 3.7.6: rest-time (downtime / bedtime) countdown on the child's phone (2×2 and 4×1):
 * "Pihenőidőig 45 perc", during it "Pihenőidő · reggel 7:00-ig", without one "Ma nincs
 * pihenőidő". Colours: sage, sand under 15 minutes, terracotta under 5 ([BedtimeCountdown],
 * [TimeLeftTone]). Redrawn by one inexact, non-waking alarm at [BedtimeView.nextRefreshAt]: every
 * minute only in the last hour before the rest time, otherwise once when what it shows changes
 * (the countdown start, the end of the rest time, midnight). No loop, never wakes the phone.
 */
class ChildBedtimeWidget : GlanceAppWidget() {

    override val sizeMode = SizeMode.Responsive(setOf(SMALL, STRIP))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val app = context.applicationContext
        withContext(Dispatchers.IO) {
            FamilyStore.init(app)
            FamilySync.init(app)
        }
        scheduleNext(app)
        provideContent {
            val storeRev by FamilyStore.revision.collectAsState()
            val paired by FamilySync.paired.collectAsState()
            val tick by WidgetRefreshBus.tick.collectAsState()
            val data = remember(storeRev, paired, tick) { load() }
            // A changed schedule (or a reused session) moves the one pending alarm.
            LaunchedEffect(data.view.nextRefreshAt, data.active) {
                if (data.active) schedule(app, data.view.nextRefreshAt) else cancel(app)
            }
            GlanceTheme { Content(context, data) }
        }
    }

    private data class Data(val state: FamilyState, val paired: Boolean, val view: BedtimeView) {
        val active: Boolean get() = state.onboarded && paired && state.role == DeviceRole.CHILD
    }

    private fun load(): Data {
        val s = FamilyStore.state.value
        return Data(s, FamilySync.isPaired, BedtimeCountdown.of(s, System.currentTimeMillis()))
    }

    @Composable
    private fun Content(context: Context, d: Data) {
        val size = LocalSize.current
        val strip = size.height < SMALL.height && size.width >= STRIP.width
        val title = context.getString(R.string.cw_bedtime_title)
        Column(
            GlanceModifier.fillMaxSize().background(Surface).cornerRadius(22.dp).padding(14.dp)
                .clickable(actionStartActivity<MainActivity>()),
            verticalAlignment = Alignment.Vertical.CenterVertically
        ) {
            if (!d.active) {
                Text(title, style = TextStyle(color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Medium))
                Spacer(GlanceModifier.height(4.dp))
                val why = if (d.state.onboarded && d.state.role == DeviceRole.PARENT) R.string.widget_child_only else R.string.tile_unpaired
                Text(context.getString(why), style = TextStyle(color = Muted, fontSize = 12.sp))
                return@Column
            }
            val v = d.view
            val tone = toneColor(v.tone)
            if (strip) {
                Text(title, style = TextStyle(color = Muted, fontSize = 12.sp), maxLines = 1)
                Text(sentence(context, v), style = TextStyle(color = if (v.kind == BedtimeView.Kind.SOON) tone else Ink, fontSize = 18.sp, fontWeight = FontWeight.Medium), maxLines = 1)
                return@Column
            }
            Text(title, style = TextStyle(color = Muted, fontSize = 13.sp), maxLines = 1)
            when (v.kind) {
                BedtimeView.Kind.SOON -> {
                    Text(duration(context, v.minutesUntil ?: 0), style = TextStyle(color = tone, fontSize = 28.sp, fontWeight = FontWeight.Medium), maxLines = 1)
                    Text(context.getString(R.string.cw_bedtime_soon_caption, formatClock(v.clockMinute ?: 0)), style = TextStyle(color = Muted, fontSize = 12.sp), maxLines = 2)
                }
                BedtimeView.Kind.LATER -> {
                    Text(formatClock(v.clockMinute ?: 0), style = TextStyle(color = Ink, fontSize = 28.sp, fontWeight = FontWeight.Medium), maxLines = 1)
                    Text(context.getString(R.string.cw_bedtime_later_caption), style = TextStyle(color = Sage, fontSize = 12.sp), maxLines = 2)
                }
                BedtimeView.Kind.ACTIVE -> {
                    Text(context.getString(R.string.cw_bedtime_active_big), style = TextStyle(color = Sage, fontSize = 24.sp, fontWeight = FontWeight.Medium), maxLines = 1)
                    Text(untilLine(context, v), style = TextStyle(color = Muted, fontSize = 12.sp), maxLines = 2)
                }
                BedtimeView.Kind.NONE_TODAY, BedtimeView.Kind.DONE_TODAY -> {
                    Spacer(GlanceModifier.height(4.dp))
                    Text(sentence(context, v), style = TextStyle(color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Medium), maxLines = 2)
                }
            }
        }
    }

    private fun sentence(context: Context, v: BedtimeView): String = when (v.kind) {
        BedtimeView.Kind.SOON -> context.getString(R.string.cw_bedtime_soon, duration(context, v.minutesUntil ?: 0))
        BedtimeView.Kind.LATER -> context.getString(R.string.cw_bedtime_later, formatClock(v.clockMinute ?: 0))
        BedtimeView.Kind.ACTIVE -> context.getString(R.string.cw_bedtime_active, untilLine(context, v))
        BedtimeView.Kind.NONE_TODAY -> context.getString(R.string.cw_bedtime_none)
        BedtimeView.Kind.DONE_TODAY -> context.getString(R.string.cw_bedtime_done)
    }

    /** "reggel 7:00-ig" for a morning end, "19:00-ig" otherwise. */
    private fun untilLine(context: Context, v: BedtimeView): String {
        val end = v.clockMinute ?: 0
        return if (end < 12 * 60) context.getString(R.string.cw_bedtime_until_morning, formatClock(end))
        else context.getString(R.string.cw_bedtime_until, formatClock(end))
    }

    private fun duration(context: Context, minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        return when {
            h == 0 -> context.getString(R.string.duration_m, m)
            m == 0 -> context.getString(R.string.duration_h, h)
            else -> context.getString(R.string.duration_hm, h, m)
        }
    }

    /** "21:30": plain text (the app's formatClock is @Composable). */
    private fun formatClock(minuteOfDay: Int): String = "%d:%02d".format(minuteOfDay / 60, minuteOfDay % 60)

    private fun toneColor(t: TimeLeftTone) = when (t) {
        TimeLeftTone.NORMAL -> Sage
        TimeLeftTone.LOW -> SandTone
        TimeLeftTone.CRITICAL -> Terra
    }

    companion object {
        private val SMALL = DpSize(110.dp, 100.dp)
        private val STRIP = DpSize(220.dp, 50.dp)

        internal const val ACTION_TICK = "com.childsafety.engine.widget.BEDTIME_TICK"
        private const val REQUEST_CODE = 0x5BED
        /** The alarm may come up to this late: inexact, batched with whatever wakes the phone anyway. */
        private const val WINDOW_MS = 20_000L

        private fun c(day: Long, night: Long) = ColorProvider(Color(day), Color(night))
        private val Surface = c(0xFFF8F6EE, 0xFF0E1310)
        private val Ink = c(0xFF2E3A2F, 0xFFF1EDE3)
        private val Muted = c(0xFF4A574A, 0xFFBDBAB0)
        private val Sage = c(0xFF3F5034, 0xFFA3B58F)
        private val SandTone = c(0xFF8A5A12, 0xFFE2B56A)
        private val Terra = c(0xFFA8543A, 0xFFC96F4F)

        private fun pending(app: Context, flags: Int): PendingIntent? = PendingIntent.getBroadcast(
            app,
            REQUEST_CODE,
            Intent(app, ChildBedtimeTickReceiver::class.java).setAction(ACTION_TICK),
            PendingIntent.FLAG_IMMUTABLE or flags
        )

        /** Computes the next redraw from the current state and moves the one alarm there. */
        internal fun scheduleNext(app: Context) {
            val s = FamilyStore.state.value
            if (!s.onboarded || s.role != DeviceRole.CHILD) { cancel(app); return }
            schedule(app, BedtimeCountdown.of(s, System.currentTimeMillis()).nextRefreshAt)
        }

        /** RTC (not RTC_WAKEUP): fires when the phone is awake anyway; FLAG_UPDATE_CURRENT keeps one alarm. */
        internal fun schedule(app: Context, at: Long) {
            runCatching {
                val am = app.getSystemService(AlarmManager::class.java) ?: return
                val pi = pending(app, PendingIntent.FLAG_UPDATE_CURRENT) ?: return
                am.setWindow(AlarmManager.RTC, at, WINDOW_MS, pi)
            }
        }

        internal fun cancel(app: Context) {
            runCatching {
                val am = app.getSystemService(AlarmManager::class.java) ?: return
                val pi = pending(app, PendingIntent.FLAG_NO_CREATE) ?: return
                am.cancel(pi)
                pi.cancel()
            }
        }

        /** One alarm's work: redraw (if a widget is placed), then the next alarm. */
        internal suspend fun onTick(app: Context) {
            withContext(Dispatchers.IO) {
                FamilyStore.init(app)
                FamilySync.init(app)
            }
            val placed = runCatching {
                GlanceAppWidgetManager(app).getGlanceIds(ChildBedtimeWidget::class.java).isNotEmpty()
            }.getOrDefault(false)
            if (!placed) { cancel(app); return }
            WidgetRefreshBus.bump()
            runCatching { ChildBedtimeWidget().updateAll(app) }
            scheduleNext(app)
        }
    }
}

/** The rest-time widget's alarm: at most once a minute, only in the hour before the rest time. */
class ChildBedtimeTickReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ChildBedtimeWidget.ACTION_TICK) return
        val app = context.applicationContext
        val pendingResult = goAsync()
        Thread({
            try {
                kotlinx.coroutines.runBlocking { runCatching { ChildBedtimeWidget.onTick(app) } }
            } finally {
                runCatching { pendingResult.finish() }
            }
        }, "SafeFrame-BedtimeWidgetTick").start()
    }
}

class ChildBedtimeWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ChildBedtimeWidget()

    /** The last rest-time widget was removed: no alarm is left behind. */
    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        ChildBedtimeWidget.cancel(context.applicationContext)
    }
}
