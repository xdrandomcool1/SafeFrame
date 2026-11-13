package com.childsafety.engine.parent

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit

sealed class ApiResult<out T> {
    data class Ok<T>(val value: T) : ApiResult<T>()
    /** The device token is no longer valid (parent removed the device). */
    object Unauthorized : ApiResult<Nothing>()
    /** Permanent rejection of this request (validation); retrying will not help. */
    data class Rejected(val code: Int, val message: String) : ApiResult<Nothing>()
    /** Network error, timeout, 5xx or 429: try again later. */
    data class Retry(val message: String) : ApiResult<Nothing>()
}

data class PairResponse(val deviceId: String, val deviceToken: String, val childName: String)

data class DeviceStatusReport(
    val appVersion: String,
    val keyboardEnabled: Boolean,
    val keyboardSelected: Boolean,
    val accessibilityEnabled: Boolean,
    val protectionRunning: Boolean,
    val pendingAlerts: Int
)

/** HTTP client for the SafeFrame parent server (server/app/main.py). */
class ParentApiClient(private val http: OkHttpClient = defaultClient) {

    fun pair(serverUrl: String, code: String, deviceName: String, appVersion: String): ApiResult<PairResponse> {
        val body = JSONObject()
            .put("code", code)
            .put("device_name", deviceName)
            .put("platform", "android")
            .put("app_version", appVersion)
        val req = Request.Builder()
            .url(endpoint(serverUrl, "/api/v1/devices/pair"))
            .post(body.toString().toRequestBody(JSON))
            .build()
        return execute(req) { json ->
            PairResponse(json.getString("device_id"), json.getString("device_token"), json.getString("child_name"))
        }
    }

    fun uploadAlert(link: ParentLink, alert: PendingAlert, screenshot: File?): ApiResult<Boolean> {
        val form = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("alert", alert.toJson().toString())
        if (screenshot != null && screenshot.isFile) {
            form.addFormDataPart("screenshot", "screenshot.jpg", screenshot.asRequestBody(JPEG))
        }
        val req = Request.Builder()
            .url(endpoint(link.serverUrl, "/api/v1/device/alerts"))
            .header("Authorization", "Bearer ${link.deviceToken}")
            .post(form.build())
            .build()
        // Ok(true) = stored now, Ok(false) = server already had it (idempotent retry).
        return execute(req) { json -> !json.optBoolean("duplicate", false) }
    }

    fun heartbeat(link: ParentLink, s: DeviceStatusReport): ApiResult<Unit> {
        val body = JSONObject()
            .put("app_version", s.appVersion)
            .put("keyboard_enabled", s.keyboardEnabled)
            .put("keyboard_selected", s.keyboardSelected)
            .put("accessibility_enabled", s.accessibilityEnabled)
            .put("protection_running", s.protectionRunning)
            .put("pending_alerts", s.pendingAlerts)
        val req = Request.Builder()
            .url(endpoint(link.serverUrl, "/api/v1/device/heartbeat"))
            .header("Authorization", "Bearer ${link.deviceToken}")
            .post(body.toString().toRequestBody(JSON))
            .build()
        return execute(req) { }
    }

    private fun <T> execute(req: Request, parse: (JSONObject) -> T): ApiResult<T> {
        return try {
            http.newCall(req).execute().use { res ->
                val text = res.body?.string().orEmpty()
                when {
                    res.isSuccessful -> ApiResult.Ok(parse(if (text.isBlank()) JSONObject() else JSONObject(text)))
                    res.code == 401 -> ApiResult.Unauthorized
                    res.code == 429 || res.code == 408 || res.code >= 500 -> ApiResult.Retry("HTTP ${res.code}")
                    else -> ApiResult.Rejected(res.code, detail(text) ?: "HTTP ${res.code}")
                }
            }
        } catch (e: IOException) {
            ApiResult.Retry(e.message ?: e.javaClass.simpleName)
        } catch (e: org.json.JSONException) {
            ApiResult.Retry("Bad server response: ${e.message}")
        }
    }

    private fun detail(text: String): String? = try {
        JSONObject(text).opt("detail")?.toString()
    } catch (e: Exception) {
        null
    }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()
        private val JPEG = "image/jpeg".toMediaType()

        val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
        }

        private fun endpoint(base: String, path: String) = base.trimEnd('/') + path

        /**
         * Validates a server URL typed by the parent. HTTPS is required, except for local network
         * addresses (home lab / emulator testing).
         * Returns the normalized URL or throws IllegalArgumentException with a Hungarian message.
         */
        fun normalizeServerUrl(input: String): String {
            var s = input.trim()
            if (!s.contains("://")) s = "https://$s"
            s = s.trimEnd('/')
            val uri = try { URI(s) } catch (e: Exception) { null }
            val host = uri?.host
            require(uri != null && host != null && (uri.scheme == "https" || uri.scheme == "http")) {
                "Érvénytelen szervercím"
            }
            if (uri.scheme == "http") {
                require(isLocalHost(host)) { "Csak https:// cím használható (helyi hálózaton http is)" }
            }
            return s
        }

        private fun isLocalHost(host: String): Boolean {
            if (host == "localhost" || host.endsWith(".local")) return true
            val parts = host.split(".").mapNotNull { it.toIntOrNull() }
            if (parts.size != 4) return false
            return parts[0] == 10 || parts[0] == 127 ||
                (parts[0] == 192 && parts[1] == 168) ||
                (parts[0] == 172 && parts[1] in 16..31)
        }
    }
}
