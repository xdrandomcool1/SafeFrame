package com.childsafety.engine.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.media.Image
import android.media.ImageReader
import android.os.SystemClock
import com.childsafety.engine.ai.SafetyCascadeEngine
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.metrics.PerformanceMonitor
import com.childsafety.engine.overlay.SafetyOverlayManager
import com.childsafety.engine.policy.PolicyEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * High-performance processor that pulls raw frames from ImageReader, converts them via buffer pool,
 * executes the 3-tier AI cascade, resolves policies, and updates overlays.
 */
class ScreenFrameProcessor(
    private val context: Context,
    val screenWidth: Int,
    val screenHeight: Int,
    val densityDpi: Int,
    val policyEngine: PolicyEngine,
    val overlayManager: SafetyOverlayManager,
    /** The ImageReader handler (capture thread): polls the foreground app while the capture is detached. */
    private val handler: android.os.Handler? = null,
    /**
     * Detaches (false) / re-attaches (true) the virtual display's surface: outside the watched apps
     * nothing is composed into the capture at all (2.6.0). Called on the capture thread.
     */
    private val setCaptureAttached: ((Boolean) -> Unit)? = null
) : ImageReader.OnImageAvailableListener {

    // Single-lane dispatcher: frames are strictly serialized, so release() only ever has to
    // wait for one in-flight inference and the ONNX session can never be closed mid-run
    // from a concurrent worker (native use-after-free crash on stop).
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))

    // Capture at most 800 px on the long side, at most half the screen, width aligned to 16 px
    // (CaptureSize, 2.6.0): the model never sees more than ~262x320 per tile.
    private val captureSize = com.childsafety.engine.ai.CaptureSize.of(screenWidth, screenHeight)
    val captureWidth = captureSize.first
    val captureHeight = captureSize.second

    // Low-res grid of the change detector in the capture's orientation (36x64 on a portrait phone),
    // so letterbox bars are found at ~1/64 of the height.
    private val cascadeEngine = SafetyCascadeEngine(
        context,
        if (captureHeight >= captureWidth) com.childsafety.engine.ai.ChangeDetector(36, 64)
        else com.childsafety.engine.ai.ChangeDetector(64, 36)
    )

    // Scroll tracking while plates are up (2.6.0): every captured frame, also the ones not analysed.
    private val scroll = com.childsafety.engine.ai.ScrollEstimator(captureHeight / ROW_STEP)
    private val sampleX = IntArray(SAMPLES) { ((2 * it + 1) * captureWidth) / (2 * SAMPLES) }
    /** Content scroll position, capture px (content moved down). Capture thread writes, worker reads. */
    @Volatile private var scrollPx = 0
    private var scrollTracking = false

    private val bufferPool = FrameBufferPool(captureWidth, captureHeight)

    private var unpackBuffer: ByteBuffer? = null

    private var lastProcessTimestamp = 0L

    // Written on the ImageReader handler thread, read/written from coroutine workers:
    // must be volatile for cross-core visibility (ARMv9 weak memory model).
    @Volatile
    private var isProcessing = false

    @Volatile
    var isPaused: Boolean = false
        set(value) {
            field = value
            if (!value) foregroundApps.invalidate()
        }

    private val foregroundApps = ForegroundAppTracker(context)
    private val ownPackage = context.packageName
    // Capture-thread only: whether the last frame was outside the watched apps.
    private var gatedOut = false
    private var gatedOutSince = 0L
    // Capture-thread only: the virtual display's surface is detached (outside the watched apps).
    private var detached = false
    private val pollWhileDetached = object : Runnable {
        override fun run() {
            if (released || !detached) return
            if (isPaused) { handler?.postDelayed(this, DETACHED_POLL_MS * 3); return } // screen off
            val now = System.currentTimeMillis()
            foregroundApps.poll(now)
            if (watches(foregroundApps.current)) {
                detached = false
                setCaptureAttached?.invoke(true)
            } else {
                handler?.postDelayed(this, DETACHED_POLL_MS)
            }
        }
    }
    private var appliedFloorMs = -1L
    // Worker-lane only: last time an "explicit image" signal was recorded for the parent.
    private var signalRecordedAt = 0L

    @Volatile
    private var released = false

    init {
        com.childsafety.engine.telemetry.DetectionLog.init(context)
        // Model load + warm-up runs on the single inference lane before any frame is
        // accepted (isProcessing drops frames meanwhile), keeping it off the main thread.
        isProcessing = true
        scope.launch {
            try {
                // Cached remote tuning (disk read) on the inference lane, before the first frame.
                com.childsafety.engine.config.RemoteConfig.init(context)
                if (!released) cascadeEngine.warmUp()
            } finally {
                isProcessing = false
            }
        }
    }

    override fun onImageAvailable(reader: ImageReader) {
        val image = try {
            reader.acquireLatestImage()
        } catch (e: Exception) {
            null
        } ?: return

        if (isPaused || released) {
            try { image.close() } catch (e: Exception) {}
            return
        }

        // Plates follow the content between analyses (also while the model is busy).
        trackScroll(image)

        // Drop immediately if cascade is already processing a frame to avoid queue buildup
        if (isProcessing) {
            try { image.close() } catch (e: Exception) {}
            return
        }

        val now = System.currentTimeMillis()

        // The parent's choice of apps: outside them nothing is analysed and nothing is covered.
        foregroundApps.poll(now)
        val protection = FamilyStore.state.value.protection
        val foreground = foregroundApps.current
        if (!watches(foreground)) {
            try { image.close() } catch (e: Exception) {}
            if (!gatedOut) {
                gatedOut = true
                gatedOutSince = now
                overlayManager.clearAll()
                scroll.reset()
                // Plate memory, crop and change history belong to the app that left.
                scope.launch { cascadeEngine.resetContent() }
            } else if (!detached && setCaptureAttached != null && handler != null && now - gatedOutSince > DETACH_AFTER_MS) {
                // Still outside the watched apps: stop composing frames into the capture at all.
                detached = true
                setCaptureAttached.invoke(false)
                handler.postDelayed(pollWhileDetached, DETACHED_POLL_MS)
            }
            return
        }
        gatedOut = false

        // The parent's scan frequency is a floor on the engine's adaptive rate (GEMINI.md §3C);
        // battery saver or a low battery raises the floor too (ScanPolicy, 2.6.0). Both only slow down.
        val recommendedFps = cascadeEngine.computeRecommendedFps()
        val m = PerformanceMonitor.metrics.value
        val floorMs = com.childsafety.engine.ai.ScanPolicy.minIntervalMs(
            protection.frequency.minIntervalMs, m.powerSave, m.batteryPct, m.charging
        )
        val minFrameIntervalMs = maxOf(1000L / recommendedFps, floorMs)
        if (floorMs != appliedFloorMs) {
            appliedFloorMs = floorMs
            // A slower scan keeps a plate up until the next look, so content cannot flash through.
            overlayManager.setPersistenceMs(maxOf(1000L, floorMs * 3 / 2))
        }

        if (now - lastProcessTimestamp < minFrameIntervalMs) {
            // Drop frame to enforce smooth adaptive FPS
            try { image.close() } catch (e: Exception) {}
            return
        }

        val bitmap = bufferPool.acquire()
        try {
            copyImageToBitmap(image, bitmap)
        } catch (e: IllegalStateException) {
            // Image was invalidated concurrently during screen-off or display transition
            bufferPool.release(bitmap)
            return
        } catch (e: Exception) {
            bufferPool.release(bitmap)
            return
        } finally {
            try {
                image.close()
            } catch (e: Exception) {
                // Ignore close exceptions
            }
        }

        lastProcessTimestamp = now
        isProcessing = true
        val capturedAtScroll = scrollPx
        // Remote tuning: at most hourly, fetched on its own thread (GEMINI.md §11).
        com.childsafety.engine.config.RemoteConfig.maybeRefresh(now)
        // Detection log (debug, off by default): which app the scores below belong to.
        com.childsafety.engine.telemetry.DetectionLog.currentApp = foreground.orEmpty()

        scope.launch {
            try {
                if (!isPaused && !released) {
                    processBitmap(bitmap, recommendedFps, capturedAtScroll)
                }
            } catch (_: Exception) {
            } finally {
                bufferPool.release(bitmap)
                isProcessing = false
            }
        }
    }

    private fun copyImageToBitmap(image: Image, bitmap: Bitmap) {
        val planes = try {
            image.planes
        } catch (e: Exception) {
            return
        }
        if (planes.isNullOrEmpty()) return
        val plane = planes[0] ?: return
        val buffer: ByteBuffer = try {
            plane.buffer
        } catch (e: Exception) {
            return
        }
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * image.width

        if (rowPadding == 0) {
            buffer.rewind()
            bitmap.copyPixelsFromBuffer(buffer)
        } else {
            val imgW = image.width
            val imgH = image.height
            val rowLen = imgW * pixelStride
            val totalBytes = imgW * imgH * 4

            val unpack = unpackBuffer?.takeIf { it.capacity() >= totalBytes }
                ?: ByteBuffer.allocateDirect(totalBytes).order(ByteOrder.nativeOrder()).also { unpackBuffer = it }
            unpack.clear()

            // Direct-to-direct bulk copy per row (no intermediate heap array)
            val capacity = buffer.capacity()
            for (y in 0 until imgH) {
                val start = y * rowStride
                buffer.limit(start + rowLen)
                buffer.position(start)
                unpack.put(buffer)
            }
            buffer.limit(capacity)
            unpack.flip()
            bitmap.copyPixelsFromBuffer(unpack)
        }
    }

    private fun processBitmap(bitmap: Bitmap, targetFps: Int, capturedAtScroll: Int) {
        // Execute 3-Tier AI Cascade
        val cascadeResult = cascadeEngine.processFrame(bitmap, capturedAtScroll)

        // Resolve Policy Rules against Detections
        val policyDecision = policyEngine.evaluate(
            evaluation = cascadeResult,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            blockAreaShare = com.childsafety.engine.ai.DetectionTuning.current.blockAreaShare
        )

        // The content kept scrolling while the model ran: place the boxes where it is now.
        val lagPx = scrollPx - capturedAtScroll
        val masks = if (lagPx == 0 || policyDecision.regionsToMask.isEmpty()) policyDecision.regionsToMask
        else {
            val dy = lagPx * screenHeight / captureHeight
            policyDecision.regionsToMask.map { r ->
                r.copy(screenBounds = android.graphics.Rect(r.screenBounds).apply { offset(0, dy) })
            }
        }

        // Update UI Overlay View
        overlayManager.updateMasks(
            rawMasks = masks,
            isFullScreenBlocked = policyDecision.isFullScreenBlocked
        )

        // The parent gets "Felnőtt tartalom a képernyőn · időpont" (never the image), at most
        // once per SIGNAL_INTERVAL_MS; FamilyStore merges repeats as well.
        if (!cascadeResult.frameSkippedDueToNoChange &&
            (policyDecision.regionsToMask.isNotEmpty() || policyDecision.isFullScreenBlocked)
        ) {
            val now = System.currentTimeMillis()
            if (now - signalRecordedAt > SIGNAL_INTERVAL_MS) {
                signalRecordedAt = now
                FamilyStore.recordSignal(
                    SignalCategory.EXPLICIT_IMAGE,
                    if (policyDecision.isFullScreenBlocked) Severity.HIGH else Severity.MEDIUM,
                    now
                )
            }
        }

        // Log Metrics for benchmarking
        PerformanceMonitor.recordFrame(
            latencyMs = cascadeResult.totalLatencyMs,
            wasSkippedNoChange = cascadeResult.frameSkippedDueToNoChange,
            tier1Triggered = cascadeResult.classification != null,
            tier2Triggered = cascadeResult.detections.isNotEmpty(),
            targetFps = targetFps,
            skippedNoSkin = cascadeResult.frameSkippedNoSkin
        )
    }

    private fun watches(foreground: String?): Boolean =
        foreground != ownPackage && FamilyStore.state.value.protection.watches(foreground)

    /**
     * Row profile of this frame straight from the RGBA plane (every [ROW_STEP]th row, [SAMPLES]
     * samples per row, black samples left out), then the shift against the previous frame. Only
     * while plates are up or remembered; the plates and their memory move with the content.
     */
    private fun trackScroll(image: Image) {
        if (!overlayManager.isShowingPlates && cascadeEngine.memory.size == 0) {
            if (scrollTracking) { scrollTracking = false; scroll.reset() }
            return
        }
        scrollTracking = true
        try {
            val plane = image.planes?.firstOrNull() ?: return
            val buf = plane.buffer
            val rs = plane.rowStride
            val ps = plane.pixelStride
            val limit = buf.limit()
            val p = scroll.profile
            for (r in 0 until scroll.rows) {
                val base = r * ROW_STEP * rs
                var sum = 0
                var n = 0
                for (i in 0 until SAMPLES) {
                    val off = base + sampleX[i] * ps
                    if (off + 2 >= limit) break
                    val l = ((buf.get(off).toInt() and 0xFF) + 2 * (buf.get(off + 1).toInt() and 0xFF) + (buf.get(off + 2).toInt() and 0xFF)) shr 2
                    if (l > com.childsafety.engine.ai.ScrollEstimator.BLACK_LUMA) { sum += l; n++ }
                }
                p[r] = if (n == 0) com.childsafety.engine.ai.ScrollEstimator.EMPTY else sum / n
            }
            val shiftRows = scroll.estimate()
            if (shiftRows != 0) {
                // Positive = content moved up; scrollPx counts "moved down".
                val dPx = -shiftRows * ROW_STEP
                scrollPx += dPx
                overlayManager.applyScroll(dPx * screenHeight / captureHeight)
            }
        } catch (_: Exception) {
            scroll.reset()
        }
    }

    /**
     * Tears the processor down safely:
     * 1. Stop accepting new frames (released flag guards both the callback and the worker).
     * 2. Bounded-wait for the in-flight inference so the ONNX session is never closed
     *    while native code is still executing (use-after-free crash on stop).
     * 3. Cancel the scope (fixes the coroutine scope leak) and free pooled bitmaps.
     */
    fun release() {
        released = true
        isPaused = true
        handler?.removeCallbacks(pollWhileDetached)

        val deadline = SystemClock.elapsedRealtime() + RELEASE_QUIESCE_TIMEOUT_MS
        while (isProcessing && SystemClock.elapsedRealtime() < deadline) {
            try {
                Thread.sleep(10)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
        }

        scope.cancel()
        cascadeEngine.close()
        bufferPool.clear()
    }

    companion object {
        // A full cascade inference is ~160ms even on mid-range hardware; 2s is a generous
        // ceiling that still keeps the service's stop path well under ANR thresholds.
        private const val RELEASE_QUIESCE_TIMEOUT_MS = 2_000L
        private const val SIGNAL_INTERVAL_MS = 10 * 60_000L
        /** Outside the watched apps this long: detach the capture surface. */
        private const val DETACH_AFTER_MS = 3_000L
        /** Foreground-app check while detached. */
        private const val DETACHED_POLL_MS = 700L
        /** Scroll profile: every 2nd capture row, 24 samples per row. */
        private const val ROW_STEP = 2
        private const val SAMPLES = 24
    }
}
