package com.childsafety.engine.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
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

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val debounceFilter = DebounceFilter(persistenceMs = 1200L)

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

    var isStackModeEnabled: Boolean = false
    private var lastKnownMasks: List<ResolvedMaskRegion> = emptyList()

    fun canDrawOverlays(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(context)
        } else {
            true
        }
    }

    @Synchronized
    fun attach() {
        isAttached = true
    }

    @Synchronized
    fun updateMasks(
        rawMasks: List<ResolvedMaskRegion>,
        isFullScreenBlocked: Boolean,
        blockTitle: String? = null,
        blockSubtitle: String? = null,
        blockInstruction: String? = null
    ) {
        if (!isAttached || !canDrawOverlays()) return

        val smoothedMasks = debounceFilter.filter(rawMasks)
        lastKnownMasks = smoothedMasks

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
                if (now - tp.lastSeenMs > 1200L) {
                    try { windowManager.removeView(tp.plate) } catch (e: Exception) {}
                    it.remove()
                }
            }
            updateStackIndices()
            return
        }

        // Match incoming masks to existing plates spatially by Euclidean distance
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
                    if (dist < 260.0 && dist < bestDist) {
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

        // Add brand-new plates for new detections
        for (newMask in unmatchedIncoming) {
            val plate = MaskPlateView(context)
            val bounds = newMask.screenBounds
            val initialW = minOf(screenW - 20, maxOf(340, bounds.width() + 40))
            val initialH = minOf(screenH - 80, maxOf(240, bounds.height() + 40))
            val initialX = (bounds.centerX() - initialW / 2).coerceIn(10, maxOf(10, screenW - initialW - 10))
            val initialY = (bounds.centerY() - initialH / 2).coerceIn(40, maxOf(40, screenH - initialH - 40))

            val params = WindowManager.LayoutParams(
                initialW, initialH,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                        WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT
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
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        // Expire plates that have not been seen for > 1500ms
        val it = trackedPlates.iterator()
        while (it.hasNext()) {
            val tp = it.next()
            if (tp !in matchedPlates && (now - tp.lastSeenMs > 1500L)) {
                try { windowManager.removeView(tp.plate) } catch (e: Exception) {}
                it.remove()
            }
        }

        // Update layout with Deadband (Freeze on static screen, follow on scroll)
        val totalPlates = trackedPlates.size
        for ((idx, tp) in trackedPlates.withIndex()) {
            tp.plate.stackIndex = idx + 1
            tp.plate.stackTotal = totalPlates
            tp.plate.isStackedMode = isStackModeEnabled

            if (tp.plate.isDragging) {
                // User is physically dragging this plate: do not modify position!
                continue
            }

            val bounds = tp.targetBounds

            if (isStackModeEnabled && totalPlates > 1) {
                val cardW = minOf(screenW - 60, 560)
                val cardH = 320
                val baseX = (screenW - cardW) / 2
                val baseY = (screenH - cardH) / 2 - 60
                val offset = (idx - totalPlates / 2) * 32
                val posX = (baseX + offset).coerceIn(20, screenW - cardW - 20)
                val posY = (baseY + offset).coerceIn(60, screenH - cardH - 60)

                var needUpdate = false
                if (tp.params.x != posX || tp.params.y != posY || tp.params.width != cardW || tp.params.height != cardH) {
                    tp.params.x = posX
                    tp.params.y = posY
                    tp.params.width = cardW
                    tp.params.height = cardH
                    needUpdate = true
                }
                if (needUpdate) {
                    try { windowManager.updateViewLayout(tp.plate, tp.params) } catch (e: Exception) {}
                }
            } else {
                // Sizing adapts to thumbnail
                val desiredW = minOf(screenW - 20, maxOf(340, bounds.width() + 40))
                val desiredH = minOf(screenH - 80, maxOf(240, bounds.height() + 40))

                // Size deadband: 24px threshold kills resizing jitter
                if (Math.abs(desiredW - tp.stableWidth) > 24) {
                    tp.stableWidth = desiredW
                }
                if (Math.abs(desiredH - tp.stableHeight) > 24) {
                    tp.stableHeight = desiredH
                }

                val targetX = (bounds.centerX() - tp.stableWidth / 2).coerceIn(10, maxOf(10, screenW - tp.stableWidth - 10))
                val targetY = (bounds.centerY() - tp.stableHeight / 2).coerceIn(40, maxOf(40, screenH - tp.stableHeight - 40))

                // Position deadband: 16px threshold completely eliminates jitter on static view!
                if (Math.abs(targetX - tp.stableX) > 16) {
                    tp.stableX = targetX
                }
                if (Math.abs(targetY - tp.stableY) > 16) {
                    tp.stableY = targetY
                }

                var needUpdate = false
                if (tp.params.x != tp.stableX || tp.params.y != tp.stableY || tp.params.width != tp.stableWidth || tp.params.height != tp.stableHeight) {
                    tp.params.x = tp.stableX
                    tp.params.y = tp.stableY
                    tp.params.width = tp.stableWidth
                    tp.params.height = tp.stableHeight
                    needUpdate = true
                }
                if (needUpdate) {
                    try { windowManager.updateViewLayout(tp.plate, tp.params) } catch (e: Exception) {}
                }
            }
        }

        updateStackIndices()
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
        val total = trackedPlates.size
        for ((i, tp) in trackedPlates.withIndex()) {
            tp.plate.stackIndex = i + 1
            tp.plate.stackTotal = total
            tp.plate.postInvalidate()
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

    fun dismissAllOverlays() {
        mainHandler.post {
            removeAllPlates()
            fullScreenBlockView?.let {
                try {
                    windowManager.removeView(it)
                } catch (e: Exception) {}
                fullScreenBlockView = null
            }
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
        }
        isAttached = false
    }
}
