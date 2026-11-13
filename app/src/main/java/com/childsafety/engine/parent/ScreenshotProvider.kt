package com.childsafety.engine.parent

import android.graphics.Bitmap
import android.os.Build
import com.childsafety.engine.accessibility.SafeFrameAccessibilityService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * One-shot frame requests served by the running MediaProjection pipeline
 * ([com.childsafety.engine.capture.ScreenFrameProcessor] calls [deliver]).
 */
object FrameSnapshotBus {
    private val lock = Any()
    private val waiters = ArrayList<CompletableDeferred<Bitmap>>()

    val hasPending: Boolean get() = synchronized(lock) { waiters.isNotEmpty() }

    fun request(): CompletableDeferred<Bitmap> {
        val d = CompletableDeferred<Bitmap>()
        synchronized(lock) { waiters.add(d) }
        return d
    }

    fun cancel(d: CompletableDeferred<Bitmap>) {
        synchronized(lock) { waiters.remove(d) }
    }

    /** Hands a frame to every waiter. Each waiter gets its own copy. */
    fun deliver(frame: Bitmap) {
        val list = synchronized(lock) { ArrayList(waiters).also { waiters.clear() } }
        for (d in list) d.complete(frame.copy(Bitmap.Config.ARGB_8888, false))
    }
}

/**
 * Takes a screenshot for an alert using the best available source:
 *  1. Accessibility service `takeScreenshot` (Android 11+): works any time, no consent dialog.
 *  2. The running MediaProjection capture (the existing SafeFrame screen protection).
 * Returns null if neither is available; the alert is still sent, just without a picture.
 */
object ScreenshotProvider {

    private const val MAX_DIMENSION = 1600
    private const val JPEG_QUALITY = 72
    private const val FRAME_TIMEOUT_MS = 1_500L

    suspend fun captureJpeg(): ByteArray? {
        val bmp = captureBitmap() ?: return null
        return try { encode(bmp) } finally { bmp.recycle() }
    }

    private suspend fun captureBitmap(): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            SafeFrameAccessibilityService.instance?.let { svc ->
                svc.captureScreen()?.let { return it }
            }
        }
        if (com.childsafety.engine.capture.MediaProjectionService.isServiceRunning) {
            val d = FrameSnapshotBus.request()
            val frame = withTimeoutOrNull(FRAME_TIMEOUT_MS) { d.await() }
            if (frame == null) FrameSnapshotBus.cancel(d)
            return frame
        }
        return null
    }

    private fun encode(src: Bitmap): ByteArray {
        val longest = max(src.width, src.height)
        val scaled = if (longest > MAX_DIMENSION) {
            val f = MAX_DIMENSION.toFloat() / longest
            Bitmap.createScaledBitmap(src, (src.width * f).roundToInt(), (src.height * f).roundToInt(), true)
        } else src
        return try {
            ByteArrayOutputStream(256 * 1024).use { out ->
                scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
                out.toByteArray()
            }
        } finally {
            if (scaled !== src) scaled.recycle()
        }
    }
}
