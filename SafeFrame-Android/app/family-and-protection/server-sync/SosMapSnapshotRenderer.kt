package com.childsafety.engine.sync

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import com.childsafety.engine.BuildConfig
import com.childsafety.engine.family.ChildLocation
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.tan

/**
 * 3.7.2: Pure Web Mercator tile math for rendering the parent's SOS notification map preview
 * (OpenStreetMap standard tiles, zero API key). Kept framework-free so unit tests verify it.
 */
object SosMapTiles {
    const val ZOOM = 16
    const val TILE_PX = 256
    const val OUT_WIDTH = 720
    const val OUT_HEIGHT = 380

    data class TileCoord(val x: Double, val y: Double)

    /** Exact fractional slippy-map tile coordinates at [zoom] for WGS84 `(lat, lon)`. */
    fun latLonToTile(lat: Double, lon: Double, zoom: Int = ZOOM): TileCoord {
        val clampedLat = lat.coerceIn(-85.05112878, 85.05112878)
        val n = (1 shl zoom).toDouble()
        val x = (lon + 180.0) / 360.0 * n
        val latRad = clampedLat * PI / 180.0
        val y = (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * n
        return TileCoord(x, y)
    }

    fun wrapTileX(x: Int, zoom: Int = ZOOM): Int {
        val n = 1 shl zoom
        return ((x % n) + n) % n
    }

    fun tileUrl(zoom: Int, x: Int, y: Int): String =
        "https://tile.openstreetmap.org/$zoom/$x/$y.png"
}

/**
 * 3.7.2: Renders a crisp `720×380` map preview bitmap for the expandable SOS notification.
 * - [renderInstant] draws an immediate 0 ms stylized dark-forest radar/map card so the SOS
 *   notification and alarm never wait on the network.
 * - [renderWithOsmTiles] composites real OpenStreetMap tiles (reusing osmdroid's cache when
 *   available, otherwise fetching over HTTPS with a short 2.5 s timeout) and paints the child's
 *   accuracy circle, pin marker, place/coordinates pill and `© OpenStreetMap` attribution.
 */
object SosMapSnapshotRenderer {

    fun renderInstant(
        location: ChildLocation,
        childName: String,
        placeName: String?,
        motionSummary: String?
    ): Bitmap {
        val bmp = Bitmap.createBitmap(SosMapTiles.OUT_WIDTH, SosMapTiles.OUT_HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawFallbackBackdrop(canvas)
        drawPinAndCaption(canvas, location, childName, placeName, motionSummary, hasOsmTiles = false)
        return bmp
    }

    fun renderWithOsmTiles(
        context: Context,
        location: ChildLocation,
        childName: String,
        placeName: String?,
        motionSummary: String?
    ): Bitmap {
        val app = context.applicationContext
        val center = SosMapTiles.latLonToTile(location.latitude, location.longitude, SosMapTiles.ZOOM)
        val baseX = floor(center.x).toInt()
        val baseY = floor(center.y).toInt()
        val maxTile = (1 shl SosMapTiles.ZOOM) - 1

        // 3x2 grid closest to the fractional center Y covers 720x380 cleanly with only 6 tiles.
        val rowOffsets = if ((center.y - baseY) < 0.5) intArrayOf(-1, 0) else intArrayOf(0, 1)
        val colOffsets = intArrayOf(-1, 0, 1)
        val targets = ArrayList<Pair<Int, Int>>(6)
        for (dy in rowOffsets) {
            val ty = baseY + dy
            if (ty in 0..maxTile) {
                for (dx in colOffsets) targets += (baseX + dx) to ty
            }
        }

        val tiles = HashMap<Pair<Int, Int>, Bitmap>(targets.size)
        val lock = Any()
        val latch = CountDownLatch(targets.size)
        val userAgent = "SafeFrame-Android/${BuildConfig.VERSION_NAME} (${app.packageName})"
        val cacheDir = File(app.cacheDir, "osmdroid/tiles/Mapnik/${SosMapTiles.ZOOM}")

        for (key in targets) {
            Thread({
                try {
                    val wx = SosMapTiles.wrapTileX(key.first, SosMapTiles.ZOOM)
                    val wy = key.second
                    val bmp = loadCachedOrFetchTile(cacheDir, SosMapTiles.ZOOM, wx, wy, userAgent)
                    if (bmp != null) synchronized(lock) { tiles[key] = bmp }
                } finally {
                    latch.countDown()
                }
            }, "SafeFrame-SosMapTile").start()
        }
        runCatching { latch.await(2_800L, TimeUnit.MILLISECONDS) }

        val out = Bitmap.createBitmap(SosMapTiles.OUT_WIDTH, SosMapTiles.OUT_HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val loadedAny = synchronized(lock) { tiles.isNotEmpty() }
        if (!loadedAny) {
            drawFallbackBackdrop(canvas)
        } else {
            canvas.drawColor(Color.parseColor("#E6E1D5"))
            val centerPxX = SosMapTiles.OUT_WIDTH / 2f
            val centerPxY = SosMapTiles.OUT_HEIGHT * 0.44f
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            synchronized(lock) {
                for ((coord, tileBmp) in tiles) {
                    val left = centerPxX + ((coord.first - center.x) * SosMapTiles.TILE_PX).toFloat()
                    val top = centerPxY + ((coord.second - center.y) * SosMapTiles.TILE_PX).toFloat()
                    canvas.drawBitmap(tileBmp, left, top, paint)
                    tileBmp.recycle()
                }
            }
        }
        drawPinAndCaption(canvas, location, childName, placeName, motionSummary, hasOsmTiles = loadedAny)
        return out
    }

    private fun loadCachedOrFetchTile(
        zoomCacheDir: File,
        zoom: Int,
        x: Int,
        y: Int,
        userAgent: String
    ): Bitmap? {
        val cached = File(zoomCacheDir, "$x/$y.png.tile")
        if (cached.isFile && cached.length() > 100L) {
            BitmapFactory.decodeFile(cached.absolutePath)?.let { return it }
        }
        var conn: HttpURLConnection? = null
        return runCatching {
            conn = (URL(SosMapTiles.tileUrl(zoom, x, y)).openConnection() as HttpURLConnection).apply {
                connectTimeout = 2_000
                readTimeout = 2_200
                setRequestProperty("User-Agent", userAgent)
                instanceFollowRedirects = true
            }
            if (conn!!.responseCode != 200) return null
            val bytes = conn!!.inputStream.use { it.readBytes() }
            if (bytes.size < 100) return null
            runCatching {
                cached.parentFile?.mkdirs()
                cached.writeBytes(bytes)
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull().also {
            runCatching { conn?.disconnect() }
        }
    }

    private fun drawFallbackBackdrop(canvas: Canvas) {
        val w = SosMapTiles.OUT_WIDTH.toFloat()
        val h = SosMapTiles.OUT_HEIGHT.toFloat()
        canvas.drawColor(Color.parseColor("#0E1310"))
        val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1D2A22")
            strokeWidth = 1.5f
        }
        var x = 36f
        while (x < w) {
            canvas.drawLine(x, 0f, x, h, gridPaint)
            x += 48f
        }
        var y = 32f
        while (y < h) {
            canvas.drawLine(0f, y, w, y, gridPaint)
            y += 48f
        }
        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.parseColor("#2A3D31")
            strokeWidth = 2f
        }
        val cx = w / 2f
        val cy = h * 0.44f
        canvas.drawCircle(cx, cy, 72f, ringPaint)
        canvas.drawCircle(cx, cy, 134f, ringPaint)
        canvas.drawCircle(cx, cy, 196f, ringPaint)
    }

    private fun drawPinAndCaption(
        canvas: Canvas,
        loc: ChildLocation,
        childName: String,
        placeName: String?,
        motionSummary: String?,
        hasOsmTiles: Boolean
    ) {
        val w = SosMapTiles.OUT_WIDTH.toFloat()
        val h = SosMapTiles.OUT_HEIGHT.toFloat()
        val cx = w / 2f
        val cy = h * 0.44f

        // Accuracy halo
        val metersPerPx = (156_543.03392 * cos(loc.latitude * PI / 180.0)) / (1 shl SosMapTiles.ZOOM)
        val radiusPx = (loc.accuracy.coerceIn(12.0, 200.0) / metersPerPx).toFloat().coerceIn(24f, 110f)
        val haloFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(54, 201, 82, 59)
            style = Paint.Style.FILL
        }
        val haloStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(170, 201, 82, 59)
            style = Paint.Style.STROKE
            strokeWidth = 2.5f
        }
        canvas.drawCircle(cx, cy, radiusPx, haloFill)
        canvas.drawCircle(cx, cy, radiusPx, haloStroke)

        // Pin drop shadow + terracotta/crimson SOS teardrop pin
        val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(85, 0, 0, 0)
        }
        canvas.drawOval(RectF(cx - 14f, cy - 4f, cx + 14f, cy + 7f), shadow)

        val pinRadius = 18f
        val pinCenterY = cy - 28f
        val pinPath = Path().apply {
            moveTo(cx, cy)
            lineTo(cx - pinRadius * 0.85f, pinCenterY + pinRadius * 0.45f)
            arcTo(
                RectF(cx - pinRadius, pinCenterY - pinRadius, cx + pinRadius, pinCenterY + pinRadius),
                150f,
                240f,
                false
            )
            close()
        }
        val pinFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#C94A35")
            style = Paint.Style.FILL
        }
        val pinBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 3.5f
        }
        canvas.drawPath(pinPath, pinFill)
        canvas.drawPath(pinPath, pinBorder)
        canvas.drawCircle(cx, pinCenterY, 6.5f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })

        // Bottom info pill (SafeFrame Forest palette)
        val pill = RectF(16f, h - 82f, w - 16f, h - 14f)
        canvas.drawRoundRect(pill, 18f, 18f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E60E1310")
        })
        canvas.drawRoundRect(pill, 18f, 18f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#3B4E41")
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
        })

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#F1EDE3")
            textSize = 24f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#BDBAB0")
            textSize = 18f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val primaryLine = buildString {
            append(childName)
            if (!placeName.isNullOrBlank()) {
                append(" · ")
                append(placeName)
            } else if (!motionSummary.isNullOrBlank()) {
                append(" · ")
                append(motionSummary)
            }
        }
        val coords = String.format(Locale.US, "%.5f, %.5f", loc.latitude, loc.longitude)
        val acc = "±${loc.accuracy.roundToInt()} m"
        val secondaryLine = "$coords  ·  $acc"

        canvas.drawText(primaryLine, pill.left + 18f, pill.top + 31f, titlePaint)
        canvas.drawText(secondaryLine, pill.left + 18f, pill.top + 56f, subPaint)

        if (hasOsmTiles) {
            val attrPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#8FA394")
                textSize = 14f
                textAlign = Paint.Align.RIGHT
            }
            canvas.drawText("© OpenStreetMap", pill.right - 16f, pill.top + 55f, attrPaint)
        }
    }
}
