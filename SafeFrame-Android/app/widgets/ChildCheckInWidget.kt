package com.childsafety.engine.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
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
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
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
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import com.childsafety.engine.MainActivity
import com.childsafety.engine.R
import com.childsafety.engine.family.Caps
import com.childsafety.engine.family.CheckIn
import com.childsafety.engine.family.CheckInKind
import com.childsafety.engine.family.CheckIns
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.sync.FamilyActions
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.sync.SyncNotifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 3.7.6: "Megérkeztem" / "Elindultam" on the child's home screen (2×1 / 4×1). One tap sends a
 * `checkin` (kind and time, no position) and shows "Elküldve · 14:32" for a minute, the same minute
 * in which [CheckIns.canSend] refuses another one. The state is the stored check-in itself, so it
 * survives a process death; the redraw at its end is a coroutine plus a backup alarm, as on the SOS
 * widget. A parent app that did not announce the `checkin` feature would drop the message, so the
 * widget says so instead of offering buttons.
 */
class ChildCheckInWidget : GlanceAppWidget() {

    override val sizeMode = SizeMode.Responsive(setOf(COMPACT, WIDE))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val app = context.applicationContext
        withContext(Dispatchers.IO) {
            FamilyStore.init(app)
            FamilySync.init(app)
        }
        provideContent {
            val storeRev by FamilyStore.revision.collectAsState()
            val paired by FamilySync.paired.collectAsState()
            val tick by WidgetRefreshBus.tick.collectAsState()
            val data = remember(storeRev, paired, tick) { load() }
            GlanceTheme { Content(context, data) }
        }
    }

    private data class Data(
        val onboarded: Boolean,
        val isChild: Boolean,
        val paired: Boolean,
        val parentReady: Boolean,
        /** The check-in of the last minute, shown instead of the buttons. */
        val sent: CheckIn?
    )

    private fun load(): Data {
        val s = FamilyStore.state.value
        val last = s.checkIns.firstOrNull()
        return Data(
            onboarded = s.onboarded,
            isChild = s.role == DeviceRole.CHILD,
            paired = FamilySync.isPaired,
            parentReady = Caps.parentTakesCheckIns(s.parentCaps),
            sent = last?.takeUnless { CheckIns.canSend(it.atMillis, System.currentTimeMillis()) }
        )
    }

    @Composable
    private fun Content(context: Context, d: Data) {
        val wide = LocalSize.current.width >= WIDE.width
        when {
            !d.onboarded || !d.paired -> Message(context.getString(R.string.widget_checkin_title), context.getString(R.string.tile_unpaired))
            !d.isChild -> Message(context.getString(R.string.widget_checkin_title), context.getString(R.string.widget_child_only))
            !d.parentReady -> Message(context.getString(R.string.widget_checkin_title), context.getString(R.string.widget_checkin_parent_outdated))
            d.sent != null -> {
                val clock = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(d.sent.atMillis))
                Message(
                    context.getString(R.string.widget_checkin_sent, clock),
                    if (wide) context.getString(R.string.widget_checkin_sent_sub)
                    else context.getString(SyncNotifications.checkInRes(d.sent.kind)),
                    sent = true
                )
            }
            else -> Row(
                GlanceModifier.fillMaxSize().background(Surface).cornerRadius(22.dp).padding(8.dp),
                verticalAlignment = Alignment.Vertical.CenterVertically
            ) {
                KindButton(context, CheckInKind.ARRIVED, wide, GlanceModifier.defaultWeight())
                Spacer(GlanceModifier.width(6.dp))
                KindButton(context, CheckInKind.DEPARTED, wide, GlanceModifier.defaultWeight())
            }
        }
    }

    @Composable
    private fun Message(title: String, body: String, sent: Boolean = false) {
        val bg = if (sent) SentBg else Surface
        Column(
            GlanceModifier.fillMaxSize().background(bg).cornerRadius(22.dp).padding(horizontal = 12.dp, vertical = 8.dp)
                .clickable(actionStartActivity<MainActivity>()),
            verticalAlignment = Alignment.Vertical.CenterVertically,
            horizontalAlignment = Alignment.Horizontal.CenterHorizontally
        ) {
            Text(
                title,
                style = TextStyle(color = if (sent) PureWhite else Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center),
                maxLines = 1
            )
            Spacer(GlanceModifier.height(2.dp))
            Text(
                body,
                style = TextStyle(color = if (sent) SoftWhite else Muted, fontSize = 11.sp, textAlign = TextAlign.Center),
                maxLines = 2
            )
        }
    }

    @Composable
    private fun KindButton(context: Context, kind: CheckInKind, wide: Boolean, modifier: GlanceModifier) {
        val arrived = kind == CheckInKind.ARRIVED
        Box(
            modifier.fillMaxHeight().background(if (arrived) AccentBtn else CardBtn).cornerRadius(16.dp)
                .clickable(actionRunCallback<ChildCheckInCallback>(actionParametersOf(ChildCheckInCallback.KIND to kind.name))),
            contentAlignment = Alignment.Center
        ) {
            Text(
                context.getString(SyncNotifications.checkInRes(kind)),
                style = TextStyle(
                    color = if (arrived) BtnInk else Ink,
                    fontSize = if (wide) 14.sp else 11.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                ),
                maxLines = 1
            )
        }
    }

    companion object {
        private val COMPACT = DpSize(110.dp, 50.dp)
        private val WIDE = DpSize(220.dp, 50.dp)
        internal const val ACTION_RESET = "com.childsafety.engine.CHECKIN_WIDGET_RESET"
        private const val REQUEST_RESET = 0x505A

        private fun c(day: Long, night: Long) = ColorProvider(Color(day), Color(night))
        private val Surface = c(0xFFF8F6EE, 0xFF0E1310)
        private val AccentBtn = c(0xFF3F5034, 0xFF283A2C)
        private val CardBtn = c(0xFFEFE8DA, 0xFF1C251F)
        private val Ink = c(0xFF2E3A2F, 0xFFF1EDE3)
        private val BtnInk = c(0xFFF8F6EE, 0xFFF1EDE3)
        private val Muted = c(0xFF4A574A, 0xFFBDBAB0)
        private val SentBg = c(0xFF2E5339, 0xFF2E5339)
        private val PureWhite = c(0xFFFFFFFF, 0xFFFFFFFF)
        private val SoftWhite = c(0xFFEBE7DF, 0xFFEBE7DF)

        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private var resetJob: Job? = null

        internal suspend fun redrawNow(app: Context) {
            WidgetRefreshBus.bump()
            runCatching { ChildCheckInWidget().updateAll(app) }
        }

        /** Brings the buttons back after [delayMs]; the alarm covers a frozen or killed process. */
        internal fun scheduleReset(app: Context, delayMs: Long) {
            resetJob?.cancel()
            resetJob = scope.launch {
                delay(delayMs + 120L)
                redrawNow(app)
            }
            runCatching {
                val am = app.getSystemService(AlarmManager::class.java) ?: return
                val pi = PendingIntent.getBroadcast(
                    app, REQUEST_RESET,
                    Intent(app, ChildCheckInResetReceiver::class.java).setAction(ACTION_RESET),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                am.set(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + delayMs + 250L, pi)
            }
        }
    }
}

/** Stores and shows the check-in first, then sends it. [CheckIns.canSend] makes a double tap harmless. */
class ChildCheckInCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext
        FamilyStore.init(app)
        FamilySync.init(app)
        val kind = CheckInKind.entries.firstOrNull { it.name == parameters[KIND] }
        val s = FamilyStore.state.value
        if (kind == null || s.role != DeviceRole.CHILD || !FamilySync.isPaired || !Caps.parentTakesCheckIns(s.parentCaps)) {
            ChildCheckInWidget.redrawNow(app)
            return
        }
        val sent = withContext(Dispatchers.IO) {
            FamilyActions.checkIn(kind).also { if (it != null) FamilyStore.commitNow() }
        }
        ChildCheckInWidget.redrawNow(app)
        if (sent == null) return
        ChildCheckInWidget.scheduleReset(app, CheckIns.waitMs(sent.atMillis, System.currentTimeMillis()))
        withContext(Dispatchers.IO) { runCatching { FamilySync.flushOnly() } }
    }

    companion object {
        val KIND = ActionParameters.Key<String>("kind")
    }
}

/** Backup receiver that brings the check-in buttons back after the "Elküldve" minute. */
class ChildCheckInResetReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ChildCheckInWidget.ACTION_RESET) return
        val app = context.applicationContext
        val pendingResult = goAsync()
        Thread({
            try {
                kotlinx.coroutines.runBlocking { ChildCheckInWidget.redrawNow(app) }
            } finally {
                runCatching { pendingResult.finish() }
            }
        }, "SafeFrame-CheckInReset").start()
    }
}

class ChildCheckInWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ChildCheckInWidget()
}
