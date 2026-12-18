package com.childsafety.engine.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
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
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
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
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import com.childsafety.engine.MainActivity
import com.childsafety.engine.R
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.sync.SosSender
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 3.7.2: Dedicated home-screen SOS widget for the child's phone.
 * Two-tap safety flow (mirrors [com.childsafety.engine.tiles.SosTile] so pocket touches cannot
 * trigger a false emergency): first tap arms for 6 seconds, second tap sends SOS + fresh location
 * immediately to the parent. Unavailable on a parent phone.
 */
class ChildSosWidget : GlanceAppWidget() {

    override val sizeMode = SizeMode.Responsive(setOf(COMPACT, WIDE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val data = withContext(Dispatchers.IO) { load(context.applicationContext) }
        provideContent { GlanceTheme { Content(context, data) } }
    }

    private enum class Phase { IDLE, ARMED, SENT }

    private data class Data(
        val onboarded: Boolean,
        val isChild: Boolean,
        val paired: Boolean,
        val phase: Phase
    )

    private fun load(app: Context): Data {
        FamilyStore.init(app)
        FamilySync.init(app)
        val s = FamilyStore.state.value
        val now = System.currentTimeMillis()
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val armedUntil = prefs.getLong(KEY_ARMED_UNTIL, 0L)
        val sentUntil = prefs.getLong(KEY_SENT_UNTIL, 0L)
        val phase = when {
            now < sentUntil -> Phase.SENT
            now < armedUntil -> Phase.ARMED
            else -> {
                if (armedUntil != 0L || sentUntil != 0L) {
                    prefs.edit().putLong(KEY_ARMED_UNTIL, 0L).putLong(KEY_SENT_UNTIL, 0L).apply()
                }
                Phase.IDLE
            }
        }
        return Data(s.onboarded, s.role == DeviceRole.CHILD, FamilySync.isPaired, phase)
    }

    @Composable
    private fun Content(context: Context, d: Data) {
        val size = LocalSize.current
        val wide = size.width >= WIDE.width

        if (!d.onboarded || !d.paired) {
            Column(
                GlanceModifier.fillMaxSize().background(Surface).cornerRadius(22.dp).padding(14.dp)
                    .clickable(actionStartActivity<MainActivity>()),
                verticalAlignment = Alignment.Vertical.CenterVertically,
                horizontalAlignment = Alignment.Horizontal.CenterHorizontally
            ) {
                Text(context.getString(R.string.sos101_tile), style = TextStyle(color = Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold))
                Spacer(GlanceModifier.height(4.dp))
                Text(context.getString(R.string.tile_unpaired), style = TextStyle(color = Muted, fontSize = 12.sp, textAlign = TextAlign.Center))
            }
            return
        }

        if (!d.isChild) {
            Column(
                GlanceModifier.fillMaxSize().background(Surface).cornerRadius(22.dp).padding(14.dp)
                    .clickable(actionStartActivity<MainActivity>()),
                verticalAlignment = Alignment.Vertical.CenterVertically,
                horizontalAlignment = Alignment.Horizontal.CenterHorizontally
            ) {
                Text(context.getString(R.string.sos101_tile), style = TextStyle(color = Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold))
                Spacer(GlanceModifier.height(4.dp))
                Text(context.getString(R.string.widget_child_only), style = TextStyle(color = Muted, fontSize = 12.sp, textAlign = TextAlign.Center))
            }
            return
        }

        when (d.phase) {
            Phase.ARMED -> {
                Column(
                    GlanceModifier.fillMaxSize().background(UrgentBg).cornerRadius(22.dp).padding(14.dp)
                        .clickable(actionRunCallback<ChildSosTapCallback>()),
                    verticalAlignment = Alignment.Vertical.CenterVertically,
                    horizontalAlignment = Alignment.Horizontal.CenterHorizontally
                ) {
                    Text(
                        context.getString(R.string.widget_sos_confirm_tap),
                        style = TextStyle(color = PureWhite, fontSize = if (wide) 18.sp else 16.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    )
                    Spacer(GlanceModifier.height(4.dp))
                    Text(
                        context.getString(R.string.widget_sos_confirm_sub),
                        style = TextStyle(color = SoftWhite, fontSize = 12.sp, textAlign = TextAlign.Center)
                    )
                    if (wide) {
                        Spacer(GlanceModifier.height(10.dp))
                        Box(
                            GlanceModifier.background(UrgentCancelBg).cornerRadius(12.dp)
                                .padding(horizontal = 14.dp, vertical = 6.dp)
                                .clickable(actionRunCallback<ChildSosCancelCallback>())
                        ) {
                            Text(context.getString(R.string.sos101_cancel), style = TextStyle(color = PureWhite, fontSize = 12.sp, fontWeight = FontWeight.Medium))
                        }
                    }
                }
            }
            Phase.SENT -> {
                Column(
                    GlanceModifier.fillMaxSize().background(SentBg).cornerRadius(22.dp).padding(14.dp)
                        .clickable(actionStartActivity<MainActivity>()),
                    verticalAlignment = Alignment.Vertical.CenterVertically,
                    horizontalAlignment = Alignment.Horizontal.CenterHorizontally
                ) {
                    Text(
                        context.getString(R.string.widget_sos_sent_title),
                        style = TextStyle(color = PureWhite, fontSize = 17.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    )
                    Spacer(GlanceModifier.height(4.dp))
                    Text(
                        context.getString(R.string.sos101_sent_sub),
                        style = TextStyle(color = SoftWhite, fontSize = 12.sp, textAlign = TextAlign.Center)
                    )
                }
            }
            Phase.IDLE -> {
                Column(
                    GlanceModifier.fillMaxSize().background(Surface).cornerRadius(22.dp).padding(14.dp)
                        .clickable(actionRunCallback<ChildSosTapCallback>()),
                    verticalAlignment = Alignment.Vertical.CenterVertically,
                    horizontalAlignment = Alignment.Horizontal.CenterHorizontally
                ) {
                    if (wide) {
                        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Vertical.CenterVertically) {
                            Box(
                                GlanceModifier.background(SosPill).cornerRadius(16.dp)
                                    .padding(horizontal = 20.dp, vertical = 14.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    context.getString(R.string.sos101_tile),
                                    style = TextStyle(color = PureWhite, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                                )
                            }
                            Spacer(GlanceModifier.width(12.dp))
                            Column(GlanceModifier.defaultWeight()) {
                                Text(
                                    context.getString(R.string.sos101_title),
                                    style = TextStyle(color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                                )
                                Spacer(GlanceModifier.height(2.dp))
                                Text(
                                    context.getString(R.string.widget_sos_idle_sub),
                                    style = TextStyle(color = Muted, fontSize = 12.sp)
                                )
                            }
                        }
                    } else {
                        Box(
                            GlanceModifier.fillMaxWidth().background(SosPill).cornerRadius(16.dp)
                                .padding(vertical = 14.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                context.getString(R.string.sos101_tile),
                                style = TextStyle(color = PureWhite, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                            )
                        }
                        Spacer(GlanceModifier.height(6.dp))
                        Text(
                            context.getString(R.string.widget_sos_idle_sub),
                            style = TextStyle(color = Muted, fontSize = 11.sp, textAlign = TextAlign.Center)
                        )
                    }
                }
            }
        }
    }

    companion object {
        private val COMPACT = DpSize(110.dp, 100.dp)
        private val WIDE = DpSize(220.dp, 100.dp)

        internal const val PREFS = "sf_sos_widget_state"
        internal const val KEY_ARMED_UNTIL = "armed_until"
        internal const val KEY_SENT_UNTIL = "sent_until"
        internal const val ARM_WINDOW_MS = 6_000L
        internal const val SENT_WINDOW_MS = 3_000L
        internal const val ACTION_RESET = "com.childsafety.engine.SOS_WIDGET_RESET"

        private fun c(day: Long, night: Long) = ColorProvider(Color(day), Color(night))
        private val Surface = c(0xFFF8F6EE, 0xFF0E1310)
        private val Ink = c(0xFF2E3A2F, 0xFFF1EDE3)
        private val Muted = c(0xFF4A574A, 0xFFBDBAB0)
        private val SosPill = c(0xFFC94A35, 0xFFC94A35)
        private val UrgentBg = c(0xFFB93826, 0xFFB93826)
        private val UrgentCancelBg = c(0xFF7D2418, 0xFF7D2418)
        private val SentBg = c(0xFF2E5339, 0xFF2E5339)
        private val PureWhite = c(0xFFFFFFFF, 0xFFFFFFFF)
        private val SoftWhite = c(0xFFEBE7DF, 0xFFEBE7DF)

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private var resetJob: Job? = null

        internal fun scheduleReset(app: Context, delayMs: Long) {
            resetJob?.cancel()
            resetJob = scope.launch {
                delay(delayMs + 100L)
                runCatching { ChildSosWidget().updateAll(app) }
            }
            // Backup alarm so OEM process freezing cannot leave the widget stuck in armed/sent.
            runCatching {
                val am = app.getSystemService(AlarmManager::class.java) ?: return
                val pi = PendingIntent.getBroadcast(
                    app,
                    0x5059,
                    Intent(app, ChildSosResetReceiver::class.java).setAction(ACTION_RESET),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + delayMs + 250L, pi)
            }
        }
    }
}

/** Two-tap SOS trigger on the child's home-screen widget (arm → confirm send). */
class ChildSosTapCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext
        FamilyStore.init(app)
        FamilySync.init(app)
        if (FamilyStore.state.value.role != DeviceRole.CHILD || !FamilySync.isPaired) {
            ChildSosWidget().updateAll(app)
            return
        }
        val prefs = app.getSharedPreferences(ChildSosWidget.PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val armedUntil = prefs.getLong(ChildSosWidget.KEY_ARMED_UNTIL, 0L)
        if (now < armedUntil) {
            val sentUntil = now + ChildSosWidget.SENT_WINDOW_MS
            prefs.edit()
                .putLong(ChildSosWidget.KEY_ARMED_UNTIL, 0L)
                .putLong(ChildSosWidget.KEY_SENT_UNTIL, sentUntil)
                .apply()
            ChildSosWidget().updateAll(app)
            ChildSosWidget.scheduleReset(app, ChildSosWidget.SENT_WINDOW_MS)
            withContext(Dispatchers.IO) {
                runCatching { SosSender.send(app) }
            }
            // Stay inside Glance's goAsync window for the remaining 3 s so the widget reliably
            // returns to the normal SOS button right away even if the launcher sleeps afterwards.
            val remaining = sentUntil - System.currentTimeMillis()
            if (remaining > 0L) delay(remaining)
            prefs.edit().putLong(ChildSosWidget.KEY_SENT_UNTIL, 0L).apply()
            ChildSosWidget().updateAll(app)
        } else {
            prefs.edit()
                .putLong(ChildSosWidget.KEY_ARMED_UNTIL, now + ChildSosWidget.ARM_WINDOW_MS)
                .putLong(ChildSosWidget.KEY_SENT_UNTIL, 0L)
                .apply()
            ChildSosWidget().updateAll(app)
            ChildSosWidget.scheduleReset(app, ChildSosWidget.ARM_WINDOW_MS)
        }
    }
}

/** Backup receiver that resets an expired armed/sent SOS widget back to idle. */
class ChildSosResetReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ChildSosWidget.ACTION_RESET) return
        val app = context.applicationContext
        val pendingResult = goAsync()
        Thread({
            try {
                kotlinx.coroutines.runBlocking { ChildSosWidget().updateAll(app) }
            } finally {
                runCatching { pendingResult.finish() }
            }
        }, "SafeFrame-SosWidgetReset").start()
    }
}

/** Cancels an armed SOS widget state before the second tap. */
class ChildSosCancelCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext
        app.getSharedPreferences(ChildSosWidget.PREFS, Context.MODE_PRIVATE).edit()
            .putLong(ChildSosWidget.KEY_ARMED_UNTIL, 0L)
            .apply()
        ChildSosWidget().updateAll(app)
    }
}

class ChildSosWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ChildSosWidget()
}
