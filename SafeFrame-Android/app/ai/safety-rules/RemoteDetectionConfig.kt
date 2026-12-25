package com.childsafety.engine.config

import android.content.Context
import com.childsafety.engine.BuildConfig
import com.childsafety.engine.ai.DetectionTuning
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Detector tuning from the relay without a new APK (`GET /app/android/config`, GEMINI.md §11).
 * Fetched at most once an hour while the screen protection runs, cached in SharedPreferences so it
 * survives a restart. Every value is clamped ([DetectionTuning.clamped]): a compromised relay can
 * move the size rule and the skin filter only inside the limits, never switch the protection off.
 * The per-class thresholds are not remote.
 */
object RemoteConfig {
    private const val PREFS = "sf_remote_config"
    private const val KEY_JSON = "json"
    private const val KEY_FETCHED_AT = "fetched_at"
    private const val KEY_ETAG = "etag"
    const val INTERVAL_MS = 3_600_000L
    /** After a failed fetch: try again in 10 minutes, not on every frame. */
    private const val RETRY_MS = 600_000L

    private lateinit var app: Context
    @Volatile private var nextFetchAt = Long.MAX_VALUE
    private val fetching = java.util.concurrent.atomic.AtomicBoolean(false)

    private val client by lazy {
        OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
    }

    private val baseUrl get() = BuildConfig.SAFEFRAME_API_BASE_URL.trimEnd('/')

    /**
     * 4.0.8: only https:// relay URLs are talked to at all. An http:// base URL (a misconfigured
     * build or a tampered property) means the config travels in cleartext, where anyone on the
     * path can rewrite the tuning — so the fetch is skipped and the built-in defaults stay.
     * Pure, unit-tested. No certificate pinning exists elsewhere in the project to follow.
     */
    fun isSecureBaseUrl(url: String): Boolean = url.trim().startsWith("https://")

    /** Loads the cached config (disk: call off the main thread, e.g. on the inference lane). */
    @Synchronized
    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val secure = isSecureBaseUrl(baseUrl)
        // 4.0.8: over an insecure base URL even the cached JSON is distrusted (it may have been
        // fetched over cleartext http): the built-in defaults stay.
        if (secure) {
            prefs.getString(KEY_JSON, null)?.let { cached -> runCatching { DetectionTuning.current = parse(JSONObject(cached)) } }
        }
        nextFetchAt = if (secure) prefs.getLong(KEY_FETCHED_AT, 0L) + INTERVAL_MS else Long.MAX_VALUE
    }

    /** Per analysed frame: one volatile compare; the fetch runs on its own thread when due. */
    fun maybeRefresh(now: Long) {
        if (now < nextFetchAt) return
        nextFetchAt = now + RETRY_MS
        if (!fetching.compareAndSet(false, true)) return
        Thread({
            try { fetch() } catch (_: Exception) { } finally { fetching.set(false) }
        }, "SafeFrame-RemoteConfig").apply { isDaemon = true }.start()
    }

    private fun fetch() {
        // 4.0.8: defense in depth — never fetch over cleartext http, whatever init decided.
        if (!isSecureBaseUrl(baseUrl)) {
            nextFetchAt = Long.MAX_VALUE
            return
        }
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // 2.7.0: the relay answers 304 when nothing changed (relay 1.7.0+), so the hourly look is a few bytes.
        val etag = prefs.getString(KEY_ETAG, null)?.takeIf { prefs.contains(KEY_JSON) }
        val request = Request.Builder().url("$baseUrl/app/android/config")
            .apply { if (etag != null) header("If-None-Match", etag) }
            .build()
        client.newCall(request).execute().use { res ->
            val now = System.currentTimeMillis()
            when {
                res.code == 304 -> {
                    prefs.edit().putLong(KEY_FETCHED_AT, now).apply()
                    nextFetchAt = now + INTERVAL_MS
                }
                res.isSuccessful -> {
                    val text = res.body?.string().orEmpty()
                    val tuning = parse(JSONObject(text))
                    DetectionTuning.current = tuning
                    prefs.edit().putString(KEY_JSON, text).putLong(KEY_FETCHED_AT, now)
                        .putString(KEY_ETAG, res.header("ETag")).apply()
                    nextFetchAt = now + INTERVAL_MS
                }
                // No config published: back to the built-in defaults.
                res.code == 404 -> {
                    DetectionTuning.current = DetectionTuning.DEFAULT
                    prefs.edit().remove(KEY_JSON).remove(KEY_ETAG).putLong(KEY_FETCHED_AT, now).apply()
                    nextFetchAt = now + INTERVAL_MS
                }
                else -> Unit // keep the cached one, retry in RETRY_MS
            }
        }
    }

    /** Missing or non-numeric fields keep their defaults; everything is clamped. */
    fun parse(json: JSONObject): DetectionTuning {
        val d = DetectionTuning.DEFAULT
        fun num(name: String, default: Float): Float =
            if (json.has(name)) json.optDouble(name, Double.NaN).toFloat().let { if (it.isNaN()) default else it } else default
        return DetectionTuning(
            smallBoxBoost = num("smallBoxBoost", d.smallBoxBoost),
            smallBoxArea = num("smallBoxArea", d.smallBoxArea),
            tinyBoxArea = num("tinyBoxArea", d.tinyBoxArea),
            tinyBoxMinScore = num("tinyBoxMinScore", d.tinyBoxMinScore),
            minSkin = num("minSkin", d.minSkin),
            minSkinTorso = num("minSkinTorso", d.minSkinTorso),
            tiles = if (json.has("tiles")) json.optInt("tiles", d.tiles) else d.tiles,
            confirmMargin = num("confirmMargin", d.confirmMargin),
            maxArea = num("maxArea", d.maxArea),
            holdMaxMs = if (json.has("holdMaxMs")) json.optLong("holdMaxMs", d.holdMaxMs) else d.holdMaxMs,
            ringTolerance = if (json.has("ringTolerance")) json.optInt("ringTolerance", d.ringTolerance) else d.ringTolerance,
            skinRule = if (json.has("skinRule")) json.optInt("skinRule", d.skinRule) else d.skinRule,
            confirmWindow = if (json.has("confirmWindow")) json.optInt("confirmWindow", d.confirmWindow) else d.confirmWindow,
            scheduler = if (json.has("scheduler")) json.optInt("scheduler", d.scheduler) else d.scheduler,
            motion = if (json.has("motion")) json.optInt("motion", d.motion) else d.motion,
            scaleCheck = if (json.has("scaleCheck")) json.optInt("scaleCheck", d.scaleCheck) else d.scaleCheck,
            skinFirst = if (json.has("skinFirst")) json.optInt("skinFirst", d.skinFirst) else d.skinFirst,
            appBoost = parseApps(json.optJSONObject("apps"))
        ).clamped()
    }

    /**
     * `"apps": { "com.zhiliaoapp.musically": { "16": 0.25, "17": 0.10 } }`: per package, extra
     * threshold per NudeNet class number. Clamped by [com.childsafety.engine.ai.AppRules.clamp].
     */
    private fun parseApps(apps: JSONObject?): Map<String, FloatArray> {
        if (apps == null) return emptyMap()
        val out = HashMap<String, FloatArray>()
        val names = apps.keys()
        while (names.hasNext()) {
            val pkg = names.next()
            val rules = apps.optJSONObject(pkg) ?: continue
            val boosts = FloatArray(com.childsafety.engine.ai.AppRules.NUM_CLASSES)
            val classes = rules.keys()
            while (classes.hasNext()) {
                val key = classes.next()
                val cls = key.toIntOrNull() ?: continue
                if (cls !in boosts.indices) continue
                boosts[cls] = rules.optDouble(key, 0.0).toFloat()
            }
            out[pkg] = boosts
        }
        return out
    }
}
