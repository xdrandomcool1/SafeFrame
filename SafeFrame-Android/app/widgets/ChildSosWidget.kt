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
import com.childsafety.engine.widget.Sos2ClaimSummary
import com.childsafety.engine.widget.Sos2ResponseSummary
import com.childsafety.engine.widget.Sos2WidgetIncidentItem
import com.childsafety.engine.widget.Sos2WidgetStateMapper
import com.childsafety.engine.widget.Sos2WidgetStrings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 3.7.2 / 3.7.5: Dedicated home-screen SOS widget for the child's phone.
 *
 * Anti-accidental & anti-spam flow ([SosWidgetStateMachine]):
 * 1. Tap 1 (`IDLE` → `PRE_ARMED`): visually nothing happens (guards against single pocket taps;
 *    silently expires after 5 s).
 * 2. Tap 2 (`PRE_ARMED` → `CONFIRMING`): widget turns red and asks "Biztos?" with confirm and
 *    cancel buttons (resets automatically after 8 s).
 * 3. Tap 3 (confirm on red "Biztos?"): sends SOS + fresh location ONCE and locks into a 60-second
 *    cooldown (`COOLDOWN`) so SOS alerts cannot pile up on the parent's phone.
 */
class ChildSosWidget : GlanceAppWidget() {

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
            val data = remember(storeRev, paired, tick) { load(app) }
            GlanceTheme { Content(context, data) }
        }
    }

    private data class Data(
        val onboarded: Boolean,
        val isChild: Boolean,
        val paired: Boolean,
        val sos: SosWidgetState,
        /** 4.0 (SOS 2.0): the child's own active incident, when one exists. */
        val activeIncident: Sos2WidgetIncidentItem? = null
    )

    private fun load(app: Context): Data {
        val s = FamilyStore.state.value
        val now = System.currentTimeMillis()
        val resolved = synchronized(stateLock) {
            val ts = readTimestamps(app)
            val r = SosWidgetStateMachine.resolve(ts, now)
            if (r.normalized != ts) writeTimestamps(app, r.normalized)
            r
        }
        // 4.0: the child's own newest active SOS 2.0 incident, for the status line.
        val incidentView = Sos2WidgetStateMapper.childView(s, now, app.getString(R.string.child_default_name))
        return Data(s.onboarded, s.role == DeviceRole.CHILD, FamilySync.isPaired, resolved, incidentView.newestActive)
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

        when (d.sos.phase) {
            SosWidgetPhase.CONFIRMING -> {
                // 4.0.8: the outer Column is NOT clickable. A pocket tap anywhere on the red
                // "Biztos?" surface must never send an SOS — only the explicit "Igen, SOS" button
                // (ChildSosTapCallback) and the "Mégse" button (ChildSosCancelCallback) are.
                Column(
                    GlanceModifier.fillMaxSize().background(UrgentBg).cornerRadius(22.dp).padding(12.dp),
                    verticalAlignment = Alignment.Vertical.CenterVertically,
                    horizontalAlignment = Alignment.Horizontal.CenterHorizontally
                ) {
                    Text(
                        context.getString(R.string.widget_sos_confirm_tap),
                        style = TextStyle(color = PureWhite, fontSize = if (wide) 19.sp else 17.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    )
                    Spacer(GlanceModifier.height(2.dp))
                    Text(
                        context.getString(R.string.widget_sos_confirm_sub),
                        style = TextStyle(color = SoftWhite, fontSize = if (wide) 12.sp else 11.sp, textAlign = TextAlign.Center),
                        maxLines = 1
                    )
                    Spacer(GlanceModifier.height(8.dp))
                    Row(
                        GlanceModifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.Horizontal.CenterHorizontally,
                        verticalAlignment = Alignment.Vertical.CenterVertically
                    ) {
                        Box(
                            GlanceModifier.defaultWeight().background(PureWhite).cornerRadius(12.dp)
                                .padding(horizontal = 8.dp, vertical = 6.dp)
                                .clickable(actionRunCallback<ChildSosTapCallback>()),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                context.getString(if (wide) R.string.widget_sos_confirm_yes else R.string.sos101_send),
                                style = TextStyle(color = UrgentBg, fontSize = 12.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center),
                                maxLines = 1
                            )
                        }
                        Spacer(GlanceModifier.width(6.dp))
                        Box(
                            GlanceModifier.background(UrgentCancelBg).cornerRadius(12.dp)
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                                .clickable(actionRunCallback<ChildSosCancelCallback>()),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                context.getString(R.string.sos101_cancel),
                                style = TextStyle(color = PureWhite, fontSize = 12.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center),
                                maxLines = 1
                            )
                        }
                    }
                }
            }
            SosWidgetPhase.COOLDOWN -> {
                val secs = SosWidgetStateMachine.cooldownSecondsLeft(d.sos.remainingMs)
                Column(
                    GlanceModifier.fillMaxSize().background(SentBg).cornerRadius(22.dp).padding(14.dp)
                        .clickable(actionRunCallback<ChildSosTapCallback>()),
                    verticalAlignment = Alignment.Vertical.CenterVertically,
                    horizontalAlignment = Alignment.Horizontal.CenterHorizontally
                ) {
                    Text(
                        context.getString(R.string.widget_sos_sent_title),
                        style = TextStyle(color = PureWhite, fontSize = if (wide) 18.sp else 16.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    )
                    Spacer(GlanceModifier.height(4.dp))
                    Text(
                        context.getString(R.string.widget_sos_cooldown_sub, secs),
                        style = TextStyle(color = SoftWhite, fontSize = 12.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
                    )
                }
            }
            // PRE_ARMED intentionally renders identically to IDLE ("egyszer nem történik semmi").
            SosWidgetPhase.IDLE, SosWidgetPhase.PRE_ARMED -> {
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

                    // 4.0 (SOS 2.0): active incident status — responses received, primary claim state.
                    // Shown only in IDLE/PRE_ARMED so it never interferes with the confirm/cooldown flow.
                    val incident = d.activeIncident
                    if (incident != null && incident.isActive) {
                        Spacer(GlanceModifier.height(8.dp))
                        ChildIncidentStatus(context, incident, wide)
                    }
                }
            }
        }
    }

    /**
     * 4.0 (SOS 2.0): the child's own active incident status — how many parents responded and
     * whether a primary responder is accepted. No location, no chat text. The resolve button
     * goes through [Sos2ResolveCallback] → [FamilyActions.sosResolve].
     *
     * All user-facing strings come from the existing HU/EN SOS2 resources via
     * [Context.getString] — no hardcoded literals. Widget-compact format strings that do not
     * yet exist as resources are flagged in docs/SOS2_WIDGETS_AND_WEAR.md for the strings owner.
     */
    @Composable
    private fun ChildIncidentStatus(context: Context, incident: Sos2WidgetIncidentItem, wide: Boolean) {
        val genericParent = context.getString(R.string.sos2_parent_generic)
        val responseText = when (incident.responseSummary) {
            Sos2ResponseSummary.NO_RESPONSE -> context.getString(R.string.sos2_child_responses_empty)
            Sos2ResponseSummary.HAS_RESPONSES -> {
                val latest = incident.latestResponses.firstOrNull()
                val who = latest?.senderAlias?.takeIf { it.isNotBlank() } ?: genericParent
                val what = latest?.response?.let { context.getString(Sos2WidgetStrings.forSummary(it)) } ?: ""
                // Compact widget line: "<count> · <alias>: <label>". A dedicated format-arg
                // resource (e.g. sos2_widget_response_summary) should replace this concatenation.
                "${incident.responseCount} · $who: $what"
            }
        }
        val claimText = when (incident.claimSummary) {
            Sos2ClaimSummary.NONE -> null
            Sos2ClaimSummary.PENDING_ONE -> context.getString(R.string.sos2_child_primary_pending_sub)
            Sos2ClaimSummary.COMPETING -> context.getString(R.string.sos2_child_primary_conflict_footer)
            Sos2ClaimSummary.ACCEPTED -> {
                val alias = incident.primaryAlias?.takeIf { it.isNotBlank() } ?: genericParent
                context.getString(R.string.sos2_primary_is, alias)
            }
        }

        Column(
            GlanceModifier.fillMaxWidth().background(SentBg).cornerRadius(12.dp).padding(horizontal = 10.dp, vertical = 8.dp)
        ) {
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Vertical.CenterVertically) {
                Text(
                    context.getString(R.string.sos2_child_active_title),
                    style = TextStyle(color = PureWhite, fontSize = 12.sp, fontWeight = FontWeight.Bold),
                    modifier = GlanceModifier.defaultWeight(),
                    maxLines = 1
                )
                Box(
                    GlanceModifier.background(PureWhite).cornerRadius(8.dp)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                        .clickable(
                            actionRunCallback<Sos2ResolveCallback>(
                                actionParametersOf(Sos2ResolveCallback.INCIDENT_ID to incident.incidentId)
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        context.getString(R.string.sos2_child_resolve_button),
                        style = TextStyle(color = SentBg, fontSize = 10.sp, fontWeight = FontWeight.Bold),
                        maxLines = 1
                    )
                }
            }
            Spacer(GlanceModifier.height(3.dp))
            Text(
                responseText,
                style = TextStyle(color = SoftWhite, fontSize = 11.sp),
                maxLines = 1
            )
            if (claimText != null) {
                Spacer(GlanceModifier.height(2.dp))
                Text(
                    claimText,
                    style = TextStyle(color = SoftWhite, fontSize = 11.sp, fontWeight = FontWeight.Medium),
                    maxLines = 2
                )
            }
        }
    }

    companion object {
        private val COMPACT = DpSize(110.dp, 100.dp)
        private val WIDE = DpSize(220.dp, 100.dp)

        internal const val PREFS = "sf_sos_widget_state"
        internal const val KEY_PRE_ARMED_UNTIL = "pre_armed_until"
        internal const val KEY_CONFIRM_UNTIL = "confirm_until"
        internal const val KEY_COOLDOWN_UNTIL = "cooldown_until"
        internal const val ACTION_RESET = "com.childsafety.engine.SOS_WIDGET_RESET"
        private const val COOLDOWN_STEP_MS = 1_000L

        internal val stateLock = Any()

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

        internal fun readTimestamps(app: Context): SosWidgetTimestamps {
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return SosWidgetTimestamps(
                preArmedUntil = prefs.getLong(KEY_PRE_ARMED_UNTIL, 0L),
                confirmUntil = prefs.getLong(KEY_CONFIRM_UNTIL, 0L),
                cooldownUntil = prefs.getLong(KEY_COOLDOWN_UNTIL, 0L)
            )
        }

        internal fun writeTimestamps(app: Context, ts: SosWidgetTimestamps) {
            app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putLong(KEY_PRE_ARMED_UNTIL, ts.preArmedUntil)
                .putLong(KEY_CONFIRM_UNTIL, ts.confirmUntil)
                .putLong(KEY_COOLDOWN_UNTIL, ts.cooldownUntil)
                .commit()
        }

        internal suspend fun redrawNow(app: Context) {
            WidgetRefreshBus.bump()
            runCatching { ChildSosWidget().updateAll(app) }
        }

        internal fun scheduleReset(app: Context, delayMs: Long) {
            resetJob?.cancel()
            resetJob = scope.launch {
                delay(delayMs + 120L)
                redrawNow(app)
            }
            scheduleBackupAlarm(app, delayMs)
        }

        /** Updates the cooldown countdown periodically and resets cleanly when cooldown ends. */
        internal fun scheduleCooldownTicks(app: Context, cooldownUntil: Long) {
            resetJob?.cancel()
            resetJob = scope.launch {
                while (true) {
                    val remaining = cooldownUntil - System.currentTimeMillis()
                    if (remaining <= 0L) {
                        redrawNow(app)
                        break
                    }
                    delay(remaining.coerceAtMost(COOLDOWN_STEP_MS) + 120L)
                    redrawNow(app)
                }
            }
            val totalDelay = (cooldownUntil - System.currentTimeMillis()).coerceAtLeast(500L)
            scheduleBackupAlarm(app, totalDelay)
        }

        internal fun cancelScheduledReset(app: Context) {
            resetJob?.cancel()
            resetJob = null
            runCatching {
                val am = app.getSystemService(AlarmManager::class.java) ?: return
                val pi = PendingIntent.getBroadcast(
                    app,
                    0x5059,
                    Intent(app, ChildSosResetReceiver::class.java).setAction(ACTION_RESET),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE
                )
                if (pi != null) am.cancel(pi)
            }
        }

        private fun scheduleBackupAlarm(app: Context, delayMs: Long) {
            // Backup alarm so OEM process freezing cannot leave the widget stuck in confirming/cooldown.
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

/**
 * Tap callback on the child SOS widget:
 * - Tap 1 (`IDLE` → `PRE_ARMED`): silent (no visual change).
 * - Tap 2 (`PRE_ARMED` → `CONFIRMING`): turns red asking "Biztos?".
 * - Tap 3 (`CONFIRMING` → `COOLDOWN`): sends SOS once and locks for 60 s.
 * - Any tap in `COOLDOWN`: refreshes remaining seconds only; never sends another SOS.
 */
class ChildSosTapCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext
        FamilyStore.init(app)
        FamilySync.init(app)
        if (FamilyStore.state.value.role != DeviceRole.CHILD || !FamilySync.isPaired) {
            ChildSosWidget.redrawNow(app)
            return
        }
        val now = System.currentTimeMillis()
        val result = synchronized(ChildSosWidget.stateLock) {
            val current = ChildSosWidget.readTimestamps(app)
            val r = SosWidgetStateMachine.onTap(current, now)
            ChildSosWidget.writeTimestamps(app, r.next)
            r
        }
        if (!result.shouldRedraw) {
            // Tap 1: nothing visible happens; pre-arm window expires lazily if untouched.
            return
        }
        ChildSosWidget.redrawNow(app)
        when (result.phase) {
            SosWidgetPhase.CONFIRMING -> ChildSosWidget.scheduleReset(app, result.remainingMs)
            SosWidgetPhase.COOLDOWN -> {
                ChildSosWidget.scheduleCooldownTicks(app, result.next.cooldownUntil)
                if (result.shouldSendSos) {
                    withContext(Dispatchers.IO) {
                        runCatching { SosSender.send(app) }
                    }
                }
            }
            SosWidgetPhase.IDLE, SosWidgetPhase.PRE_ARMED -> Unit
        }
    }
}

/** Backup receiver that resets an expired confirming/cooldown SOS widget back to idle. */
class ChildSosResetReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ChildSosWidget.ACTION_RESET) return
        val app = context.applicationContext
        val pendingResult = goAsync()
        Thread({
            try {
                kotlinx.coroutines.runBlocking { ChildSosWidget.redrawNow(app) }
            } finally {
                runCatching { pendingResult.finish() }
            }
        }, "SafeFrame-SosWidgetReset").start()
    }
}

/** Cancels the red "Biztos?" confirmation prompt back to idle without sending SOS. */
class ChildSosCancelCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        val next = synchronized(ChildSosWidget.stateLock) {
            val current = ChildSosWidget.readTimestamps(app)
            val updated = SosWidgetStateMachine.onCancel(current, now)
            ChildSosWidget.writeTimestamps(app, updated)
            updated
        }
        if (now >= next.cooldownUntil) {
            ChildSosWidget.cancelScheduledReset(app)
        }
        ChildSosWidget.redrawNow(app)
    }
}

class ChildSosWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ChildSosWidget()
}
