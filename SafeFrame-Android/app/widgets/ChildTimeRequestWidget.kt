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
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.LinearProgressIndicator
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
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.RequestStatus
import com.childsafety.engine.family.TimeRequest
import com.childsafety.engine.family.UsageRepository
import com.childsafety.engine.sync.FamilyActions
import com.childsafety.engine.sync.FamilySync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 3.7.2: Dedicated home-screen Time Request widget for the child's phone.
 * Shows remaining screen time today and lets the child send an extra-time request (+15 / +30 /
 * +60 min) in one tap directly from the home screen, or see the status of an open request.
 */
class ChildTimeRequestWidget : GlanceAppWidget() {

    override val sizeMode = SizeMode.Responsive(setOf(COMPACT, MEDIUM))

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
        val used = UsageRepository(app).let { if (it.hasAccess()) it.today(now).totalMinutes else 0 }
        return Data(s, used, LimitPolicy.minutesLeft(s, used, now), LimitPolicy.limitToday(s, now), FamilySync.isPaired, now)
    }

    @Composable
    private fun Content(context: Context, d: Data) {
        val size = LocalSize.current
        val wide = size.width >= MEDIUM.width

        Column(
            GlanceModifier.fillMaxSize().background(Surface).cornerRadius(22.dp).padding(14.dp)
                .clickable(actionStartActivity<MainActivity>()),
            verticalAlignment = Alignment.Vertical.CenterVertically
        ) {
            if (!d.state.onboarded || !d.paired) {
                Text(context.getString(R.string.widget_time_request_title), style = TextStyle(color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Medium))
                Spacer(GlanceModifier.height(4.dp))
                Text(context.getString(R.string.tile_unpaired), style = TextStyle(color = Muted, fontSize = 12.sp))
                return@Column
            }
            if (d.state.role != DeviceRole.CHILD) {
                Text(context.getString(R.string.widget_time_request_title), style = TextStyle(color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Medium))
                Spacer(GlanceModifier.height(4.dp))
                Text(context.getString(R.string.widget_child_only), style = TextStyle(color = Muted, fontSize = 12.sp))
                return@Column
            }

            // Header: title + time left today
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Vertical.CenterVertically) {
                Text(
                    context.getString(R.string.widget_time_request_title),
                    style = TextStyle(color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold),
                    modifier = GlanceModifier.defaultWeight()
                )
                val badge = when {
                    d.left == null -> fmt(context, d.used)
                    d.left == 0 -> context.getString(R.string.guard_time_up)
                    else -> fmt(context, d.left)
                }
                Text(
                    badge,
                    style = TextStyle(color = if (d.left == 0) Sunset else Mint, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                )
            }

            if (d.left != null && d.limit > 0) {
                Spacer(GlanceModifier.height(6.dp))
                LinearProgressIndicator(
                    progress = (d.used.toFloat() / d.limit).coerceIn(0f, 1f),
                    modifier = GlanceModifier.fillMaxWidth().height(5.dp),
                    color = if (d.left == 0) Sunset else Mint,
                    backgroundColor = Track
                )
            }

            Spacer(GlanceModifier.height(10.dp))

            val openTimeReq = d.state.requests.firstOrNull { !it.isProtectionPause && it.isOpen(d.now) }
            if (openTimeReq != null) {
                Box(
                    GlanceModifier.fillMaxWidth().background(PendingBg).cornerRadius(14.dp)
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Column {
                        Text(
                            context.getString(R.string.widget_request_pending, openTimeReq.minutes),
                            style = TextStyle(color = Ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        )
                        Text(
                            context.getString(R.string.widget_time_request_waiting),
                            style = TextStyle(color = Muted, fontSize = 11.sp)
                        )
                    }
                }
            } else {
                Row(GlanceModifier.fillMaxWidth()) {
                    MinuteChip(context.getString(R.string.widget_req_plus15), 15, GlanceModifier.defaultWeight())
                    Spacer(GlanceModifier.width(8.dp))
                    MinuteChip(context.getString(R.string.widget_req_plus30), 30, GlanceModifier.defaultWeight())
                    if (wide) {
                        Spacer(GlanceModifier.width(8.dp))
                        MinuteChip(context.getString(R.string.widget_req_plus60), 60, GlanceModifier.defaultWeight())
                    }
                }
                val recent = d.state.requests.firstOrNull {
                    !it.isProtectionPause &&
                        it.status != RequestStatus.PENDING &&
                        d.now - it.requestedAt in 0..RECENT_ANSWER_MS
                }
                if (recent != null) {
                    Spacer(GlanceModifier.height(6.dp))
                    val note = if (recent.status == RequestStatus.APPROVED) {
                        context.getString(R.string.notif_answer_yes, recent.grantedMinutes ?: recent.minutes)
                    } else {
                        context.getString(R.string.child_request_denied)
                    }
                    Text(
                        note,
                        style = TextStyle(color = if (recent.status == RequestStatus.APPROVED) Mint else Muted, fontSize = 11.sp)
                    )
                }
            }
        }
    }

    @Composable
    private fun MinuteChip(label: String, minutes: Int, modifier: GlanceModifier) {
        Box(
            modifier.background(AccentBtn).cornerRadius(14.dp).padding(vertical = 10.dp)
                .clickable(actionRunCallback<ChildRequestTimeCallback>(actionParametersOf(ChildRequestTimeCallback.MINUTES to minutes))),
            contentAlignment = Alignment.Center
        ) {
            Text(
                label,
                style = TextStyle(color = BtnInk, fontSize = 13.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            )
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
        private val COMPACT = DpSize(110.dp, 100.dp)
        private val MEDIUM = DpSize(240.dp, 100.dp)
        private const val RECENT_ANSWER_MS = 10 * 60_000L

        private fun c(day: Long, night: Long) = ColorProvider(Color(day), Color(night))
        private val Surface = c(0xFFF8F6EE, 0xFF0E1310)
        private val PendingBg = c(0xFFEFE8DA, 0xFF1C251F)
        private val AccentBtn = c(0xFF3F5034, 0xFF283A2C)
        private val Track = c(0xFFE3DACA, 0xFF2B372F)
        private val Ink = c(0xFF2E3A2F, 0xFFF1EDE3)
        private val BtnInk = c(0xFFF8F6EE, 0xFFF1EDE3)
        private val Muted = c(0xFF4A574A, 0xFFBDBAB0)
        private val Mint = c(0xFF3F5034, 0xFFA3B58F)
        private val Sunset = c(0xFF8A5A12, 0xFFE2B56A)
    }
}

/** Sends a quick extra-time request directly from the child's home-screen widget. */
class ChildRequestTimeCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext
        FamilyStore.init(app)
        FamilySync.init(app)
        if (FamilyStore.state.value.role != DeviceRole.CHILD || !FamilySync.isPaired) {
            ChildTimeRequestWidget().updateAll(app)
            return
        }
        val minutes = (parameters[MINUTES] ?: 15).coerceIn(TimeRequest.MIN_MINUTES, TimeRequest.MAX_MINUTES)
        withContext(Dispatchers.IO) {
            FamilyActions.requestMoreTime(minutes, null)
            runCatching { FamilySync.flushOnly() }
            com.childsafety.engine.limits.UsageGuardService.startIfNeeded(app)
        }
        SafeFrameWidget.updateAllNow(app)
    }

    companion object {
        val MINUTES = ActionParameters.Key<Int>("minutes")
    }
}

class ChildTimeRequestWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ChildTimeRequestWidget()
}
