package com.childsafety.engine.parent

import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * An alert waiting to be delivered to the parent server. Field names match the server's
 * `DeviceAlert` model (server/app/main.py).
 */
data class PendingAlert(
    val id: String = UUID.randomUUID().toString(),
    val kind: String,            // text | visual | tamper | test
    val category: String,        // FlagCategory name, VISUAL_NUDITY, TAMPER, TEST
    val severity: Int,
    val label: String,
    val matchedText: String? = null,
    val context: String? = null,
    val appPackage: String? = null,
    val occurredAt: Long = System.currentTimeMillis() / 1000
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("kind", kind)
        put("category", category)
        put("severity", severity)
        put("label", label.take(200))
        matchedText?.let { put("matched_text", it.take(500)) }
        context?.let { put("context", it.take(1000)) }
        appPackage?.let { put("app_package", it.take(200)) }
        put("occurred_at", occurredAt)
    }

    companion object {
        fun fromJson(o: JSONObject) = PendingAlert(
            id = o.getString("id"),
            kind = o.getString("kind"),
            category = o.getString("category"),
            severity = o.getInt("severity"),
            label = o.getString("label"),
            matchedText = o.optString("matched_text").takeIf { o.has("matched_text") },
            context = o.optString("context").takeIf { o.has("context") },
            appPackage = o.optString("app_package").takeIf { o.has("app_package") },
            occurredAt = o.getLong("occurred_at")
        )
    }
}

/** One queued alert on disk: the JSON is the commit marker, the screenshot is optional. */
data class QueuedAlert(val alert: PendingAlert, val screenshot: File?)

/**
 * Crash-safe, process-death-safe FIFO of alerts, stored as files in app-private storage.
 *
 * Write order is screenshot first, then JSON, each via tmp-file + atomic rename, so a queued
 * alert is visible only once it is complete. Nothing is lost if the app is killed or the phone
 * reboots before the upload succeeds.
 */
class AlertQueue(private val dir: File, private val maxItems: Int = MAX_ITEMS) {

    init { dir.mkdirs() }

    @Synchronized
    fun enqueue(alert: PendingAlert, screenshotJpeg: ByteArray?) {
        if (screenshotJpeg != null) atomicWrite(File(dir, "${alert.id}.jpg"), screenshotJpeg)
        atomicWrite(File(dir, "${alert.id}.json"), alert.toJson().toString().toByteArray(Charsets.UTF_8))
        trim()
    }

    @Synchronized
    fun list(): List<QueuedAlert> = dir.listFiles { f -> f.name.endsWith(".json") }
        .orEmpty()
        .mapNotNull { f ->
            try {
                val alert = PendingAlert.fromJson(JSONObject(f.readText(Charsets.UTF_8)))
                val shot = File(dir, "${alert.id}.jpg").takeIf { it.isFile }
                QueuedAlert(alert, shot)
            } catch (e: Exception) {
                f.delete() // corrupt entry can never be sent
                null
            }
        }
        .sortedWith(compareBy({ it.alert.occurredAt }, { it.alert.id }))

    @Synchronized
    fun size(): Int = dir.listFiles { f -> f.name.endsWith(".json") }?.size ?: 0

    @Synchronized
    fun remove(id: String) {
        File(dir, "$id.json").delete()
        File(dir, "$id.jpg").delete()
    }

    @Synchronized
    fun dropScreenshot(id: String) {
        File(dir, "$id.jpg").delete()
    }

    @Synchronized
    fun clear() {
        dir.listFiles()?.forEach { it.delete() }
    }

    /** Bounded queue: when full, the least severe, oldest alerts are dropped first. */
    private fun trim() {
        val items = list()
        if (items.size <= maxItems) return
        items.sortedWith(compareBy({ it.alert.severity }, { it.alert.occurredAt }))
            .take(items.size - maxItems)
            .forEach { remove(it.alert.id) }
    }

    private fun atomicWrite(target: File, bytes: ByteArray) {
        val tmp = File(dir, target.name + ".tmp")
        tmp.outputStream().use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        if (!tmp.renameTo(target)) {
            target.delete()
            check(tmp.renameTo(target)) { "rename failed for ${target.name}" }
        }
    }

    companion object {
        const val MAX_ITEMS = 500
    }
}
