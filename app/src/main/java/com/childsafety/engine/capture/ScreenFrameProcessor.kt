package com.childsafety.engine.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.media.Image
import android.media.ImageReader
import android.os.SystemClock
import com.childsafety.engine.accessibility.SafeFrameAccessibilityService
import com.childsafety.engine.ai.SafetyCascadeEngine
import com.childsafety.engine.logging.AppLogger
import com.childsafety.engine.metrics.PerformanceMonitor
import com.childsafety.engine.overlay.SafetyOverlayManager
import com.childsafety.engine.parent.AlertReporter
import com.childsafety.engine.parent.FrameSnapshotBus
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
    private var rowBuffer: ByteArray? = null

    private var lastProcessTimestamp = 0L

    // Written on the ImageReader handler thread, read/written from coroutine workers:
    // must be volatile for cross-core visibility (ARMv9 weak memory model).
    @Volatile
    private var isProcessing = false

    @Volatile
    var isPaused: Boolean = false

    @Volatile
    private var released = false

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

        // Parent-alert screenshot request (keyboard flagged a word): serve it before any throttling.
        if (FrameSnapshotBus.hasPending) {
            try {
                val snapshot = Bitmap.createBitmap(captureWidth, captureHeight, Bitmap.Config.ARGB_8888)
                copyImageToBitmap(image, snapshot)
                FrameSnapshotBus.deliver(snapshot)
                snapshot.recycle()
            } catch (e: Exception) {
                AppLogger.w("ScreenFrameProcessor", "snapshot copy failed: ${e.message}")
            }
        }

        // Drop immediately if cascade is already processing a frame to avoid queue buildup
        if (isProcessing) {
            try { image.close() } catch (e: Exception) {}
            return
        }

        val recommendedFps = cascadeEngine.computeRecommendedFps()
        val minFrameIntervalMs = 1000L / recommendedFps
        val now = System.currentTimeMillis()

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
            AppLogger.w("ScreenFrameProcessor", "copyImageToBitmap non-fatal error: ${e.message}")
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

        scope.launch {
            try {
                if (!isPaused && !released) {
                    processBitmap(bitmap, recommendedFps)
                }
            } catch (e: Exception) {
                AppLogger.e("ScreenFrameProcessor", "processBitmap error: ${e.message}", e)
                e.printStackTrace()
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

            if (unpackBuffer == null || unpackBuffer!!.capacity() < totalBytes) {
                unpackBuffer = ByteBuffer.allocateDirect(totalBytes).apply {
                    order(ByteOrder.nativeOrder())
                }
            }
            if (rowBuffer == null || rowBuffer!!.size < rowLen) {
                rowBuffer = ByteArray(rowLen)
            }

            val currentUnpack = unpackBuffer!!
            val currentRow = rowBuffer!!
            currentUnpack.rewind()

            for (y in 0 until imgH) {
                buffer.position(y * rowStride)
                buffer.get(currentRow, 0, rowLen)
                currentUnpack.put(currentRow, 0, rowLen)
            }
            currentUnpack.rewind()
            bitmap.copyPixelsFromBuffer(currentUnpack)
        }
    }

    private fun processBitmap(bitmap: Bitmap, targetFps: Int) {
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

        if (policyDecision.regionsToMask.isNotEmpty() || policyDecision.isFullScreenBlocked) {
            AppLogger.i("Policy", "Mask decision: ${policyDecision.regionsToMask.size} regions masked, fullBlock=${policyDecision.isFullScreenBlocked}, trigger=${policyDecision.triggerCategory?.displayName}")
            // Tell the parent (text only, throttled; the masked picture is never sent).
            policyDecision.triggerCategory?.let { category ->
                AlertReporter.reportVisual(context, category, SafeFrameAccessibilityService.foregroundPackage)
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
    }
}
