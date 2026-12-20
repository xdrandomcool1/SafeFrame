package com.childsafety.engine.ui.parent

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.childsafety.engine.R
import com.childsafety.engine.ai.ModelRuntime
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.metrics.NativeEngineStatus
import com.childsafety.engine.metrics.StageTimes
import com.childsafety.engine.security.ParentalSecurityManager
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.sync.PinSync
import com.childsafety.engine.sync.SyncRunner
import com.childsafety.engine.ui.components.CapsuleButton
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.rememberHaptics
import com.childsafety.engine.ui.theme.Sf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings → "Ellenőrzés": whether this phone talks to the relay, when the shared PIN was set and
 * when the child's position last arrived, plus "Szinkron most" (PIN + one sync round).
 */
@Composable
fun DiagnosticsSection(state: FamilyState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()
    var refresh by remember { mutableLongStateOf(0L) }
    var busy by remember { mutableStateOf(false) }
    var lastSync by remember { mutableLongStateOf(0L) }
    var pinAt by remember { mutableLongStateOf(0L) }
    var relayVersion by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(refresh) {
        withContext(Dispatchers.IO) {
            lastSync = context.getSharedPreferences("safeframe_sync_meta", Context.MODE_PRIVATE).getLong("last_sync_ok", 0L)
            pinAt = runCatching { ParentalSecurityManager(context.applicationContext).pinSetAt() }.getOrDefault(0L)
            relayVersion = relayHealthVersion()
        }
    }
    val now = System.currentTimeMillis()
    fun ago(t: Long) = DateUtils.getRelativeTimeSpanString(t, now, DateUtils.MINUTE_IN_MILLIS).toString()
    val serverOk = FamilySync.isPaired && now - lastSync < 120_000

    InsetGroup(header = stringResource(R.string.diag_header)) {
        Row(
            stringResource(R.string.diag_server),
            ok = serverOk,
            detail = listOfNotNull(
                if (lastSync > 0) stringResource(R.string.diag_last, ago(lastSync)) else stringResource(R.string.diag_never),
                relayVersion?.let { stringResource(R.string.diag_relay_version, it) }
            ).joinToString(" · ")
        )
        // 2.7.0: the other phone's SafeFrame, from its heartbeat; an older one may miss features.
        val childVersion = state.child.versionCode
        if (state.role == DeviceRole.PARENT) {
            RowDivider()
            Row(
                stringResource(R.string.diag_child_app),
                ok = childVersion != null && childVersion >= com.childsafety.engine.BuildConfig.VERSION_CODE,
                detail = when {
                    childVersion == null -> stringResource(R.string.diag_child_app_unknown)
                    childVersion < com.childsafety.engine.BuildConfig.VERSION_CODE ->
                        stringResource(R.string.diag_child_app_old, state.child.versionName ?: childVersion.toString())
                    else -> state.child.versionName ?: childVersion.toString()
                }
            )
        }
        RowDivider()
        Row(
            stringResource(R.string.diag_pin),
            ok = pinAt > 0,
            detail = if (pinAt > 0) stringResource(R.string.diag_pin_set, ago(pinAt)) else stringResource(R.string.diag_pin_none)
        )
        if (state.role == DeviceRole.PARENT) {
            RowDivider()
            val loc = state.location
            Row(
                stringResource(R.string.diag_location),
                ok = loc != null && now - loc.atMillis < 15 * 60_000L,
                detail = if (loc != null) stringResource(R.string.diag_last, ago(loc.atMillis)) else stringResource(R.string.diag_location_none)
            )
        }
    }
    CapsuleButton(
        stringResource(if (busy) R.string.diag_sending else R.string.diag_sync_now),
        onClick = {
            if (busy) return@CapsuleButton
            busy = true
            scope.launch {
                withContext(Dispatchers.IO) { PinSync.send(context) }
                SyncRunner.run(context)
                busy = false
                haptics.success()
                refresh++
            }
        },
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
    )
    // 2.7.0: a plain-text report for support: versions, states and times, never content or ids.
    val copied = stringResource(R.string.diag_copied)
    // 2.16.1: the last crash (filesDir/crash_log.txt) goes into the copied report, so a phone that
    // cannot be connected to a computer can still show what failed.
    val lastCrash = androidx.compose.runtime.remember { runCatching { com.childsafety.engine.ChildSafetyApplication.getLastCrash(context) }.getOrNull() }
    val report = diagnosticsReport(state, lastSync, pinAt, relayVersion, now, lastCrash)
    // The button itself confirms (check + "copied", announced to TalkBack), so no Toast.
    com.childsafety.engine.ui.components.CopyButton(
        stringResource(R.string.diag_copy),
        copiedText = copied,
        onCopy = {
            val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                ?: return@CopyButton false
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("SafeFrame", report))
            haptics.confirm()
            true
        },
        modifier = Modifier.padding(bottom = 4.dp),
        color = Sf.colors.secondary
    )

    // 2.8.0 (idea 127): the same kind of report plus the last 200 METRIC lines, handed to the app
    // the parent picks in the share sheet. Nothing is uploaded anywhere by SafeFrame itself.
    val shareEmpty = stringResource(R.string.parent28_log_empty)
    val chooserTitle = stringResource(R.string.parent28_log_share_chooser)
    val subject = stringResource(R.string.parent28_log_share_subject)
    com.childsafety.engine.ui.components.SecondaryButton(
        stringResource(R.string.parent28_log_share),
        onClick = {
            val text = shareableLog(report)
            if (text == null) {
                android.widget.Toast.makeText(context, shareEmpty, android.widget.Toast.LENGTH_SHORT).show()
            } else {
                // No FileProvider in the manifest: plain text in the intent extra, no file is written.
                val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(android.content.Intent.EXTRA_SUBJECT, subject)
                    putExtra(android.content.Intent.EXTRA_TEXT, text)
                }
                runCatching { context.startActivity(android.content.Intent.createChooser(send, chooserTitle)) }
                haptics.confirm()
            }
        },
        modifier = Modifier.padding(bottom = 4.dp),
        color = Sf.colors.secondary
    )
    Text(
        stringResource(R.string.parent28_log_share_sub),
        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
        color = Sf.colors.muted,
        modifier = Modifier.padding(bottom = 20.dp)
    )
}

/** How many METRIC lines the share carries (the in-memory ring keeps 600). */
private const val SHARE_LINES = 200

/**
 * 2.8.0 (idea 127): the text the parent shares. Device model, app version and the last
 * [SHARE_LINES] `[METRIC]` lines; null when this phone has no metric lines yet (so the caller can
 * say so instead of sharing an empty file). No FileProvider exists in the manifest, so this is a
 * plain `EXTRA_TEXT` – nothing is written to disk and nothing is uploaded by the app.
 */
private fun shareableLog(report: String): String? {
    val lines = com.childsafety.engine.logging.AppLogger.logs.value
        .filter { it.level == com.childsafety.engine.logging.LogLevel.METRIC }
        .takeLast(SHARE_LINES)
    if (lines.isEmpty()) return null
    return buildString {
        appendLine("SafeFrame ${com.childsafety.engine.BuildConfig.VERSION_NAME} (${com.childsafety.engine.BuildConfig.VERSION_CODE})")
        appendLine("${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})")
        appendLine("---")
        appendLine(report)
        appendLine("---")
        lines.forEach { appendLine(it.toDisplayString()) }
    }.trimEnd()
}

/** GET /health on the relay: its version, or null when it cannot be reached. */
private fun relayHealthVersion(): String? = runCatching {
    val base = com.childsafety.engine.BuildConfig.SAFEFRAME_API_BASE_URL.trimEnd('/')
    if (!base.startsWith("http")) return null
    val client = okhttp3.OkHttpClient.Builder()
        .connectTimeout(5, java.util.concurrent.TimeUnit.SECONDS).readTimeout(5, java.util.concurrent.TimeUnit.SECONDS).build()
    client.newCall(okhttp3.Request.Builder().url("$base/health").build()).execute().use { res ->
        if (!res.isSuccessful) null else org.json.JSONObject(res.body?.string().orEmpty()).optString("version").ifBlank { null }
    }
}.getOrNull()

/** The support report: no names, no device ids, no content. */
private fun diagnosticsReport(state: FamilyState, lastSync: Long, pinAt: Long, relay: String?, now: Long, lastCrash: String? = null): String {
    fun age(t: Long) = if (t <= 0) "-" else "${(now - t) / 60_000} min"
    val m = com.childsafety.engine.metrics.PerformanceMonitor.metrics.value
    return buildString {
        appendLine("SafeFrame ${com.childsafety.engine.BuildConfig.VERSION_NAME} (${com.childsafety.engine.BuildConfig.VERSION_CODE})")
        appendLine("Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}) · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
        appendLine("Role: ${state.role} · paired: ${FamilySync.isPaired}")
        appendLine("Relay: ${relay ?: "unreachable"} · last sync: ${age(lastSync)} · PIN set: ${age(pinAt)}")
        appendLine("Protection: ${if (state.protection.enabled) "on" else "off"}, ${state.protection.frequency}, apps: ${if (state.protection.allApps) "all" else state.protection.watchedApps.size}")
        if (state.role == DeviceRole.PARENT) {
            val c = state.child
            appendLine("Child app: ${c.versionName ?: "-"} · last seen: ${age(c.lastSeenAt)} · battery: ${c.batteryPct ?: "-"}% · running: ${state.childProtectionRunning} · usage access: ${state.childUsageAccess}")
        } else {
            appendLine("Model: ${m.activeModel.ifBlank { "-" }} · latency: ${m.avgInferenceLatencyMs} ms · warm-up: ${m.warmupMs} ms")
            appendLine(com.childsafety.engine.metrics.PerformanceMonitor.batterySegment(m).trim().removeSuffix("|").trimEnd())
            appendLine(com.childsafety.engine.metrics.PerformanceMonitor.thermalSegment(m).trim().removeSuffix("|").trimEnd())
            appendLine("Native: ${NativeEngineStatus.current().wire} · ONNX threads/lane: ${ModelRuntime.intraOpThreads}")
            appendLine(StageTimes.live.formatSegment())
        }
        append("Signals: ${state.signals.size} · requests: ${state.requests.size}")
        // The stack trace only: class and method names, no family content.
        if (!lastCrash.isNullOrBlank()) {
            appendLine()
            appendLine("Last crash:")
            append(lastCrash.lineSequence().take(40).joinToString("\n"))
        }
    }
}

@Composable
private fun Row(title: String, ok: Boolean, detail: String) {
    GroupRow(
        title = title, subtitle = detail,
        icon = if (ok) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline,
        iconTint = if (ok) Sf.colors.ok else Sf.colors.attention
    )
}
