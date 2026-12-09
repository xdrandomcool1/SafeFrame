package com.childsafety.engine.capture

import android.content.Context
import android.graphics.Bitmap
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.SystemClock
import com.childsafety.engine.ai.CascadeEvaluationResult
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
import java.nio.ByteBuffer

/**
 * High-performance processor that pulls raw frames from ImageReader, converts them via buffer pool,
 * executes the 3-tier AI cascade on a zero-allocation single worker lane, resolves policies, and
 * updates overlays.
 */
class ScreenFrameProcessor(
    private val context: Context,
    screenWidth: Int,
    screenHeight: Int,
    val densityDpi: Int,
    val policyEngine: PolicyEngine,
    val overlayManager: SafetyOverlayManager,
    // The ImageReader's callback handler: the held trailing frame (3.4.0) is woken on this thread.
    private val captureHandler: Handler,
    private val onTargetFrequencyChanged: ((ScanFrequency) -> Unit)? = null,
    private val onGatedOutChanged: ((gatedOut: Boolean, canDetach: Boolean) -> Unit)? = null,
    private val onFrameArrived: (() -> Unit)? = null
) : ImageReader.OnImageAvailableListener {

    private val cascadeEngine = SafetyCascadeEngine(context)

    @Volatile
    var screenWidth: Int = screenWidth
        private set

    @Volatile
    var screenHeight: Int = screenHeight
        private set

    // 2.8.0 (idea 46/47) + 3.2.1: capture at a third of the screen with 64-px width alignment so
    // Adreno/Mali/Exynos gralloc buffers arrive padding-free (single copy, no unpackBuffer).
    private val initialCaptureSize = captureSizeFor(screenWidth, screenHeight)

    @Volatile
    var captureWidth: Int = initialCaptureSize[0]
        private set

    @Volatile
    var captureHeight: Int = initialCaptureSize[1]
        private set

    // Single-slot lane holds at most 1 in-flight bitmap; 2 pooled slots suffice instead of 3.
    private val bufferPool = FrameBufferPool(captureWidth, captureHeight, maxPoolSize = 2)
    private val frameCopy = FrameCopy()

    // Trailing-frame throttle: keeps the newest frame it drops and hands it back when the interval
    // ends (FrameThrottle), so a last change followed by a still screen is analysed. Monotonic
    // time (SystemClock.uptimeMillis): the wake is a Handler delay on the same clock.
    private val throttle = FrameThrottle<Image> { image -> closeQuietly(image) }
    // Capture thread: the dueAt the wake is posted for (NO_WAKE: none), so a burst of dropped
    // frames with the same deadline does not re-post it for each one.
    private var scheduledWakeAt = NO_WAKE
    private val trailingWake = Runnable {
        try {
            onTrailingWake()
        } catch (_: Throwable) {
        }
    }

    // 3.3.0: full-cover texts, read once (no per-frame string lookups).
    private val blockTitle = context.getString(com.childsafety.engine.R.string.block_overlay_title)
    private val blockSubtitle = context.getString(com.childsafety.engine.R.string.block_overlay_subtitle)
    private val failClosedSubtitle = context.getString(com.childsafety.engine.R.string.block_overlay_fail_closed)

    @Volatile
    var isPaused: Boolean = false
        set(value) {
            field = value
            if (!value) {
                foregroundApps.invalidate()
                resetThrottle()
            }
        }

    private val foregroundApps = ForegroundAppTracker(context)
    private val ownPackage = context.packageName

    // Capture-thread only: whether the last frame was outside the watched apps.
    private var gatedOut = false
    private var lastCanDetach = false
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

    @Volatile
    private var appChanged = false

    @Volatile
    private var dimensionsChanged = false

    @Volatile
    private var released = false

    // Single-slot reusable analysis lane: frames are strictly serialized with zero per-frame
    // coroutine/lambda allocation, bounded quiesce in release(), and Throwable isolation.
    private val analysisLane = FrameAnalysisLane<Bitmap>(
        threadName = "SafeFrame-AnalysisLane",
        onFrame = ::runFrameOnLane,
        onRelease = { bitmap -> bufferPool.release(bitmap) },
        onError = { _, frameScreenW, frameScreenH ->
            if (!released) runCatching { failFrame(frameScreenW, frameScreenH) }
        },
        onIdle = ::onLaneIdle
    )

    init {
        runCatching { com.childsafety.engine.telemetry.DetectionLog.init(context) }
        // Model load + warm-up runs on the single inference lane before any frame is
        // accepted (analysisLane.isBusy drops frames meanwhile), keeping it off the main thread.
        analysisLane.submitWarmUp {
            // Cached remote tuning (disk read) on the inference lane, before the first frame.
            runCatching { com.childsafety.engine.config.RemoteConfig.init(context) }
            if (!released) cascadeEngine.warmUp()
        }
    }

    /**
     * Updates logical screen and capture surface dimensions after `onCapturedContentResize`.
     * Called on the capture handler thread before the resized surface is attached.
     */
    fun updateDimensions(
        newScreenWidth: Int,
        newScreenHeight: Int,
        newCaptureWidth: Int,
        newCaptureHeight: Int
    ) {
        if (newScreenWidth <= 0 || newScreenHeight <= 0 || newCaptureWidth <= 0 || newCaptureHeight <= 0) return
        val changed = newScreenWidth != screenWidth ||
            newScreenHeight != screenHeight ||
            newCaptureWidth != captureWidth ||
            newCaptureHeight != captureHeight
        if (!changed) return
        screenWidth = newScreenWidth
        screenHeight = newScreenHeight
        captureWidth = newCaptureWidth
        captureHeight = newCaptureHeight
        bufferPool.resize(newCaptureWidth, newCaptureHeight)
        dimensionsChanged = true
        // A frame held from the old reader has the old size: drop it (capture thread).
        throttle.clear()
        resetThrottle()
    }

    /** Ensures the very next frame after resume or surface re-attach is analysed immediately. */
    fun resetThrottle() {
        throttle.reset()
    }

    /**
     * Lane thread: the lane finished a frame (or the warm-up) and is idle; a frame held meanwhile
     * (3.4.0) is handed to the capture thread. The lane clears isBusy before this reads hasHeld, so
     * a frame held just before is seen here or by its own timer, which then finds the lane free.
     */
    private fun onLaneIdle() {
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
        val busy = analysisLane.isBusy
        val image = throttle.takeDue(now, busy)
        if (image == null) {
            // Woken early: wait for the deadline. Busy: the lane wakes this when it is idle.
            if (!busy) scheduleTrailingWake(now)
            return
        }
        // Goes through every gate again (pause, watched apps, current interval) as a new frame.
        handleFrame(image)
    }

    /**
     * Polled on the capture handler thread while the VirtualDisplay surface is detached because
     * the foreground app was outside the parent's watched list. Returns true when capture must
     * re-attach immediately (child returned to a watched app or usage access was revoked).
     */
    fun pollWhileGatedOut(now: Long = System.currentTimeMillis()): Boolean = try {
        if (released || isPaused) {
            false
        } else {
            foregroundApps.poll(now, force = true, minIntervalMs = ForegroundAppTracker.DETACHED_POLL_MS)
            val protection = FamilyStore.state.value.protection
            val foreground = foregroundApps.current
            val watched = isWatched(protection, foreground)
            val canDetach = canDetachWhileGatedOut(protection, foreground)
            if (watched || !canDetach) {
                gatedOut = false
                lastCanDetach = false
                if (foreground != lastForeground) {
                    lastForeground = foreground
                    appChanged = true
                }
                resetThrottle()
                true
            } else {
                false
            }
        }
    } catch (_: Throwable) {
        // Fail closed: re-attach on any unexpected error.
        gatedOut = false
        lastCanDetach = false
        true
    }

    override fun onImageAvailable(reader: ImageReader) {
        // Nothing thrown here may escape to the capture HandlerThread looper and kill the process.
        try {
            handleImage(reader)
        } catch (_: Throwable) {
        }
    }

    private fun handleImage(reader: ImageReader) {
        val image = try {
            reader.acquireLatestImage()
        } catch (_: Throwable) {
            null
        } ?: return

        try {
            onFrameArrived?.invoke()
        } catch (_: Throwable) {
        }
        handleFrame(image)
    }

    /** Capture thread: a new image, or the held one when it is due (3.4.0). Owns [image]. */
    private fun handleFrame(image: Image) {
        if (isPaused || released) {
            closeQuietly(image)
            throttle.clear()
            return
        }

        // The cascade is already processing a frame: no queue builds up. 3.4.0: the newest such
        // frame is held for when the lane is free instead of closed (FrameThrottle).
        if (analysisLane.isBusy) {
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
            closeQuietly(image)
            throttle.clear()
            val canDetach = canDetachWhileGatedOut(protection, foreground)
            if (!gatedOut) {
                gatedOut = true
                lastCanDetach = canDetach
                runCatching { overlayManager.clearAll() }
                runCatching { onGatedOutChanged?.invoke(true, canDetach) }
            } else if (lastCanDetach != canDetach) {
                lastCanDetach = canDetach
                runCatching { onGatedOutChanged?.invoke(true, canDetach) }
            }
            return
        }
        if (gatedOut) {
            gatedOut = false
            lastCanDetach = false
            runCatching { onGatedOutChanged?.invoke(false, false) }
        }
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
            runCatching {
                overlayManager.setPersistenceMs(maxOf(1000L, protection.frequency.minIntervalMs * 3 / 2))
            }
            runCatching { onTargetFrequencyChanged?.invoke(protection.frequency) }
        }

        // Smooth adaptive FPS: a frame within the interval is not analysed now. 3.4.0: the newest
        // one is held and analysed when the interval ends, unless a newer frame came first.
        val tick = SystemClock.uptimeMillis()
        if (!throttle.offer(image, tick, minFrameIntervalMs)) {
            scheduleTrailingWake(tick)
            return
        }

        val bitmap = try {
            bufferPool.acquire()
        } catch (_: Throwable) {
            closeQuietly(image)
            return
        }
        val copyStart = System.nanoTime()
        val copied = try {
            copyImageToBitmap(image, bitmap)
        } catch (_: Throwable) {
            false
        } finally {
            closeQuietly(image)
        }
        if (!copied) {
            // Nothing was copied: the bitmap still holds the previous frame (or image size was
            // mid-resize). Drop without advancing the throttle so the next image runs at once.
            bufferPool.release(bitmap)
            return
        }
        StageTimes.live.record(StageTimes.COPY, System.nanoTime() - copyStart)

        val accepted = try {
            // Remote tuning: at most hourly, fetched on its own thread (GEMINI.md §11).
            com.childsafety.engine.config.RemoteConfig.maybeRefresh(now)
            // 2.18.3: our plates as the overlay last laid them out (GEMINI.md §27); null switches
            // the plate exemption and the ring rule off together with the plate memory.
            cascadeEngine.setPlateRegions(
                if (com.childsafety.engine.ai.DetectionTuning.current.holdMaxMs > 0L) overlayManager.plateRegions else null
            )
            // Detection log (debug, off by default): which app the scores below belong to.
            com.childsafety.engine.ai.PreciseSpatialDetector.foregroundApp = foreground.orEmpty()
            com.childsafety.engine.telemetry.DetectionLog.currentApp =
                foreground ?: if (foregroundApps.hasAccess) "" else NO_USAGE_ACCESS

            analysisLane.trySubmit(bitmap, recommendedFps, screenWidth, screenHeight)
        } catch (_: Throwable) {
            false
        }

        if (accepted) {
            throttle.markAnalysed(tick)
        } else {
            bufferPool.release(bitmap)
        }
    }

    /**
     * Detaching the VirtualDisplay surface for an unwatched app is only safe when UsageStatsManager
     * is genuinely available and reported the foreground app (or protection itself is disabled);
     * otherwise stay fail-closed attached.
     */
    private fun canDetachWhileGatedOut(protection: ScreenProtection, foreground: String?): Boolean =
        !protection.enabled || (foregroundApps.hasAccess && foreground != null)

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
     * Copies [image] into [bitmap]. Returns false when nothing was copied (dimension mismatch
     * mid-resize, invalid plane, or buffer error) so the caller drops it instead of analysing a
     * stale screen. Tight-stride frames copy directly without an intermediate unpack buffer.
     */
    private fun copyImageToBitmap(image: Image, bitmap: Bitmap): Boolean {
        val planes = try {
            image.planes
        } catch (_: Throwable) {
            return false
        }
        if (planes.isNullOrEmpty()) return false
        val plane = planes[0] ?: return false
        val buffer: ByteBuffer = try {
            plane.buffer
        } catch (_: Throwable) {
            return false
        } ?: return false

        val prepared = frameCopy.prepareRgbaBuffer(
            src = buffer,
            imageWidth = image.width,
            imageHeight = image.height,
            targetWidth = bitmap.width,
            targetHeight = bitmap.height,
            pixelStride = plane.pixelStride,
            rowStride = plane.rowStride
        ) ?: return false

        bitmap.copyPixelsFromBuffer(prepared)
        return true
    }

    private fun runFrameOnLane(bitmap: Bitmap, targetFps: Int, frameScreenWidth: Int, frameScreenHeight: Int) {
        if (isPaused || released) return
        processBitmap(bitmap, targetFps, frameScreenWidth, frameScreenHeight)
    }

    /** A frame whose analysis threw. The policy treats it as a failed run (fail closed). */
    private fun failFrame(frameScreenWidth: Int, frameScreenHeight: Int) {
        val decision = policyEngine.evaluate(
            evaluation = CascadeEvaluationResult(frameSkippedDueToNoChange = false, inferenceFailed = true),
            screenWidth = frameScreenWidth,
            screenHeight = frameScreenHeight
        )
        overlayManager.updateMasks(
            rawMasks = decision.regionsToMask,
            isFullScreenBlocked = decision.isFullScreenBlocked,
            blockTitle = if (decision.isFullScreenBlocked) blockTitle else null,
            blockSubtitle = if (!decision.isFullScreenBlocked) null else if (decision.failClosed) failClosedSubtitle else blockSubtitle
        )
    }

    private fun processBitmap(
        bitmap: Bitmap,
        targetFps: Int,
        frameScreenWidth: Int,
        frameScreenHeight: Int
    ) {
        // 2.7.0 + 3.2.1: a new app in front or a display resize starts from a clean slate
        // (on this lane, never mid-inference).
        if (appChanged || dimensionsChanged) {
            appChanged = false
            dimensionsChanged = false
            cascadeEngine.onAppChanged()
        }
        // Execute 3-Tier AI Cascade
        val cascadeResult = cascadeEngine.processFrame(bitmap)
        val overlayStart = System.nanoTime()

        // Resolve Policy Rules against Detections
        val policyDecision = policyEngine.evaluate(
            evaluation = cascadeResult,
            screenWidth = frameScreenWidth,
            screenHeight = frameScreenHeight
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

    private fun closeQuietly(image: Image) {
        try {
            image.close()
        } catch (_: Throwable) {
        }
    }

    /**
     * Tears the processor down safely:
     * 1. Stop accepting new frames (released flag guards both the callback and the worker).
     * 2. Bounded-wait for the in-flight inference so the ONNX session is never closed
     *    while native code is still executing (use-after-free crash on stop).
     * 3. Close the cascade engine, free pooled bitmaps, and drop any fallback unpack buffer.
     */
    fun release() {
        released = true
        isPaused = true

        try {
            analysisLane.close(RELEASE_QUIESCE_TIMEOUT_MS)
        } catch (_: Throwable) {
        }
        try {
            cascadeEngine.close()
        } catch (_: Throwable) {
        }
        try {
            bufferPool.clear()
        } catch (_: Throwable) {
        }
        try {
            frameCopy.clear()
        } catch (_: Throwable) {
        }
        // 3.4.0: no wake after the stop; the held frame is closed on its own thread (the reader is
        // usually closed already, which frees it anyway).
        try {
            captureHandler.removeCallbacks(trailingWake)
            captureHandler.post { throttle.clear() }
        } catch (_: Throwable) {
        }
    }

    companion object {
        const val CAPTURE_SCALE = FrameCopy.CAPTURE_SCALE

        // A full cascade inference is ~160ms even on mid-range hardware; 2s is a generous
        // ceiling that still keeps the service's stop path well under ANR thresholds.
        private const val RELEASE_QUIESCE_TIMEOUT_MS = 2_000L
        private const val SIGNAL_INTERVAL_MS = 10 * 60_000L
        /** No trailing-frame wake is posted. */
        private const val NO_WAKE = Long.MIN_VALUE

        /** One covered moment per this interval at most: a long scroll through one post counts once. */
        private const val COVERED_INTERVAL_MS = 30_000L

        /** Detection log app name when the phone has no usage access (2.6.0). */
        const val NO_USAGE_ACCESS = "(no-usage-access)"

        /** Delegates to [FrameCopy.captureSizeFor] (64-px width alignment, aspect-preserving). */
        internal fun captureSizeFor(width: Int, height: Int): IntArray =
            FrameCopy.captureSizeFor(width, height)
    }
}
