package com.childsafety.engine.capture

import android.content.Context
import android.graphics.Bitmap
import android.media.Image
import android.media.ImageReader
import com.childsafety.engine.ai.SafetyCascadeEngine
import com.childsafety.engine.logging.AppLogger
import com.childsafety.engine.metrics.PerformanceMonitor
import com.childsafety.engine.overlay.SafetyOverlayManager
import com.childsafety.engine.policy.PolicyEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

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
    internal var cascadeEngine: SafetyCascadeEngine? = null,
    internal val bufferPool: FrameBufferPool = FrameBufferPool(screenWidth / 2, screenHeight / 2)
) : ImageReader.OnImageAvailableListener {

    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.Default)

    // Capture at half resolution for AI analysis to slash memory bandwidth by 75%
    val captureWidth = screenWidth / 2
    val captureHeight = screenHeight / 2

    private val isReleased = AtomicBoolean(false)
    private val isPaused = AtomicBoolean(false)
    private val isProcessing = AtomicBoolean(false)

    private val activeJobs = ConcurrentHashMap.newKeySet<Job>()
    private val unpackLock = Any()

    private var unpackBuffer: ByteBuffer? = null
    private var lastProcessTimestamp = 0L

    fun isReleased(): Boolean = isReleased.get()
    fun isPaused(): Boolean = isPaused.get()
    fun isProcessing(): Boolean = isProcessing.get()

    fun pause() {
        isPaused.set(true)
    }

    fun resume() {
        isPaused.set(false)
    }

    fun stop() {
        isReleased.set(true)
        scope.cancel()
        for (j in activeJobs) {
            j.cancel()
        }
    }

    fun release() {
        stop()

        // Synchronously drain or clear in-flight jobs (up to 200ms)
        val drainDeadline = System.currentTimeMillis() + 200L
        while (activeJobs.isNotEmpty() && System.currentTimeMillis() < drainDeadline) {
            try {
                Thread.sleep(10)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
        }
        activeJobs.clear()

        try {
            cascadeEngine?.close()
        } catch (e: Exception) {
            AppLogger.w("ScreenFrameProcessor", "Error closing cascade engine: ${e.message}")
        }
        cascadeEngine = null

        try {
            bufferPool.clear()
        } catch (e: Exception) {
            AppLogger.w("ScreenFrameProcessor", "Error clearing buffer pool: ${e.message}")
        }

        synchronized(unpackLock) {
            unpackBuffer = null
        }
    }

    override fun onImageAvailable(reader: ImageReader) {
        // Fast-path rejection during shutdown or screen-off
        if (isReleased.get() || isPaused.get()) {
            safelyDiscardImage(reader)
            return
        }

        val image = try {
            reader.acquireLatestImage()
        } catch (e: IllegalStateException) {
            // Reader closed during transition - normal shutdown behavior
            return
        } catch (e: RuntimeException) {
            AppLogger.w("ScreenFrameProcessor", "Failed acquiring frame from reader: ${e.message}")
            return
        } catch (e: Exception) {
            return
        } ?: return

        handleAcquiredImage(image)
    }

    private fun safelyDiscardImage(reader: ImageReader) {
        try {
            reader.acquireLatestImage()?.close()
        } catch (ignored: Exception) {
            // Reader closed or invalid
        }
    }

    internal fun handleAcquiredImage(image: Image): Boolean {
        try {
            if (isReleased.get() || isPaused.get()) {
                return false
            }

            // Drop immediately if cascade is already processing a frame
            if (isProcessing.get()) {
                return false
            }

            val recommendedFps = try {
                getCascadeEngine().computeRecommendedFps()
            } catch (e: Exception) {
                4
            }
            val minFrameIntervalMs = 1000L / recommendedFps
            val now = System.currentTimeMillis()

            if (now - lastProcessTimestamp < minFrameIntervalMs) {
                // Drop frame to enforce adaptive FPS and throttle CPU load
                return false
            }

            val bitmap = bufferPool.acquire()

            val copySuccess = try {
                if (isReleased.get() || isPaused.get()) {
                    bufferPool.release(bitmap)
                    return false
                }
                copyImageToBitmap(image, bitmap)
            } catch (e: IllegalStateException) {
                AppLogger.w("ScreenFrameProcessor", "Image is already closed during copy: ${e.message}")
                bufferPool.release(bitmap)
                return false
            } catch (e: RuntimeException) {
                AppLogger.w("ScreenFrameProcessor", "RuntimeException during copy: ${e.message}")
                bufferPool.release(bitmap)
                return false
            } catch (e: Exception) {
                AppLogger.e("ScreenFrameProcessor", "copyImageToBitmap error: ${e.message}", e)
                bufferPool.release(bitmap)
                return false
            }

            if (!copySuccess) {
                bufferPool.release(bitmap)
                return false
            }

            // Atomic compare-and-set ensures only one processing job runs at a time
            if (!isProcessing.compareAndSet(false, true)) {
                bufferPool.release(bitmap)
                return false
            }

            lastProcessTimestamp = now

            val processJob = scope.launch {
                try {
                    if (!isReleased.get() && !isPaused.get()) {
                        processBitmap(bitmap, recommendedFps)
                    }
                } catch (e: CancellationException) {
                    // Expected during teardown or pause
                } catch (e: Exception) {
                    AppLogger.e("ScreenFrameProcessor", "processBitmap error: ${e.message}", e)
                } finally {
                    bufferPool.release(bitmap)
                    isProcessing.set(false)
                }
            }

            activeJobs.add(processJob)
            processJob.invokeOnCompletion {
                activeJobs.remove(processJob)
            }

            return true
        } finally {
            try {
                image.close()
            } catch (ignored: Exception) {
                // Ignore close exceptions if image was invalidated concurrently
            }
        }
    }

    internal fun copyImageToBitmap(image: Image, bitmap: Bitmap): Boolean {
        return try {
            val planes = try {
                image.planes
            } catch (e: IllegalStateException) {
                AppLogger.w("ScreenFrameProcessor", "Image is already closed accessing planes: ${e.message}")
                return false
            } catch (e: RuntimeException) {
                AppLogger.w("ScreenFrameProcessor", "RuntimeException accessing planes: ${e.message}")
                return false
            }

            if (planes.isNullOrEmpty()) {
                AppLogger.w("ScreenFrameProcessor", "Image planes are empty")
                return false
            }

            val plane = planes[0] ?: return false
            val buffer: ByteBuffer = try {
                plane.buffer
            } catch (e: IllegalStateException) {
                AppLogger.w("ScreenFrameProcessor", "Image is already closed accessing plane buffer: ${e.message}")
                return false
            } catch (e: RuntimeException) {
                AppLogger.w("ScreenFrameProcessor", "RuntimeException accessing plane buffer: ${e.message}")
                return false
            } ?: return false

            val pixelStride = if (plane.pixelStride > 0) plane.pixelStride else 4
            val imgW = if (image.width > 0) image.width else captureWidth
            val imgH = if (image.height > 0) image.height else captureHeight
            val rowStride = if (plane.rowStride > 0) plane.rowStride else imgW * pixelStride
            val rowPadding = rowStride - pixelStride * imgW

            if (rowPadding == 0) {
                buffer.rewind()
                bitmap.copyPixelsFromBuffer(buffer)
            } else {
                val rowLen = imgW * pixelStride
                val totalBytes = imgW * imgH * 4

                synchronized(unpackLock) {
                    val existing = unpackBuffer
                    val unpack: ByteBuffer = if (existing == null || existing.capacity() < totalBytes) {
                        ByteBuffer.allocateDirect(totalBytes).apply {
                            order(ByteOrder.nativeOrder())
                        }.also { unpackBuffer = it }
                    } else {
                        existing
                    }

                    unpack.rewind()
                    for (y in 0 until imgH) {
                        val rowStart = y * rowStride
                        buffer.position(rowStart)
                        buffer.limit(rowStart + rowLen)
                        unpack.put(buffer)
                    }
                    unpack.rewind()
                    bitmap.copyPixelsFromBuffer(unpack)
                }
            }
            true
        } catch (e: IllegalStateException) {
            AppLogger.w("ScreenFrameProcessor", "Image is already closed during copyImageToBitmap: ${e.message}")
            false
        } catch (e: RuntimeException) {
            AppLogger.w("ScreenFrameProcessor", "RuntimeException during copyImageToBitmap: ${e.message}")
            false
        } catch (e: Exception) {
            AppLogger.e("ScreenFrameProcessor", "copyImageToBitmap error: ${e.message}", e)
            false
        }
    }

    private fun getCascadeEngine(): SafetyCascadeEngine {
        var engine = cascadeEngine
        if (engine == null) {
            engine = SafetyCascadeEngine(context)
            cascadeEngine = engine
        }
        return engine
    }

    private fun processBitmap(bitmap: Bitmap, targetFps: Int) {
        val engine = getCascadeEngine()

        // Execute 3-Tier AI Cascade
        val cascadeResult = engine.processFrame(bitmap)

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
}
