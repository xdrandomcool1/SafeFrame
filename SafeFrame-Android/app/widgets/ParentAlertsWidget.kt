package com.childsafety.engine.widget

import android.content.Context
import android.content.Intent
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
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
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
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.SafetySignal
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.family.TimeRequest
import com.childsafety.engine.sync.FamilyActions
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.sync.ParentUsage
import com.childsafety.engine.sync.SyncNotifications
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 3.7.2: Interactive home-screen widget for the parent's Android phone.
 * - Lists open time requests and protection-pause ("Szünet") requests with inline approve / +15 /
 *   deny buttons.
 * - Lists recent safety alerts (SOS, bullying, grooming, explicit image, etc.); tapping any alert
 *   opens the Alerts screen directly to that alert's detail guide.
 * - Offers one-tap extra time grants (+15 min / +30 min) and quick jump to the live Map / Alerts.
 */
class ParentAlertsWidget : GlanceAppWidget() {

    override val sizeMode = SizeMode.Responsive(setOf(COMPACT, TALL))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val data = withContext(Dispatchers.IO) { load(context.applicationContext) }
        provideContent { GlanceTheme { Content(context, data) } }
    }

    private data class Data(
        val state: FamilyState,
        val used: Int,
        val left: Int?,
        val paired: Boolean,
        val familyId: String?,
        val now: Long
    )

    private fun load(app: Context): Data {
        FamilyStore.init(app)
        FamilySync.init(app)
        val s = FamilyStore.state.value
        val now = System.currentTimeMillis()
        val used = ParentUsage.load(app)
        val household = FamilySync.household()
        val fid = if (household.familyIds.size > 1) household.active else null
        return Data(s, used, LimitPolicy.minutesLeft(s, used, now), FamilySync.isPaired, fid, now)
    }

    private fun navIntent(context: Context, destination: String, familyId: String?, signalAt: Long? = null): Intent =
        Intent(context, MainActivity::class.java).apply {
            action = "com.childsafety.engine.WIDGET_${destination}_${signalAt ?: 0L}_${familyId ?: "p"}"
            if (familyId != null) putExtra(SyncNotifications.EXTRA_FAMILY, familyId)
            putExtra(SyncNotifications.EXTRA_DESTINATION, destination)
            if (signalAt != null) putExtra(SyncNotifications.EXTRA_SIGNAL_AT, signalAt)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }

    @Composable
    private fun Content(context: Context, d: Data) {
        val size = LocalSize.current
        val tall = size.height >= TALL.height
        val wide = size.width >= 260.dp
        val name = d.state.childName.ifBlank { context.getString(R.string.child_default_name) }

        if (!d.state.onboarded || !d.paired) {
            Column(
                GlanceModifier.fillMaxSize().background(Surface).cornerRadius(22.dp).padding(16.dp)
                    .clickable(actionStartActivity(navIntent(context, SyncNotifications.DEST_TODAY, d.familyId))),
                verticalAlignment = Alignment.Vertical.CenterVertically
            ) {
                Text(context.getString(R.string.widget_parent_control_title), style = TextStyle(color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold))
                Spacer(GlanceModifier.height(4.dp))
                Text(context.getString(R.string.tile_unpaired), style = TextStyle(color = Muted, fontSize = 13.sp))
            }
            return
        }

        if (d.state.role != DeviceRole.PARENT) {
            Column(
                GlanceModifier.fillMaxSize().background(Surface).cornerRadius(22.dp).padding(16.dp)
                    .clickable(actionStartActivity(navIntent(context, SyncNotifications.DEST_TODAY, d.familyId))),
                verticalAlignment = Alignment.Vertical.CenterVertically
            ) {
                Text(context.getString(R.string.widget_parent_control_title), style = TextStyle(color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold))
                Spacer(GlanceModifier.height(4.dp))
                Text(context.getString(R.string.widget_parent_only), style = TextStyle(color = Muted, fontSize = 13.sp))
            }
            return
        }

        val openRequests = d.state.requests.filter { it.isOpen(d.now) }
        val unreadCount = d.state.signals.count { it.atMillis > d.state.signalsSeenAt }
        val maxSignals = when {
            tall && openRequests.isEmpty() -> 3
            tall -> 2
            openRequests.isEmpty() -> 2
            else -> 1
        }
        val recentSignals = d.state.signals.take(maxSignals)

        Column(
            GlanceModifier.fillMaxSize().background(Surface).cornerRadius(22.dp).padding(14.dp)
        ) {
            // 1. Header: child name + remaining time + unread signals pill
            Row(
                GlanceModifier.fillMaxWidth()
                    .clickable(actionStartActivity(navIntent(context, SyncNotifications.DEST_TODAY, d.familyId))),
                verticalAlignment = Alignment.Vertical.CenterVertically
            ) {
                Column(GlanceModifier.defaultWeight()) {
                    Text(name, style = TextStyle(color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold))
                    val timeStatus = when {
                        d.state.pauseUntil > d.now -> context.getString(R.string.tile_pause)
                        d.left == null -> "${fmt(context, d.used)} · ${context.getString(R.string.widget_used_today)}"
                        d.left == 0 -> context.getString(R.string.guard_time_up)
                        else -> "${fmt(context, d.left)} · ${context.getString(R.string.widget_left_today)}"
                    }
                    Text(
                        timeStatus,
                        style = TextStyle(color = if (d.left == 0) Sunset else Mint, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    )
                }
                if (unreadCount > 0) {
                    Box(
                        GlanceModifier.background(UrgentBadge).cornerRadius(12.dp)
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                            .clickable(actionStartActivity(navIntent(context, SyncNotifications.DEST_SIGNALS, d.familyId)))
                    ) {
                        Text(
                            context.getString(R.string.widget_parent_unread_badge, unreadCount),
                            style = TextStyle(color = PureWhite, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        )
                    }
                }
            }

            Spacer(GlanceModifier.height(8.dp))

            // 2. Open requests (interactive inline approve / deny)
            if (openRequests.isNotEmpty()) {
                openRequests.take(if (tall) 2 else 1).forEachIndexed { idx, req ->
                    if (idx > 0) Spacer(GlanceModifier.height(6.dp))
                    RequestBlock(context, req)
                }
                Spacer(GlanceModifier.height(8.dp))
            }

            // 3. Recent alerts (clickable — opens Alerts screen directly to the alert's guide)
            Column(GlanceModifier.fillMaxWidth().defaultWeight()) {
                if (recentSignals.isEmpty()) {
                    Row(
                        GlanceModifier.fillMaxWidth().background(CardBg).cornerRadius(14.dp)
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                            .clickable(actionStartActivity(navIntent(context, SyncNotifications.DEST_SIGNALS, d.familyId))),
                        verticalAlignment = Alignment.Vertical.CenterVertically
                    ) {
                        Text(
                            context.getString(R.string.widget_parent_no_alerts),
                            style = TextStyle(color = Muted, fontSize = 12.sp),
                            modifier = GlanceModifier.defaultWeight()
                        )
                        Text("›", style = TextStyle(color = Muted, fontSize = 15.sp, fontWeight = FontWeight.Bold))
                    }
                } else {
                    recentSignals.forEachIndexed { idx, signal ->
                        if (idx > 0) Spacer(GlanceModifier.height(6.dp))
                        AlertRow(context, signal, d.familyId, isNew = signal.atMillis > d.state.signalsSeenAt)
                    }
                }
            }

            Spacer(GlanceModifier.height(8.dp))

            // 4. Quick actions bar: grant extra time (+15 / +30) + open Map / Alerts
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Vertical.CenterVertically) {
                Box(
                    GlanceModifier.defaultWeight().background(PrimaryAction).cornerRadius(12.dp).padding(vertical = 8.dp)
                        .clickable(actionRunCallback<ParentGrantTimeCallback>(actionParametersOf(ParentGrantTimeCallback.STEPS to 1))),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        context.getString(R.string.widget_req_plus15),
                        style = TextStyle(color = BtnInk, fontSize = 12.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    )
                }
                Spacer(GlanceModifier.width(6.dp))
                Box(
                    GlanceModifier.defaultWeight().background(PrimaryAction).cornerRadius(12.dp).padding(vertical = 8.dp)
                        .clickable(actionRunCallback<ParentGrantTimeCallback>(actionParametersOf(ParentGrantTimeCallback.STEPS to 2))),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        context.getString(R.string.widget_req_plus30),
                        style = TextStyle(color = BtnInk, fontSize = 12.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    )
                }
                Spacer(GlanceModifier.width(6.dp))
                if (wide) {
                    Box(
                        GlanceModifier.defaultWeight().background(CardBg).cornerRadius(12.dp).padding(vertical = 8.dp)
                            .clickable(actionStartActivity(navIntent(context, SyncNotifications.DEST_LOCATION, d.familyId))),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            context.getString(R.string.sos101_action_map),
                            style = TextStyle(color = Ink, fontSize = 12.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
                        )
                    }
                    Spacer(GlanceModifier.width(6.dp))
                }
                Box(
                    GlanceModifier.defaultWeight().background(CardBg).cornerRadius(12.dp).padding(vertical = 8.dp)
                        .clickable(actionStartActivity(navIntent(context, SyncNotifications.DEST_SIGNALS, d.familyId))),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        context.getString(R.string.widget_parent_alerts_btn),
                        style = TextStyle(color = Ink, fontSize = 12.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
                    )
                }
            }
        }
    }

    @Composable
    private fun RequestBlock(context: Context, req: TimeRequest) {
        Column(
            GlanceModifier.fillMaxWidth().background(RequestBg).cornerRadius(14.dp).padding(10.dp)
        ) {
            val title = if (req.isProtectionPause) {
                context.getString(R.string.widget_parent_pause_req_title)
            } else {
                context.getString(R.string.widget_parent_time_req_title, req.minutes)
            }
            Text(title, style = TextStyle(color = Ink, fontSize = 13.sp, fontWeight = FontWeight.Bold))
            if (req.isProtectionPause) {
                Text(
                    context.getString(R.string.pause_request_turns_off_protection),
                    style = TextStyle(color = Sunset, fontSize = 11.sp)
                )
            }
            Spacer(GlanceModifier.height(6.dp))
            Row(GlanceModifier.fillMaxWidth()) {
                val approveLabel = if (req.isProtectionPause) {
                    context.getString(R.string.pause_request_approve_short)
                } else {
                    context.getString(R.string.request_approve)
                }
                Box(
                    GlanceModifier.defaultWeight().background(ApproveBtn).cornerRadius(10.dp).padding(vertical = 7.dp)
                        .clickable(
                            actionRunCallback<ParentAnswerRequestCallback>(
                                actionParametersOf(
                                    ParentAnswerRequestCallback.REQUEST_ID to req.id,
                                    ParentAnswerRequestCallback.APPROVE to true,
                                    ParentAnswerRequestCallback.MINUTES to if (req.isProtectionPause) 0 else req.minutes
                                )
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(approveLabel, style = TextStyle(color = BtnInk, fontSize = 12.sp, fontWeight = FontWeight.Bold))
                }
                if (!req.isProtectionPause && req.minutes != 15) {
                    Spacer(GlanceModifier.width(6.dp))
                    Box(
                        GlanceModifier.background(CardBg).cornerRadius(10.dp).padding(horizontal = 10.dp, vertical = 7.dp)
                            .clickable(
                                actionRunCallback<ParentAnswerRequestCallback>(
                                    actionParametersOf(
                                        ParentAnswerRequestCallback.REQUEST_ID to req.id,
                                        ParentAnswerRequestCallback.APPROVE to true,
                                        ParentAnswerRequestCallback.MINUTES to 15
                                    )
                                )
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(context.getString(R.string.notif_plus15), style = TextStyle(color = Ink, fontSize = 12.sp, fontWeight = FontWeight.Bold))
                    }
                }
                Spacer(GlanceModifier.width(6.dp))
                Box(
                    GlanceModifier.background(CardBg).cornerRadius(10.dp).padding(horizontal = 12.dp, vertical = 7.dp)
                        .clickable(
                            actionRunCallback<ParentAnswerRequestCallback>(
                                actionParametersOf(
                                    ParentAnswerRequestCallback.REQUEST_ID to req.id,
                                    ParentAnswerRequestCallback.APPROVE to false,
                                    ParentAnswerRequestCallback.MINUTES to 0
                                )
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(context.getString(R.string.widget_parent_deny_short), style = TextStyle(color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Medium))
                }
            }
        }
    }

    @Composable
    private fun AlertRow(context: Context, signal: SafetySignal, familyId: String?, isNew: Boolean) {
        val label = context.getString(SyncNotifications.signalRes(signal.category))
        val timeText = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(signal.atMillis))
        val dotColor = when {
            signal.category == SignalCategory.SOS || signal.severity == Severity.HIGH -> UrgentBadge
            signal.severity == Severity.MEDIUM -> Sunset
            else -> Mint
        }
        val openAction = actionStartActivity(
            navIntent(context, SyncNotifications.DEST_SIGNALS, familyId, signalAt = signal.atMillis)
        )
        Row(
            GlanceModifier.fillMaxWidth().background(CardBg).cornerRadius(12.dp)
                .padding(horizontal = 10.dp, vertical = 8.dp)
                .clickable(openAction),
            verticalAlignment = Alignment.Vertical.CenterVertically
        ) {
            Text("●", style = TextStyle(color = dotColor, fontSize = 10.sp))
            Spacer(GlanceModifier.width(8.dp))
            Text(
                label,
                style = TextStyle(
                    color = Ink,
                    fontSize = 12.sp,
                    fontWeight = if (isNew || signal.category == SignalCategory.SOS) FontWeight.Bold else FontWeight.Medium
                ),
                modifier = GlanceModifier.defaultWeight(),
                maxLines = 1
            )
            Spacer(GlanceModifier.width(6.dp))
            Text(timeText, style = TextStyle(color = Muted, fontSize = 11.sp))
            Spacer(GlanceModifier.width(4.dp))
            Text("›", style = TextStyle(color = Muted, fontSize = 14.sp, fontWeight = FontWeight.Bold))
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
        private val COMPACT = DpSize(240.dp, 130.dp)
        private val TALL = DpSize(240.dp, 210.dp)

        private fun c(day: Long, night: Long) = ColorProvider(Color(day), Color(night))
        private val Surface = c(0xFFF8F6EE, 0xFF0E1310)
        private val CardBg = c(0xFFEFE8DA, 0xFF1B241E)
        private val RequestBg = c(0xFFE9DFCD, 0xFF232F27)
        private val PrimaryAction = c(0xFF3F5034, 0xFF2B3E2F)
        private val ApproveBtn = c(0xFF3F5034, 0xFF3A5A40)
        private val UrgentBadge = c(0xFFC94A35, 0xFFC94A35)
        private val Ink = c(0xFF2E3A2F, 0xFFF1EDE3)
        private val BtnInk = c(0xFFF8F6EE, 0xFFF1EDE3)
        private val PureWhite = c(0xFFFFFFFF, 0xFFFFFFFF)
        private val Muted = c(0xFF4A574A, 0xFFBDBAB0)
        private val Mint = c(0xFF3F5034, 0xFFA3B58F)
        private val Sunset = c(0xFF8A5A12, 0xFFE2B56A)
    }
}

/** Approves or denies an open time or protection-pause request directly from the parent widget. */
class ParentAnswerRequestCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext
        FamilyStore.init(app)
        FamilySync.init(app)
        if (FamilyStore.state.value.role != DeviceRole.PARENT || !FamilySync.isPaired) return
        val id = parameters[REQUEST_ID] ?: return
        val approve = parameters[APPROVE] ?: return
        val minutes = parameters[MINUTES]?.takeIf { it > 0 }
        withContext(Dispatchers.IO) {
            FamilyActions.answer(id, approve, minutes)
            runCatching { FamilySync.flushOnly() }
        }
        ParentAlertsWidget().updateAll(app)
        SafeFrameWidget.requestUpdate(app)
    }

    companion object {
        val REQUEST_ID = ActionParameters.Key<Long>("request_id")
        val APPROVE = ActionParameters.Key<Boolean>("approve")
        val MINUTES = ActionParameters.Key<Int>("minutes")
    }
}

/** Grants +15 min (1 step) or +30 min (2 steps) directly from the parent widget. */
class ParentGrantTimeCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext
        FamilyStore.init(app)
        FamilySync.init(app)
        if (FamilyStore.state.value.role != DeviceRole.PARENT || !FamilySync.isPaired) return
        val steps = (parameters[STEPS] ?: 1).coerceIn(1, 4)
        withContext(Dispatchers.IO) {
            val baseNow = System.currentTimeMillis()
            repeat(steps) { idx ->
                FamilyActions.quick(FamilyActions.Quick.PLUS_15, now = baseNow + idx)
            }
            runCatching { FamilySync.flushOnly() }
        }
        ParentAlertsWidget().updateAll(app)
        SafeFrameWidget.requestUpdate(app)
    }

    companion object {
        val STEPS = ActionParameters.Key<Int>("steps")
    }
}

class ParentAlertsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ParentAlertsWidget()
}
