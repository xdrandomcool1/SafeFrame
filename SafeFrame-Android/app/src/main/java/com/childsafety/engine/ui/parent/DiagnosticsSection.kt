package com.childsafety.engine.ui.parent

import android.content.Context
import android.text.format.DateUtils
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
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
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyState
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
import com.childsafety.engine.ui.theme.SfPalette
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
    val report = diagnosticsReport(state, lastSync, pinAt, relayVersion, now)
    com.childsafety.engine.ui.components.SecondaryButton(
        stringResource(R.string.diag_copy),
        onClick = {
            val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
            clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("SafeFrame", report))
            android.widget.Toast.makeText(context, copied, android.widget.Toast.LENGTH_SHORT).show()
            haptics.confirm()
        },
        modifier = Modifier.padding(bottom = 20.dp),
        color = Sf.colors.secondary
    )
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
private fun diagnosticsReport(state: FamilyState, lastSync: Long, pinAt: Long, relay: String?, now: Long): String {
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
            appendLine("Model: ${m.activeModel.ifBlank { "-" }} · latency: ${m.avgInferenceLatencyMs} ms · warm-up: ${m.warmupMs} ms · temp: ${m.batteryTempC} °C")
        }
        append("Signals: ${state.signals.size} · requests: ${state.requests.size}")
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
