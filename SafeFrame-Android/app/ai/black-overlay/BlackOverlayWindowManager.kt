package com.childsafety.engine.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import com.childsafety.engine.ai.CaptureMapping
import com.childsafety.engine.config.SteadyPlateTuning
import com.childsafety.engine.metrics.StageTimes
import com.childsafety.engine.policy.MaskAction
import com.childsafety.engine.policy.ResolvedMaskRegion
import com.childsafety.engine.policy.SafetyCategory

/**
 * Manages 100% solid, zero-transparency privacy shield plates and blocking windows directly via WindowManager.
 *
 * 2.8.0: plates are matched to detections with [RegionMatcher] (the same test the debounce filter
 * uses), their layout snaps to a 4 px grid, and the dead stack-mode plumbing is gone. A long press
 * on a plate opens its own bubble (see [MaskPlateView]) and can start a drag; the manager only
 * leaves a dragged plate alone until the finger is lifted.
 */
class SafetyOverlayManager(private val context: Context) {

    companion object {
        private const val OVERLAY_PERMISSION_CACHE_MS = 5_000L

        /** 3.5.5: tighter 4 px compositor snap grid for razor-sharp plate alignment. */
        private const val GRID_PX = 4

        /** Tight plate rim around the PolicyEngine-padded box (keeps plates centred on small targets). */
        private const val MARGIN_X = 6
        private const val MARGIN_Y = 8

        private const val MIN_PLATE_PX = 32
        private const val PLATE_EXPIRY_MS = 350L
        private const val PLATE_EXPIRY_SCHEDULE_EXTRA_MS = 40L

        private const val MSG_APPLY = 1
        private const val MSG_CLEANUP = 2
        private const val MSG_DETACH = 3
        private const val MSG_DISMISS_FULLSCREEN = 4
    }

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    /**
     * Looper-pooled messages carry the handoff generation in arg1/arg2. Unlike a shared Runnable,
     * an already-dequeued old message cannot consume a newer payload; unlike a new lambda per
     * frame, obtainMessage() reuses Android's message pool.
     */
    private val mainHandler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(message: Message) {
            when (message.what) {
                MSG_APPLY -> applyPostedUpdate(decodeGeneration(message))
                MSG_CLEANUP, MSG_DETACH -> cleanupPostedOverlays(decodeGeneration(message))
                MSG_DISMISS_FULLSCREEN -> dismissFullScreenBlockOnMainThread(decodeGeneration(message))
            }
        }
    }
    private val debounceFilter = DebounceFilter(persistenceMs = 400L)

    /**
     * 3.6.0 (make-before-break, [PlateSettle]): lays the plates out again once the windows added in
     * the last pass are on screen, so a plate held at its old extent may shrink to its target.
     */
    private val settleRelayout = Runnable {
        try {
            if (trackedPlates.isNotEmpty() && fullScreenBlockView == null) {
                layoutPlates(System.currentTimeMillis(), screenWidth(), screenHeight())
                syncOverlayStateFlags()
            }
        } catch (_: Throwable) {
        }
    }
    private val settleOut = IntArray(4)
    /** Main-thread only: winning distance from RegionMatcher.bestMatch, avoiding a second hypot. */
    private val matchDistanceScratch = DoubleArray(1)

    // Main-thread only: one expiry callback at most, with its current wall-clock deadline.
    private var expiryArmed = false
    private var expiryDueAtMs = Long.MAX_VALUE

    /**
     * 3.5.7: guarantees unmatched plates expire on schedule even if VirtualDisplay stops emitting
     * frames. 4.0.1: only those; a confirmed plate on a still screen stays (PlateSettle.timerExpires).
     */
    private val expiryCleanup = Runnable {
        expiryArmed = false
        expiryDueAtMs = Long.MAX_VALUE
        try {
            expireStalePlatesOnMainThread()
        } catch (_: Throwable) {
        }
    }

    private class TrackedPlate(
        val plate: MaskPlateView,
        var params: WindowManager.LayoutParams,
        var targetBounds: Rect,
        var lastSeenMs: Long,
        var stableWidth: Int,
        var stableHeight: Int,
        var stableX: Int,
        var stableY: Int,
        /** Set when the child let go of a dragged plate: the next frame puts it straight back. */
        var snapNext: Boolean = false,
        /** 3.6.0: until then the plate may grow but not shrink (new plates are being added). */
        var holdShrinkUntilMs: Long = 0L,
        /**
         * 4.0.1 (steady flag ON only): the last applied analysis confirmed this box
         * ([PlateSettle.timerExpires]). Always false when the flag is OFF, so the legacy 350 ms
         * expiry timer applies to every plate exactly as in 8d0900d.
         */
        var live: Boolean = false
    ) {
        fun seen(mask: ResolvedMaskRegion, now: Long) {
            lastSeenMs = now
            live = SteadyPlateTuning.current.steadyEnabled && !mask.held
            targetBounds = mask.screenBounds
            plate.setRegion(mask)
        }

        /** Not in this update: the expiry window starts at the first miss, not at the last frame. */
        fun missed(now: Long) {
            // Legacy (8d0900d, steady OFF): no first-miss re-stamp; expireNow uses lastSeenMs.
            if (!SteadyPlateTuning.current.steadyEnabled) return
            if (!live) return
            live = false
            lastSeenMs = now
        }
    }

    private val trackedPlates = mutableListOf<TrackedPlate>()
    private var fullScreenBlockView: FullScreenBlockView? = null
    @Volatile private var isAttached = false

    // Main-thread overlay state mirrored for the worker thread so updateMasks can skip
    // dispatching no-op frames (empty masks, nothing on screen) without a cross-thread read.
    @Volatile private var hasActivePlates = false
    @Volatile private var hasFullScreenBlock = false

    // Latest-only, generation-tagged handoff. The two payloads are reused: offeredUpdate is
    // confined to the manager monitor, applyingUpdate to the main thread.
    private val handoff = OverlayUpdateHandoff()
    private val offeredUpdate = OverlayUpdate()
    private val applyingUpdate = OverlayUpdate()

    /** Guarded by the manager monitor; a weaker dismiss never supersedes a full cleanup/detach. */
    private var barrierKind = OverlayBarrierKind.NONE
    private var barrierGeneration = Long.MIN_VALUE

    private fun decodeGeneration(message: Message): Long =
        (message.arg1.toLong() shl 32) or (message.arg2.toLong() and 0xffffffffL)

    private fun handoffMessage(what: Int, generation: Long): Message = mainHandler.obtainMessage(
        what,
        (generation ushr 32).toInt(),
        generation.toInt()
    )

    /** Called with this manager's monitor held. */
    private fun postApplyGenerationLocked(generation: Long) {
        try {
            if (!mainHandler.sendMessage(handoffMessage(MSG_APPLY, generation))) {
                handoff.postFailed(generation)
            }
        } catch (t: Throwable) {
            handoff.postFailed(generation)
            throw t
        }
    }

    /** Called with this manager's monitor held. */
    private fun postOfferedUpdateLocked() {
        val generation = handoff.offer(offeredUpdate) ?: return
        postApplyGenerationLocked(generation)
    }

    private fun applyPostedUpdate(generation: Long) {
        if (!handoff.beginApply(generation, isAttached, applyingUpdate)) return
        // A window error on the main thread must not kill the process (and the capture).
        try {
            val uiStart = System.nanoTime()
            val update = applyingUpdate
            applyMasksOnMainThread(
                update.masks,
                update.fullScreen,
                update.title,
                update.subtitle,
                update.instruction,
                update.sceneCut
            )
            StageTimes.live.record(StageTimes.UI, System.nanoTime() - uiStart)
        } catch (_: Throwable) {
        } finally {
            handoff.finishApply(generation)
        }
    }

    /** Manager monitor first, then handoff: the same lock order as every worker path. */
    private fun barrierIsCurrentOnMain(generation: Long, kind: OverlayBarrierKind): Boolean {
        synchronized(this) {
            if (barrierGeneration != generation || barrierKind != kind) return false
        }
        return handoff.isCleanupCurrent(generation)
    }

    /** Clears only the barrier that actually finished; a newer barrier keeps its own state. */
    private fun finishBarrier(generation: Long, kind: OverlayBarrierKind) {
        synchronized(this) {
            if (barrierGeneration == generation && barrierKind == kind) {
                barrierGeneration = Long.MIN_VALUE
                barrierKind = OverlayBarrierKind.NONE
            }
        }
    }

    /** Ordered clear/detach barrier. A stale barrier must not remove a newer generation's plates. */
    private fun cleanupPostedOverlays(generation: Long) {
        if (!barrierIsCurrentOnMain(generation, OverlayBarrierKind.FULL)) return
        try {
            removeAllPlates()
            fullScreenBlockView?.let {
                try { windowManager.removeView(it) } catch (_: Exception) {}
                fullScreenBlockView = null
            }
        } catch (_: Throwable) {
        } finally {
            try { syncOverlayStateFlags() } catch (_: Throwable) {}
            finishBarrier(generation, OverlayBarrierKind.FULL)
        }
    }

    /** Full-screen-only barrier: ordinary plates are preserved, a newer cover is applied after it. */
    private fun dismissFullScreenBlockOnMainThread(generation: Long) {
        if (!barrierIsCurrentOnMain(generation, OverlayBarrierKind.FULL_SCREEN)) return
        try {
            fullScreenBlockView?.let {
                try { windowManager.removeView(it) } catch (_: Exception) {}
                fullScreenBlockView = null
            }
        } catch (_: Throwable) {
        } finally {
            try { syncOverlayStateFlags() } catch (_: Throwable) {}
            finishBarrier(generation, OverlayBarrierKind.FULL_SCREEN)
        }
    }

    /** Queued messages can be removed; an already-dequeued one is stopped by its generation. */
    private fun removeHandoffMessagesLocked() {
        mainHandler.removeMessages(MSG_APPLY)
        mainHandler.removeMessages(MSG_CLEANUP)
        mainHandler.removeMessages(MSG_DETACH)
        mainHandler.removeMessages(MSG_DISMISS_FULLSCREEN)
    }

    /** Called with this manager's monitor held before a clear/detach barrier is posted. */
    private fun invalidateHandoffLocked(): Long {
        val generation = handoff.invalidate()
        removeHandoffMessagesLocked()
        return generation
    }

    /** Called with this manager's monitor held. */
    private fun postCleanupLocked(generation: Long, detach: Boolean) {
        barrierGeneration = generation
        barrierKind = OverlayBarrierKind.FULL
        try {
            if (!mainHandler.sendMessage(handoffMessage(if (detach) MSG_DETACH else MSG_CLEANUP, generation))) {
                finishBarrier(generation, OverlayBarrierKind.FULL)
            }
        } catch (t: Throwable) {
            finishBarrier(generation, OverlayBarrierKind.FULL)
            throw t
        }
    }

    /** Called with this manager's monitor held. */
    private fun postFullScreenDismissLocked(generation: Long) {
        barrierGeneration = generation
        barrierKind = OverlayBarrierKind.FULL_SCREEN
        try {
            if (!mainHandler.sendMessage(handoffMessage(MSG_DISMISS_FULLSCREEN, generation))) {
                finishBarrier(generation, OverlayBarrierKind.FULL_SCREEN)
            }
        } catch (t: Throwable) {
            finishBarrier(generation, OverlayBarrierKind.FULL_SCREEN)
            throw t
        }
    }

    /**
     * 2.18.3: the plates on screen as normalized l, t, r, b quadruples (null = none), for the
     * capture side: the change detector leaves them out and the plate memory measures the ring
     * around them. A new array is published only when a plate came, went or moved, so a still
     * screen allocates nothing here.
     */
    @Volatile var plateRegions: FloatArray? = null
        private set

    /**
     * 3.6.0: notified on the main thread right after one or more expired plates are removed so the
     * processor immediately forces a fresh grid sweep on the newly uncovered screen.
     */
    @Volatile var onPlatesRemoved: (() -> Unit)? = null

    /**
     * Where the screen sits in the captured frame (set by the frame processor, after 3.2.0). With
     * it the plates are laid out in absolute real-display coordinates ([screenWidth] x
     * [screenHeight] = the real display in its current rotation) and [plateRegions] are published
     * in frame coordinates, the ones the change detector and the plate memory sample in. Until
     * 3.2.0 a plate's (x, y) was measured from the status bar's bottom edge and scaled to the app
     * area, so it landed up to a status bar too low in portrait and far off in landscape.
     */
    @Volatile var captureMapping: CaptureMapping? = null

    // canDrawOverlays() performs a WindowManager binder call; it must not run per frame.
    @Volatile private var cachedOverlayPermission = false
    @Volatile private var lastOverlayPermissionCheckMs = 0L

    fun canDrawOverlays(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(context)
        } else {
            true
        }
    }

    private fun canDrawOverlaysCached(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        val now = SystemClock.elapsedRealtime()
        if (now - lastOverlayPermissionCheckMs > OVERLAY_PERMISSION_CACHE_MS) {
            lastOverlayPermissionCheckMs = now
            cachedOverlayPermission = Settings.canDrawOverlays(context)
        }
        return cachedOverlayPermission
    }

    @Synchronized
    fun attach() {
        isAttached = true
        // Refresh the cached permission immediately on attach.
        lastOverlayPermissionCheckMs = 0L
        canDrawOverlaysCached()
        // 2.8.0 (idea 80): the matching radius follows the screen size.
        debounceFilter.setScreenSize(screenWidth(), screenHeight())
    }

    @Synchronized
    fun updateMasks(
        rawMasks: List<ResolvedMaskRegion>,
        isFullScreenBlocked: Boolean,
        blockTitle: String? = null,
        blockSubtitle: String? = null,
        blockInstruction: String? = null,
        sceneCut: Boolean = false,
        /** 4.0.1: false when [rawMasks] are only latched by the policy (nothing detected any more). */
        confirmed: Boolean = true
    ) {
        if (!isAttached || !canDrawOverlaysCached()) return

        // Rotation changes the screen under the filter; two int reads per frame are cheap.
        debounceFilter.setScreenSize(screenWidth(), screenHeight())
        // 3.5.7: on a fast swipe / scene cut, forget old-scene entries immediately so stale plates
        // drop at once instead of hiding the new screen for seconds.
        if (sceneCut) debounceFilter.clear()
        val smoothedMasks = debounceFilter.filter(rawMasks)

        // Nothing to show and nothing to remove: skip the main-thread dispatch entirely on clean
        // static screens. If an older update is posted or being applied, the clean state must
        // replace/follow it instead of returning.
        if (smoothedMasks.isEmpty() && !isFullScreenBlocked && !hasActivePlates && !hasFullScreenBlock &&
            !handoff.hasPendingOrApplying()
        ) return

        // 4.0.1 (steady ON only): when nothing was confirmed, every offered region is merely latched
        // and may run out on the timer. OFF: legacy — masks pass through unmarked.
        offeredUpdate.masks = if (!SteadyPlateTuning.current.steadyEnabled || confirmed) smoothedMasks
        else smoothedMasks.map { if (it.held) it else it.copy(held = true) }
        offeredUpdate.fullScreen = isFullScreenBlocked
        offeredUpdate.title = blockTitle
        offeredUpdate.subtitle = blockSubtitle
        offeredUpdate.instruction = blockInstruction
        offeredUpdate.sceneCut = sceneCut
        postOfferedUpdateLocked()
    }

    private fun screenWidth(): Int = captureMapping?.displayWidth ?: context.resources.displayMetrics.widthPixels

    private fun screenHeight(): Int = captureMapping?.displayHeight ?: context.resources.displayMetrics.heightPixels

    /** Main thread only. */
    private fun cancelExpiryCleanup() {
        mainHandler.removeCallbacks(expiryCleanup)
        expiryArmed = false
        expiryDueAtMs = Long.MAX_VALUE
    }

    /**
     * Arms the first expiry, keeps an already-earlier callback, and moves a later one earlier.
     * An early callback rearms itself for refreshed survivors, so unchanged frames need no new
     * Handler message. Main thread only.
     */
    private fun scheduleExpiryCleanup(now: Long) {
        if (trackedPlates.isEmpty()) {
            cancelExpiryCleanup()
            return
        }
        // Only plates the last analysis did not confirm have a deadline (PlateSettle.timerExpires).
        var earliestLastSeenMs = Long.MAX_VALUE
        var index = 0
        while (index < trackedPlates.size) {
            val tp = trackedPlates[index]
            if (!tp.live && tp.lastSeenMs < earliestLastSeenMs) earliestLastSeenMs = tp.lastSeenMs
            index++
        }
        if (earliestLastSeenMs == Long.MAX_VALUE) {
            cancelExpiryCleanup()
            return
        }
        val dueAtMs = earliestLastSeenMs + PLATE_EXPIRY_MS + PLATE_EXPIRY_SCHEDULE_EXTRA_MS
        if (!PlateSettle.shouldArmExpiry(expiryArmed, expiryDueAtMs, dueAtMs)) return
        mainHandler.removeCallbacks(expiryCleanup)
        val posted = try {
            mainHandler.postDelayed(expiryCleanup, (dueAtMs - now).coerceAtLeast(0L))
        } catch (_: Throwable) {
            false
        }
        expiryArmed = posted
        expiryDueAtMs = if (posted) dueAtMs else Long.MAX_VALUE
    }

    private fun applyMasksOnMainThread(
        masks: List<ResolvedMaskRegion>,
        fullScreenBlock: Boolean,
        blockTitle: String? = null,
        blockSubtitle: String? = null,
        blockInstruction: String? = null,
        sceneCut: Boolean = false
    ) {
        // 1. Handle Full Screen Block
        if (fullScreenBlock) {
            if (fullScreenBlockView == null) {
                val blockView = FullScreenBlockView(context)
                if (blockTitle != null && blockSubtitle != null) {
                    blockView.setMessage(blockTitle, blockSubtitle, blockInstruction ?: "")
                }
                blockView.onDismissRequested = {
                    dismissFullScreenBlock()
                }
                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    overlayType(),
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
                            WindowManager.LayoutParams.FLAG_SECURE,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    alpha = 1.0f
                }
                try {
                    windowManager.addView(blockView, params)
                    fullScreenBlockView = blockView
                } catch (_: Exception) {
                }
            } else if (blockTitle != null && blockSubtitle != null) {
                fullScreenBlockView?.setMessage(blockTitle, blockSubtitle, blockInstruction ?: "")
            }
            removeAllPlates()
            syncOverlayStateFlags()
            return
        } else {
            fullScreenBlockView?.let {
                try { windowManager.removeView(it) } catch (_: Exception) {}
                fullScreenBlockView = null
            }
        }

        // 2. Spatial Tracking & Anti-Jitter Deadband Plate Management
        val screenW = screenWidth()
        val screenH = screenHeight()
        val now = System.currentTimeMillis()

        if (masks.isEmpty()) {
            var removedViews: MutableList<MaskPlateView>? = null
            val it = trackedPlates.iterator()
            while (it.hasNext()) {
                val tp = it.next()
                tp.missed(now)
                if (PlateSettle.expireNow(sceneCut, now, tp.lastSeenMs, PLATE_EXPIRY_MS)) {
                    (removedViews ?: ArrayList<MaskPlateView>(trackedPlates.size).also { removedViews = it }).add(tp.plate)
                    it.remove()
                }
            }
            // Update plateRegions BEFORE removeView triggers SurfaceFlinger's next frame so
            // ChangeDetector never treats newly uncovered pixels as exempt.
            syncOverlayStateFlags()
            removedViews?.let { views ->
                for (v in views) {
                    try { windowManager.removeView(v) } catch (_: Exception) {}
                }
                onPlatesRemoved?.invoke()
            }
            scheduleExpiryCleanup(now)
            return
        }

        if (refreshUnchangedPlates(masks, now, screenW, screenH, sceneCut)) return

        // Match incoming masks to existing plates: one matcher, one threshold table (2.8.0, idea 79).
        val maxMatchDistance = RegionMatcher.maxDistancePx(screenW, screenH)
        val unmatchedIncoming = masks.toMutableList()
        val matchedPlates = mutableSetOf<TrackedPlate>()

        while (unmatchedIncoming.isNotEmpty()) {
            var bestDist = Double.MAX_VALUE
            var bestMaskIdx = -1
            var bestPlate: TrackedPlate? = null

            for (mIdx in unmatchedIncoming.indices) {
                val bounds = unmatchedIncoming[mIdx].screenBounds
                // Nearest still-unpaired plate for this mask, then the closest pair overall: the
                // same global-best pairing this loop always did, through the shared matcher.
                val candidate = RegionMatcher.bestMatch(
                    target = bounds,
                    candidates = trackedPlates,
                    bounds = { it.targetBounds },
                    maxDistancePx = maxMatchDistance,
                    skip = { it in matchedPlates },
                    distanceOut = matchDistanceScratch
                ) ?: continue
                val dist = matchDistanceScratch[0]
                if (dist < bestDist) {
                    bestDist = dist
                    bestMaskIdx = mIdx
                    bestPlate = candidate
                }
            }

            if (bestPlate != null && bestMaskIdx >= 0) {
                val mask = unmatchedIncoming.removeAt(bestMaskIdx)
                matchedPlates.add(bestPlate)
                bestPlate.seen(mask, now)
            } else {
                break
            }
        }

        // 3.6.0 make-before-break: when this pass adds windows, the plates already on screen must
        // not uncover anything before the new windows are composed (a new window reaches the screen
        // a frame later than a relayout). They keep at least their current extent for SETTLE_MS.
        if (unmatchedIncoming.isNotEmpty()) {
            val holdUntil = now + PlateSettle.SETTLE_MS
            for (tp in matchedPlates) tp.holdShrinkUntilMs = holdUntil
            mainHandler.removeCallbacks(settleRelayout)
            mainHandler.postDelayed(settleRelayout, PlateSettle.SETTLE_MS + 16L)
        }

        // Add brand-new plates for new detections
        for (newMask in unmatchedIncoming) {
            val plate = MaskPlateView(context)
            val bounds = newMask.screenBounds
            val initialW = snapSizeBounded((bounds.width() + MARGIN_X * 2).coerceIn(MIN_PLATE_PX, screenW), screenW)
            val initialH = snapSizeBounded((bounds.height() + MARGIN_Y * 2).coerceIn(MIN_PLATE_PX, screenH), screenH)
            val initialX = snapPosition((bounds.left - MARGIN_X).coerceIn(0, maxOf(0, screenW - initialW)))
            val initialY = snapPosition((bounds.top - MARGIN_Y).coerceIn(0, maxOf(0, screenH - initialH)))

            val params = WindowManager.LayoutParams(
                initialW, initialH,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                        WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.OPAQUE
            ).apply {
                // After 3.2.0 / 3.6.3: (x, y) are absolute physical display coordinates from the
                // top-left corner, including across display cutouts and system bars on API 30+.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setFitInsetsTypes(0)
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
                gravity = Gravity.TOP or Gravity.LEFT
                x = initialX
                y = initialY
                alpha = 1.0f
            }

            plate.windowParams = params
            plate.setRegion(newMask)

            val tp = TrackedPlate(
                plate = plate,
                params = params,
                targetBounds = bounds,
                lastSeenMs = now,
                stableWidth = initialW,
                stableHeight = initialH,
                stableX = initialX,
                stableY = initialY,
                live = SteadyPlateTuning.current.steadyEnabled && !newMask.held
            )
            setupPlateListeners(tp)

            try {
                windowManager.addView(plate, params)
                // Publish only a successfully attached window. A failed add stays untracked, so
                // the next apply retries instead of refreshing an invisible plate until expiry.
                trackedPlates.add(tp)
                matchedPlates.add(tp)
            } catch (_: Exception) {
            }
        }

        // Expire plates that have not been seen for > PLATE_EXPIRY_MS (or immediately on a scene cut).
        var removedViews: MutableList<MaskPlateView>? = null
        val it = trackedPlates.iterator()
        while (it.hasNext()) {
            val tp = it.next()
            if (tp in matchedPlates) continue
            tp.missed(now)
            if (PlateSettle.expireNow(sceneCut, now, tp.lastSeenMs, PLATE_EXPIRY_MS)) {
                (removedViews ?: ArrayList<MaskPlateView>(trackedPlates.size).also { removedViews = it }).add(tp.plate)
                it.remove()
            }
        }

        layoutPlates(now, screenW, screenH)

        // Publish updated plateRegions BEFORE removeView so newly uncovered pixels are never exempt.
        syncOverlayStateFlags()
        removedViews?.let { views ->
            for (v in views) {
                try { windowManager.removeView(v) } catch (_: Exception) {}
            }
            onPlatesRemoved?.invoke()
        }
        // Every apply with surviving plates arms expiry, including a first all-new/all-matched pass.
        scheduleExpiryCleanup(now)
    }

    private fun sameBounds(a: Rect, b: Rect): Boolean =
        a.left == b.left && a.top == b.top && a.right == b.right && a.bottom == b.bottom

    /**
     * Main-thread fast path for an unchanged set of plates. It refreshes liveness and metadata but
     * skips the mutable-list/set matching. setRegion() deduplicates identical regions itself and
     * still notices an OverlayDebug revision change. Any size/order change, scene cut or matcher
     * rejection falls back to the full make-before-break path. The common expiry scheduler arms a
     * missing callback, keeps an already-earlier one, and rearms refreshed survivors after a callback.
     */
    private fun refreshUnchangedPlates(
        masks: List<ResolvedMaskRegion>,
        now: Long,
        screenW: Int,
        screenH: Int,
        sceneCut: Boolean
    ): Boolean {
        if (sceneCut || masks.isEmpty() || trackedPlates.size != masks.size) return false
        val maxMatchDistance = RegionMatcher.maxDistancePx(screenW, screenH)
        for (i in masks.indices) {
            val current = trackedPlates[i].targetBounds
            val incoming = masks[i].screenBounds
            if (!sameBounds(current, incoming) ||
                !RegionMatcher.matches(current, incoming, maxMatchDistance)
            ) return false
        }

        for (i in masks.indices) {
            trackedPlates[i].seen(masks[i], now)
        }
        // EMA may still be settling towards an unchanged target; layoutPlates remains authoritative.
        layoutPlates(now, screenW, screenH)
        syncOverlayStateFlags()
        scheduleExpiryCleanup(now)
        return true
    }

    /**
     * Lays every plate out at its target with the deadband and snappy EMA smoothing (100% frozen on
     * a static screen, fast tracking on motion). 3.6.0: a plate inside its make-before-break hold
     * ([TrackedPlate.holdShrinkUntilMs]) is laid out at the union of its current and target extent.
     */
    private fun layoutPlates(now: Long, screenW: Int, screenH: Int) {
        for (tp in trackedPlates) {
            // A plate the child is dragging follows the finger, not the content.
            if (tp.plate.isDragging) continue

            val bounds = tp.targetBounds

            val desiredW = (bounds.width() + MARGIN_X * 2).coerceIn(MIN_PLATE_PX, screenW)
            val desiredH = (bounds.height() + MARGIN_Y * 2).coerceIn(MIN_PLATE_PX, screenH)
            val targetX = (bounds.left - MARGIN_X).coerceIn(0, maxOf(0, screenW - desiredW))
            val targetY = (bounds.top - MARGIN_Y).coerceIn(0, maxOf(0, screenH - desiredH))

            // A plate the child just dropped goes straight back over its content.
            if (tp.snapNext) {
                tp.snapNext = false
                tp.stableX = targetX
                tp.stableY = targetY
                tp.stableWidth = desiredW
                tp.stableHeight = desiredH
            }

            val dx = Math.abs(targetX - tp.stableX)
            val dy = Math.abs(targetY - tp.stableY)
            val dw = Math.abs(desiredW - tp.stableWidth)
            val dh = Math.abs(desiredH - tp.stableHeight)

            // Micro-drift (< 6px): completely freeze (no WindowManager layout calls, zero jitter on static screen)
            if (dx >= 6 || dy >= 6 || dw >= 6 || dh >= 6) {
                if (dx > 28 || dy > 28 || dw > 28 || dh > 28) {
                    // Fast movement / scroll jump: snap immediately to avoid exposing content
                    tp.stableX = targetX
                    tp.stableY = targetY
                    tp.stableWidth = desiredW
                    tp.stableHeight = desiredH
                } else {
                    // Smooth continuous motion: snappy EMA (0.25 old / 0.75 new)
                    tp.stableX = (tp.stableX * 0.25f + targetX * 0.75f).toInt().coerceIn(0, maxOf(0, screenW - MIN_PLATE_PX))
                    tp.stableY = (tp.stableY * 0.25f + targetY * 0.75f).toInt().coerceIn(0, maxOf(0, screenH - MIN_PLATE_PX))
                    tp.stableWidth = (tp.stableWidth * 0.25f + desiredW * 0.75f).toInt().coerceIn(MIN_PLATE_PX, screenW)
                    tp.stableHeight = (tp.stableHeight * 0.25f + desiredH * 0.75f).toInt().coerceIn(MIN_PLATE_PX, screenH)
                }
            }

            // 2.8.0 (idea 78): the compositor gets whole 8 px steps. The size rounds up and the
            // position down, so a plate can only grow; the smoothed values stay unsnapped, so the
            // deadband/EMA above is unchanged and a static screen still issues no layout call.
            var snappedW = snapSizeBounded(tp.stableWidth, screenW)
            var snappedH = snapSizeBounded(tp.stableHeight, screenH)
            var snappedX = snapPosition(tp.stableX.coerceIn(0, maxOf(0, screenW - snappedW)))
            var snappedY = snapPosition(tp.stableY.coerceIn(0, maxOf(0, screenH - snappedH)))
            if (now < tp.holdShrinkUntilMs) {
                PlateSettle.settledBounds(
                    tp.params.x, tp.params.y, tp.params.width, tp.params.height,
                    snappedX, snappedY, snappedW, snappedH, holding = true, out = settleOut
                )
                snappedX = settleOut[0]; snappedY = settleOut[1]
                snappedW = settleOut[2].coerceAtMost(screenW); snappedH = settleOut[3].coerceAtMost(screenH)
            }

            if (tp.params.x != snappedX || tp.params.y != snappedY ||
                tp.params.width != snappedW || tp.params.height != snappedH
            ) {
                tp.params.x = snappedX
                tp.params.y = snappedY
                tp.params.width = snappedW
                tp.params.height = snappedH
                try { windowManager.updateViewLayout(tp.plate, tp.params) } catch (_: Exception) {}
            }
        }
    }

    /** 3.5.7: main-thread sweep that removes plates the last analysis dropped, even on a still screen. */
    private fun expireStalePlatesOnMainThread() {
        if (trackedPlates.isEmpty()) return
        val now = System.currentTimeMillis()
        var removedViews: MutableList<MaskPlateView>? = null
        val it = trackedPlates.iterator()
        while (it.hasNext()) {
            val tp = it.next()
            if (PlateSettle.timerExpires(tp.live, now, tp.lastSeenMs, PLATE_EXPIRY_MS)) {
                (removedViews ?: ArrayList<MaskPlateView>(trackedPlates.size).also { removedViews = it }).add(tp.plate)
                it.remove()
            }
        }
        removedViews?.let { views ->
            syncOverlayStateFlags()
            for (v in views) {
                try { windowManager.removeView(v) } catch (_: Exception) {}
            }
            onPlatesRemoved?.invoke()
        }
        // Also rearms when this callback fired before a refreshed survivor's new deadline.
        scheduleExpiryCleanup(now)
    }

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    /** Down to the grid: the plate may start a few pixels earlier, never later. */
    private fun snapPosition(value: Int): Int =
        if (value >= 0) (value / GRID_PX) * GRID_PX
        else -((-value + GRID_PX - 1) / GRID_PX) * GRID_PX

    /** Up to the grid: a plate never loses a pixel of coverage. */
    private fun snapSize(value: Int): Int = ((value + GRID_PX - 1) / GRID_PX) * GRID_PX

    /** [snapSize], but never past [limit] (the screen): a plate cannot be wider than the display. */
    private fun snapSizeBounded(value: Int, limit: Int): Int {
        val snapped = snapSize(value)
        return if (snapped > limit) snapPosition(limit) else snapped
    }

    /**
     * Mirrors main-thread overlay state into volatile flags so the capture worker thread
     * can cheaply decide whether dispatching a frame update is necessary.
     */
    private fun syncOverlayStateFlags() {
        hasActivePlates = trackedPlates.isNotEmpty()
        hasFullScreenBlock = fullScreenBlockView != null
        publishPlateRegions()
    }

    /** Main thread: republishes [plateRegions] when the plates' windows differ from the last copy. */
    private fun publishPlateRegions() {
        val w = screenWidth().toFloat()
        val h = screenHeight().toFloat()
        val m = captureMapping
        val last = plateRegions
        if (trackedPlates.isEmpty() || w <= 0f || h <= 0f) {
            if (last != null) plateRegions = null
            return
        }
        var same = last != null && last.size == trackedPlates.size * 4
        if (same && last != null) {
            for (i in trackedPlates.indices) {
                val p = trackedPlates[i].params
                if (last[i * 4] != regionX(m, p.x / w) || last[i * 4 + 1] != regionY(m, p.y / h) ||
                    last[i * 4 + 2] != regionX(m, (p.x + p.width) / w) || last[i * 4 + 3] != regionY(m, (p.y + p.height) / h)
                ) {
                    same = false
                    break
                }
            }
        }
        if (same) return
        val out = FloatArray(trackedPlates.size * 4)
        for (i in trackedPlates.indices) {
            val p = trackedPlates[i].params
            out[i * 4] = regionX(m, p.x / w)
            out[i * 4 + 1] = regionY(m, p.y / h)
            out[i * 4 + 2] = regionX(m, (p.x + p.width) / w)
            out[i * 4 + 3] = regionY(m, (p.y + p.height) / h)
        }
        plateRegions = out
    }

    /** Display-normalized plate edge to the frame coordinates the capture side samples in. */
    private fun regionX(m: CaptureMapping?, displayX: Float): Float = m?.frameX(displayX) ?: displayX

    private fun regionY(m: CaptureMapping?, displayY: Float): Float = m?.frameY(displayY) ?: displayY

    private fun setupPlateListeners(tp: TrackedPlate) {
        val plate = tp.plate
        val params = tp.params

        // 2.8.0: the only two callbacks left; the bubble itself handles "Rendben" and "Ez téves".
        plate.onDragMove = { newX, newY ->
            // Kept on screen: a drag must not carry the plate away and leave the content open.
            params.x = newX.coerceIn(0, maxOf(0, screenWidth() - params.width))
            params.y = newY.coerceIn(0, maxOf(0, screenHeight() - params.height))
            tp.stableX = params.x
            tp.stableY = params.y
            try {
                windowManager.updateViewLayout(plate, params)
            } catch (_: Exception) {
            }
        }

        // On release the plate is no longer "dragging": the next frame snaps it back over the
        // content it belongs to (a dragged plate must never leave the detected area uncovered).
        plate.onDragEnd = {
            tp.snapNext = true
        }
    }

    private fun removeAllPlates() {
        cancelExpiryCleanup()
        for (tp in trackedPlates) {
            try {
                windowManager.removeView(tp.plate)
            } catch (_: Exception) {}
        }
        trackedPlates.clear()
    }

    @Synchronized
    fun dismissFullScreenBlock() {
        // A full cleanup/detach (or an earlier dismiss) keeps its stronger/earlier queue position.
        if (!fullScreenDismissAllowed(barrierKind)) return
        // Seal the already-posted payload instead of deleting/reposting it: original APPLY keeps
        // its position before expiry and this dismiss; newer offers post behind the dismiss.
        val generation = handoff.sealForFullScreenDismiss()
        postFullScreenDismissLocked(generation)
    }

    /**
     * Debug entry point (MediaProjectionService ACTION_TEST_STACK): three plates at fixed spots,
     * used to look at the plate styling without waiting for a detection.
     */
    @Synchronized
    fun showTestStackedWindows() {
        val testMasks = listOf(
            ResolvedMaskRegion(
                category = SafetyCategory.NUDITY,
                action = MaskAction.MASK_SOLID_SHIELD,
                screenBounds = Rect(120, 320, 680, 800),
                confidence = 0.95f
            ),
            ResolvedMaskRegion(
                category = SafetyCategory.VIOLENCE,
                action = MaskAction.MASK_SOLID_SHIELD,
                screenBounds = Rect(160, 680, 720, 1160),
                confidence = 0.89f
            ),
            ResolvedMaskRegion(
                category = SafetyCategory.WEAPONS,
                action = MaskAction.MASK_SOLID_SHIELD,
                screenBounds = Rect(200, 1040, 760, 1520),
                confidence = 0.82f
            )
        )
        isAttached = true
        offeredUpdate.clear()
        offeredUpdate.masks = testMasks
        postOfferedUpdateLocked()
    }

    /** How long a plate stays after its content was last seen (longer for slower scan rates). */
    fun setPersistenceMs(ms: Long) {
        debounceFilter.setPersistenceMs(ms)
    }

    /**
     * Removes every plate and forgets tracked regions at once, e.g. when the child leaves a
     * watched app: the debounce persistence would otherwise keep plates over the next app.
     */
    @Synchronized
    fun clearAll() {
        debounceFilter.clear()
        // Always post the barrier, even when the flags look clean: an older cleanup may be queued
        // and a first plate's apply may already be dequeued. Generation checks make both safe.
        dismissAllOverlays()
    }

    @Synchronized
    fun dismissAllOverlays() {
        val generation = invalidateHandoffLocked()
        postCleanupLocked(generation, detach = false)
    }

    @Synchronized
    fun detach() {
        isAttached = false
        // Clear while holding the manager monitor, before a fresh attach/update can filter a frame.
        // Deferring this to MSG_DETACH could apply pre-detach entries after reattachment, and a
        // superseding cleanup could make that deferred clear go missing altogether.
        debounceFilter.clear()
        val generation = invalidateHandoffLocked()
        postCleanupLocked(generation, detach = true)
    }
}
