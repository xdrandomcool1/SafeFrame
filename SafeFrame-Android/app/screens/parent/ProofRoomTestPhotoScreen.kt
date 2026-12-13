package com.childsafety.engine.ui.parent

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.ImageNotSupported
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.childsafety.engine.R
import com.childsafety.engine.ai.BoxExplanation
import com.childsafety.engine.ai.DetectionTuning
import com.childsafety.engine.ai.DetectorLab
import com.childsafety.engine.ai.Explanation
import com.childsafety.engine.ai.MaskRules
import com.childsafety.engine.ai.SkinTone
import com.childsafety.engine.ui.components.CapsuleButton
import com.childsafety.engine.ui.components.EmptyState
import com.childsafety.engine.ui.components.InfoChip
import com.childsafety.engine.ui.components.Page
import com.childsafety.engine.ui.components.PrimaryButton
import com.childsafety.engine.ui.components.SectionHeader
import com.childsafety.engine.ui.components.StatTile
import com.childsafety.engine.ui.components.StatusDot
import com.childsafety.engine.ui.components.SurfaceCard
import com.childsafety.engine.ui.theme.Sf
import com.childsafety.engine.ui.theme.SfPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * 2.10.0 (competition): the Proof Room. A parent picks one photo and the *real* detector runs on
 * it on the device; every candidate box is drawn over the photo with the numbers that decided it.
 *
 * Why this screen exists: the product claims "the analysis happens on the phone". A claim like
 * that is only worth something if it can be checked, so this screen is built to be falsifiable —
 * it shows the skips too (a decorative demo would only show masks), it reports the model's
 * checksum and latency, and it says "the model did not run" instead of implying "safe".
 *
 * [DetectorLab] does the work; this file only presents. It never writes the photo anywhere.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProofRoomScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settingsLabel = stringResource(R.string.tab_settings)

    var image by remember { mutableStateOf<ImageBitmap?>(null) }
    var report by remember { mutableStateOf<DetectorLab.Report?>(null) }
    var running by remember { mutableStateOf(false) }
    var unreadable by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(-1) }
    var offline by remember { mutableStateOf(!hasValidatedInternet(context)) }

    // The network chip must not lie: it is re-read whenever the screen comes back to the front,
    // because airplane mode is toggled outside the app.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) offline = !hasValidatedInternet(context)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    // The lab keeps a detector (session + letterbox buffers) alive between photos. Leaving the
    // screen gives those buffers back; the shared model session itself stays loaded.
    DisposableEffect(Unit) {
        onDispose { DetectorLab.release() }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { picked ->
        if (picked == null) return@rememberLauncherForActivityResult
        image = null
        report = null
        selected = -1
        unreadable = false
        failed = false
        running = true
        scope.launch {
            try {
                // A display copy is decoded here because DetectorLab drops its own bitmap as soon
                // as the analysis is done (nothing of the photo is allowed to linger). Same
                // pixels, same boxes: the boxes are normalized over the image, not over this copy.
                val decoded = withContext(Dispatchers.IO) { decodeForDisplay(context, picked) }
                image = decoded
                if (decoded == null) {
                    unreadable = true
                    return@launch
                }
                report = DetectorLab.analyse(context, picked)
            } catch (cancelled: CancellationException) {
                // Leaving the screen mid-analysis is not a failure to report.
                throw cancelled
            } catch (_: Throwable) {
                // A stuck "running" line would be worse than an error: it would look like work in
                // progress forever, and never like a result. Say the model did not run instead.
                failed = true
            } finally {
                running = false
            }
        }
    }
    val pick = {
        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    Page(
        title = stringResource(R.string.proof10_title),
        subtitle = stringResource(R.string.proof10_subtitle),
        backLabel = settingsLabel,
        onBack = onClose
    ) {
        // Header facts: the network state (green only when there really is no validated internet)
        // and the one promise this screen is about.
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            NetworkBadge(offline = offline)
            InfoChip(stringResource(R.string.proof10_privacy), Icons.Outlined.Lock)
        }
        Spacer(Modifier.height(Sf.groupGap))

        // The photo is shown as soon as it is decoded, so the parent sees what is being analysed
        // while the model still runs; the boxes arrive with the report.
        val shown = image
        val current = report
        if (shown != null) {
            PhotoCard(
                image = shown,
                boxes = current?.boxes.orEmpty(),
                selected = selected,
                onSelect = { selected = it }
            )
            Spacer(Modifier.height(Sf.groupGap))
        }

        if (running) {
            RunningCard()
        } else if (unreadable) {
            SurfaceCard {
                EmptyState(
                    icon = Icons.Outlined.ImageNotSupported,
                    title = stringResource(R.string.proof10_unreadable_title),
                    body = stringResource(R.string.proof10_unreadable_body)
                )
                PrimaryButton(stringResource(R.string.proof10_pick), onClick = pick, icon = Icons.Outlined.PhotoLibrary)
            }
        } else if (failed || current?.inferenceFailed == true) {
            // Both a failed report and a thrown analysis land here: the screen must say the model
            // did not run, never imply the photo is clean.
            SurfaceCard {
                EmptyState(
                    icon = Icons.Outlined.ImageNotSupported,
                    title = stringResource(R.string.proof10_failed_title),
                    body = stringResource(R.string.proof10_failed_body)
                )
            }
        } else if (current == null) {
            SurfaceCard {
                Text(
                    stringResource(R.string.proof10_pick_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Sf.colors.secondary
                )
                Spacer(Modifier.height(16.dp))
                PrimaryButton(stringResource(R.string.proof10_pick), onClick = pick, icon = Icons.Outlined.PhotoLibrary)
            }
        } else if (current.boxes.isEmpty()) {
            SurfaceCard {
                EmptyState(
                    icon = Icons.Outlined.Search,
                    title = stringResource(R.string.proof10_empty_title),
                    body = stringResource(R.string.proof10_empty_body)
                )
            }
        } else {
            // The selected box's numbers sit directly under the photo: the parent taps an outline
            // and the reason is where the eye already is, not three cards further down.
            DetailCard(boxes = current.boxes, selected = selected)
            Spacer(Modifier.height(Sf.groupGap))
            SummaryStrip(current)
            Spacer(Modifier.height(Sf.groupGap))
            Histogram(current)
        }

        // Retry stays reachable after every outcome, including a failure: the point of the screen
        // is that the parent can try again and see for themselves. No receipt for a failed run —
        // "0 boxes" on a receipt would read like a clean bill of health.
        if (!running && shown != null) {
            val receipt = current?.takeIf { !it.inferenceFailed }
            Spacer(Modifier.height(Sf.groupGap))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CapsuleButton(
                    text = stringResource(R.string.proof10_pick_again),
                    onClick = pick,
                    filled = true,
                    icon = Icons.Outlined.PhotoLibrary
                )
                if (receipt != null) {
                    CapsuleButton(
                        text = stringResource(R.string.proof10_receipt),
                        onClick = { shareReceipt(context, receipt) },
                        icon = Icons.Outlined.Share
                    )
                }
            }
            if (receipt != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.proof10_receipt_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = Sf.colors.muted,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }
        }
    }
}

/**
 * The photo and its boxes in one card. The frame ratio is clamped so a very tall screenshot or a
 * panorama cannot take over the page; the canvas letterboxes whatever is left over, which is why
 * the outlines stay on the body part they belong to.
 */
@Composable
private fun PhotoCard(image: ImageBitmap, boxes: List<BoxExplanation>, selected: Int, onSelect: (Int) -> Unit) {
    SurfaceCard(padding = PaddingValues(12.dp)) {
        val ratio = image.width.toFloat() / image.height.toFloat()
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(ratio.coerceIn(0.55f, 1.9f))
                .clip(Sf.iconTileShape)
                .background(SfPalette.Plate)
        ) {
            ProofRoomCanvas(
                image = image,
                boxes = boxes,
                selected = selected,
                onSelect = onSelect,
                modifier = Modifier.fillMaxSize()
            )
        }
        Spacer(Modifier.height(12.dp))
        // Same tokens the canvas draws with, so the legend cannot drift from the outlines.
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            LegendSwatch(Sf.colors.accent, stringResource(R.string.proof10_legend_masked))
            LegendSwatch(Sf.colors.secondary.copy(alpha = 0.55f), stringResource(R.string.proof10_legend_skipped))
            LegendSwatch(Sf.colors.ink, stringResource(R.string.proof10_legend_selected))
        }
    }
}

/** One legend entry: the outline colour as a small ring, then its words. */
@Composable
private fun LegendSwatch(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(12.dp).border(1.5.dp, color))
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = Sf.colors.secondary)
    }
}

/** The numbers of one run: how many boxes, how many of them would be masked, and what ran. */
@Composable
private fun SummaryStrip(report: DetectorLab.Report) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        StatTile(stringResource(R.string.proof10_sum_boxes), report.boxes.size.toString(), Modifier.weight(1f))
        StatTile(stringResource(R.string.proof10_sum_masked), report.masked.size.toString(), Modifier.weight(1f))
        StatTile(stringResource(R.string.proof10_sum_skipped), report.skipped.size.toString(), Modifier.weight(1f))
    }
    Spacer(Modifier.height(10.dp))
    Text(
        stringResource(R.string.proof10_sum_meta, report.model, report.tiles, report.latencyMs),
        style = Sf.figure.copy(fontSize = 12.sp, lineHeight = 17.sp),
        color = Sf.colors.muted,
        modifier = Modifier.padding(horizontal = 4.dp)
    )
}

/**
 * The payload: the selected box's class, its score and the single number that decided it. A skip
 * with a numeric cause shows measured vs required ([Explanation.measuredFor]/[thresholdFor]) so
 * "it skipped this" can be checked against "and it needed that".
 */
@Composable
private fun DetailCard(boxes: List<BoxExplanation>, selected: Int) {
    SurfaceCard {
        SectionHeader(stringResource(R.string.proof10_detail_header))
        val box = boxes.getOrNull(selected)
        if (box == null) {
            Text(
                stringResource(R.string.proof10_detail_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = Sf.colors.secondary
            )
            return@SurfaceCard
        }
        // The skin minimum that actually applied: the live path uses the tuned per-class value.
        val tuning = DetectionTuning.current
        val minSkin = SkinTone.minSkinFor(box.classId, tuning.minSkin, tuning.minSkinTorso)
        val required = Explanation.thresholdFor(box, minSkin)
        val measured = Explanation.measuredFor(box)
        val token = stringResource(tokenLabel(Explanation.decisionToken(box.decision)))

        Text(
            stringResource(R.string.proof10_detail_title, selected + 1, box.className),
            style = MaterialTheme.typography.titleMedium,
            color = Sf.colors.ink,
            modifier = Modifier.semantics { heading() }
        )
        Spacer(Modifier.height(6.dp))
        // The verdict is the whole payload: class, the number that decided it, what it had to
        // beat, and the token the detection log uses for the same reason.
        Text(
            verdictLine(box, required, measured, token),
            style = Sf.figure.copy(fontSize = 13.sp, lineHeight = 19.sp),
            color = if (box.masked) Sf.colors.accent else Sf.colors.ink
        )
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(
                R.string.proof10_facts,
                if (box.skin < 0f) stringResource(R.string.proof10_unknown_value) else two(box.skin),
                percent(box.area)
            ),
            style = MaterialTheme.typography.bodySmall,
            color = Sf.colors.muted
        )
        if (box.alwaysMasked) {
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.proof10_note_always),
                style = MaterialTheme.typography.bodySmall,
                color = Sf.colors.muted
            )
        }
    }
}

/** The one-line decision: measured value against what it had to beat, then the token. */
@Composable
private fun verdictLine(box: BoxExplanation, required: Float, measured: Float, token: String): String = when {
    // A bare genitalia/anus box was not decided by the size rule but by the explicit floor, so the
    // gate shown must be that floor: showing 0.55 for a box masked at 0.80 would be a false receipt.
    box.alwaysMasked -> stringResource(
        R.string.proof10_verdict_mask, box.className, two(box.score), two(MaskRules.EXPLICIT_ALWAYS), token
    )
    box.masked -> {
        val gate = if (box.required > 0f) box.required else box.threshold
        stringResource(R.string.proof10_verdict_mask, box.className, two(box.score), two(gate), token)
    }
    // SKIP_HUGE is the one skip whose gate is an upper bound, and [Explanation.thresholdFor]
    // deliberately answers -1 for it. The real bound is the tuned size ceiling, so show that.
    box.decision == MaskRules.SKIP_HUGE -> stringResource(
        R.string.proof10_verdict_max, box.className, percent(box.area), percent(DetectionTuning.current.maxArea), token
    )
    measured >= 0f && required > 0f -> {
        val label = stringResource(measuredLabel(box.decision))
        stringResource(R.string.proof10_verdict_compare, box.className, label, two(measured), two(required), token)
    }
    // The remaining skips (wait/flat/edge/chrome) carry no measured number in [BoxExplanation]: the
    // reason token is the whole answer, and area/skin are on the facts line above.
    else -> stringResource(R.string.proof10_verdict_reason, box.className, two(box.score), token)
}

/** Which number the skip was decided on, as a label ("score", "skin", "aspect"). */
private fun measuredLabel(decision: Int): Int = when (decision) {
    MaskRules.BELOW, MaskRules.SKIP_SIZE -> R.string.proof10_measured_score
    MaskRules.SKIP_SKIN -> R.string.proof10_measured_skin
    MaskRules.SKIP_SHAPE, MaskRules.SKIP_ASPECT -> R.string.proof10_measured_aspect
    else -> R.string.proof10_measured_score
}

/** Compact `token → count` chips, in the detector's own token order so two runs compare by eye. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Histogram(report: DetectorLab.Report) {
    SectionHeader(stringResource(R.string.proof10_hist_header))
    val counts = report.skipHistogram()
    if (counts.isEmpty()) {
        Text(
            stringResource(R.string.proof10_hist_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = Sf.colors.secondary,
            modifier = Modifier.padding(horizontal = 4.dp)
        )
        return
    }
    val tokens = Explanation.TOKENS.filter { counts.containsKey(it) } +
        counts.keys.filter { it !in Explanation.TOKENS }.sorted()
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        tokens.forEach { token ->
            InfoChip(
                text = stringResource(R.string.proof10_hist_chip, stringResource(tokenLabel(token)), counts.getValue(token)),
                icon = Icons.Outlined.Block
            )
        }
    }
}

@Composable
private fun RunningCard() {
    SurfaceCard {
        Text(
            stringResource(R.string.proof10_running),
            style = Sf.figure.copy(fontSize = 13.sp, lineHeight = 19.sp),
            color = Sf.colors.accent
        )
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.proof10_running_body),
            style = MaterialTheme.typography.bodyMedium,
            color = Sf.colors.secondary
        )
    }
}

/** The real state of the network: green only when there is no validated internet capability. */
@Composable
private fun NetworkBadge(offline: Boolean) {
    Row(
        Modifier
            .clip(Sf.chipShape)
            .background(Sf.colors.raised)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        StatusDot(if (offline) Sf.colors.ok else Sf.colors.muted)
        Spacer(Modifier.width(6.dp))
        Text(
            stringResource(if (offline) R.string.proof10_offline else R.string.proof10_online),
            style = MaterialTheme.typography.labelMedium,
            color = Sf.colors.ink
        )
    }
}

private fun tokenLabel(token: String): Int = when (token) {
    "mask" -> R.string.proof10_token_mask
    "below" -> R.string.proof10_token_below
    "skin" -> R.string.proof10_token_skin
    "size" -> R.string.proof10_token_size
    "wait" -> R.string.proof10_token_wait
    "shape" -> R.string.proof10_token_shape
    "huge" -> R.string.proof10_token_huge
    "aspect" -> R.string.proof10_token_aspect
    "flat" -> R.string.proof10_token_flat
    "edge" -> R.string.proof10_token_edge
    "chrome" -> R.string.proof10_token_chrome
    else -> R.string.proof10_token_unknown
}

/**
 * True only when the active network has a *validated* internet capability. `NET_CAPABILITY_INTERNET`
 * alone means "this network claims to route", not "it works"; the validated flag is what the system
 * sets after a real connectivity check, so an unvalidated captive portal counts as offline.
 *
 * When the state cannot be read at all it answers true (i.e. "not offline"): this chip is allowed to
 * be uninformative, but it must never tell the parent the phone is offline when it is not.
 */
internal fun hasValidatedInternet(context: Context): Boolean {
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return true
    val caps = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
    return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}

/** Shares the receipt as plain text. Nothing is written to disk; the text is the whole artifact. */
private fun shareReceipt(context: Context, report: DetectorLab.Report) {
    val text = DetectorLab.receiptText(report) { Explanation.decisionToken(it) }
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    val chooser = Intent.createChooser(send, context.getString(R.string.proof10_receipt_chooser))
    // A phone with no share target must not crash the screen it is meant to prove.
    runCatching { context.startActivity(chooser) }
}

/**
 * A display copy of the picked photo, capped at the same long side the analysis decode uses
 * ([DetectorLab.MAX_SIDE]), so the copy and the analysed pixels never diverge by a resize step.
 * Returns null when the file is not a readable image, so the screen can say so instead of showing
 * an empty frame.
 */
private fun decodeForDisplay(context: Context, uri: Uri): ImageBitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    runCatching { context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= DetectorLab.MAX_SIDE) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    val bitmap = runCatching {
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    }.getOrNull() ?: return null
    return bitmap.asImageBitmap()
}

// Dot decimals on purpose: the screen shows the same numbers as the receipt and the detection log,
// so a value read here must be searchable there. Locale-aware commas would break that.
private fun two(v: Float): String = String.format(Locale.US, "%.2f", v)

private fun percent(v: Float): String = String.format(Locale.US, "%.1f%%", v * 100f)
