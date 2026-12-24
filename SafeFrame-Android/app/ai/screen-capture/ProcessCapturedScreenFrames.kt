package com.childsafety.engine.capture

import com.childsafety.engine.overlay.PlateSettle
import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.WindowManager
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.SystemClock
import com.childsafety.engine.ai.CaptureMapping
import com.childsafety.engine.ai.SafetyCascadeEngine
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.ScanFrequency
import com.childsafety.engine.family.ScreenProtection
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.metrics.PerformanceMonitor
import com.childsafety.engine.metrics.StageTimes
import com.childsafety.engine.nativebridge.SafeFrameNative
import com.childsafety.engine.overlay.SafetyOverlayManager
import com.childsafety.engine.policy.PolicyEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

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
    // The ImageReader's callback handler: the held trailing frame (3.4.0) is woken on this thread.
    private val captureHandler: Handler
) : ImageReader.OnImageAvailableListener {

    // Single-lane dispatcher: frames are strictly serialized, so release() only ever has to
    // wait for one in-flight inference and the ONNX session can never be closed mid-run
    // from a concurrent worker (native use-after-free crash on stop).
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))

    init {
        // 3.6.1: a new run for the native crash breaker, before the cascade builds its native
        // objects (change detector handle) and the first frame reaches the Rust kernels.
        com.childsafety.engine.nativebridge.NativeCrashGuard.onEngineStart()
    }

    private val cascadeEngine = SafetyCascadeEngine(context)

    // 3.5.4: capture at a 640 px short side with the long side scaled proportionally and rounded
    // UP to a multiple of 8 (e.g. 640x1424 on 1080x2400). Combined with real display sizing in
    // MediaProjectionService, the screen fills the full 640 px content width. The default grid uses
    // 3 big 640x640 and 8 small 384x384 true-square regions; each is scaled to the fixed 320x320
    // model input without aspect-ratio letterbox padding (GEMINI.md §33).
    val captureWidth: Int
    val captureHeight: Int

    private val bufferPool: FrameBufferPool

    private var unpackBuffer: ByteBuffer? = null

    // Where the screen sits in the captured frame (CaptureMapping, after 3.2.0). The capture
    // surface keeps its start-time portrait size while the system mirrors the whole real display
    // into it aspect-fit, so the frame is not the screen: a few pixels of pillarbox in portrait, a
    // thin band in landscape. The real display size is polled on the capture thread at most every
    // DISPLAY_POLL_MS into a reused Point; a new mapping is built only when it changed (rotation).
    private val defaultDisplay: Display? = try {
        (context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.getDisplay(Display.DEFAULT_DISPLAY)
    } catch (_: Exception) {
        null
    }
    private val windowManager: WindowManager? = try {
        context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
    } catch (_: Exception) {
        null
    }
    private val realSize = Point()
    private var displayPolledAt = 0L
    @Volatile private var mapping: CaptureMapping? = null

    // 3.4.0 (#3): the throttle keeps the newest frame it drops and hands it back when the interval
    // ends (FrameThrottle), so a last change followed by a still screen is analysed. Monotonic
    // time (SystemClock.uptimeMillis): the wake is a Handler delay on the same clock.
    private val throttle = FrameThrottle<Image> { image ->
        try { image.close() } catch (_: Throwable) {}
    }
    // Capture thread: the dueAt the wake is posted for (NO_WAKE: none), so a burst of dropped
    // frames with the same deadline does not re-post it for each one.
    private var scheduledWakeAt = NO_WAKE
    private val trailingWake = Runnable {
        try {
            onTrailingWake()
        } catch (_: Throwable) {
        }
    }

    // 3.6.0: static-screen follow-up sweep (capture thread only). Android's VirtualDisplay only
    // emits an Image when the screen redraws; if a new static image opens and stops redrawing, the
    // remaining squares of the 3-square sweep (or a pending weak-box confirm) finish on the last
    // captured bitmap automatically instead of waiting for the next scroll or tap. Any newer live
    // Image cancels the follow-up immediately.
    private var followUpBitmap: Bitmap? = null
    private var followUpMapping: CaptureMapping? = null
    private var followUpForeground: String? = null
    private var followUpStep = 0
    private var followUpGen = 0L
    private var liveGeneration = 0L
    private val followUpWake = Runnable {
        try {
            onFollowUpWake()
        } catch (_: Throwable) {
        }
    }

    // Written on the ImageReader handler thread, read/written from coroutine workers:
    // must be volatile for cross-core visibility (ARMv9 weak memory model).
    @Volatile
    private var isProcessing = false

    @Volatile
    var isPaused: Boolean = false
        set(value) {
            // Resume: the fail window starts again, before the watchdog can see the capture as
            // running, so nothing from before the pause (the ping above all) counts as silence.
            if (field && !value) watchdogSignals.resetWindow()
            field = value
            if (!value) foregroundApps.invalidate()
        }

    // 3.3.0: full-cover texts, read once (no per-frame string lookups).
    private val blockTitle = context.getString(com.childsafety.engine.R.string.block_overlay_title)
    private val blockSubtitle = context.getString(com.childsafety.engine.R.string.block_overlay_subtitle)
    private val failClosedSubtitle = context.getString(com.childsafety.engine.R.string.block_overlay_fail_closed)
    // 4.0.8: the independent watchdog's cover says honestly why it is up.
    private val watchdogSubtitle = context.getString(com.childsafety.engine.R.string.block_overlay_watchdog)

    /**
     * 4.0.8: the independent fail-closed watchdog (FailClosedWatchdog). Its signals are written
     * from the capture thread and the analysis lane, read from the watchdog's own thread.
     */
    internal val watchdogSignals = WatchdogSignals()

    /** Set by the service once the ImageReader exists; null = unknown (treated as valid). */
    @Volatile var surfaceValidProvider: (() -> Boolean)? = null

    private val watchdog = FailClosedWatchdog(
        context = context,
        captureHandler = captureHandler,
        signals = watchdogSignals,
        shouldBeCapturing = ::watchdogShouldCapture,
        surfaceValid = { surfaceValidProvider?.invoke() ?: true },
        onFire = ::onWatchdogFire
    )

    private val foregroundApps = ForegroundAppTracker(context)
    private val ownPackage = context.packageName
    // Capture-thread only: whether the last frame was outside the watched apps.
    private var gatedOut = false
    private var appliedFrequency: ScanFrequency? = null
    // Capture thread (idea 58): the parent's settings and the last watch decision. watches() is
    // only recomputed when the protection object or the foreground app actually changed, so even
    // a changing screen does not repeat the same set lookup for every captured frame.
    private var cachedProtection: ScreenProtection? = null
    private var cachedForeground: String? = null
    private var cachedWatched = false
    private var watchCacheValid = false
    // Worker-lane only: last time an "explicit image" signal was recorded for the parent.
    private var signalRecordedAt = 0L
    // Worker-lane only: last time today's "covered" count went up (2.7.0, at most every 30 s).
    private var coveredCountedAt = 0L
    // Capture thread: the app in front on the last watched frame; a change is handed to the lane.
    private var lastForeground: String? = null
    @Volatile private var appChanged = false
    @Volatile private var plateRemovedPending = false

    @Volatile
    private var released = false

    // 2.8.0 (idea 60): release() waits on this condition instead of polling isProcessing every
    // 10 ms; the worker signals it in its finally block. A condition (not Any.wait) because Kotlin
    // does not expose the monitor methods on Any, and no new dependency is needed.
    private val idleLock = ReentrantLock()
    private val idleSignal = idleLock.newCondition()

    init {
        val size = captureSizeFor(screenWidth, screenHeight)
        captureWidth = size[0]
        captureHeight = size[1]
        // 4 pooled bitmaps: 1 in flight + 1 optional follow-up + spare capacity (no GC churn).
        bufferPool = FrameBufferPool(captureWidth, captureHeight, maxPoolSize = 4)
        overlayManager.onPlatesRemoved = { plateRemovedPending = true }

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
                // 4.0.8: the lane proved it is alive (warm-up finished, one way or the other).
                watchdogSignals.lastSuccessfulAnalysisAtMs = watchdogSignals.now()
                onLaneIdle()
            }
        }
        // 4.0.8: the independent fail-closed watchdog starts with the processor and stops in
        // release(); its fail window runs from now, so a slow warm-up is not a false trigger.
        watchdog.start()
    }

    /** Sets isProcessing under the lock and reports whether the frame may still be processed. */
    private fun beginProcessing(): Boolean {
        idleLock.lock()
        try {
            // Re-checked under the lock: release() may have passed its own check meanwhile.
            if (released) return false
            isProcessing = true
            return true
        } finally {
            idleLock.unlock()
        }
    }

    /** Clears isProcessing and wakes release(); the only place a frame ends. */
    private fun markIdle() {
        idleLock.lock()
        try {
            isProcessing = false
            idleSignal.signalAll()
        } finally {
            idleLock.unlock()
        }
    }

    /**
     * The lane finished a frame (or the warm-up): idle, and a frame held meanwhile (3.4.0) is
     * handed to the capture thread. isProcessing is cleared before hasHeld is read, so a frame held
     * just before is seen here or by its own timer, which then finds the lane free: never by neither.
     */
    private fun onLaneIdle() {
        markIdle()
        if (throttle.hasHeld) {
            try {
                captureHandler.post(trailingWake)
            } catch (_: Throwable) {
            }
        }
    }

    /** Capture thread: (re)posts the wake for the held frame's deadline. */
    private fun scheduleTrailingWake(now: Long) {
        val due = throttle.dueAt
        if (scheduledWakeAt == due) return
        scheduledWakeAt = due
        captureHandler.removeCallbacks(trailingWake)
        captureHandler.postDelayed(trailingWake, maxOf(0L, due - now))
    }

    /** Capture thread: the held frame's deadline passed, or the lane turned idle. */
    private fun onTrailingWake() {
        scheduledWakeAt = NO_WAKE
        if (!throttle.hasHeld) return
        val now = SystemClock.uptimeMillis()
        val busy = isProcessing
        val image = throttle.takeDue(now, busy)
        if (image == null) {
            // Woken early: wait for the deadline. Busy: the lane wakes this when it is idle.
            if (!busy) scheduleTrailingWake(now)
            return
        }
        // Goes through every gate again (pause, watched apps, current interval) as a new frame.
        handleFrame(image)
    }

    override fun onImageAvailable(reader: ImageReader) {
        // 3.3.0: nothing thrown here may reach the capture thread's looper. An uncaught error
        // (an OutOfMemoryError while the phone is short of memory, a thread that cannot be
        // started) killed the whole process, and with it the screen capture, silently.
        try {
            handleImage(reader)
        } catch (_: Throwable) {
        }
    }

    private fun handleImage(reader: ImageReader) {
        val image = try {
            reader.acquireLatestImage()
        } catch (e: Exception) {
            // 4.0.8: a throwing acquire is positive evidence of a broken reader for the watchdog.
            watchdogSignals.consecutiveAcquireFailures++
            null
        }
        if (image == null) return
        watchdogSignals.consecutiveAcquireFailures = 0
        handleFrame(image)
    }

    /** Capture thread: cancels any pending static-screen follow-up and releases its bitmap. */
    private fun clearFollowUp() {
        captureHandler.removeCallbacks(followUpWake)
        followUpBitmap?.let { bufferPool.release(it) }
        followUpBitmap = null
        followUpMapping = null
        followUpForeground = null
        followUpStep = 0
        followUpGen = 0L
    }

    /** Capture thread: schedules a follow-up analysis on [bitmap] when no newer live image arrived. */
    private fun onFollowUpReady(
        bitmap: Bitmap, frameMapping: CaptureMapping?, foreground: String?,
        nextStep: Int, delayMs: Long, generation: Long
    ) {
        if (released) {
            if (!bitmap.isRecycled) bitmap.recycle()
            return
        }
        if (generation != liveGeneration || isProcessing || isPaused || gatedOut || throttle.hasHeld) {
            bufferPool.release(bitmap)
            return
        }
        clearFollowUp()
        followUpBitmap = bitmap
        followUpMapping = frameMapping
        followUpForeground = foreground
        followUpStep = nextStep
        followUpGen = generation
        captureHandler.postDelayed(followUpWake, delayMs)
    }

    /** Capture thread: finishes remaining squares / weak-box confirm on a still screen. */
    private fun onFollowUpWake() {
        val bitmap = followUpBitmap ?: return
        val frameMapping = followUpMapping
        val foreground = followUpForeground
        val step = followUpStep
        val gen = followUpGen
        followUpBitmap = null
        followUpMapping = null
        followUpForeground = null
        followUpStep = 0
        followUpGen = 0L
        if (released) {
            if (!bitmap.isRecycled) bitmap.recycle()
            return
        }
        if (gen != liveGeneration || isPaused || gatedOut || isProcessing || throttle.hasHeld) {
            bufferPool.release(bitmap)
            return
        }
        val protection = FamilyStore.state.value.protection
        if (!isWatched(protection, foregroundApps.current)) {
            bufferPool.release(bitmap)
            return
        }
        val now = System.currentTimeMillis()
        val recommendedFps = cascadeEngine.computeRecommendedFps()
        throttle.markAnalysed(SystemClock.uptimeMillis())
        if (!beginProcessing()) {
            bufferPool.release(bitmap)
            return
        }
        try {
            queueFrame(bitmap, now, foreground, recommendedFps, frameMapping, followUp = step, generation = gen)
        } catch (t: Throwable) {
            bufferPool.release(bitmap)
            markIdle()
        }
    }

    /** Capture thread: a new image, or the held one when it is due (3.4.0). Owns [image]. */
    private fun handleFrame(image: Image) {
        // 4.0.8: any image at all proves the reader + capture handler are alive (watchdog signal).
        watchdogSignals.lastImageCallbackAtMs = watchdogSignals.now()
        liveGeneration++
        clearFollowUp()
        if (isPaused || released) {
            try { image.close() } catch (e: Exception) {}
            throttle.clear()
            return
        }

        // The cascade is already processing a frame: no queue builds up. 3.4.0: the newest such
        // frame is held for when the lane is free instead of closed (FrameThrottle).
        if (isProcessing) {
            val tick = SystemClock.uptimeMillis()
            throttle.offerWhileBusy(image, tick)
            scheduleTrailingWake(tick)
            return
        }

        val now = System.currentTimeMillis()

        // The parent's choice of apps: outside them nothing is analysed and nothing is covered.
        // 2.8.0 (idea 57): the usage-stats query is skipped while the screen has not changed since
        // the last analysed frame (a still screen cannot have switched apps), so it only runs when
        // something moved, and then at most every ForegroundAppTracker.POLL_MS. While the frame is
        // gated out the cascade never runs, so there is no change signal to rely on: poll normally.
        foregroundApps.poll(now, force = gatedOut || cascadeEngine.changeDetector.lastFrameChangedStrongly)
        val protection = FamilyStore.state.value.protection
        val foreground = foregroundApps.current
        // 4.0.8: app-change evidence for the watchdog (a switched app definitely redrew the screen).
        watchdogSignals.foregroundAtLastImage = foreground
        val watched = isWatched(protection, foreground)
        if (!watched) {
            try { image.close() } catch (e: Exception) {}
            throttle.clear()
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
        // If a plate just lifted off the screen, inspect the newly uncovered frame immediately.
        val recommendedFps = cascadeEngine.computeRecommendedFps()
        val minFrameIntervalMs = if (plateRemovedPending) {
            0L
        } else {
            maxOf(1000L / recommendedFps, protection.frequency.minIntervalMs)
        }
        if (protection.frequency != appliedFrequency) {
            appliedFrequency = protection.frequency
            // A slower scan keeps a plate up until the next look, so content cannot flash through.
            overlayManager.setPersistenceMs(maxOf(400L, protection.frequency.minIntervalMs * 3 / 2))
        }

        // Smooth adaptive FPS: a frame within the interval is not analysed now. 3.4.0: the newest
        // one is held and analysed when the interval ends, unless a newer frame came first.
        val tick = SystemClock.uptimeMillis()
        if (!throttle.offer(image, tick, minFrameIntervalMs)) {
            scheduleTrailingWake(tick)
            return
        }

        val bitmap = bufferPool.acquire()
        val copyStart = System.nanoTime()
        val copied = try {
            copyImageToBitmap(image, bitmap)
        } catch (e: IllegalStateException) {
            // Image was invalidated concurrently during screen-off or display transition
            false
        } catch (e: Exception) {
            false
        } finally {
            try {
                image.close()
            } catch (e: Exception) {
                // Ignore close exceptions
            }
        }
        if (!copied) {
            // Nothing was copied: the bitmap still shows the previous frame. Drop it without
            // advancing the throttle, so the next image is analysed at once.
            bufferPool.release(bitmap)
            return
        }
        StageTimes.live.record(StageTimes.COPY, System.nanoTime() - copyStart)

        throttle.markAnalysed(tick)
        val frameMapping = refreshMapping(now)
        if (!beginProcessing()) {
            bufferPool.release(bitmap)
            return
        }
        try {
            queueFrame(bitmap, now, foreground, recommendedFps, frameMapping, generation = liveGeneration)
        } catch (t: Throwable) {
            // The frame never reached the lane: free it, or isProcessing would stay set and every
            // later frame would be dropped (the analysis would stop for good).
            bufferPool.release(bitmap)
            markIdle()
        }
    }

    private fun queueFrame(
        bitmap: Bitmap, now: Long, foreground: String?, recommendedFps: Int,
        frameMapping: CaptureMapping?, followUp: Int = 0, generation: Long = 0L
    ) {
        // Remote tuning: at most hourly, fetched on its own thread (GEMINI.md §11).
        com.childsafety.engine.config.RemoteConfig.maybeRefresh(now)
        // 2.18.3: our plates as the overlay last laid them out (GEMINI.md §27); null switches the
        // plate exemption and the ring rule off together with the plate memory.
        cascadeEngine.setPlateRegions(
            if (com.childsafety.engine.ai.DetectionTuning.current.holdMaxMs > 0L) overlayManager.plateRegions else null
        )
        // Detection log (debug, off by default): which app the scores below belong to.
        com.childsafety.engine.ai.PreciseSpatialDetector.foregroundApp = foreground.orEmpty()
        // 3.6.1: the slowest pace the grid path's weak-box confirm window must cover.
        com.childsafety.engine.ai.PreciseSpatialDetector.scanFloorMs =
            FamilyStore.state.value.protection.frequency.minIntervalMs
        com.childsafety.engine.telemetry.DetectionLog.currentApp =
            foreground ?: if (foregroundApps.hasAccess) "" else NO_USAGE_ACCESS

        scope.launch {
            var analysedOk = false
            var drainGracePending = false
            try {
                if (!isPaused && !released) {
                    val outcome = processBitmap(bitmap, recommendedFps, frameMapping)
                    analysedOk = outcome > 0
                    drainGracePending = outcome == PROCESS_DRAIN_GRACE
                }
            } catch (_: Throwable) {
                // 3.3.0: an Error (out of memory) is caught too, so it cannot kill the process,
                // and the frame counts as a failed analysis for the fail-closed cover.
                if (!released) runCatching { failFrame(frameMapping) }
            } finally {
                // Read cascadeEngine state BEFORE markIdle() so release() cannot close it mid-read.
                val needEngineFollowUp = analysedOk && cascadeEngine.needsFollowUp
                val needScrollRefine = cascadeEngine.scrollRefinePending
                val wantFollowUp = !isPaused && !released && !throttle.hasHeld &&
                    (needEngineFollowUp || needScrollRefine || drainGracePending) && followUp < MAX_FOLLOW_UPS
                val delayMs = if (wantFollowUp) {
                    if (needEngineFollowUp) {
                        val sweepNow = cascadeEngine.sweepPending
                        val protection = FamilyStore.state.value.protection
                        val fps = cascadeEngine.computeRecommendedFps()
                        if (sweepNow) {
                            protection.frequency.minIntervalMs
                        } else {
                            maxOf(1000L / fps, protection.frequency.minIntervalMs)
                        }
                    } else if (needScrollRefine) {
                        cascadeEngine.refineDelayMs()
                    } else {
                        GRACE_DRAIN_WAKE_MS
                    }
                } else {
                    0L
                }
                // Clear isProcessing BEFORE scheduling any wake so a 0 ms follow-up never sees busy.
                markIdle()
                var handedOff = false
                if (wantFollowUp && !released) {
                    val nextStep = followUp + 1
                    handedOff = try {
                        captureHandler.post {
                            onFollowUpReady(bitmap, frameMapping, foreground, nextStep, delayMs, generation)
                        }
                    } catch (_: Throwable) {
                        false
                    }
                }
                if (!handedOff) {
                    if (released) {
                        if (!bitmap.isRecycled) bitmap.recycle()
                    } else {
                        bufferPool.release(bitmap)
                    }
                }
                if (throttle.hasHeld) {
                    try {
                        captureHandler.post(trailingWake)
                    } catch (_: Throwable) {
                    }
                }
            }
        }
    }

    /**
     * Whether the app in front is watched, cached by (protection, foreground) as in idea 58.
     * Same rules as before: our own screens are never scanned, an unknown foreground app counts
     * as watched (fail closed).
     */
    private fun isWatched(protection: ScreenProtection, foreground: String?): Boolean {
        if (watchCacheValid && cachedProtection == protection && cachedForeground == foreground) {
            return cachedWatched
        }
        val watched = foreground != ownPackage && protection.watches(foreground)
        cachedProtection = protection
        cachedForeground = foreground
        cachedWatched = watched
        watchCacheValid = true
        return watched
    }

    /**
     * Copies the image into [bitmap]. Returns false when nothing was copied: the pooled bitmap
     * still holds the *previous* frame then, so the caller must drop it instead of analysing a
     * stale screen (2.14.1 — a silent failure used to re-analyse the old frame as new).
     */
    private fun copyImageToBitmap(image: Image, bitmap: Bitmap): Boolean {
        val planes = try {
            image.planes
        } catch (e: Exception) {
            return false
        }
        if (planes.isNullOrEmpty()) return false
        val plane = planes[0] ?: return false
        val buffer: ByteBuffer = try {
            plane.buffer
        } catch (e: Exception) {
            return false
        }
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * image.width

        if (rowPadding == 0) {
            buffer.rewind()
            bitmap.copyPixelsFromBuffer(buffer)
        } else if (SafeFrameNative.enabled &&
            SafeFrameNative.nativeUnpackRgbaToBitmap(
                buffer, rowStride, pixelStride, image.width, image.height, bitmap
            )
        ) {
            return true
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
        return true
    }

    /**
     * Capture thread: the mapping for the frame just accepted. The real display size is read at most
     * every [DISPLAY_POLL_MS] (no allocation unless the size changed); the overlay gets the same
     * instance, so plates and the plate regions it publishes use the same geometry. Null when the
     * display cannot be read: the frame is then treated as the screen, as before.
     */
    private fun refreshMapping(now: Long): CaptureMapping? {
        val current = mapping
        if (current != null && now - displayPolledAt < DISPLAY_POLL_MS) return current
        displayPolledAt = now
        var w = 0
        var h = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val bounds = windowManager?.maximumWindowMetrics?.bounds
                if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                    w = bounds.width()
                    h = bounds.height()
                }
            } catch (_: Exception) {
            }
        }
        if (w <= 0 || h <= 0) {
            val display = defaultDisplay ?: return current
            try {
                @Suppress("DEPRECATION")
                display.getRealSize(realSize)
                w = realSize.x
                h = realSize.y
            } catch (_: Exception) {
                return current
            }
        }
        if (w <= 0 || h <= 0) return current
        if (current != null && current.matches(captureWidth, captureHeight, w, h)) return current
        val fresh = CaptureMapping(captureWidth, captureHeight, w, h)
        // The screen turned: the previous layout's boxes, history and held plates no longer fit
        // the frame. Start from a clean slate on the lane, exactly as for a new app in front.
        if (current != null) appChanged = true
        mapping = fresh
        overlayManager.captureMapping = fresh
        return fresh
    }

    /** 3.3.0: a frame whose analysis threw. The policy treats it as a failed run (fail closed). */
    private fun failFrame(frameMapping: CaptureMapping?) {
        val decision = policyEngine.evaluate(
            evaluation = com.childsafety.engine.ai.CascadeEvaluationResult(frameSkippedDueToNoChange = false, inferenceFailed = true),
            screenWidth = frameMapping?.displayWidth ?: screenWidth,
            screenHeight = frameMapping?.displayHeight ?: screenHeight,
            mapping = frameMapping
        )
        // 4.0.8: the watchdog's own cover is never lifted by a failed frame.
        val latched = watchdogSignals.coverLatched
        overlayManager.updateMasks(
            rawMasks = if (latched) emptyList() else decision.regionsToMask,
            isFullScreenBlocked = decision.isFullScreenBlocked || latched,
            blockTitle = if (decision.isFullScreenBlocked || latched) blockTitle else null,
            blockSubtitle = when {
                latched -> watchdogSubtitle
                !decision.isFullScreenBlocked -> null
                decision.failClosed -> failClosedSubtitle
                else -> blockSubtitle
            }
        )
    }

    /**
     * 4.0.8: whether the capture should be running right now, read from the watchdog's thread.
     * Fail closed: when the family state cannot be read, assume it should be capturing.
     */
    private fun watchdogShouldCapture(): Boolean {
        if (released || isPaused) return false
        return try {
            val protection = FamilyStore.state.value.protection
            val foreground = foregroundApps.current
            protection.enabled && foreground != ownPackage && protection.watches(foreground)
        } catch (_: Throwable) {
            true
        }
    }

    /**
     * 4.0.8: the watchdog fired (its own thread). Applies the full-screen cover through the same
     * overlay path as the evaluate-driven fail-closed cover, latches so it never loops, and
     * records the honest parent signal + ledger entry + [METRIC] [PerfMetrics] line. The latch is
     * released only by a successfully analysed genuine scene cut in [processBitmap].
     */
    private fun onWatchdogFire(trigger: WatchdogTrigger) {
        if (released || watchdogSignals.coverLatched) return
        watchdogSignals.coverLatched = true
        try {
            overlayManager.updateMasks(
                rawMasks = emptyList(),
                isFullScreenBlocked = true,
                blockTitle = blockTitle,
                blockSubtitle = watchdogSubtitle
            )
        } catch (_: Throwable) {
        }
        try {
            FamilyStore.recordSignal(
                com.childsafety.engine.family.SignalCategory.SCREEN_PROTECTION_OFF,
                com.childsafety.engine.family.Severity.HIGH
            )
            com.childsafety.engine.telemetry.DecisionLedger.noteFailClosedCover()
            com.childsafety.engine.logging.AppLogger.metric(
                "PerfMetrics", "Fail-closed watchdog cover: $trigger"
            )
            // The signal reaches the parent now, not at the next heartbeat round.
            com.childsafety.engine.sync.FamilySync.syncNow()
        } catch (_: Throwable) {
        }
    }

    /**
     * Runs the cascade, policy and overlay update.
     * Returns [PROCESS_ANALYSED] on a normal analysed frame, [PROCESS_DRAIN_GRACE] when detections
     * are already empty while PolicyEngine is still holding plates in its short grace window (so a
     * still screen finishes draining them instead of waiting 4 s), or [PROCESS_NONE] otherwise.
     */
    private fun processBitmap(bitmap: Bitmap, targetFps: Int, frameMapping: CaptureMapping?): Int {
        // 2.7.0: a new app in front starts from a clean slate (on this lane, never mid-inference).
        if (appChanged) {
            appChanged = false
            plateRemovedPending = false
            cascadeEngine.onAppChanged()
        } else if (plateRemovedPending) {
            plateRemovedPending = false
            cascadeEngine.onPlateRemoved()
        }
        // Execute 3-Tier AI Cascade
        val cascadeResult = cascadeEngine.processFrame(bitmap, frameMapping)

        // 4.0.8: watchdog liveness signals from the lane. Any non-failed outcome (analysed,
        // skipped-no-change, blank) proves the lane is alive; the motion run feeds the
        // died-mid-motion trigger. Skipped frames carry no new change information.
        if (!cascadeResult.inferenceFailed) {
            watchdogSignals.lastSuccessfulAnalysisAtMs = watchdogSignals.now()
            if (!cascadeResult.frameSkippedDueToNoChange) {
                val cd = cascadeEngine.changeDetector
                if (cd.lastFrameBlank) {
                    watchdogSignals.changingFrameRun = 0
                    watchdogSignals.lastFrameStrongChange = false
                } else {
                    val changed = cd.lastChangedShare > 0f || cd.lastFrameChangedStrongly
                    watchdogSignals.changingFrameRun =
                        if (changed) watchdogSignals.changingFrameRun + 1 else 0
                    watchdogSignals.lastFrameStrongChange = cd.lastFrameChangedStrongly
                }
            }
            // The watchdog's cover lifts only on a successfully analysed genuine scene cut:
            // the pipeline provably sees new content again, not just its own black cover.
            if (watchdogSignals.coverLatched && !cascadeResult.frameSkippedDueToNoChange &&
                cascadeResult.sceneCut
            ) {
                watchdogSignals.coverLatched = false
            }
        }
        val overlayStart = System.nanoTime()

        // Resolve Policy Rules against Detections: frame boxes onto the real display (absolute
        // plate coordinates) when the mapping is known, the old app-area scaling otherwise.
        val policyDecision = policyEngine.evaluate(
            evaluation = cascadeResult,
            screenWidth = frameMapping?.displayWidth ?: screenWidth,
            screenHeight = frameMapping?.displayHeight ?: screenHeight,
            mapping = frameMapping
        )

        // Update UI Overlay View. 3.3.0: the full cover says why it is up (the texts are set on
        // every blocked frame, so a cover after a fail-closed one never keeps the wrong words).
        // 4.0.8: while the watchdog's cover is latched it stays up whatever the policy decides,
        // until a successfully analysed scene cut releases the latch above.
        val failClosed = policyDecision.failClosed
        val watchdogLatched = watchdogSignals.coverLatched
        val blocked = policyDecision.isFullScreenBlocked || watchdogLatched
        overlayManager.updateMasks(
            rawMasks = if (watchdogLatched) emptyList() else policyDecision.regionsToMask,
            isFullScreenBlocked = blocked,
            blockTitle = if (blocked) blockTitle else null,
            blockSubtitle = when {
                watchdogLatched -> watchdogSubtitle
                !policyDecision.isFullScreenBlocked -> null
                failClosed -> failClosedSubtitle
                else -> blockSubtitle
            },
            // 3.6.0: a mode refinement (scroll / local motion settled) is the same scene; passing
            // it as a scene cut removed every plate missed on that one frame at once (flicker).
            sceneCut = PlateSettle.overlaySceneCut(cascadeResult.sceneCut, cascadeResult.modeRefined),
            // 4.0.1: regions without a detection are the policy's grace latch and may run out on the
            // overlay's timer; a failed run keeps its plates (fail closed).
            confirmed = cascadeResult.inferenceFailed || cascadeResult.detections.isNotEmpty()
        )
        // 3.4.0 (#2): policy + overlay update on the lane, for analysed frames only.
        if (!cascadeResult.frameSkippedDueToNoChange) {
            StageTimes.live.record(StageTimes.OVERLAY, System.nanoTime() - overlayStart)
        }

        // The parent gets "Felnőtt tartalom a képernyőn · időpont" (never the image), at most
        // once per SIGNAL_INTERVAL_MS; FamilyStore merges repeats as well. A fail-closed cover
        // (3.3.0) found nothing, so it is neither counted nor reported.
        if (!cascadeResult.frameSkippedDueToNoChange && !failClosed &&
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
        if (!cascadeResult.inferenceFailed && cascadeResult.detections.isEmpty() &&
            policyDecision.regionsToMask.isNotEmpty()
        ) {
            return PROCESS_DRAIN_GRACE
        }
        return if (!cascadeResult.frameSkippedDueToNoChange && !cascadeResult.inferenceFailed) {
            PROCESS_ANALYSED
        } else {
            PROCESS_NONE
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
        overlayManager.onPlatesRemoved = null
        // 4.0.8: the watchdog dies with the processor; its cover latch dies with the overlay.
        watchdog.stop()

        // 2.8.0 (idea 60): the worker signals idleSignal in its finally block, so this waits
        // instead of polling every 10 ms (a 160 ms inference was ~16 wake-ups before). The 2 s
        // ceiling is unchanged: a stuck inference must not hold the service's stop path.
        idleLock.lock()
        try {
            val deadline = SystemClock.elapsedRealtime() + RELEASE_QUIESCE_TIMEOUT_MS
            while (isProcessing) {
                val remainingMs = deadline - SystemClock.elapsedRealtime()
                if (remainingMs <= 0L) break
                try {
                    idleSignal.await(remainingMs, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
            }
        } finally {
            idleLock.unlock()
        }

        scope.cancel()
        cascadeEngine.close()
        // 3.6.1: the pipeline stopped cleanly (native crash breaker, idempotent).
        com.childsafety.engine.nativebridge.NativeCrashGuard.onCleanStop()

        // 3.4.0 / 3.6.0: no wake after the stop; release any held image / follow-up bitmap on the
        // capture thread and clear the pool (fallback directly if the handler thread already quit).
        val posted = try {
            captureHandler.removeCallbacks(trailingWake)
            captureHandler.removeCallbacks(followUpWake)
            captureHandler.post {
                clearFollowUp()
                throttle.clear()
                bufferPool.clear()
            }
        } catch (_: Throwable) {
            false
        }
        if (!posted) bufferPool.clear()
    }

    companion object {
        /**
         * 3.5.4: capture surface short side (640 px = 2 x 320), so the 3 big squares are 640x640
         * and the 8 small overlapping squares are 384x384 (1.67x sharper than 320-wide capture for
         * reliable 1/8- and 1/12-screen thumbnail detection, always >= 320 px).
         */
        const val TARGET_SHORT_SIDE_PX = 640
        /** Tablets and tall 21:9 phones (e.g. 1080x2520 -> 640x1496). */
        private const val MAX_LONG_SIDE_PX = 2048
        /** Both sides are aligned to this (multiple of 8: keeps the ImageReader row stride aligned). */
        private const val SIZE_ALIGNMENT = 8
        /** Cap on consecutive static-screen follow-ups per captured frame (2.5 s settle + 8 small squares + confirms). */
        private const val MAX_FOLLOW_UPS = 12
        private const val PROCESS_NONE = 0
        private const val PROCESS_ANALYSED = 1
        private const val PROCESS_DRAIN_GRACE = 2
        /** Follow-up delay to drain PolicyEngine's MASK_GRACE_MS (450 ms) on a still screen. */
        private const val GRACE_DRAIN_WAKE_MS = 480L

        // A full cascade inference is ~160ms even on mid-range hardware; 2s is a generous
        // ceiling that still keeps the service's stop path well under ANR thresholds.
        private const val RELEASE_QUIESCE_TIMEOUT_MS = 2_000L
        private const val SIGNAL_INTERVAL_MS = 10 * 60_000L
        /** How often the real display size is re-read for the capture mapping (rotation). */
        private const val DISPLAY_POLL_MS = 500L
        /** No trailing-frame wake is posted (3.4.0). */
        private const val NO_WAKE = Long.MIN_VALUE
        /** One covered moment per this interval at most: a long scroll through one post counts once. */
        private const val COVERED_INTERVAL_MS = 30_000L
        /** Detection log app name when the phone has no usage access (2.6.0). */
        const val NO_USAGE_ACCESS = "(no-usage-access)"

        /**
         * 3.6.0: capture surface for a [width] x [height] screen.
         *
         * The short side is always [TARGET_SHORT_SIDE_PX] (640 px) and the long side scales
         * proportionally, rounded UP to a multiple of [SIZE_ALIGNMENT] (capped at
         * [MAX_LONG_SIDE_PX]). Rounding the long side up guarantees that Android's aspect-fit
         * mirror scales by the 640 px short side, so the screen content fills the full 640 px width
         * (e.g. 1080x2400 -> 640x1424: three big 640x640 squares and eight small 384x384 squares).
         * Called once per processor, never per frame.
         */
        internal fun captureSizeFor(width: Int, height: Int): IntArray {
            val w = width.coerceAtLeast(1)
            val h = height.coerceAtLeast(1)
            val shortTarget = TARGET_SHORT_SIDE_PX
            fun alignUp8(px: Double): Int {
                val ceilPx = kotlin.math.ceil(px).toInt().coerceIn(shortTarget, MAX_LONG_SIDE_PX)
                val aligned = ((ceilPx + SIZE_ALIGNMENT - 1) / SIZE_ALIGNMENT) * SIZE_ALIGNMENT
                return aligned.coerceAtMost(MAX_LONG_SIDE_PX)
            }
            return if (h >= w) {
                intArrayOf(shortTarget, alignUp8(shortTarget.toDouble() * h / w))
            } else {
                intArrayOf(alignUp8(shortTarget.toDouble() * w / h), shortTarget)
            }
        }
    }
}
