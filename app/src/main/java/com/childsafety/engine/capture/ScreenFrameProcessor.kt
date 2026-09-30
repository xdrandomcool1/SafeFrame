package com.childsafety.engine.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.media.Image
import android.media.ImageReader
import com.childsafety.engine.ai.SafetyCascadeEngine
import com.childsafety.engine.logging.AppLogger
import com.childsafety.engine.metrics.PerformanceMonitor
import com.childsafety.engine.overlay.SafetyOverlayManager
import com.childsafety.engine.policy.PolicyEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val cascadeEngine = SafetyCascadeEngine(context)

    // Capture at half resolution for AI analysis to slash memory bandwidth by 75%
    val captureWidth = screenWidth / 2
    val captureHeight = screenHeight / 2

    private val bufferPool = FrameBufferPool(captureWidth, captureHeight)

    private var unpackBuffer: ByteBuffer? = null
    private var rowBuffer: ByteArray? = null

    private var lastProcessTimestamp = 0L
    private var isProcessing = false

    override fun onImageAvailable(reader: ImageReader) {
        val image = try {
            reader.acquireLatestImage()
        } catch (e: Exception) {
            null
        } ?: return

        // Drop immediately if cascade is already processing a frame
        if (isProcessing) {
            image.close()
            return
        }

        val recommendedFps = cascadeEngine.computeRecommendedFps()
        val minFrameIntervalMs = 1000L / recommendedFps
        val now = System.currentTimeMillis()

        if (now - lastProcessTimestamp < minFrameIntervalMs) {
            // Drop frame to enforce adaptive FPS and throttle CPU load
            image.close()
            return
        }

        val bitmap = bufferPool.acquire()
        try {
            copyImageToBitmap(image, bitmap)
        } catch (e: Exception) {
            AppLogger.e("ScreenFrameProcessor", "copyImageToBitmap error: ${e.message}", e)
            bufferPool.release(bitmap)
            image.close()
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
                processBitmap(bitmap, recommendedFps)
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
        val plane = image.planes[0]
        val buffer: ByteBuffer = plane.buffer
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

    fun release() {
        cascadeEngine.close()
        bufferPool.clear()
    }
}
