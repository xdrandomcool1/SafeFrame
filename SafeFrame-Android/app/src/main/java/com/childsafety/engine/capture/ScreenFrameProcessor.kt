package com.childsafety.engine.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.media.Image
import android.media.ImageReader
import android.os.SystemClock
import com.childsafety.engine.ai.SafetyCascadeEngine
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.ScanFrequency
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
    val overlayManager: SafetyOverlayManager
) : ImageReader.OnImageAvailableListener {

    // Single-lane dispatcher: frames are strictly serialized, so release() only ever has to
    // wait for one in-flight inference and the ONNX session can never be closed mid-run
    // from a concurrent worker (native use-after-free crash on stop).
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val cascadeEngine = SafetyCascadeEngine(context)

    // Capture at half resolution for AI analysis: proven 100% compatible across all Android display compositors
    val captureWidth = screenWidth / 2
    val captureHeight = screenHeight / 2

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
    private var appliedFrequency: ScanFrequency? = null
    // Worker-lane only: last time an "explicit image" signal was recorded for the parent.
    private var signalRecordedAt = 0L
    // Worker-lane only: last time today's "covered" count went up (2.7.0, at most every 30 s).
    private var coveredCountedAt = 0L
    // Capture thread: the app in front on the last watched frame; a change is handed to the lane.
    private var lastForeground: String? = null
    @Volatile private var appChanged = false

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
        val watched = foreground != ownPackage && protection.watches(foreground)
        if (!watched) {
            try { image.close() } catch (e: Exception) {}
            if (!gatedOut) {
                gatedOut = true
                overlayManager.clearAll()
            }
            return
        }
        gatedOut = false
        if (foreground != lastForeground) {
            lastForeground = foreground
            appChanged = true
        }

        // The parent's scan frequency is a floor on the engine's adaptive rate (GEMINI.md §3C).
        val recommendedFps = cascadeEngine.computeRecommendedFps()
        val minFrameIntervalMs = maxOf(1000L / recommendedFps, protection.frequency.minIntervalMs)
        if (protection.frequency != appliedFrequency) {
            appliedFrequency = protection.frequency
            // A slower scan keeps a plate up until the next look, so content cannot flash through.
            overlayManager.setPersistenceMs(maxOf(1000L, protection.frequency.minIntervalMs * 3 / 2))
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
        // Remote tuning: at most hourly, fetched on its own thread (GEMINI.md §11).
        com.childsafety.engine.config.RemoteConfig.maybeRefresh(now)
        // Detection log (debug, off by default): which app the scores below belong to.
        com.childsafety.engine.ai.PreciseSpatialDetector.foregroundApp = foreground.orEmpty()
        com.childsafety.engine.telemetry.DetectionLog.currentApp =
            foreground ?: if (foregroundApps.hasAccess) "" else NO_USAGE_ACCESS

        scope.launch {
            try {
                if (!isPaused && !released) {
                    processBitmap(bitmap, recommendedFps)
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

    private fun processBitmap(bitmap: Bitmap, targetFps: Int) {
        // 2.7.0: a new app in front starts from a clean slate (on this lane, never mid-inference).
        if (appChanged) {
            appChanged = false
            cascadeEngine.onAppChanged()
        }
        // Execute 3-Tier AI Cascade
        val cascadeResult = cascadeEngine.processFrame(bitmap)

        // Resolve Policy Rules against Detections
        val policyDecision = policyEngine.evaluate(
            evaluation = cascadeResult,
            screenWidth = screenWidth,
            screenHeight = screenHeight
        )

        // Update UI Overlay View
        overlayManager.updateMasks(
            rawMasks = policyDecision.regionsToMask,
            isFullScreenBlocked = policyDecision.isFullScreenBlocked
        )

        // The parent gets "Felnőtt tartalom a képernyőn · időpont" (never the image), at most
        // once per SIGNAL_INTERVAL_MS; FamilyStore merges repeats as well.
        if (!cascadeResult.frameSkippedDueToNoChange &&
            (policyDecision.regionsToMask.isNotEmpty() || policyDecision.isFullScreenBlocked)
        ) {
            val now = System.currentTimeMillis()
            // Today's count for the child's "Ma" and the parent's heartbeat: a number, nothing else.
            if (now - coveredCountedAt > COVERED_INTERVAL_MS) {
                coveredCountedAt = now
                FamilyStore.countCovered(now)
            }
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
            targetFps = targetFps
        )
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
        /** One covered moment per this interval at most: a long scroll through one post counts once. */
        private const val COVERED_INTERVAL_MS = 30_000L
        /** Detection log app name when the phone has no usage access (2.6.0). */
        const val NO_USAGE_ACCESS = "(no-usage-access)"
    }
}
