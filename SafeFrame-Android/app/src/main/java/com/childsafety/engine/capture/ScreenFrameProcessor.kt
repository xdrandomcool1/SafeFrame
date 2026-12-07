package com.childsafety.engine.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.view.Display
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
    private val cascadeEngine = SafetyCascadeEngine(context)

    // 2.8.0 (idea 46/47): capture at a third of the screen instead of half. On a 1080x2400 phone
    // half was 540x1200 = 2.59 MB of RGBA per frame copied into a pooled bitmap; a third is
    // 360x800 = 1.15 MB (-56 %, ~7 MB/s less memory traffic at 5 FPS) and the three ImageReader
    // buffers shrink the same way. The model input barely changes: a tile keeps the frame's
    // aspect (FrameTiling takes 55 % of the long side), so 540x660 and 360x440 both letterbox to
    // ~262x320. What the tile carries in real screen pixels drops from 540x660 to 360x440, i.e.
    // the compositor resamples 1080 px down to 360 instead of 540 before the model sees it, so
    // fine detail (small faces, thin straps) is softer. Detection quality must therefore be
    // re-measured on a phone with the detection log (docs/RUNBOOK.md "Detection log") before this
    // stays; set CAPTURE_SCALE back to 2 to compare.
    // The scale is clamped so a small screen does not lose all detail (short side >= 360 px) and a
    // tablet/desktop mode does not pay for pixels the model never sees (long side <= 1600 px), and
    // both sides are rounded down to a multiple of 8: an 8-aligned width keeps the ImageReader row
    // stride padding-free on most compositors, so copyImageToBitmap takes the fast bulk path.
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

    // 3.3.0: full-cover texts, read once (no per-frame string lookups).
    private val blockTitle = context.getString(com.childsafety.engine.R.string.block_overlay_title)
    private val blockSubtitle = context.getString(com.childsafety.engine.R.string.block_overlay_subtitle)
    private val failClosedSubtitle = context.getString(com.childsafety.engine.R.string.block_overlay_fail_closed)

    private val foregroundApps = ForegroundAppTracker(context)
    private val ownPackage = context.packageName
    // Capture-thread only: whether the last frame was outside the watched apps.
    private var gatedOut = false
    private var appliedFrequency: ScanFrequency? = null
    // Capture thread (idea 58): the parent's settings and the last watch decision. watches() is
    // only recomputed when the protection object or the foreground app actually changed, so a
    // static screen at 5 FPS does not repeat the same set lookup 5 times a second.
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
        bufferPool = FrameBufferPool(captureWidth, captureHeight)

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
                onLaneIdle()
            }
        }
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
            null
        } ?: return
        handleFrame(image)
    }

    /** Capture thread: a new image, or the held one when it is due (3.4.0). Owns [image]. */
    private fun handleFrame(image: Image) {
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
        val recommendedFps = cascadeEngine.computeRecommendedFps()
        val minFrameIntervalMs = maxOf(1000L / recommendedFps, protection.frequency.minIntervalMs)
        if (protection.frequency != appliedFrequency) {
            appliedFrequency = protection.frequency
            // A slower scan keeps a plate up until the next look, so content cannot flash through.
            overlayManager.setPersistenceMs(maxOf(1000L, protection.frequency.minIntervalMs * 3 / 2))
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
            queueFrame(bitmap, now, foreground, recommendedFps, frameMapping)
        } catch (t: Throwable) {
            // The frame never reached the lane: free it, or isProcessing would stay set and every
            // later frame would be dropped (the analysis would stop for good).
            bufferPool.release(bitmap)
            markIdle()
        }
    }

    private fun queueFrame(bitmap: Bitmap, now: Long, foreground: String?, recommendedFps: Int, frameMapping: CaptureMapping?) {
        // Remote tuning: at most hourly, fetched on its own thread (GEMINI.md §11).
        com.childsafety.engine.config.RemoteConfig.maybeRefresh(now)
        // 2.18.3: our plates as the overlay last laid them out (GEMINI.md §27); null switches the
        // plate exemption and the ring rule off together with the plate memory.
        cascadeEngine.setPlateRegions(
            if (com.childsafety.engine.ai.DetectionTuning.current.holdMaxMs > 0L) overlayManager.plateRegions else null
        )
        // Detection log (debug, off by default): which app the scores below belong to.
        com.childsafety.engine.ai.PreciseSpatialDetector.foregroundApp = foreground.orEmpty()
        com.childsafety.engine.telemetry.DetectionLog.currentApp =
            foreground ?: if (foregroundApps.hasAccess) "" else NO_USAGE_ACCESS

        scope.launch {
            try {
                if (!isPaused && !released) {
                    processBitmap(bitmap, recommendedFps, frameMapping)
                }
            } catch (_: Throwable) {
                // 3.3.0: an Error (out of memory) is caught too, so it cannot kill the process,
                // and the frame counts as a failed analysis for the fail-closed cover.
                if (!released) runCatching { failFrame(frameMapping) }
            } finally {
                bufferPool.release(bitmap)
                onLaneIdle()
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
        val display = defaultDisplay ?: return current
        try {
            @Suppress("DEPRECATION")
            display.getRealSize(realSize)
        } catch (_: Exception) {
            return current
        }
        if (realSize.x <= 0 || realSize.y <= 0) return current
        if (current != null && current.matches(captureWidth, captureHeight, realSize.x, realSize.y)) return current
        val fresh = CaptureMapping(captureWidth, captureHeight, realSize.x, realSize.y)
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
        overlayManager.updateMasks(
            rawMasks = decision.regionsToMask,
            isFullScreenBlocked = decision.isFullScreenBlocked,
            blockTitle = if (decision.isFullScreenBlocked) blockTitle else null,
            blockSubtitle = if (!decision.isFullScreenBlocked) null else if (decision.failClosed) failClosedSubtitle else blockSubtitle
        )
    }

    private fun processBitmap(bitmap: Bitmap, targetFps: Int, frameMapping: CaptureMapping?) {
        // 2.7.0: a new app in front starts from a clean slate (on this lane, never mid-inference).
        if (appChanged) {
            appChanged = false
            cascadeEngine.onAppChanged()
        }
        // Execute 3-Tier AI Cascade
        val cascadeResult = cascadeEngine.processFrame(bitmap, frameMapping)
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
        val failClosed = policyDecision.failClosed
        overlayManager.updateMasks(
            rawMasks = policyDecision.regionsToMask,
            isFullScreenBlocked = policyDecision.isFullScreenBlocked,
            blockTitle = if (policyDecision.isFullScreenBlocked) blockTitle else null,
            blockSubtitle = if (!policyDecision.isFullScreenBlocked) null else if (failClosed) failClosedSubtitle else blockSubtitle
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
        bufferPool.clear()

        // 3.4.0: no wake after the stop; the held frame is closed on its own thread (the reader is
        // usually closed already, which frees it anyway).
        try {
            captureHandler.removeCallbacks(trailingWake)
            captureHandler.post { throttle.clear() }
        } catch (_: Throwable) {
        }
    }

    companion object {
        /**
         * 2.8.0 (idea 46/47): divisor between the screen and the capture surface. 3 = a third
         * (360x800 on a 1080x2400 phone instead of 540x1200). Set it back to 2 to compare
         * detection quality on a phone without touching anything else.
         */
        const val CAPTURE_SCALE = 3
        /** A third of a small screen would be too coarse: the short side aims at >= this. */
        private const val MIN_SHORT_SIDE_PX = 360
        /** Tablets and desktop mode: the 320 px model never sees more than this anyway. */
        private const val MAX_LONG_SIDE_PX = 1600
        /** Both sides are rounded down to this (multiple of 8: keeps the ImageReader row stride aligned). */
        private const val SIZE_ALIGNMENT = 8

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
         * Capture surface for a [width] x [height] screen: screen / [CAPTURE_SCALE], clamped to a
         * [MIN_SHORT_SIDE_PX] short side and a [MAX_LONG_SIDE_PX] long side, then rounded down to
         * a multiple of [SIZE_ALIGNMENT]. Called once per processor, never per frame.
         *
         * The two clamps can contradict each other on an extreme aspect (a foldable in desktop
         * mode, a 1:5 surface): the short side wins, because too few pixels there is what makes
         * the detector blind, while a long side over the cap only costs memory the model cannot
         * use. On any normal phone the result is simply screen / [CAPTURE_SCALE].
         */
        internal fun captureSizeFor(width: Int, height: Int): IntArray {
            val longSide = maxOf(width, height)
            val shortSide = minOf(width, height)
            var divisor = CAPTURE_SCALE
            // Small screen: a third would be too coarse, so fall back towards half / full.
            while (divisor > 1 && shortSide / divisor < MIN_SHORT_SIDE_PX) divisor--
            // Huge surface (tablet, desktop mode): more pixels than the model can use.
            while (longSide / divisor > MAX_LONG_SIDE_PX && shortSide / (divisor + 1) >= MIN_SHORT_SIDE_PX) divisor++
            val w = (width / divisor) / SIZE_ALIGNMENT * SIZE_ALIGNMENT
            val h = (height / divisor) / SIZE_ALIGNMENT * SIZE_ALIGNMENT
            return intArrayOf(maxOf(w, SIZE_ALIGNMENT), maxOf(h, SIZE_ALIGNMENT))
        }
    }
}
