package com.childsafety.engine.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import com.childsafety.engine.policy.MaskAction
import com.childsafety.engine.policy.ResolvedMaskRegion
import com.childsafety.engine.policy.SafetyCategory

/**
 * Manages 100% solid, zero-transparency privacy shield plates and blocking windows directly via WindowManager.
 * Supports multiple blocking windows simultaneously, interactive dragging, z-order elevation,
 * and unified card-stacking (stacking/cascading).
 */
class SafetyOverlayManager(private val context: Context) {

    companion object {
        private const val OVERLAY_PERMISSION_CACHE_MS = 5_000L
    }

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val debounceFilter = DebounceFilter(persistenceMs = 1000L)

    private class TrackedPlate(
        val plate: MaskPlateView,
        var params: WindowManager.LayoutParams,
        var lastCenterX: Int,
        var lastCenterY: Int,
        var targetBounds: Rect,
        var lastSeenMs: Long,
        var stableWidth: Int,
        var stableHeight: Int,
        var stableX: Int,
        var stableY: Int
    )

    private val trackedPlates = mutableListOf<TrackedPlate>()
    private var fullScreenBlockView: FullScreenBlockView? = null
    private var isAttached = false

    // Main-thread overlay state mirrored for the worker thread so updateMasks can skip
    // dispatching no-op frames (empty masks, nothing on screen) without a cross-thread read.
    @Volatile private var hasActivePlates = false
    @Volatile private var hasFullScreenBlock = false

    // canDrawOverlays() performs a WindowManager binder call; it must not run per frame.
    @Volatile private var cachedOverlayPermission = false
    @Volatile private var lastOverlayPermissionCheckMs = 0L

    /** Plates (or the full-screen block) are on screen; read from the capture thread. */
    val isShowingPlates: Boolean get() = hasActivePlates || hasFullScreenBlock

    var isStackModeEnabled: Boolean = false
    private var lastKnownMasks: List<ResolvedMaskRegion> = emptyList()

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
    }

    @Synchronized
    fun updateMasks(
        rawMasks: List<ResolvedMaskRegion>,
        isFullScreenBlocked: Boolean,
        blockTitle: String? = null,
        blockSubtitle: String? = null,
        blockInstruction: String? = null
    ) {
        if (!isAttached || !canDrawOverlaysCached()) return

        val smoothedMasks = debounceFilter.filter(rawMasks)
        lastKnownMasks = smoothedMasks

        // Nothing to show and nothing to remove: skip the main-thread dispatch entirely.
        // This avoids waking up the UI thread at 5-8 Hz on clean static screens.
        if (smoothedMasks.isEmpty() && !isFullScreenBlocked && !hasActivePlates && !hasFullScreenBlock) return

        mainHandler.post {
            applyMasksOnMainThread(smoothedMasks, isFullScreenBlocked, blockTitle, blockSubtitle, blockInstruction)
        }
    }

    private fun applyMasksOnMainThread(
        masks: List<ResolvedMaskRegion>,
        fullScreenBlock: Boolean,
        blockTitle: String? = null,
        blockSubtitle: String? = null,
        blockInstruction: String? = null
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
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    } else {
                        @Suppress("DEPRECATION")
                        WindowManager.LayoutParams.TYPE_PHONE
                    },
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
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            } else if (blockTitle != null && blockSubtitle != null) {
                fullScreenBlockView?.setMessage(blockTitle, blockSubtitle, blockInstruction ?: "")
            }
            removeAllPlates()
            syncOverlayStateFlags()
            return
        } else {
            fullScreenBlockView?.let {
                try { windowManager.removeView(it) } catch (e: Exception) {}
                fullScreenBlockView = null
            }
        }

        // 2. Spatial Tracking & Anti-Jitter Deadband Plate Management
        val screenW = context.resources.displayMetrics.widthPixels
        val screenH = context.resources.displayMetrics.heightPixels
        val now = System.currentTimeMillis()

        if (masks.isEmpty()) {
            val it = trackedPlates.iterator()
            while (it.hasNext()) {
                val tp = it.next()
                if (now - tp.lastSeenMs > 1000L) {
                    try { windowManager.removeView(tp.plate) } catch (e: Exception) {}
                    it.remove()
                }
            }
            updateStackIndices()
            syncOverlayStateFlags()
            return
        }

        // Match incoming masks to existing plates spatially using IoU and distance
        val unmatchedIncoming = masks.toMutableList()
        val matchedPlates = mutableSetOf<TrackedPlate>()

        while (unmatchedIncoming.isNotEmpty()) {
            var bestDist = Double.MAX_VALUE
            var bestMaskIdx = -1
            var bestPlate: TrackedPlate? = null

            for (mIdx in unmatchedIncoming.indices) {
                val mask = unmatchedIncoming[mIdx]
                val mCx = mask.screenBounds.centerX()
                val mCy = mask.screenBounds.centerY()

                for (tp in trackedPlates) {
                    if (tp in matchedPlates) continue
                    val dist = Math.hypot((mCx - tp.lastCenterX).toDouble(), (mCy - tp.lastCenterY).toDouble())
                    val iou = calculateIoU(mask.screenBounds, tp.targetBounds)
                    // High-precision matching: match if overlapping (IoU > 0.15) or close (< 300px)
                    if ((iou > 0.15f || dist < 300.0) && dist < bestDist) {
                        bestDist = dist
                        bestMaskIdx = mIdx
                        bestPlate = tp
                    }
                }
            }

            if (bestPlate != null && bestMaskIdx >= 0) {
                val mask = unmatchedIncoming.removeAt(bestMaskIdx)
                matchedPlates.add(bestPlate)
                bestPlate.lastSeenMs = now
                bestPlate.targetBounds = mask.screenBounds
                bestPlate.lastCenterX = mask.screenBounds.centerX()
                bestPlate.lastCenterY = mask.screenBounds.centerY()
                bestPlate.plate.setRegion(mask)
            } else {
                break
            }
        }

        val marginX = 20
        val marginY = 24

        // Add brand-new plates for new detections
        for (newMask in unmatchedIncoming) {
            val plate = MaskPlateView(context)
            val bounds = newMask.screenBounds
            val initialW = (bounds.width() + marginX * 2).coerceIn(40, screenW)
            val initialH = (bounds.height() + marginY * 2).coerceIn(40, screenH)
            val initialX = (bounds.left - marginX).coerceIn(0, maxOf(0, screenW - initialW))
            val initialY = (bounds.top - marginY).coerceIn(0, maxOf(0, screenH - initialH))

            val params = WindowManager.LayoutParams(
                initialW, initialH,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                        WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.OPAQUE
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = initialX
                y = initialY
                alpha = 1.0f
            }

            plate.windowParams = params
            plate.setRegion(newMask)

            val tp = TrackedPlate(
                plate = plate,
                params = params,
                lastCenterX = bounds.centerX(),
                lastCenterY = bounds.centerY(),
                targetBounds = bounds,
                lastSeenMs = now,
                stableWidth = initialW,
                stableHeight = initialH,
                stableX = initialX,
                stableY = initialY
            )
            trackedPlates.add(tp)
            matchedPlates.add(tp)

            setupPlateListeners(tp)

            try {
                windowManager.addView(plate, params)
            } catch (_: Exception) {
            }
        }

        // Expire plates that have not been seen for > 1000ms
        val it = trackedPlates.iterator()
        while (it.hasNext()) {
            val tp = it.next()
            if (tp !in matchedPlates && (now - tp.lastSeenMs > 1000L)) {
                try {
                    windowManager.removeView(tp.plate)
                } catch (e: Exception) {}
                it.remove()
            }
        }

        // Update layout with Deadband & EMA Smoothing (100% frozen on static screen, glide smoothly on scroll)
        val totalPlates = trackedPlates.size
        for ((idx, tp) in trackedPlates.withIndex()) {
            tp.plate.stackIndex = idx + 1
            tp.plate.stackTotal = totalPlates
            tp.plate.isStackedMode = isStackModeEnabled

            if (tp.plate.isDragging) {
                continue
            }

            val bounds = tp.targetBounds

            val desiredW = (bounds.width() + marginX * 2).coerceIn(40, screenW)
            val desiredH = (bounds.height() + marginY * 2).coerceIn(40, screenH)
            val targetX = (bounds.left - marginX).coerceIn(0, maxOf(0, screenW - desiredW))
            val targetY = (bounds.top - marginY).coerceIn(0, maxOf(0, screenH - desiredH))

            val dx = Math.abs(targetX - tp.stableX)
            val dy = Math.abs(targetY - tp.stableY)
            val dw = Math.abs(desiredW - tp.stableWidth)
            val dh = Math.abs(desiredH - tp.stableHeight)

            // Micro-drift (< 6px): completely freeze (no WindowManager layout calls, zero jitter on static screen)
            if (dx >= 6 || dy >= 6 || dw >= 6 || dh >= 6) {
                if (dx > 40 || dy > 40) {
                    // Fast movement / scroll jump: snap immediately to avoid exposing content
                    tp.stableX = targetX
                    tp.stableY = targetY
                    tp.stableWidth = desiredW
                    tp.stableHeight = desiredH
                } else {
                    // Smooth continuous motion: glide with Exponential Moving Average (EMA)
                    tp.stableX = (tp.stableX * 0.40f + targetX * 0.60f).toInt().coerceIn(0, maxOf(0, screenW - 40))
                    tp.stableY = (tp.stableY * 0.40f + targetY * 0.60f).toInt().coerceIn(0, maxOf(0, screenH - 40))
                    tp.stableWidth = (tp.stableWidth * 0.40f + desiredW * 0.60f).toInt().coerceIn(40, screenW)
                    tp.stableHeight = (tp.stableHeight * 0.40f + desiredH * 0.60f).toInt().coerceIn(40, screenH)
                }
            }

            if (tp.params.x != tp.stableX || tp.params.y != tp.stableY || tp.params.width != tp.stableWidth || tp.params.height != tp.stableHeight) {
                tp.params.x = tp.stableX
                tp.params.y = tp.stableY
                tp.params.width = tp.stableWidth
                tp.params.height = tp.stableHeight
                try { windowManager.updateViewLayout(tp.plate, tp.params) } catch (e: Exception) {}
            }
        }

        updateStackIndices()
        syncOverlayStateFlags()
    }

    /**
     * Mirrors main-thread overlay state into volatile flags so the capture worker thread
     * can cheaply decide whether dispatching a frame update is necessary.
     */
    private fun syncOverlayStateFlags() {
        hasActivePlates = trackedPlates.isNotEmpty()
        hasFullScreenBlock = fullScreenBlockView != null
    }

    private fun setupPlateListeners(tp: TrackedPlate) {
        val plate = tp.plate
        val params = tp.params

        plate.onDragMove = { newX, newY ->
            params.x = newX
            params.y = newY
            tp.stableX = newX
            tp.stableY = newY
            try {
                windowManager.updateViewLayout(plate, params)
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        plate.onBringToFront = {
            bringPlateToFront(plate)
        }

        plate.onToggleStackRequested = {
            toggleStackMode()
        }

        plate.onUnlockRequested = {
            dismissPlate(plate)
        }

        plate.onReportRequested = { region ->
            val dm = context.resources.displayMetrics
            val screen = (dm.widthPixels.toLong() * dm.heightPixels).coerceAtLeast(1)
            val b = region.screenBounds
            val area = (b.width().toLong() * b.height()).toFloat() / screen
            com.childsafety.engine.telemetry.DetectionLog.report(region.classId, region.confidence, area, region.skin)
        }
    }

    /**
     * Toggles between content-anchored positioning and centered card deck stacking.
     */
    fun toggleStackMode(masks: List<ResolvedMaskRegion>? = null) {
        isStackModeEnabled = !isStackModeEnabled
        val currentMasks = masks ?: lastKnownMasks
        if (currentMasks.isNotEmpty()) {
            applyMasksOnMainThread(currentMasks, fullScreenBlock = false)
        }
    }

    /**
     * Re-orders windows in WindowManager to bring the selected plate to top of z-order.
     */
    fun bringPlateToFront(plate: MaskPlateView) {
        val tp = trackedPlates.find { it.plate === plate } ?: return
        if (plate.parent != null) {
            try {
                windowManager.removeView(plate)
                windowManager.addView(plate, tp.params)
                if (trackedPlates.remove(tp)) {
                    trackedPlates.add(tp)
                    updateStackIndices()
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun updateStackIndices() {
        // Plates are a solid opaque background; stack indices do not affect drawing, so no
        // invalidation is needed here (it used to redraw every plate on every frame).
        val total = trackedPlates.size
        for ((i, tp) in trackedPlates.withIndex()) {
            tp.plate.stackIndex = i + 1
            tp.plate.stackTotal = total
        }
    }

    fun dismissPlate(plate: MaskPlateView) {
        mainHandler.post {
            val tp = trackedPlates.find { it.plate === plate }
            if (tp != null) {
                try {
                    windowManager.removeView(plate)
                } catch (e: Exception) {}
                trackedPlates.remove(tp)
                updateStackIndices()
                syncOverlayStateFlags()
            }
        }
    }

    private fun removeAllPlates() {
        for (tp in trackedPlates) {
            try {
                windowManager.removeView(tp.plate)
            } catch (e: Exception) {}
        }
        trackedPlates.clear()
    }

    fun dismissFullScreenBlock() {
        mainHandler.post {
            fullScreenBlockView?.let {
                try {
                    windowManager.removeView(it)
                } catch (e: Exception) {}
                fullScreenBlockView = null
            }
            syncOverlayStateFlags()
        }
    }

    /**
     * Demonstrates multiple blocking windows in stacked deck mode for testing.
     */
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
        isStackModeEnabled = true
        mainHandler.post {
            isAttached = true
            lastKnownMasks = testMasks
            applyMasksOnMainThread(testMasks, fullScreenBlock = false)
        }
    }

    /**
     * The content scrolled by [dyPx] screen pixels (positive = down) between analyses (2.6.0,
     * ScrollEstimator): every plate and every remembered region moves with it at once, instead of
     * waiting for the next analysis while the content slides out from under the plate.
     */
    fun applyScroll(dyPx: Int) {
        if (dyPx == 0 || !hasActivePlates) return
        debounceFilter.shift(dyPx)
        mainHandler.post {
            val screenH = context.resources.displayMetrics.heightPixels
            for (tp in trackedPlates) {
                if (tp.plate.isDragging) continue
                tp.targetBounds = Rect(tp.targetBounds).apply { offset(0, dyPx) }
                tp.lastCenterY += dyPx
                // Plates may slide partly off screen; the window is clamped like a new plate.
                tp.stableY = (tp.stableY + dyPx).coerceIn(-tp.stableHeight + 1, screenH - 1)
                tp.params.y = tp.stableY
                try { windowManager.updateViewLayout(tp.plate, tp.params) } catch (_: Exception) {}
            }
        }
    }

    /** How long a plate stays after its content was last seen (longer for slower scan rates). */
    fun setPersistenceMs(ms: Long) {
        debounceFilter.setPersistenceMs(ms)
    }

    /**
     * Removes every plate and forgets tracked regions at once, e.g. when the child leaves a
     * watched app: the debounce persistence would otherwise keep plates over the next app.
     */
    fun clearAll() {
        debounceFilter.clear()
        lastKnownMasks = emptyList()
        if (!hasActivePlates && !hasFullScreenBlock) return
        dismissAllOverlays()
    }

    fun dismissAllOverlays() {
        mainHandler.post {
            removeAllPlates()
            fullScreenBlockView?.let {
                try {
                    windowManager.removeView(it)
                } catch (e: Exception) {}
                fullScreenBlockView = null
            }
            syncOverlayStateFlags()
        }
    }

    @Synchronized
    fun detach() {
        mainHandler.post {
            removeAllPlates()
            fullScreenBlockView?.let {
                try {
                    windowManager.removeView(it)
                } catch (e: Exception) {}
                fullScreenBlockView = null
            }
            debounceFilter.clear()
            syncOverlayStateFlags()
        }
        isAttached = false
    }

    private fun calculateIoU(a: Rect, b: Rect): Float {
        val intersectLeft = maxOf(a.left, b.left)
        val intersectTop = maxOf(a.top, b.top)
        val intersectRight = minOf(a.right, b.right)
        val intersectBottom = minOf(a.bottom, b.bottom)
        if (intersectRight <= intersectLeft || intersectBottom <= intersectTop) return 0f
        val interArea = (intersectRight - intersectLeft).toLong() * (intersectBottom - intersectTop)
        val areaA = (a.right - a.left).toLong() * (a.bottom - a.top)
        val areaB = (b.right - b.left).toLong() * (b.bottom - b.top)
        val unionArea = areaA + areaB - interArea
        return if (unionArea > 0) interArea.toFloat() / unionArea.toFloat() else 0f
    }
}
