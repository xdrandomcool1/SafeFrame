package com.childsafety.engine.ui.parent

import ai.onnxruntime.OrtEnvironment
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ImageNotSupported
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.BuildConfig
import com.childsafety.engine.R
import com.childsafety.engine.ai.ModelRuntime
import com.childsafety.engine.telemetry.EgressMeter
import com.childsafety.engine.ui.components.CopyButton
import com.childsafety.engine.ui.components.GlassChip
import com.childsafety.engine.ui.components.GroupRow
import com.childsafety.engine.ui.components.InfoChip
import com.childsafety.engine.ui.components.InsetGroup
import com.childsafety.engine.ui.components.Page
import com.childsafety.engine.ui.components.PrimaryButton
import com.childsafety.engine.ui.components.RowDivider
import com.childsafety.engine.ui.components.SecondaryButton
import com.childsafety.engine.ui.components.SectionHeader
import com.childsafety.engine.ui.components.StatTile
import com.childsafety.engine.ui.components.StatusDot
import com.childsafety.engine.ui.components.SurfaceCard
import com.childsafety.engine.ui.rememberHaptics
import com.childsafety.engine.ui.theme.Sf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.Locale

/*
 * 2.10.0 Integrity screen (Settings → "Mérés és ujjlenyomat", behind the parent PIN).
 *
 * It exists for one reason: the privacy promise is cheap to say, so this screen replaces adjectives
 * with numbers that can be checked. Five blocks:
 *
 * 1. which model file is running, its SHA-256 (measured here, by hashing the packaged asset, and
 *    compared with the value burned into the APK at build time), the ORT version, the intra-op
 *    threads and the measured warm-up;
 * 2. how many bytes this app's UID has moved, straight from `TrafficStats` – the platform's own
 *    counter, not ours – plus a baseline/wait/sample button that shows the delta;
 * 3. the twelve message types the app can send, each with one plain sentence;
 * 4. what SafeFrame knowingly gets wrong;
 * 5. what this screen cannot prove, so the claim is not oversold.
 *
 * Rules kept: no animation, no glow, nothing that only exists to look convincing. A number the
 * phone does not report is shown as "not measurable", never as a zero.
 */

/** 2.11.0: the one detector model every phone runs. */
private const val MODEL_ASSET = ModelRuntime.MODEL_ASSET

/** How long the "measure now" button waits between its two samples. */
private const val MEASURE_WAIT_SECONDS = 4

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun IntegrityScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()

    var refresh by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var fingerprint by remember { mutableStateOf(Fingerprint()) }
    var egress by remember { mutableStateOf<EgressMeter.Sample?>(null) }

    var measuring by remember { mutableStateOf(false) }
    var secondsLeft by remember { mutableIntStateOf(0) }
    var delta by remember { mutableStateOf<EgressMeter.Sample?>(null) }

    LaunchedEffect(refresh) {
        loading = true
        val fp = withContext(Dispatchers.IO) { readFingerprint(context) }
        val sample = withContext(Dispatchers.IO) { EgressMeter.sample() }
        fingerprint = fp
        egress = sample
        loading = false
    }

    val measured = fingerprint.measuredSha
    val expected = fingerprint.expectedSha
    val verifyState = when {
        loading -> VerifyState.LOADING
        measured == null -> VerifyState.UNREADABLE
        expected.isEmpty() -> VerifyState.NO_PIN
        measured.equals(expected, ignoreCase = true) ->
            if (fingerprint.running) VerifyState.MATCH_RUNNING else VerifyState.MATCH_IDLE
        else -> VerifyState.MISMATCH
    }
    val verifyText = stringResource(
        when (verifyState) {
            VerifyState.LOADING -> R.string.integrity10_measuring
            VerifyState.MATCH_RUNNING -> R.string.integrity10_sha_verify_ok
            VerifyState.MATCH_IDLE -> R.string.integrity10_sha_verify_ok_idle
            VerifyState.MISMATCH -> R.string.integrity10_sha_verify_mismatch
            VerifyState.NO_PIN -> R.string.integrity10_sha_verify_no_pin
            VerifyState.UNREADABLE -> R.string.integrity10_sha_verify_unknown
        }
    )
    val verifyIcon: ImageVector = when (verifyState) {
        VerifyState.MATCH_RUNNING, VerifyState.MATCH_IDLE -> Icons.Outlined.CheckCircle
        VerifyState.MISMATCH -> Icons.Outlined.ErrorOutline
        VerifyState.LOADING -> Icons.Outlined.Refresh
        else -> Icons.Outlined.WarningAmber
    }
    val verifyColor: Color = when (verifyState) {
        VerifyState.MATCH_RUNNING, VerifyState.MATCH_IDLE -> Sf.colors.ok
        VerifyState.MISMATCH -> Sf.colors.serious
        else -> Sf.colors.attention
    }

    val copiedText = stringResource(R.string.integrity10_sha_copied)
    // The copy button confirms in place (and to TalkBack); a long-pressed row keeps the Toast.
    fun copyHash(hash: String, toast: Boolean = true): Boolean {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
        clipboard.setPrimaryClip(ClipData.newPlainText("SafeFrame", hash))
        if (toast) Toast.makeText(context, copiedText, Toast.LENGTH_SHORT).show()
        haptics.confirm()
        return true
    }

    val noValue = stringResource(R.string.integrity10_no_value)
    val unreadable = stringResource(R.string.integrity10_unreadable)
    val unmeasurable = stringResource(R.string.integrity10_egress_unmeasurable)
    val measuringText = stringResource(R.string.integrity10_measuring)

    Page(
        title = stringResource(R.string.integrity10_title),
        subtitle = stringResource(R.string.integrity10_subtitle),
        backLabel = stringResource(R.string.tab_settings),
        onBack = onClose
    ) {
        // ---------------------------------------------------------------- 1. model fingerprint
        SectionHeader(stringResource(R.string.integrity10_model_header))
        SurfaceCard(padding = PaddingValues(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(
                    when {
                        !fingerprint.running -> Sf.colors.muted
                        verifyState == VerifyState.MISMATCH -> Sf.colors.serious
                        else -> Sf.colors.ok
                    }
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    when {
                        !fingerprint.running -> stringResource(R.string.integrity10_model_none)
                        else -> stringResource(R.string.integrity10_model_fp32)
                    },
                    style = MaterialTheme.typography.headlineSmall.copy(fontSize = 22.sp, lineHeight = 28.sp),
                    color = Sf.colors.ink
                )
            }
        }
        Spacer(Modifier.height(Sf.groupGap))

        val attribution = stringResource(R.string.integrity10_model_attribution)
        InsetGroup(
            footer = if (fingerprint.running) {
                attribution
            } else {
                stringResource(R.string.integrity10_model_none_footer) + "\n\n" + attribution
            }
        ) {
            GroupRow(
                title = stringResource(R.string.integrity10_model_file),
                value = fingerprint.assetPath.ifBlank { noValue }
            )
            RowDivider(inset = false)
            GroupRow(
                title = stringResource(R.string.integrity10_threads),
                value = if (fingerprint.running) fingerprint.threads.toString() else noValue
            )
            RowDivider(inset = false)
            GroupRow(
                title = stringResource(R.string.integrity10_warmup),
                value = if (fingerprint.running && fingerprint.warmupMs >= 0L) {
                    stringResource(R.string.integrity10_ms, fingerprint.warmupMs)
                } else {
                    noValue
                }
            )
            RowDivider(inset = false)
            GroupRow(
                title = stringResource(R.string.integrity10_ort),
                value = fingerprint.ortVersion ?: unreadable
            )
        }

        // ---------------------------------------------------------------- SHA-256 fingerprint
        InsetGroup(
            header = stringResource(R.string.integrity10_sha_header),
            footer = stringResource(R.string.integrity10_sha_how) + " " +
                stringResource(R.string.integrity10_sha_long_press)
        ) {
            HashRow(
                label = stringResource(R.string.integrity10_sha_measured),
                hash = measured,
                placeholder = unreadable,
                onLongPress = { copyHash(it) }
            )
            RowDivider(inset = false)
            HashRow(
                label = stringResource(R.string.integrity10_sha_expected),
                hash = expected.ifEmpty { null },
                placeholder = stringResource(R.string.integrity10_sha_verify_no_pin),
                onLongPress = { copyHash(it) }
            )
            RowDivider(inset = false)
            GroupRow(title = verifyText, icon = verifyIcon, iconTint = verifyColor)
        }
        if (measured != null) {
            CopyButton(
                stringResource(R.string.integrity10_sha_copy),
                copiedText = copiedText,
                onCopy = { copyHash(measured, toast = false) },
                color = Sf.colors.secondary
            )
        }
        SecondaryButton(
            stringResource(R.string.integrity10_refresh),
            onClick = { refresh++ },
            color = Sf.colors.secondary
        )
        Spacer(Modifier.height(Sf.groupGap))

        // ---------------------------------------------------------------- 2. egress meter
        val sample = egress
        SectionHeader(stringResource(R.string.integrity10_egress_header))
        SurfaceCard {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatTile(
                    label = stringResource(R.string.integrity10_egress_tx),
                    value = sample?.let { humanBytes(it.txBytes) } ?: if (loading) measuringText else unmeasurable,
                    modifier = Modifier.weight(1f)
                )
                StatTile(
                    label = stringResource(R.string.integrity10_egress_rx),
                    value = sample?.let { humanBytes(it.rxBytes) } ?: if (loading) measuringText else unmeasurable,
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.height(10.dp))
            if (sample != null && EgressMeter.isMeasurable(sample)) {
                // The raw count in mono, so the human figure above can be checked against it.
                Text(
                    stringResource(
                        R.string.integrity10_egress_raw_line,
                        sample.txBytes.toString(),
                        sample.rxBytes.toString()
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = Sf.colors.secondary
                )
            } else if (sample != null) {
                Text(
                    stringResource(R.string.integrity10_egress_unmeasurable_why),
                    style = MaterialTheme.typography.bodySmall,
                    color = Sf.colors.attention
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.integrity10_egress_since_boot),
                style = MaterialTheme.typography.bodySmall,
                color = Sf.colors.muted
            )

            Spacer(Modifier.height(16.dp))
            PrimaryButton(
                text = if (measuring) {
                    stringResource(R.string.integrity10_measure_running, secondsLeft)
                } else {
                    stringResource(R.string.integrity10_measure)
                },
                onClick = {
                    if (!measuring) {
                        measuring = true
                        delta = null
                        secondsLeft = MEASURE_WAIT_SECONDS
                        scope.launch {
                            val baseline = withContext(Dispatchers.IO) { EgressMeter.sample() }
                            for (s in MEASURE_WAIT_SECONDS downTo 1) {
                                secondsLeft = s
                                delay(1_000L)
                            }
                            secondsLeft = 0
                            val now = withContext(Dispatchers.IO) { EgressMeter.sample() }
                            delta = EgressMeter.delta(baseline, now)
                            egress = now
                            measuring = false
                            haptics.confirm()
                        }
                    }
                },
                enabled = !measuring,
                icon = Icons.Outlined.Refresh
            )
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.integrity10_measure_note),
                style = MaterialTheme.typography.bodySmall,
                color = Sf.colors.muted
            )

            val d = delta
            if (d != null) {
                Spacer(Modifier.height(14.dp))
                Text(
                    stringResource(R.string.integrity10_measure_result),
                    style = Sf.label.copy(fontSize = 12.sp, lineHeight = 17.sp),
                    color = Sf.colors.secondary
                )
                Spacer(Modifier.height(4.dp))
                if (EgressMeter.isMeasurable(d)) {
                    Text(
                        stringResource(
                            R.string.integrity10_measure_result_line,
                            humanBytes(d.txBytes).orEmpty(),
                            humanBytes(d.rxBytes).orEmpty()
                        ),
                        style = MaterialTheme.typography.bodyLarge,
                        color = Sf.colors.ink
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        stringResource(
                            R.string.integrity10_egress_raw_line,
                            d.txBytes.toString(),
                            d.rxBytes.toString()
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = Sf.colors.secondary
                    )
                } else {
                    Text(
                        stringResource(R.string.integrity10_egress_unmeasurable_why),
                        style = MaterialTheme.typography.bodySmall,
                        color = Sf.colors.attention
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
            Text(
                stringResource(R.string.integrity10_egress_what),
                style = MaterialTheme.typography.bodySmall,
                color = Sf.colors.muted
            )
        }
        Spacer(Modifier.height(Sf.groupGap))

        // ---------------------------------------------------------------- 3. what leaves the phone
        SectionHeader(stringResource(R.string.integrity10_types_header))
        Text(
            stringResource(R.string.integrity10_types_lead),
            style = MaterialTheme.typography.bodyMedium,
            color = Sf.colors.secondary,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        Spacer(Modifier.height(10.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            InfoChip(stringResource(R.string.integrity10_chip_no_image), Icons.Outlined.ImageNotSupported)
            InfoChip(stringResource(R.string.integrity10_chip_no_text), Icons.Outlined.Block)
        }
        Spacer(Modifier.height(14.dp))

        // Index into TypeFilter.values(), not the enum itself: an Int is always bundle-safe for
        // rememberSaveable, an enum relies on the auto-saver accepting Serializable.
        var filterIndex by rememberSaveable { mutableIntStateOf(0) }
        val senderFilter = TypeFilter.values()[filterIndex.coerceIn(0, TypeFilter.values().lastIndex)]
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TypeFilter.values().forEachIndexed { index, f ->
                GlassChip(
                    text = stringResource(f.label),
                    selected = senderFilter == f,
                    onClick = { filterIndex = index }
                )
            }
        }
        Spacer(Modifier.height(14.dp))

        val visible = MESSAGE_TYPES.filter { type ->
            when (senderFilter) {
                TypeFilter.ALL -> true
                TypeFilter.CHILD -> type.fromChild
                TypeFilter.PARENT -> type.fromParent
            }
        }
        InsetGroup(footer = stringResource(R.string.integrity10_types_footer)) {
            visible.forEachIndexed { i, type ->
                if (i > 0) RowDivider(inset = false)
                GroupRow(
                    title = stringResource(type.title),
                    subtitle = stringResource(type.body)
                )
            }
        }

        // ---------------------------------------------------------------- 4. known issues
        SectionHeader(stringResource(R.string.integrity10_known_header))
        Text(
            stringResource(R.string.integrity10_known_lead),
            style = MaterialTheme.typography.bodyMedium,
            color = Sf.colors.secondary,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        Spacer(Modifier.height(10.dp))
        InsetGroup(footer = stringResource(R.string.integrity10_known_footer)) {
            KNOWN_ISSUES.forEachIndexed { i, issue ->
                if (i > 0) RowDivider(inset = false)
                GroupRow(
                    title = stringResource(issue.title),
                    subtitle = stringResource(issue.body),
                    icon = Icons.Outlined.WarningAmber,
                    iconTint = Sf.colors.attention
                )
            }
        }

        // ---------------------------------------------------------------- 5. what this does not prove
        InsetGroup(header = stringResource(R.string.integrity10_limit_header)) {
            GroupRow(
                title = stringResource(R.string.integrity10_limit_traffic_title),
                subtitle = stringResource(R.string.integrity10_limit_traffic_body),
                icon = Icons.Outlined.Info,
                iconTint = Sf.colors.muted
            )
            RowDivider(inset = false)
            GroupRow(
                title = stringResource(R.string.integrity10_limit_screen_title),
                subtitle = stringResource(R.string.integrity10_limit_screen_body),
                icon = Icons.Outlined.Info,
                iconTint = Sf.colors.muted
            )
        }
    }
}

// -------------------------------------------------------------------- model fingerprint

/** What the screen knows about the running model; read once per refresh, off the main thread. */
private data class Fingerprint(
    val running: Boolean = false,
    val assetPath: String = "",
    val measuredSha: String? = null,
    val expectedSha: String = "",
    val ortVersion: String? = null,
    val threads: Int = 0,
    val warmupMs: Long = -1L
)

private enum class VerifyState { LOADING, MATCH_RUNNING, MATCH_IDLE, MISMATCH, NO_PIN, UNREADABLE }

/**
 * Reads the fingerprint from `ModelRuntime` and hashes the packaged asset.
 *
 * The hash is measured here, not taken from `ModelRuntime`: hashing the asset is what makes the
 * check a measurement rather than a restatement of the load gate. `ModelRuntime` refuses to adopt
 * a session whose bytes do not match the pin, so a match on the running file means the same bytes
 * the model runs from.
 *
 * When no model is loaded (the protection is not running, or this is the parent's phone) the
 * packaged model file is verified instead, and the screen says so.
 */
private fun readFingerprint(context: Context): Fingerprint {
    val active = ModelRuntime.activeAssetPath
    val running = active.isNotBlank()
    val path = if (running) active else MODEL_ASSET
    return Fingerprint(
        running = running,
        assetPath = path,
        measuredSha = hashAsset(context, path),
        expectedSha = expectedHashFor(path),
        ortVersion = ortVersion(),
        threads = ModelRuntime.intraOpThreads,
        warmupMs = ModelRuntime.warmupMs
    )
}

/**
 * SHA-256 of the asset, streamed in 64 KB chunks, or null when it cannot be read.
 *
 * Streaming on purpose: the model is 12 MB, and reading it into a `ByteArray` just to hash it
 * would spike the heap on a screen that may be opened while the detector holds its own copy. The
 * hex is identical to `ModelRuntime.sha256Hex` (same digest, same lowercase encoding).
 */
private fun hashAsset(context: Context, assetPath: String): String? = try {
    val digest = MessageDigest.getInstance("SHA-256")
    context.assets.open(assetPath).use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n <= 0) break
            digest.update(buffer, 0, n)
        }
    }
    digest.digest().joinToString("") { "%02x".format(it) }
} catch (t: Throwable) {
    null
}

/** The hash burned into the APK at build time (`modelSha` in app/build.gradle.kts); empty = not pinned. */
private fun expectedHashFor(assetPath: String): String =
    if (assetPath == MODEL_ASSET) BuildConfig.MODEL_SHA256 else ""

/**
 * The ONNX Runtime version actually loaded by this process (`OrtEnvironment.getVersion()`), not the
 * dependency version from the build file. Null when the native library cannot be started here.
 */
private fun ortVersion(): String? = try {
    OrtEnvironment.getEnvironment().version
} catch (t: Throwable) {
    null
}

/**
 * First 8 hex, an ellipsis, last 8 hex. A full 64-character hash does not fit on a phone screen
 * and wraps into an unreadable block; the full value stays available by long-press.
 */
private fun groupedHash(hash: String): String {
    val clean = hash.trim()
    if (clean.length <= 20) return clean
    return clean.substring(0, 8) + " … " + clean.substring(clean.length - 8)
}

/** One hash as a mono, grouped line; long-press copies the full value when [onLongPress] is given. */
@Composable
private fun HashRow(
    label: String,
    hash: String?,
    placeholder: String,
    onLongPress: ((String) -> Unit)?
) {
    // Bound to explicitly typed non-null locals first, so the gesture lambda captures plain
    // `String` / `(String) -> Unit` values instead of relying on smart casts across a lambda.
    val pressModifier = if (hash != null && onLongPress != null) {
        val full: String = hash
        val copy: (String) -> Unit = onLongPress
        Modifier.pointerInput(full) { detectTapGestures(onLongPress = { copy(full) }) }
    } else {
        Modifier
    }
    Column(
        Modifier
            .fillMaxWidth()
            .then(pressModifier)
            .padding(horizontal = Sf.rowPadding, vertical = 12.dp)
    ) {
        Text(
            label,
            style = Sf.label.copy(fontSize = 12.sp, lineHeight = 17.sp),
            color = Sf.colors.secondary
        )
        Spacer(Modifier.height(4.dp))
        Text(
            if (hash != null) groupedHash(hash) else placeholder,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.6.sp),
            color = Sf.colors.ink
        )
    }
}

// -------------------------------------------------------------------- egress helpers

/** Human form for a byte count, or null when the platform reported [EgressMeter.UNMEASURABLE]. */
private fun humanBytes(bytes: Long): String? = when {
    bytes < 0L -> null
    bytes < 1_000L -> "$bytes B"
    bytes < 1_000_000L -> String.format(Locale.getDefault(), "%.1f KB", bytes / 1_000.0)
    else -> String.format(Locale.getDefault(), "%.1f MB", bytes / 1_000_000.0)
}

// -------------------------------------------------------------------- message types

private enum class TypeFilter(val label: Int) {
    ALL(R.string.integrity10_filter_all),
    CHILD(R.string.integrity10_filter_child),
    PARENT(R.string.integrity10_filter_parent)
}

/**
 * The twelve message types of `WireMessage` (core/sync/SyncEngine.kt) and docs/ARCHITECTURE.md.
 * `pin_update` travels both ways (newest `at` wins), so it is listed under both senders.
 * Nothing here carries pixels, text or a screenshot.
 */
private data class MessageType(
    val title: Int,
    val body: Int,
    val fromChild: Boolean,
    val fromParent: Boolean
)

private val MESSAGE_TYPES = listOf(
    MessageType(
        R.string.integrity10_type_time_request,
        R.string.integrity10_type_time_request_body,
        fromChild = true, fromParent = false
    ),
    MessageType(
        R.string.integrity10_type_time_answer,
        R.string.integrity10_type_time_answer_body,
        fromChild = false, fromParent = true
    ),
    MessageType(
        R.string.integrity10_type_pause_request,
        R.string.integrity10_type_pause_request_body,
        fromChild = true, fromParent = false
    ),
    MessageType(
        R.string.integrity10_type_pause_answer,
        R.string.integrity10_type_pause_answer_body,
        fromChild = false, fromParent = true
    ),
    MessageType(
        R.string.integrity_type_answer_note,
        R.string.integrity_type_answer_note_body,
        fromChild = false, fromParent = true
    ),
    MessageType(
        R.string.integrity_type_checkin,
        R.string.integrity_type_checkin_body,
        fromChild = true, fromParent = false
    ),
    MessageType(
        R.string.integrity10_type_signal,
        R.string.integrity10_type_signal_body,
        fromChild = true, fromParent = false
    ),
    MessageType(
        R.string.integrity10_type_limits_update,
        R.string.integrity10_type_limits_update_body,
        fromChild = false, fromParent = true
    ),
    MessageType(
        R.string.integrity10_type_agreement_update,
        R.string.integrity10_type_agreement_update_body,
        fromChild = false, fromParent = true
    ),
    MessageType(
        R.string.integrity10_type_quick_action,
        R.string.integrity10_type_quick_action_body,
        fromChild = false, fromParent = true
    ),
    MessageType(
        R.string.integrity10_type_heartbeat,
        R.string.integrity10_type_heartbeat_body,
        fromChild = true, fromParent = false
    ),
    MessageType(
        R.string.integrity10_type_location,
        R.string.integrity10_type_location_body,
        fromChild = true, fromParent = false
    ),
    MessageType(
        R.string.integrity10_type_pin_update,
        R.string.integrity10_type_pin_update_body,
        fromChild = true, fromParent = true
    ),
    MessageType(
        R.string.integrity10_type_protection_update,
        R.string.integrity10_type_protection_update_body,
        fromChild = false, fromParent = true
    ),
    MessageType(
        R.string.integrity10_type_app_list,
        R.string.integrity10_type_app_list_body,
        fromChild = true, fromParent = false
    ),
    MessageType(
        R.string.integrity10_type_app_list_request,
        R.string.integrity10_type_app_list_request_body,
        fromChild = false, fromParent = true
    )
)

// -------------------------------------------------------------------- known issues

/** A known mistake: title and one plain sentence. */
private data class KnownIssue(val title: Int, val body: Int)

/** Hand-written, deliberately unsoftened. If this list shrinks, the model changed, not the wording. */
private val KNOWN_ISSUES = listOf(
    KnownIssue(
        R.string.integrity10_known_skin_title,
        R.string.integrity10_known_skin_body
    ),
    KnownIssue(
        R.string.integrity10_known_drawn_title,
        R.string.integrity10_known_drawn_body
    ),
    KnownIssue(
        R.string.integrity10_known_photo_title,
        R.string.integrity10_known_photo_body
    ),
    KnownIssue(
        R.string.integrity10_known_small_title,
        R.string.integrity10_known_small_body
    ),
    KnownIssue(
        R.string.integrity10_known_swim_title,
        R.string.integrity10_known_swim_body
    )
)
