package com.childsafety.engine.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import androidx.glance.appwidget.updateAll
import com.childsafety.engine.BuildConfig
import com.childsafety.engine.core.sync.Household
import com.childsafety.engine.family.ChildLocation
import com.childsafety.engine.sync.SosMapTiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * The static map behind the wide (4×2) location widget: OpenStreetMap tiles around the child's
 * last position with a pin, `512 × 256` RGB_565, cached as a PNG in the app's cache folder.
 *
 * Network rules (the SOS map's, never more): the same zoom, tile cache folder and User-Agent as
 * [com.childsafety.engine.sync.SosMapSnapshotRenderer], at most [WidgetMapPlan.MAX_TILES] tiles per
 * render, a cached tile is never fetched again, and [WidgetMapPolicy] allows a render only after a
 * real move and not more than once per 10 minutes per child. Only children shown on a wide location
 * widget are rendered. No tile = no map (the widget falls back to its plain surface).
 */
object ParentLocationMap {
    private const val DIR = "widget_maps"
    private const val TILE_TIMEOUT_MS = 2_000
    private const val WIDE_MIN_DP = 250

    private class Entry(val bitmap: Bitmap, val latitude: Double, val longitude: Double)

    private val memory = ConcurrentHashMap<String, Entry>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val renderLock = Mutex()

    /** "Minden adat törlése": no drawn map stays in memory (the files go with the cache folder). */
    fun forgetAll() = memory.clear()

    private fun name(familyId: String?): String = Household.safeName(familyId ?: "p")

    private fun file(app: Context, familyId: String?): File = File(File(app.cacheDir, DIR), "${name(familyId)}.png")

    /**
     * The map for [familyId] when one was rendered and still shows [loc] (memory only: safe on the
     * composition thread). A map drawn for a place the child has since left is not shown.
     */
    fun bitmap(familyId: String?, loc: ChildLocation?): Bitmap? {
        val e = memory[name(familyId)] ?: return null
        if (loc == null || !WidgetMapPolicy.shows(e.latitude, e.longitude, loc)) return null
        return e.bitmap
    }

    /** Loads rendered maps from disk into memory (IO thread; after a process restart). */
    fun preload(app: Context) {
        for (child in ParentWidgetChildren.all()) {
            val key = name(child.familyId)
            if (memory.containsKey(key)) continue
            val f = file(app, child.familyId)
            if (!f.isFile) continue
            val stamp = ParentWidgetPrefs.mapStamp(app, child.familyId)?.takeIf { it.hadTiles } ?: continue
            BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 })
                ?.let { memory[key] = Entry(it, stamp.latitude, stamp.longitude) }
        }
    }

    /** Forgets a child's map (removed child or no location any more). */
    private fun drop(app: Context, familyId: String?) {
        memory.remove(name(familyId))
        runCatching { file(app, familyId).delete() }
    }

    /** Renders the maps that [WidgetMapPolicy] allows, off the caller's thread; redraws when one changed. */
    fun refreshAsync(app: Context) {
        val wanted = childrenOnWideWidgets(app)
        if (wanted.isEmpty()) return
        scope.launch {
            if (!renderLock.tryLock()) return@launch // one render round at a time; the next sync retries
            var changed = false
            try {
                val now = System.currentTimeMillis()
                for (child in ParentWidgetChildren.all()) {
                    if (child.familyId !in wanted) continue
                    val loc = child.state.location?.takeIf { it.isValid } ?: continue
                    val stamp = ParentWidgetPrefs.mapStamp(app, child.familyId)
                    if (!WidgetMapPolicy.needsRender(stamp, loc, now)) continue
                    val bmp = runCatching { render(app, loc) }.getOrNull()
                    ParentWidgetPrefs.saveMapStamp(app, child.familyId, WidgetMapStamp(loc.latitude, loc.longitude, now, bmp != null))
                    if (bmp != null) {
                        val f = file(app, child.familyId)
                        runCatching {
                            f.parentFile?.mkdirs()
                            f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        }
                        memory[name(child.familyId)] = Entry(bmp, loc.latitude, loc.longitude)
                        changed = true
                    } else if (memory.containsKey(name(child.familyId)) || file(app, child.familyId).exists()) {
                        // The old map shows a place the child has left: no map beats a wrong one.
                        drop(app, child.familyId)
                        changed = true
                    }
                }
            } finally {
                renderLock.unlock()
            }
            if (changed) {
                WidgetRefreshBus.bump()
                runCatching { ParentLocationWidget().updateAll(app) }
            }
        }
    }

    /** Family ids (null = the single unpaired slot) shown on a location widget at least 4 cells wide. */
    private fun childrenOnWideWidgets(app: Context): Set<String?> {
        val mgr = AppWidgetManager.getInstance(app) ?: return emptySet()
        val ids = ParentWidgetRefresh.widgetIds(app, ParentLocationWidgetReceiver::class.java)
        if (ids.isEmpty()) return emptySet()
        val out = HashSet<String?>()
        for (id in ids) {
            val opts = runCatching { mgr.getAppWidgetOptions(id) }.getOrNull() ?: continue
            val maxW = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0)
            if (maxW < WIDE_MIN_DP) continue
            val target = ParentWidgetChildren.target(app, id, allowAll = false, default = WidgetChildDefault.FIRST)
            out += ParentWidgetChildren.pick(target).familyId
        }
        return out
    }

    private fun render(app: Context, loc: ChildLocation): Bitmap? {
        val zoom = SosMapTiles.ZOOM
        val plan = WidgetMapPlan.tiles(loc.latitude, loc.longitude, zoom)
        if (plan.isEmpty()) return null
        val cacheDir = File(app.cacheDir, "osmdroid/tiles/Mapnik/$zoom")
        val userAgent = "SafeFrame-Android/${BuildConfig.VERSION_NAME} (${app.packageName})"
        val out = Bitmap.createBitmap(WidgetMapPlan.WIDTH, WidgetMapPlan.HEIGHT, Bitmap.Config.RGB_565)
        val canvas = Canvas(out)
        canvas.drawColor(Color.parseColor("#E6E1D5"))
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        var loaded = 0
        for (t in plan.take(WidgetMapPlan.MAX_TILES)) {
            val tile = loadTile(cacheDir, zoom, t.x, t.y, userAgent) ?: continue
            canvas.drawBitmap(tile, t.left, t.top, paint)
            tile.recycle()
            loaded++
        }
        if (loaded == 0) {
            out.recycle()
            return null
        }
        drawPin(canvas, loc)
        return out
    }

    private fun drawPin(canvas: Canvas, loc: ChildLocation) {
        val cx = WidgetMapPlan.WIDTH / 2f
        val cy = WidgetMapPlan.HEIGHT / 2f
        val radius = (loc.accuracy.coerceIn(10.0, 200.0) * WidgetMapPlan.pxPerMetre(loc.latitude)).toFloat().coerceIn(14f, 90f)
        canvas.drawCircle(cx, cy, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(48, 201, 111, 79) })
        canvas.drawCircle(cx, cy, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(150, 201, 111, 79)
            style = Paint.Style.STROKE
            strokeWidth = 2f
        })
        canvas.drawCircle(cx, cy, 11f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        canvas.drawCircle(cx, cy, 7.5f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#C96F4F") })

        // OpenStreetMap's licence asks for the attribution on every map image.
        val attr = "© OpenStreetMap"
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#2E3A2F")
            textSize = 13f
        }
        val w = text.measureText(attr)
        val box = RectF(WidgetMapPlan.WIDTH - w - 14f, WidgetMapPlan.HEIGHT - 22f, WidgetMapPlan.WIDTH - 4f, WidgetMapPlan.HEIGHT - 4f)
        canvas.drawRoundRect(box, 6f, 6f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(200, 248, 246, 238) })
        canvas.drawText(attr, box.left + 5f, box.bottom - 5f, text)
    }

    /** The SOS map's tile cache layout (`<x>/<y>.png.tile`), so a tile fetched by either is shared. */
    private fun loadTile(zoomDir: File, zoom: Int, x: Int, y: Int, userAgent: String): Bitmap? {
        val cached = File(zoomDir, "$x/$y.png.tile")
        if (cached.isFile && cached.length() > 100L) {
            BitmapFactory.decodeFile(cached.absolutePath)?.let { return it }
        }
        var conn: HttpURLConnection? = null
        return try {
            val c = (URL(SosMapTiles.tileUrl(zoom, x, y)).openConnection() as HttpURLConnection).apply {
                connectTimeout = TILE_TIMEOUT_MS
                readTimeout = TILE_TIMEOUT_MS
                setRequestProperty("User-Agent", userAgent)
                instanceFollowRedirects = true
            }
            conn = c
            if (c.responseCode != 200) return null
            val bytes = c.inputStream.use { it.readBytes() }
            if (bytes.size < 100) return null
            runCatching {
                cached.parentFile?.mkdirs()
                cached.writeBytes(bytes)
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { conn?.disconnect() }
        }
    }
}
