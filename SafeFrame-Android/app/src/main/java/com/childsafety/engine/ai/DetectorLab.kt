package com.childsafety.engine.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream

/**
 * 2.10.0 (competition): runs the real detector on a single photo the user picked, and returns the
 * full decision trace for every candidate box. This is the engine behind the Proof Room.
 *
 * Guarantees, each of them load-bearing for the demo:
 *  - **The photo never leaves the phone and never touches disk.** It is decoded from the picked
 *    [Uri] straight into memory, downscaled to at most [MAX_SIDE] px, analysed, and dropped. No
 *    cache file, no upload, no log line with pixel data.
 *  - **It does not disturb live protection.** The detector's tensors are process-wide and guarded
 *    per lane ([ModelRuntime.laneLock]); a lab photo takes the same lane locks around its tiles,
 *    so it can never interleave with a live frame's run; lab mode in [PreciseSpatialDetector] skips
 *    the detection log and the temporal-confirm history.
 *  - **It uses the same thresholds as the live path** (the per-class table, the size rule, the skin
 *    filter, the remote tuning snapshot) — a photo is judged exactly like a screen frame. That is
 *    what makes the screen evidence rather than a demo animation.
 *
 * A private [PreciseSpatialDetector] instance is kept so repeated photos reuse the loaded session
 * and the letterbox scratch buffers.
 */
object DetectorLab {
    /** Long side cap. The live path letterboxes to 320 px anyway; this only bounds the decode. */
    const val MAX_SIDE = 1600

    /** One analysed photo. */
    data class Report(
        val boxes: List<BoxExplanation>,
        val latencyMs: Long,
        val width: Int,
        val height: Int,
        val inferenceFailed: Boolean,
        val model: String,
        val tiles: Int,
        /** SHA-256 of the running model file, for the receipt. */
        val modelSha256: String
    ) {
        val masked: List<BoxExplanation> get() = boxes.filter { it.masked }
        val skipped: List<BoxExplanation> get() = boxes.filter { !it.masked }

        /** How many boxes were skipped for each reason token ([Explanation.decisionToken]). */
        fun skipHistogram(): Map<String, Int> =
            skipped.groupingBy { Explanation.decisionToken(it.decision) }.eachCount()
    }

    @Volatile private var detector: PreciseSpatialDetector? = null

    /**
     * Analyses [uri]. Returns a failed [Report] rather than throwing when the image cannot be
     * decoded or the model is unavailable, so the screen can say so in plain words.
     */
    suspend fun analyse(context: Context, uri: Uri): Report = withContext(Dispatchers.Default) {
        val app = context.applicationContext
        val bitmap = decode(app, uri)
            ?: return@withContext Report(emptyList(), 0, 0, 0, true, "", 0, "")
        try {
            val d = detector ?: PreciseSpatialDetector(app).also { detector = it }
            // Same reasoning as the live path: load on demand, retry in the background if it fails.
            if (!d.ensureLoaded()) {
                return@withContext Report(
                    emptyList(), 0, bitmap.width, bitmap.height, true,
                    d.activeModelName, 0, modelSha(app)
                )
            }
            val boxes = ArrayList<BoxExplanation>(24)
            val started = System.nanoTime()
            val result = d.detect(bitmap, boxes)
            Report(
                boxes = boxes,
                latencyMs = (System.nanoTime() - started) / 1_000_000,
                width = bitmap.width,
                height = bitmap.height,
                inferenceFailed = result.inferenceFailed,
                model = d.activeModelName,
                tiles = d.lastTiles,
                modelSha256 = modelSha(app)
            )
        } finally {
            bitmap.recycle()
        }
    }

    /** Forgets the lab detector's scratch state (e.g. on app stop). The shared session stays. */
    @Synchronized
    fun release() {
        detector?.close()
        detector = null
    }

    /** Decodes [uri] with a long-side cap. Returns null when it is not a readable image. */
    private fun decode(context: Context, uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        readStream(context, uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val raw = readStream(context, uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        // ARGB_8888 is what the packer wants; a hardware bitmap cannot be read back cheaply.
        return if (raw.config == Bitmap.Config.ARGB_8888) raw else raw.copy(Bitmap.Config.ARGB_8888, false).also { raw.recycle() }
    }

    private fun readStream(context: Context, uri: Uri): InputStream? =
        runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()

    /** SHA-256 of the model actually in use, read from the asset (cached by the runtime). */
    private fun modelSha(context: Context): String {
        val path = ModelRuntime.activeAssetPath.ifEmpty { ModelRuntime.MODEL_ASSET }
        return runCatching {
            context.assets.open(path).use { PreciseSpatialDetector.sha256Hex(it.readBytes()) }
        }.getOrDefault("")
    }

    /** Small helper for the receipt: the report as a plain-text block. */
    fun receiptText(r: Report, decisionToken: (Int) -> String): String = buildString {
        appendLine("SafeFrame proof")
        appendLine("model: ${r.model} (${r.modelSha256})")
        appendLine("image: ${r.width}x${r.height}, tiles ${r.tiles}, ${r.latencyMs} ms")
        appendLine("boxes: ${r.boxes.size}, masked ${r.masked.size}, skipped ${r.skipped.size}")
        r.skipHistogram().forEach { (k, v) -> appendLine("  skip $k: $v") }
        r.boxes.forEach { b ->
            appendLine(
                "  ${b.className} ${"%.3f".format(b.score)} area ${"%.4f".format(b.area)} " +
                    "skin ${"%.2f".format(b.skin)} -> ${decisionToken(b.decision)}"
            )
        }
    }
}
