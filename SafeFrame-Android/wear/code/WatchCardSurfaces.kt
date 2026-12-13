package com.childsafety.engine.watch

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.material.CircularProgressIndicator
import androidx.wear.protolayout.material.ProgressIndicatorColors
import androidx.wear.protolayout.material.Text
import androidx.wear.protolayout.material.Typography
import androidx.wear.protolayout.material.layouts.EdgeContentLayout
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
import com.childsafety.engine.core.watch.WatchSnapshot
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/** What the tile and the complication show, for both roles. */
private data class Glance(val big: String, val caption: String, val value: Float, val max: Float)

private fun clock(minutes: Int) = "%d:%02d".format(minutes / 60, minutes % 60)

private fun glance(context: Context, s: WatchSnapshot): Glance {
    val pending = s.pendingMinutes
    val left = s.leftMinutes
    return when {
        s.isParent && pending != null -> Glance("+$pending", context.getString(R.string.asks, s.childName, pending), s.usedMinutes.toFloat(), s.limitMinutes.toFloat())
        s.isParent -> Glance(clock(s.usedMinutes), s.childName, s.usedMinutes.toFloat(), s.limitMinutes.toFloat())
        left != null -> Glance("$left", context.getString(R.string.minutes_left), left.toFloat(), s.limitMinutes.toFloat())
        else -> Glance(clock(s.usedMinutes), context.getString(R.string.used_today), 0f, 0f)
    }
}

private const val MINT = 0xFF2EE6B8.toInt()
private const val TRACK = 0x26FFFFFF
private const val WHITE = 0xFFFFFFFF.toInt()
private const val SECONDARY = 0xB3FFFFFF.toInt()

/** Tile: the time ring with today's number; tap opens the app. Redrawn when the phone pushes. */
class SafeFrameTileService : TileService() {

    override fun onTileRequest(request: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> {
        val s = WatchStore.load(this)
        val content: LayoutElementBuilders.LayoutElement = if (s == null || !s.paired) {
            Text.Builder(this, getString(if (s == null) R.string.waiting else R.string.not_paired))
                .setTypography(Typography.TYPOGRAPHY_CAPTION1).setColor(argb(WHITE)).setMaxLines(3).build()
        } else {
            val g = glance(this, s)
            EdgeContentLayout.Builder(request.deviceConfiguration)
                .setEdgeContent(
                    CircularProgressIndicator.Builder()
                        .setProgress(s.progress)
                        .setCircularProgressIndicatorColors(ProgressIndicatorColors(argb(MINT), argb(TRACK)))
                        .build()
                )
                .setPrimaryLabelTextContent(Text.Builder(this, getString(R.string.app_name)).setTypography(Typography.TYPOGRAPHY_CAPTION1).setColor(argb(SECONDARY)).build())
                .setContent(Text.Builder(this, g.big).setTypography(Typography.TYPOGRAPHY_DISPLAY1).setColor(argb(WHITE)).build())
                .setSecondaryLabelTextContent(Text.Builder(this, g.caption).setTypography(Typography.TYPOGRAPHY_CAPTION2).setColor(argb(SECONDARY)).setMaxLines(2).build())
                .build()
        }
        val open = ModifiersBuilders.Clickable.Builder()
            .setId("open")
            .setOnClick(
                ActionBuilders.LaunchAction.Builder().setAndroidActivity(
                    ActionBuilders.AndroidActivity.Builder().setPackageName(packageName).setClassName(WatchActivity::class.java.name).build()
                ).build()
            ).build()
        val root = LayoutElementBuilders.Box.Builder()
            .setWidth(expand()).setHeight(expand())
            .setModifiers(ModifiersBuilders.Modifiers.Builder().setClickable(open).build())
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

    override fun onTileResourcesRequest(request: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> =
        Futures.immediateFuture(ResourceBuilders.Resources.Builder().setVersion(RESOURCES).build())

    private companion object {
        const val RESOURCES = "1"
    }
}

/** Complication: minutes left (child) or used / the pending request (parent). */
class MinutesComplicationService : SuspendingComplicationDataSourceService() {

    override fun getPreviewData(type: ComplicationType): ComplicationData? = data(
        type, WatchSnapshot(isParent = false, paired = true, childName = "Bence", usedMinutes = 85, limitMinutes = 120, leftMinutes = 35)
    )

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? =
        WatchStore.load(this)?.takeIf { it.paired }?.let { data(request.complicationType, it) } ?: NoDataComplicationData()

    private fun data(type: ComplicationType, s: WatchSnapshot): ComplicationData? {
        val g = glance(this, s)
        val description = PlainComplicationText.Builder("${g.big} ${g.caption}").build()
        val tap = PendingIntent.getActivity(this, 0, Intent(this, WatchActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val max = g.max.coerceAtLeast(1f)
        return when (type) {
            ComplicationType.SHORT_TEXT -> ShortTextComplicationData.Builder(PlainComplicationText.Builder(g.big).build(), description)
                .setTitle(PlainComplicationText.Builder(getString(R.string.minutes)).build())
                .setTapAction(tap)
                .build()
            ComplicationType.RANGED_VALUE -> RangedValueComplicationData.Builder(g.value.coerceIn(0f, max), 0f, max, description)
                .setText(PlainComplicationText.Builder(g.big).build())
                .setTapAction(tap)
                .build()
            else -> null
        }
    }
}
