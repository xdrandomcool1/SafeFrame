package com.childsafety.engine.parent

import android.content.Context
import com.childsafety.engine.logging.AppLogger
import com.childsafety.engine.policy.SafetyCategory
import com.childsafety.engine.textguard.FlagEngine
import com.childsafety.engine.textguard.FlagMatch
import com.childsafety.engine.textguard.Lexicon
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Lazily loaded, process-wide Hungarian detector (lexicon from assets). */
object TextGuard {
    @Volatile private var engine: FlagEngine? = null

    fun get(context: Context): FlagEngine = engine ?: synchronized(this) {
        engine ?: FlagEngine(
            Lexicon.parse(context.applicationContext.assets.open(FlagEngine.ASSET_NAME).use { it.readBytes().decodeToString() })
        ).also { engine = it }
    }
}

/**
 * Single entry point for everything that should reach the parent. Each report is written to the
 * persistent queue first, then an upload is scheduled; delivery survives app kills, reboots and
 * offline periods.
 */
object AlertReporter {

    private const val TAG = "AlertReporter"
    private const val DEDUP_WINDOW_MS = 3 * 60_000L
    private const val VISUAL_THROTTLE_MS = 2 * 60_000L
    private const val CONTEXT_CHARS = 200

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val recent = LinkedHashMap<String, Long>()

    /** Called by the keyboard / accessibility service for each match. */
    fun reportText(context: Context, match: FlagMatch, fullText: String, appPackage: String?) {
        val app = context.applicationContext
        if (!ParentLinkStore.get(app).isPaired) return
        if (!firstInWindow("t:${match.entryId}:${match.matchedText.lowercase()}", DEDUP_WINDOW_MS)) return

        val snippet = fullText.takeLast(CONTEXT_CHARS).trim()
        val alert = PendingAlert(
            kind = "text",
            category = match.category.name,
            severity = match.severity,
            label = match.label,
            matchedText = match.matchedText,
            context = snippet,
            appPackage = appPackage
        )
        scope.launch {
            val shot = try { ScreenshotProvider.captureJpeg() } catch (e: Exception) { null }
            store(app, alert, shot)
        }
    }

    /** Called by the on-device image filter when it had to mask / block content. No picture is sent. */
    fun reportVisual(context: Context, category: SafetyCategory, appPackage: String?) {
        val app = context.applicationContext
        if (!ParentLinkStore.get(app).isPaired) return
        val (serverCategory, label, severity) = when (category) {
            SafetyCategory.NUDITY, SafetyCategory.EXPLICIT_SEXUAL ->
                Triple("VISUAL_NUDITY", "Meztelen / szexuális kép a képernyőn (kitakarva)", 2)
            SafetyCategory.SELF_HARM -> Triple("SELF_HARM", "Önsértésre utaló kép a képernyőn", 3)
            SafetyCategory.GORE, SafetyCategory.VIOLENCE, SafetyCategory.WEAPONS ->
                Triple("VIOLENCE", "Erőszakos kép a képernyőn", 2)
            SafetyCategory.DRUGS -> Triple("DRUGS", "Drogra utaló kép a képernyőn", 2)
            else -> return
        }
        if (!firstInWindow("v:$serverCategory:$appPackage", VISUAL_THROTTLE_MS)) return
        val alert = PendingAlert(kind = "visual", category = serverCategory, severity = severity,
            label = label, appPackage = appPackage)
        // Deliberately no screenshot: we never transmit explicit imagery.
        scope.launch { store(app, alert, null) }
    }

    fun reportTest(context: Context) {
        val app = context.applicationContext
        val alert = PendingAlert(kind = "test", category = "TEST", severity = 1,
            label = "Teszt riasztás a gyermek telefonjáról")
        scope.launch { store(app, alert, ScreenshotProvider.captureJpeg()) }
    }

    private fun store(context: Context, alert: PendingAlert, screenshot: ByteArray?) {
        try {
            ParentAlerts.queue(context).enqueue(alert, screenshot)
            AlertUploadWorker.enqueue(context)
            AppLogger.metric("PerfMetrics", "alert_queued kind=${alert.kind} category=${alert.category} severity=${alert.severity} screenshot=${screenshot != null}")
        } catch (e: Exception) {
            AppLogger.e(TAG, "Failed to queue alert: ${e.message}", e)
        }
    }

    @Synchronized
    private fun firstInWindow(key: String, windowMs: Long): Boolean {
        val now = System.currentTimeMillis()
        recent.entries.removeAll { now - it.value > windowMs.coerceAtLeast(DEDUP_WINDOW_MS) }
        val last = recent[key]
        if (last != null && now - last < windowMs) return false
        recent[key] = now
        return true
    }
}
