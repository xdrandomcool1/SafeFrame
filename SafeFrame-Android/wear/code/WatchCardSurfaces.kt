package com.childsafety.engine.watch

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.material.ChipColors
import androidx.wear.protolayout.material.CircularProgressIndicator
import androidx.wear.protolayout.material.CompactChip
import androidx.wear.protolayout.material.ProgressIndicatorColors
import androidx.wear.protolayout.material.Text
import androidx.wear.protolayout.material.Typography
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.NoDataComplicationData
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import com.childsafety.engine.core.watch.WatchGlance
import com.childsafety.engine.core.watch.WatchProtection
import com.childsafety.engine.core.watch.WatchSnapshot
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

private fun clock(minutes: Int) = "%d:%02d".format(minutes / 60, minutes % 60)

// --- 4.0 (SOS 2.0): locale-neutral contract fields → localised display strings (tile context) ---

/** String resource for a SosResponse enum name as displayed in a summary (third person). */
private fun sosResponseLabelRes(name: String?): Int = when (name) {
    "SEEN" -> R.string.sos_response_label_seen
    "CAN_GO" -> R.string.sos_response_label_can_go
    "CANNOT_GO" -> R.string.sos_response_label_cannot_go
    "GOING" -> R.string.sos_response_label_going
    else -> R.string.sos_response_label_seen
}

/** Builds the response summary from locale-neutral WatchGlance fields; null = no response yet. */
private fun sosResponseSummary(context: Context, g: WatchGlance): String? {
    if (g.sosResponseCount <= 0 || g.sosLatestResponseName == null) return null
    val alias = g.sosLatestResponseAlias?.takeIf { it.isNotBlank() }
        ?: context.getString(R.string.sos_parent_generic)
    val label = context.getString(sosResponseLabelRes(g.sosLatestResponseName))
    return context.getString(R.string.sos_response_summary, g.sosResponseCount, alias, label)
}

/** True when the claim state is COMPETING. */
private fun sosHasCompetingClaims(g: WatchGlance): Boolean =
    g.sosClaimStateName == "COMPETING" || g.sosCompetingCount >= 2

/** The one big figure; "–" when the phone does not know it (never a made-up 0). */
private fun big(g: WatchGlance): String = when (g.kind) {
    WatchGlance.Kind.TIME_REQUEST -> "+${g.minutes}"
    WatchGlance.Kind.USED -> g.minutes?.let(::clock)
    WatchGlance.Kind.PAUSE_REQUEST -> "II"
    WatchGlance.Kind.SOS_ACTIVE -> "SOS"
    else -> g.minutes?.toString()
} ?: "–"

private fun caption(context: Context, g: WatchGlance, s: WatchSnapshot): String = when (g.kind) {
    WatchGlance.Kind.TIME_REQUEST -> context.getString(R.string.asks, s.childName, g.minutes ?: 0)
    WatchGlance.Kind.PAUSE_REQUEST -> context.getString(R.string.asks_pause, s.childName)
    WatchGlance.Kind.SOS_ACTIVE -> {
        val name = s.sosChildName?.takeIf { it.isNotBlank() }
        if (name != null && s.isParent) context.getString(R.string.sos_active_child, name)
        else context.getString(R.string.sos_active_title)
    }
    WatchGlance.Kind.LEFT -> context.getString(R.string.minutes_left)
    WatchGlance.Kind.USED -> if (s.isParent) s.childName else context.getString(R.string.used_today)
    else -> context.getString(R.string.no_data)
}

/** Second line: what a request means, more requests waiting, a protection problem, or the rest time. */
private fun status(context: Context, g: WatchGlance): String? = when {
    g.kind == WatchGlance.Kind.SOS_ACTIVE -> sosResponseSummary(context, g) ?: context.getString(R.string.sos_no_response)
    g.kind == WatchGlance.Kind.PAUSE_REQUEST -> context.getString(R.string.asks_pause_sub)
    g.openRequests > 1 -> context.getString(R.string.open_requests, g.openRequests)
    g.protection == WatchProtection.STOPPED -> context.getString(R.string.protection_stopped)
    g.protection == WatchProtection.OFF -> context.getString(R.string.protection_off)
    g.resting && g.restMinute != null -> context.getString(R.string.rest_until, clock(g.restMinute!!))
    g.restMinute != null -> context.getString(R.string.rest_from, clock(g.restMinute!!))
    g.protection == WatchProtection.RUNNING -> context.getString(R.string.protection_running)
    else -> null
}

private const val MINT = 0xFF2EE6B8.toInt()
private const val TRACK = 0x26FFFFFF
private const val WHITE = 0xFFFFFFFF.toInt()
private const val INK = 0xFF1B1640.toInt()
private const val SECONDARY = 0xB3FFFFFF.toInt()

/**
 * Tile: the time ring with today's number, then protection / rest time, and one button that opens
 * what the watch app already does: the child's minute picker, or the parent's answer buttons. A
 * request is never answered from the tile itself, so a stray tap grants nothing. Redrawn when the
 * phone pushes a new state.
 */
class SafeFrameTileService : TileService() {

    override fun onTileRequest(request: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        val s = WatchStore.load(this)
        val g = WatchGlance.of(s, System.currentTimeMillis())
        val content: LayoutElementBuilders.LayoutElement = if (s == null || g.kind == WatchGlance.Kind.NO_DATA) {
            text(getString(if (s == null) R.string.waiting else R.string.not_paired), Typography.TYPOGRAPHY_CAPTION1, WHITE, lines = 3)
        } else {
            face(request, s, g)
        }
        val root = LayoutElementBuilders.Box.Builder()
            .setWidth(expand()).setHeight(expand())
            .setModifiers(ModifiersBuilders.Modifiers.Builder().setClickable(open("open", pick = false)).build())
            .addContent(content)
            .build()
        return Futures.immediateFuture(
            TileBuilders.Tile.Builder()
                .setResourcesVersion(RESOURCES)
                .setFreshnessIntervalMillis(30 * 60_000L)
                .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(root))
                .build()
        )
    }

    private fun face(request: RequestBuilders.TileRequest, s: WatchSnapshot, g: WatchGlance): LayoutElementBuilders.LayoutElement {
        val column = LayoutElementBuilders.Column.Builder()
            .addContent(text(big(g), Typography.TYPOGRAPHY_DISPLAY2, if (g.kind == WatchGlance.Kind.SOS_ACTIVE) 0xFFFF4D6D.toInt() else WHITE))
            .addContent(text(caption(this, g, s), Typography.TYPOGRAPHY_CAPTION1, WHITE))
        status(this, g)?.let { column.addContent(text(it, Typography.TYPOGRAPHY_CAPTION2, SECONDARY, lines = 2)) }
        // 4.0: competing claims get a warning line on the tile.
        if (g.kind == WatchGlance.Kind.SOS_ACTIVE && sosHasCompetingClaims(g)) {
            column.addContent(text(getString(R.string.sos_competing_claims), Typography.TYPOGRAPHY_CAPTION2, 0xFFFF4D6D.toInt(), lines = 1))
        }
        val waiting = s.pendingId != null
        val button = when {
            // 4.0: an active SOS opens the watch app (where the response chips live), never a quick action.
            g.kind == WatchGlance.Kind.SOS_ACTIVE -> chip(request, R.string.answer, "open", pick = false)
            s.isParent && waiting -> chip(request, R.string.answer, "answer", pick = false)
            !s.isParent && !waiting && g.kind != WatchGlance.Kind.UNKNOWN -> chip(request, R.string.request_short, "pick", pick = true)
            else -> null
        }
        button?.let {
            column.addContent(LayoutElementBuilders.Spacer.Builder().setHeight(dp(6f)).build()).addContent(it)
        }
        val box = LayoutElementBuilders.Box.Builder().setWidth(expand()).setHeight(expand())
        // No ring without a limit or without today's number: an empty one would read as "0 used".
        g.progress?.let {
            box.addContent(
                CircularProgressIndicator.Builder()
                    .setProgress(it)
                    .setCircularProgressIndicatorColors(ProgressIndicatorColors(argb(MINT), argb(TRACK)))
                    .build()
            )
        }
        return box.addContent(
            LayoutElementBuilders.Box.Builder()
                .setModifiers(
                    ModifiersBuilders.Modifiers.Builder()
                        .setPadding(ModifiersBuilders.Padding.Builder().setStart(dp(26f)).setEnd(dp(26f)).build()).build()
                )
                .addContent(column.build()).build()
        ).build()
    }

    private fun text(value: String, typography: Int, color: Int, lines: Int = 1) =
        Text.Builder(this, value).setTypography(typography).setColor(argb(color)).setMaxLines(lines).build()

    private fun chip(request: RequestBuilders.TileRequest, label: Int, id: String, pick: Boolean) =
        CompactChip.Builder(this, getString(label), open(id, pick), request.deviceConfiguration)
            .setChipColors(ChipColors(argb(MINT), argb(INK))).build()

    private fun open(id: String, pick: Boolean): ModifiersBuilders.Clickable {
        val activity = ActionBuilders.AndroidActivity.Builder().setPackageName(packageName).setClassName(WatchActivity::class.java.name)
        if (pick) activity.addKeyToExtraMapping(WatchActivity.EXTRA_PICK, ActionBuilders.booleanExtra(true))
        return ModifiersBuilders.Clickable.Builder().setId(id)
            .setOnClick(ActionBuilders.LaunchAction.Builder().setAndroidActivity(activity.build()).build())
            .build()
    }

    override fun onTileResourcesRequest(request: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> =
        Futures.immediateFuture(ResourceBuilders.Resources.Builder().setVersion(RESOURCES).build())

    private companion object {
        const val RESOURCES = "1"
    }
}

/**
 * Complication: minutes left (child), used or the waiting request (parent). Not known, not paired or
 * not from today: [NoDataComplicationData], never a 0.
 */
class MinutesComplicationService : SuspendingComplicationDataSourceService() {

    override fun getPreviewData(type: ComplicationType): ComplicationData? {
        val now = System.currentTimeMillis()
        val s = WatchSnapshot(isParent = false, paired = true, childName = "Bence", usedMinutes = 85, limitMinutes = 120, leftMinutes = 35, updatedAt = now)
        return data(type, s, WatchGlance.of(s, now))
    }

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? {
        val s = WatchStore.load(this) ?: return NoDataComplicationData()
        return data(request.complicationType, s, WatchGlance.of(s, System.currentTimeMillis())) ?: NoDataComplicationData()
    }

    private fun data(type: ComplicationType, s: WatchSnapshot, g: WatchGlance): ComplicationData? {
        if (!g.hasNumber) return null
        val text = PlainComplicationText.Builder(big(g)).build()
        val description = PlainComplicationText.Builder("${big(g)} ${caption(this, g, s)}").build()
        val title = PlainComplicationText.Builder(
            getString(
                when (g.kind) {
                    WatchGlance.Kind.LEFT -> R.string.minutes
                    WatchGlance.Kind.TIME_REQUEST -> R.string.asks_short
                    else -> R.string.today
                }
            )
        ).build()
        val tap = PendingIntent.getActivity(this, 0, Intent(this, WatchActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return when (type) {
            ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(text, description).setTitle(title).setTapAction(tap).build()
            // A range needs a limit; without one a face with this slot shows no data.
            ComplicationType.RANGED_VALUE -> g.progress?.let { used ->
                // The child's arc empties with the time left, the parent's fills with the time used.
                val value = if (g.kind == WatchGlance.Kind.LEFT) 1f - used else used
                RangedValueComplicationData.Builder(value, 0f, 1f, description).setText(text).setTitle(title).setTapAction(tap).build()
            }
            else -> null
        }
    }
}
