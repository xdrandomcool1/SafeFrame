package com.childsafety.engine.widget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationManagerCompat
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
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
import com.childsafety.engine.family.HouseholdScope
import com.childsafety.engine.family.LimitPolicy
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.family.SosResponse
import com.childsafety.engine.sync.FamilyActions
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.sync.SosAlertController
import com.childsafety.engine.sync.SosAlertPlayer
import com.childsafety.engine.sync.SyncNotifications
import com.childsafety.engine.widget.Sos2ClaimSummary
import com.childsafety.engine.widget.Sos2ResponseSummary
import com.childsafety.engine.widget.Sos2WidgetIncidentItem
import com.childsafety.engine.widget.Sos2WidgetStrings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 3.7.2 / 3.7.5: Interactive home-screen hub widget for the parent's Android phone.
 * - Scrollable [LazyColumn] showing ALL open child requests (extra screen time AND protection
 *   pause/"Szünet" requests across every child in the household), screen-protection off/stopped
 *   notices, active SOS alarm stop banner, and ALL recent safety alerts.
 * - Every item can be handled directly from the home screen WITHOUT opening the app:
 *   approve / +15 / deny time requests, approve (turn off protection) / deny break requests,
 *   turn screen protection back on, silence an active SOS alarm, mark individual or all alerts
 *   read, and trigger +15 / +30 / Pause / Bedtime quick controls.
 */
class ParentAlertsWidget : GlanceAppWidget() {

    override val sizeMode = SizeMode.Responsive(setOf(COMPACT, TALL))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val app = context.applicationContext
        // 3.7.6: the feed may be set to one child for this widget (ParentWidgetConfigActivity).
        val appWidgetId = runCatching { GlanceAppWidgetManager(app).getAppWidgetId(id) }.getOrDefault(WidgetChildChoiceStore.INVALID_ID)
        withContext(Dispatchers.IO) {
            FamilyStore.init(app)
            FamilySync.init(app)
            WidgetRefreshBus.refreshUsage(app)
        }
        provideContent {
            val storeRev by FamilyStore.revision.collectAsState()
            val paired by FamilySync.paired.collectAsState()
            val familyIds by FamilySync.familyIds.collectAsState()
            val tick by WidgetRefreshBus.tick.collectAsState()
            val data = remember(storeRev, paired, familyIds, tick) { loadFromMemory(app, appWidgetId) }
            GlanceTheme { Content(context, data) }
        }
    }

    private data class Data(
        val activeState: FamilyState,
        val activeUsed: Int,
        val activeLeft: Int?,
        val paired: Boolean,
        val activeFamilyId: String?,
        val feed: ParentWidgetFeed,
        val now: Long,
        /** 3.7.6: the one child this widget is set to; null = every child (the quick controls act on the selected one). */
        val scopedFamilyId: String? = null
    )

    private fun loadFromMemory(app: Context, appWidgetId: Int): Data {
        val now = System.currentTimeMillis()
        val household = FamilySync.household()
        val defaultName = app.getString(R.string.child_default_name)
        val scoped = (ParentWidgetChildren.target(app, appWidgetId, allowAll = true, default = WidgetChildDefault.ALL) as? WidgetChildTarget.Child)
            ?.familyId?.takeIf { it in household.familyIds }
        val activeState = scoped?.let { FamilyStore.stateOf(household.slotOf(it)) } ?: FamilyStore.state.value

        val allChildren = if (household.familyIds.isEmpty()) {
            val slot = FamilyStore.selectedSlot
            val used = WidgetRefreshBus.usedForParentSlot(slot)
            listOf(ParentWidgetChildSnapshot(null, slot, activeState.childName, activeState, used))
        } else {
            household.familyIds.map { fid ->
                val slot = household.slotOf(fid)
                val st = FamilyStore.stateOf(slot)
                ParentWidgetChildSnapshot(fid, slot, st.childName, st, WidgetRefreshBus.usedForParentSlot(slot))
            }
        }
        val children = if (scoped != null) allChildren.filter { it.familyId == scoped } else allChildren

        val activeSlot = scoped?.let { household.slotOf(it) } ?: FamilyStore.selectedSlot
        val activeUsed = WidgetRefreshBus.usedForParentSlot(activeSlot)
        val activeFamilyId = scoped ?: if (household.familyIds.size > 1) household.active else household.familyIds.firstOrNull()
        val feed = ParentWidgetFeedBuilder.build(
            children = children,
            now = now,
            sosAlarmPlaying = SosAlertPlayer.isPlaying,
            defaultChildName = defaultName
        )
        return Data(
            activeState = activeState,
            activeUsed = activeUsed,
            activeLeft = LimitPolicy.minutesLeft(activeState, activeUsed, now),
            paired = FamilySync.isPaired,
            activeFamilyId = activeFamilyId,
            feed = feed,
            now = now,
            scopedFamilyId = scoped
        )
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
        val wide = size.width >= 260.dp
        val name = d.activeState.childName.ifBlank { context.getString(R.string.child_default_name) }

        if (!d.activeState.onboarded || !d.paired) {
            Column(
                GlanceModifier.fillMaxSize().background(Surface).cornerRadius(22.dp).padding(16.dp)
                    .clickable(actionStartActivity(navIntent(context, SyncNotifications.DEST_TODAY, d.activeFamilyId))),
                verticalAlignment = Alignment.Vertical.CenterVertically
            ) {
                Text(context.getString(R.string.widget_parent_control_title), style = TextStyle(color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold))
                Spacer(GlanceModifier.height(4.dp))
                Text(context.getString(R.string.tile_unpaired), style = TextStyle(color = Muted, fontSize = 13.sp))
            }
            return
        }

        if (d.activeState.role != DeviceRole.PARENT) {
            Column(
                GlanceModifier.fillMaxSize().background(Surface).cornerRadius(22.dp).padding(16.dp)
                    .clickable(actionStartActivity(navIntent(context, SyncNotifications.DEST_TODAY, d.activeFamilyId))),
                verticalAlignment = Alignment.Vertical.CenterVertically
            ) {
                Text(context.getString(R.string.widget_parent_control_title), style = TextStyle(color = Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold))
                Spacer(GlanceModifier.height(4.dp))
                Text(context.getString(R.string.widget_parent_only), style = TextStyle(color = Muted, fontSize = 13.sp))
            }
            return
        }

        val feed = d.feed
        val paused = d.activeState.pauseUntil > d.now
        val bedtime = d.activeState.bedtimeFrom > 0 && LimitPolicy.isDowntime(d.activeState, d.now)

        Column(
            GlanceModifier.fillMaxSize().background(Surface).cornerRadius(22.dp).padding(12.dp)
        ) {
            // 1. Header: child name + remaining time + request/unread pills (mark-all-read inline!)
            Row(
                GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.Vertical.CenterVertically
            ) {
                Column(
                    GlanceModifier.defaultWeight()
                        .clickable(actionStartActivity(navIntent(context, SyncNotifications.DEST_TODAY, d.activeFamilyId)))
                ) {
                    Text(name, style = TextStyle(color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold), maxLines = 1)
                    val timeStatus = when {
                        paused -> context.getString(R.string.tile_pause)
                        d.activeLeft == null -> "${fmt(context, d.activeUsed)} · ${context.getString(R.string.widget_used_today)}"
                        d.activeLeft == 0 -> context.getString(R.string.guard_time_up)
                        else -> "${fmt(context, d.activeLeft)} · ${context.getString(R.string.widget_left_today)}"
                    }
                    Text(
                        timeStatus,
                        style = TextStyle(color = if (d.activeLeft == 0 || paused) Sunset else Mint, fontSize = 12.sp, fontWeight = FontWeight.Medium),
                        maxLines = 1
                    )
                }
                if (feed.totalOpenRequests > 0) {
                    Box(
                        GlanceModifier.background(RequestBadge).cornerRadius(12.dp)
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text(
                            context.getString(R.string.widget_parent_requests_badge, feed.totalOpenRequests),
                            style = TextStyle(color = PureWhite, fontSize = 11.sp, fontWeight = FontWeight.Bold),
                            maxLines = 1
                        )
                    }
                }
                if (feed.totalUnreadAlerts > 0) {
                    if (feed.totalOpenRequests > 0) Spacer(GlanceModifier.width(4.dp))
                    Box(
                        GlanceModifier.background(UrgentBadge).cornerRadius(12.dp)
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                            .clickable(
                                actionRunCallback<ParentAckAllSignalsCallback>(
                                    actionParametersOf(ParentAckAllSignalsCallback.FAMILY_ID to (d.scopedFamilyId ?: ""))
                                )
                            )
                    ) {
                        Text(
                            context.getString(R.string.widget_parent_mark_all_read, feed.totalUnreadAlerts),
                            style = TextStyle(color = PureWhite, fontSize = 11.sp, fontWeight = FontWeight.Bold),
                            maxLines = 1
                        )
                    }
                }
            }

            Spacer(GlanceModifier.height(8.dp))

            // 2. Scrollable unified feed: SOS stop banner + SOS 2.0 incidents + ALL open requests + protection status + ALL alerts
            LazyColumn(
                modifier = GlanceModifier.fillMaxWidth().defaultWeight()
            ) {
                if (feed.sosAlarmPlaying) {
                    item(itemId = 1L) {
                        Box(GlanceModifier.fillMaxWidth().padding(bottom = 6.dp)) {
                            SosActiveBanner(context)
                        }
                    }
                }

                // 4.0 (SOS 2.0): active shared SOS incidents with inline parent responses.
                items(
                    feed.sosIncidents,
                    itemId = { (5L shl 56) or ((it.incidentId.hashCode().toLong() xor ((it.familyId?.hashCode()?.toLong() ?: 0L) shl 20)) and 0x00FF_FFFF_FFFF_FFFFL) }
                ) { incident ->
                    Box(GlanceModifier.fillMaxWidth().padding(bottom = 6.dp)) {
                        SosIncidentCard(context, incident, showChild = feed.multiChild)
                    }
                }

                items(
                    feed.openRequests,
                    itemId = { (1L shl 56) or ((it.request.id xor ((it.familyId?.hashCode()?.toLong() ?: 0L) shl 20)) and 0x00FF_FFFF_FFFF_FFFFL) }
                ) { item ->
                    Box(GlanceModifier.fillMaxWidth().padding(bottom = 6.dp)) {
                        RequestBlock(context, item, showChild = feed.multiChild)
                    }
                }

                items(
                    feed.protectionIssues,
                    itemId = { (2L shl 56) or ((((it.familyId?.hashCode()?.toLong() ?: 0L) shl 2) or (if (it.isOff) 1L else 2L)) and 0x00FF_FFFF_FFFF_FFFFL) }
                ) { issue ->
                    Box(GlanceModifier.fillMaxWidth().padding(bottom = 6.dp)) {
                        ProtectionIssueRow(context, issue, showChild = feed.multiChild)
                    }
                }

                items(
                    feed.checkIns,
                    itemId = { (4L shl 56) or ((it.checkIn.id xor ((it.familyId?.hashCode()?.toLong() ?: 0L) shl 20)) and 0x00FF_FFFF_FFFF_FFFFL) }
                ) { item ->
                    Box(GlanceModifier.fillMaxWidth().padding(bottom = 6.dp)) {
                        CheckInRow(context, item, showChild = feed.multiChild)
                    }
                }

                if (feed.isEmpty) {
                    item(itemId = 2L) {
                        Box(
                            GlanceModifier.fillMaxWidth().background(CardBg).cornerRadius(14.dp)
                                .padding(horizontal = 12.dp, vertical = 12.dp)
                        ) {
                            Text(
                                context.getString(R.string.widget_parent_all_clear),
                                style = TextStyle(color = Muted, fontSize = 12.sp)
                            )
                        }
                    }
                } else {
                    items(
                        feed.alerts,
                        itemId = { (3L shl 56) or (((it.signal.atMillis shl 4) xor it.signal.category.ordinal.toLong() xor ((it.familyId?.hashCode()?.toLong() ?: 0L) shl 24)) and 0x00FF_FFFF_FFFF_FFFFL) }
                    ) { alert ->
                        Box(GlanceModifier.fillMaxWidth().padding(bottom = 6.dp)) {
                            AlertRow(context, alert, showChild = feed.multiChild)
                        }
                    }
                }
            }

            Spacer(GlanceModifier.height(6.dp))

            // 3. Quick-control bar: 100% inline actions without opening the app (+15 / +30 / Pause / Bedtime)
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Vertical.CenterVertically) {
                QuickControlButton(
                    label = context.getString(R.string.widget_req_plus15),
                    bg = PrimaryAction,
                    fg = BtnInk,
                    modifier = GlanceModifier.defaultWeight(),
                    action = actionRunCallback<ParentGrantTimeCallback>(
                        actionParametersOf(ParentGrantTimeCallback.STEPS to 1, ParentGrantTimeCallback.FAMILY_ID to (d.scopedFamilyId ?: ""))
                    )
                )
                Spacer(GlanceModifier.width(5.dp))
                QuickControlButton(
                    label = context.getString(R.string.widget_req_plus30),
                    bg = PrimaryAction,
                    fg = BtnInk,
                    modifier = GlanceModifier.defaultWeight(),
                    action = actionRunCallback<ParentGrantTimeCallback>(
                        actionParametersOf(ParentGrantTimeCallback.STEPS to 2, ParentGrantTimeCallback.FAMILY_ID to (d.scopedFamilyId ?: ""))
                    )
                )
                Spacer(GlanceModifier.width(5.dp))
                QuickControlButton(
                    label = context.getString(if (paused) R.string.widget_pause_end else R.string.tile_pause),
                    bg = if (paused) ActiveAction else CardBg,
                    fg = if (paused) PureWhite else Ink,
                    modifier = GlanceModifier.defaultWeight(),
                    action = actionRunCallback<ParentQuickActionCallback>(
                        actionParametersOf(
                            ParentQuickActionCallback.ACTION to if (paused) FamilyActions.Quick.PAUSE_END.name else FamilyActions.Quick.PAUSE_NOW.name,
                            ParentQuickActionCallback.FAMILY_ID to (d.scopedFamilyId ?: "")
                        )
                    )
                )
                if (wide) {
                    Spacer(GlanceModifier.width(5.dp))
                    QuickControlButton(
                        label = context.getString(if (bedtime) R.string.widget_parent_bedtime_end else R.string.widget_parent_bedtime_short),
                        bg = if (bedtime) ActiveAction else CardBg,
                        fg = if (bedtime) PureWhite else Ink,
                        modifier = GlanceModifier.defaultWeight(),
                        action = actionRunCallback<ParentQuickActionCallback>(
                            actionParametersOf(
                                ParentQuickActionCallback.ACTION to if (bedtime) FamilyActions.Quick.BEDTIME_END.name else FamilyActions.Quick.BEDTIME_NOW.name,
                                ParentQuickActionCallback.FAMILY_ID to (d.scopedFamilyId ?: "")
                            )
                        )
                    )
                }
            }
        }
    }

    @Composable
    private fun SosActiveBanner(context: Context) {
        Row(
            GlanceModifier.fillMaxWidth().background(UrgentBadge).cornerRadius(14.dp)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Vertical.CenterVertically
        ) {
            Text(
                context.getString(R.string.widget_parent_sos_ringing),
                style = TextStyle(color = PureWhite, fontSize = 13.sp, fontWeight = FontWeight.Bold),
                modifier = GlanceModifier.defaultWeight(),
                maxLines = 1
            )
            Spacer(GlanceModifier.width(6.dp))
            Box(
                GlanceModifier.background(PureWhite).cornerRadius(10.dp)
                    .padding(horizontal = 10.dp, vertical = 6.dp)
                    .clickable(actionRunCallback<ParentStopSosCallback>()),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    context.getString(R.string.sos101_action_stop),
                    style = TextStyle(color = UrgentBadge, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                )
            }
        }
    }

    /**
     * 4.0 (SOS 2.0): one active shared SOS incident on the parent's widget. Shows the child name
     * (family scope), time, latest responses per parent, competing/accepted primary claims, and
     * inline SEEN / CAN_GO / CANNOT_GO / GOING buttons via [Sos2RespondCallback].
     *
     * No precise location and no chat text here — those stay in the app by default.
     * All user-facing strings come from the existing HU/EN SOS2 resources via [Context.getString].
     */
    @Composable
    private fun SosIncidentCard(context: Context, incident: Sos2WidgetIncidentItem, showChild: Boolean) {
        val genericParent = context.getString(R.string.sos2_parent_generic)
        val prefix = if (showChild) "${incident.childName} · " else ""
        val timeText = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(incident.createdAt))
        val stateLabel = context.getString(
            if (incident.isActive) R.string.sos2_list_active else R.string.sos2_list_resolved
        )
        val title = prefix + "SOS · " + stateLabel

        // Latest response summary line.
        val responseLine = when (incident.responseSummary) {
            Sos2ResponseSummary.NO_RESPONSE -> context.getString(R.string.sos2_responses_empty)
            Sos2ResponseSummary.HAS_RESPONSES -> {
                incident.latestResponses.take(3).joinToString(" · ") { r ->
                    val who = r.senderAlias?.takeIf { it.isNotBlank() } ?: genericParent
                    val label = context.getString(Sos2WidgetStrings.forSummary(r.response))
                    "$who: $label"
                }
            }
        }

        // Primary claim line.
        val claimLine = when (incident.claimSummary) {
            Sos2ClaimSummary.NONE -> null
            Sos2ClaimSummary.PENDING_ONE -> context.getString(R.string.sos2_child_primary_pending_sub)
            Sos2ClaimSummary.COMPETING -> context.getString(R.string.sos2_primary_competing_title)
            Sos2ClaimSummary.ACCEPTED -> {
                val alias = incident.primaryAlias?.takeIf { it.isNotBlank() } ?: genericParent
                context.getString(R.string.sos2_primary_is, alias)
            }
        }

        Column(
            GlanceModifier.fillMaxWidth().background(UrgentBadge).cornerRadius(14.dp).padding(10.dp)
        ) {
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Vertical.CenterVertically) {
                Text(
                    title,
                    style = TextStyle(color = PureWhite, fontSize = 13.sp, fontWeight = FontWeight.Bold),
                    modifier = GlanceModifier.defaultWeight(),
                    maxLines = 1
                )
                Spacer(GlanceModifier.width(4.dp))
                Text(timeText, style = TextStyle(color = SoftWhite, fontSize = 11.sp))
            }
            Spacer(GlanceModifier.height(3.dp))
            Text(
                responseLine,
                style = TextStyle(color = SoftWhite, fontSize = 11.sp),
                maxLines = 2
            )
            if (claimLine != null) {
                Spacer(GlanceModifier.height(2.dp))
                Text(
                    claimLine,
                    style = TextStyle(color = SoftWhite, fontSize = 11.sp, fontWeight = FontWeight.Medium),
                    maxLines = 2
                )
            }

            // Inline response buttons — only for active incidents.
            if (incident.isActive) {
                Spacer(GlanceModifier.height(6.dp))
                Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Vertical.CenterVertically) {
                    SosResponseButton(context, incident, SosResponse.SEEN, modifier = GlanceModifier.defaultWeight())
                    Spacer(GlanceModifier.width(4.dp))
                    SosResponseButton(context, incident, SosResponse.CAN_GO, modifier = GlanceModifier.defaultWeight())
                    Spacer(GlanceModifier.width(4.dp))
                    SosResponseButton(context, incident, SosResponse.GOING, modifier = GlanceModifier.defaultWeight())
                    Spacer(GlanceModifier.width(4.dp))
                    SosResponseButton(context, incident, SosResponse.CANNOT_GO, modifier = GlanceModifier.defaultWeight())
                }
            }
        }
    }

    @Composable
    private fun SosResponseButton(
        context: Context,
        incident: Sos2WidgetIncidentItem,
        response: SosResponse,
        modifier: GlanceModifier
    ) {
        Box(
            modifier.background(PureWhite).cornerRadius(8.dp).padding(vertical = 5.dp)
                .clickable(
                    actionRunCallback<Sos2RespondCallback>(
                        actionParametersOf(
                            Sos2RespondCallback.INCIDENT_ID to incident.incidentId,
                            Sos2RespondCallback.RESPONSE to response.name,
                            Sos2RespondCallback.FAMILY_ID to (incident.familyId ?: "")
                        )
                    )
                ),
            contentAlignment = Alignment.Center
        ) {
            Text(
                context.getString(Sos2WidgetStrings.forButton(response)),
                style = TextStyle(color = UrgentBadge, fontSize = 10.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center),
                maxLines = 1
            )
        }
    }

    @Composable
    private fun RequestBlock(context: Context, item: ParentWidgetRequestItem, showChild: Boolean) {
        val req = item.request
        val timeText = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(req.requestedAt))
        val prefix = if (showChild) "${item.childName} · " else ""
        val title = if (req.isProtectionPause) {
            prefix + context.getString(R.string.widget_parent_pause_req_title)
        } else {
            prefix + context.getString(R.string.widget_parent_time_req_title, req.minutes)
        }
        val reasonText = req.reason?.let { context.getString(SyncNotifications.reasonRes(it)) }

        Column(
            GlanceModifier.fillMaxWidth().background(RequestBg).cornerRadius(14.dp).padding(10.dp)
        ) {
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.Vertical.CenterVertically) {
                Text(
                    title,
                    style = TextStyle(color = Ink, fontSize = 13.sp, fontWeight = FontWeight.Bold),
                    modifier = GlanceModifier.defaultWeight(),
                    maxLines = 1
                )
                Spacer(GlanceModifier.width(4.dp))
                Text(timeText, style = TextStyle(color = Muted, fontSize = 11.sp))
            }
            if (req.isProtectionPause) {
                Spacer(GlanceModifier.height(2.dp))
                Text(
                    context.getString(R.string.pause_request_turns_off_protection),
                    style = TextStyle(color = Sunset, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                )
            } else if (reasonText != null) {
                Spacer(GlanceModifier.height(2.dp))
                Text(reasonText, style = TextStyle(color = Muted, fontSize = 11.sp), maxLines = 1)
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
                                answerParams(item.familyId, req.id, approve = true, minutes = if (req.isProtectionPause) 0 else req.minutes)
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(approveLabel, style = TextStyle(color = BtnInk, fontSize = 12.sp, fontWeight = FontWeight.Bold), maxLines = 1)
                }
                if (!req.isProtectionPause && req.minutes != 15) {
                    Spacer(GlanceModifier.width(6.dp))
                    Box(
                        GlanceModifier.background(CardBg).cornerRadius(10.dp).padding(horizontal = 10.dp, vertical = 7.dp)
                            .clickable(
                                actionRunCallback<ParentAnswerRequestCallback>(
                                    answerParams(item.familyId, req.id, approve = true, minutes = 15)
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
                                answerParams(item.familyId, req.id, approve = false, minutes = 0)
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
    private fun ProtectionIssueRow(context: Context, issue: ParentWidgetProtectionIssue, showChild: Boolean) {
        val prefix = if (showChild) "${issue.childName} · " else ""
        val label = prefix + context.getString(
            if (issue.isOff) R.string.widget_parent_protection_off else R.string.widget_parent_protection_stopped
        )
        val btnLabel = context.getString(
            if (issue.isOff) R.string.widget_parent_protection_enable else R.string.widget_parent_protection_resend
        )
        Row(
            GlanceModifier.fillMaxWidth().background(RequestBg).cornerRadius(12.dp)
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Vertical.CenterVertically
        ) {
            Text("●", style = TextStyle(color = Sunset, fontSize = 10.sp))
            Spacer(GlanceModifier.width(6.dp))
            Text(
                label,
                style = TextStyle(color = Ink, fontSize = 12.sp, fontWeight = FontWeight.Medium),
                modifier = GlanceModifier.defaultWeight(),
                maxLines = 1
            )
            Spacer(GlanceModifier.width(6.dp))
            Box(
                GlanceModifier.background(ApproveBtn).cornerRadius(9.dp)
                    .padding(horizontal = 10.dp, vertical = 5.dp)
                    .clickable(
                        actionRunCallback<ParentEnableProtectionCallback>(
                            actionParametersOf(ParentEnableProtectionCallback.FAMILY_ID to (issue.familyId ?: ""))
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(btnLabel, style = TextStyle(color = BtnInk, fontSize = 11.sp, fontWeight = FontWeight.Bold), maxLines = 1)
            }
        }
    }

    @Composable
    private fun AlertRow(context: Context, item: ParentWidgetAlertItem, showChild: Boolean) {
        val signal = item.signal
        val prefix = if (showChild) "${item.childName} · " else ""
        val label = prefix + context.getString(SyncNotifications.signalRes(signal.category))
        val timeText = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(signal.atMillis))
        val dotColor = when {
            signal.category == SignalCategory.SOS || signal.severity == Severity.HIGH -> UrgentBadge
            signal.severity == Severity.MEDIUM -> Sunset
            else -> Mint
        }
        val openAction = actionStartActivity(
            navIntent(context, SyncNotifications.DEST_SIGNALS, item.familyId, signalAt = signal.atMillis)
        )
        Row(
            GlanceModifier.fillMaxWidth().background(CardBg).cornerRadius(12.dp)
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.Vertical.CenterVertically
        ) {
            Row(
                GlanceModifier.defaultWeight().clickable(openAction),
                verticalAlignment = Alignment.Vertical.CenterVertically
            ) {
                Text("●", style = TextStyle(color = dotColor, fontSize = 10.sp))
                Spacer(GlanceModifier.width(7.dp))
                Text(
                    label,
                    style = TextStyle(
                        color = Ink,
                        fontSize = 12.sp,
                        fontWeight = if (item.isUnread || signal.category == SignalCategory.SOS) FontWeight.Bold else FontWeight.Medium
                    ),
                    modifier = GlanceModifier.defaultWeight(),
                    maxLines = 1
                )
                Spacer(GlanceModifier.width(4.dp))
                Text(timeText, style = TextStyle(color = Muted, fontSize = 11.sp))
            }
            if (item.isUnread) {
                Spacer(GlanceModifier.width(6.dp))
                Box(
                    GlanceModifier.background(AckBtn).cornerRadius(8.dp)
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                        .clickable(
                            actionRunCallback<ParentAckSignalCallback>(
                                actionParametersOf(
                                    ParentAckSignalCallback.FAMILY_ID to (item.familyId ?: ""),
                                    ParentAckSignalCallback.AT_MILLIS to signal.atMillis
                                )
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text("✓", style = TextStyle(color = Ink, fontSize = 11.sp, fontWeight = FontWeight.Bold))
                }
            }
        }
    }

    /** 3.7.6: "Bence · Megérkeztem · Iskola" with the time; a tap opens "Hol van?". */
    @Composable
    private fun CheckInRow(context: Context, item: ParentWidgetCheckInItem, showChild: Boolean) {
        val c = item.checkIn
        val label = listOfNotNull(
            item.childName.takeIf { showChild },
            context.getString(SyncNotifications.checkInRes(c.kind)),
            c.place
        ).joinToString(" · ")
        Row(
            GlanceModifier.fillMaxWidth().background(CardBg).cornerRadius(14.dp)
                .padding(horizontal = 10.dp, vertical = 9.dp)
                .clickable(actionStartActivity(navIntent(context, SyncNotifications.DEST_LOCATION, item.familyId))),
            verticalAlignment = Alignment.Vertical.CenterVertically
        ) {
            Text("✓", style = TextStyle(color = Mint, fontSize = 12.sp, fontWeight = FontWeight.Bold))
            Spacer(GlanceModifier.width(7.dp))
            Text(
                label,
                style = TextStyle(color = Ink, fontSize = 12.sp, fontWeight = FontWeight.Medium),
                modifier = GlanceModifier.defaultWeight(),
                maxLines = 1
            )
            Spacer(GlanceModifier.width(4.dp))
            Text(
                SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(c.atMillis)),
                style = TextStyle(color = Muted, fontSize = 11.sp)
            )
        }
    }

    @Composable
    private fun QuickControlButton(
        label: String,
        bg: androidx.glance.unit.ColorProvider,
        fg: androidx.glance.unit.ColorProvider,
        modifier: GlanceModifier,
        action: androidx.glance.action.Action
    ) {
        Box(
            modifier.background(bg).cornerRadius(12.dp).padding(vertical = 8.dp).clickable(action),
            contentAlignment = Alignment.Center
        ) {
            Text(
                label,
                style = TextStyle(color = fg, fontSize = 12.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center),
                maxLines = 1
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
        private val COMPACT = DpSize(240.dp, 130.dp)
        private val TALL = DpSize(240.dp, 210.dp)

        private fun c(day: Long, night: Long) = ColorProvider(Color(day), Color(night))
        private val Surface = c(0xFFF8F6EE, 0xFF0E1310)
        private val CardBg = c(0xFFEFE8DA, 0xFF1B241E)
        private val RequestBg = c(0xFFE9DFCD, 0xFF232F27)
        private val AckBtn = c(0xFFDED3BE, 0xFF2E3D33)
        private val PrimaryAction = c(0xFF3F5034, 0xFF2B3E2F)
        private val ApproveBtn = c(0xFF3F5034, 0xFF3A5A40)
        private val ActiveAction = c(0xFFC96F4F, 0xFFA8543A)
        private val RequestBadge = c(0xFF3F5034, 0xFF3A5A40)
        private val UrgentBadge = c(0xFFC94A35, 0xFFC94A35)
        private val Ink = c(0xFF2E3A2F, 0xFFF1EDE3)
        private val BtnInk = c(0xFFF8F6EE, 0xFFF1EDE3)
        private val PureWhite = c(0xFFFFFFFF, 0xFFFFFFFF)
        private val SoftWhite = c(0xFFEBE7DF, 0xFFEBE7DF)
        private val Muted = c(0xFF4A574A, 0xFFBDBAB0)
        private val Mint = c(0xFF3F5034, 0xFFA3B58F)
        private val Sunset = c(0xFF8A5A12, 0xFFE2B56A)

        internal fun answerParams(familyId: String?, requestId: Long, approve: Boolean, minutes: Int): ActionParameters =
            actionParametersOf(
                ParentAnswerRequestCallback.FAMILY_ID to (familyId ?: ""),
                ParentAnswerRequestCallback.REQUEST_ID to requestId,
                ParentAnswerRequestCallback.APPROVE to approve,
                ParentAnswerRequestCallback.MINUTES to minutes
            )

        internal fun runInChildScope(familyId: String?, block: () -> Unit) {
            val fid = familyId?.takeIf { it.isNotBlank() }
            val household = FamilySync.household()
            if (fid != null && fid in household.familyIds) {
                HouseholdScope.run(HouseholdScope.Scope(fid, household.slotOf(fid))) { block() }
            } else {
                block()
            }
        }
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
        val familyId = parameters[FAMILY_ID]
        withContext(Dispatchers.IO) {
            ParentAlertsWidget.runInChildScope(familyId) {
                FamilyActions.answer(id, approve, minutes)
                FamilyStore.commitNow()
            }
            runCatching { NotificationManagerCompat.from(app).cancel(id.toInt()) }
        }
        SafeFrameWidget.updateAllNow(app)
        withContext(Dispatchers.IO) {
            runCatching { FamilySync.flushOnly() }
        }
    }

    companion object {
        val FAMILY_ID = ActionParameters.Key<String>("family_id")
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
            // 3.7.6: a widget set to one child acts on that child (empty / absent = the selected one).
            ParentAlertsWidget.runInChildScope(parameters[FAMILY_ID]) {
                val baseNow = System.currentTimeMillis()
                repeat(steps) { idx ->
                    FamilyActions.quick(FamilyActions.Quick.PLUS_15, now = baseNow + idx)
                }
                FamilyStore.commitNow()
            }
        }
        SafeFrameWidget.updateAllNow(app)
        withContext(Dispatchers.IO) {
            runCatching { FamilySync.flushOnly() }
        }
    }

    companion object {
        val STEPS = ActionParameters.Key<Int>("steps")
        val FAMILY_ID = ActionParameters.Key<String>("family_id")
    }
}

/** Toggles Pause / Bedtime directly from the parent widget without opening the app. */
class ParentQuickActionCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext
        FamilyStore.init(app)
        FamilySync.init(app)
        if (FamilyStore.state.value.role != DeviceRole.PARENT || !FamilySync.isPaired) return
        val action = FamilyActions.Quick.entries.firstOrNull { it.name == parameters[ACTION] } ?: return
        withContext(Dispatchers.IO) {
            ParentAlertsWidget.runInChildScope(parameters[FAMILY_ID]) {
                FamilyActions.quick(action)
                FamilyStore.commitNow()
            }
        }
        SafeFrameWidget.updateAllNow(app)
        withContext(Dispatchers.IO) {
            runCatching { FamilySync.flushOnly() }
        }
    }

    companion object {
        val ACTION = ActionParameters.Key<String>("action")
        val FAMILY_ID = ActionParameters.Key<String>("family_id")
    }
}

/** Restores screen protection, keyboard warnings and the saved limits directly from the parent widget. */
class ParentEnableProtectionCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext
        FamilyStore.init(app)
        FamilySync.init(app)
        if (FamilyStore.state.value.role != DeviceRole.PARENT || !FamilySync.isPaired) return
        val familyId = parameters[FAMILY_ID]
        withContext(Dispatchers.IO) {
            ParentAlertsWidget.runInChildScope(familyId) {
                FamilyActions.resumeAllProtection()
                FamilyStore.commitNow()
            }
        }
        SafeFrameWidget.updateAllNow(app)
        withContext(Dispatchers.IO) {
            runCatching { FamilySync.flushOnly() }
        }
    }

    companion object {
        val FAMILY_ID = ActionParameters.Key<String>("family_id")
    }
}

/** Marks an alert (and older alerts for that child) as read directly in the parent widget. */
class ParentAckSignalCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext
        FamilyStore.init(app)
        FamilySync.init(app)
        if (FamilyStore.state.value.role != DeviceRole.PARENT) return
        val atMillis = parameters[AT_MILLIS] ?: return
        val familyId = parameters[FAMILY_ID]
        withContext(Dispatchers.IO) {
            ParentAlertsWidget.runInChildScope(familyId) {
                FamilyStore.update { s ->
                    if (atMillis > s.signalsSeenAt) s.copy(signalsSeenAt = atMillis) else s
                }
                FamilyStore.commitNow()
            }
            runCatching { NotificationManagerCompat.from(app).cancel((atMillis % Int.MAX_VALUE).toInt()) }
        }
        SafeFrameWidget.updateAllNow(app)
    }

    companion object {
        val FAMILY_ID = ActionParameters.Key<String>("family_id")
        val AT_MILLIS = ActionParameters.Key<Long>("at_millis")
    }
}

/** Marks all unread alerts read across every child in the household without opening the app. */
class ParentAckAllSignalsCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext
        FamilyStore.init(app)
        FamilySync.init(app)
        if (FamilyStore.state.value.role != DeviceRole.PARENT) return
        val only = parameters[FAMILY_ID]?.takeIf { it.isNotBlank() }
        withContext(Dispatchers.IO) {
            val h = FamilySync.household()
            if (only != null && only in h.familyIds) {
                // 3.7.6: a widget set to one child marks only that child's alerts read.
                ParentAlertsWidget.runInChildScope(only) {
                    FamilyStore.update { s ->
                        val newest = s.signals.maxOfOrNull { it.atMillis } ?: s.signalsSeenAt
                        if (newest > s.signalsSeenAt) s.copy(signalsSeenAt = newest) else s
                    }
                    FamilyStore.commitNow()
                }
            } else if (h.familyIds.isEmpty()) {
                FamilyStore.update { s ->
                    val newest = s.signals.maxOfOrNull { it.atMillis } ?: s.signalsSeenAt
                    if (newest > s.signalsSeenAt) s.copy(signalsSeenAt = newest) else s
                }
                FamilyStore.commitNow()
            } else {
                FamilySync.forEachFamily {
                    FamilyStore.update { s ->
                        val newest = s.signals.maxOfOrNull { it.atMillis } ?: s.signalsSeenAt
                        if (newest > s.signalsSeenAt) s.copy(signalsSeenAt = newest) else s
                    }
                    FamilyStore.commitNow()
                }
            }
        }
        SafeFrameWidget.updateAllNow(app)
    }

    companion object {
        val FAMILY_ID = ActionParameters.Key<String>("family_id")
    }
}

/** Immediately silences an active 5-second SOS alarm right from the parent widget. */
class ParentStopSosCallback : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val app = context.applicationContext
        SosAlertController.stop(app)
        SafeFrameWidget.updateAllNow(app)
    }
}

class ParentAlertsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ParentAlertsWidget()

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        ParentWidgetPrefs.choices(context).remove(appWidgetIds)
    }
}
