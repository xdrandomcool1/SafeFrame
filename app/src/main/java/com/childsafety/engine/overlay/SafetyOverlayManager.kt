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
    private val debounceFilter = DebounceFilter(persistenceMs = 300L)

    private val plateViews = mutableListOf<MaskPlateView>()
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

        // 2. Handle Multi-Window Regional Plates with Stacking Support
        val screenW = context.resources.displayMetrics.widthPixels
        val screenH = context.resources.displayMetrics.heightPixels

        while (plateViews.size < masks.size) {
            val plate = MaskPlateView(context)
            plateViews.add(plate)
        }

        for (i in masks.indices) {
            val mask = masks[i]
            val plate = plateViews[i]
            plate.setRegion(mask)
            plate.stackIndex = i + 1
            plate.stackTotal = masks.size
            plate.isStackedMode = isStackModeEnabled

            val bounds = mask.screenBounds

            // Calculate card dimensions
            val cardW = if (isStackModeEnabled) {
                minOf(screenW - 60, 560)
            } else {
                minOf(screenW - 20, maxOf(340, bounds.width()))
            }
            val cardH = if (isStackModeEnabled) {
                320
            } else {
                minOf(screenH - 80, maxOf(240, bounds.height()))
            }

            // Calculate card position (Stacked deck in center vs. centered over content)
            val posX: Int
            val posY: Int

            if (isStackModeEnabled && masks.size > 1) {
                val baseX = (screenW - cardW) / 2
                val baseY = (screenH - cardH) / 2 - 60
                val offset = (i - masks.size / 2) * 32
                posX = (baseX + offset).coerceIn(20, screenW - cardW - 20)
                posY = (baseY + offset).coerceIn(60, screenH - cardH - 60)
            } else {
                val targetX = bounds.centerX() - cardW / 2
                val targetY = bounds.centerY() - cardH / 2
                posX = targetX.coerceIn(10, maxOf(10, screenW - cardW - 10))
                posY = targetY.coerceIn(40, maxOf(40, screenH - cardH - 40))
            }

            val params = plate.windowParams ?: WindowManager.LayoutParams(
                cardW,
                cardH,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else {
                    @Suppress("DEPRECATION")
                    WindowManager.LayoutParams.TYPE_PHONE
                },
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                        WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                alpha = 1.0f
            }

            params.width = cardW
            params.height = cardH
            if (!plate.isDragging) {
                params.x = posX
                params.y = posY
            }
            plate.windowParams = params

            // Interactive Drag and Drop to reposition or stack windows manually
            plate.onDragMove = { newX, newY ->
                params.x = newX
                params.y = newY
                try {
                    windowManager.updateViewLayout(plate, params)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }

            // Bring tapped window to the front
            plate.onBringToFront = {
                bringPlateToFront(plate)
            }

            // Toggle unified stack mode
            plate.onToggleStackRequested = {
                toggleStackMode(masks)
            }

            // Dismiss single plate
            plate.onUnlockRequested = {
                dismissPlate(plate)
            }

            if (plate.parent == null) {
                try {
                    windowManager.addView(plate, params)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            } else {
                try {
                    windowManager.updateViewLayout(plate, params)
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }

        // Remove unused plates
        while (plateViews.size > masks.size) {
            val excess = plateViews.removeAt(plateViews.size - 1)
            try {
                windowManager.removeView(excess)
            } catch (e: Exception) {}
        }

        updateStackIndices()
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
        if (plate.parent != null && plate.windowParams != null) {
            try {
                windowManager.removeView(plate)
                windowManager.addView(plate, plate.windowParams)
                if (plateViews.remove(plate)) {
                    plateViews.add(plate)
                    updateStackIndices()
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun updateStackIndices() {
        for (i in plateViews.indices) {
            plateViews[i].stackIndex = i + 1
            plateViews[i].stackTotal = plateViews.size
            plateViews[i].postInvalidate()
        }
    }

    fun dismissPlate(plate: MaskPlateView) {
        mainHandler.post {
            try {
                windowManager.removeView(plate)
            } catch (e: Exception) {}
            plateViews.remove(plate)
            updateStackIndices()
        }
    }

    private fun removeAllPlates() {
        for (plate in plateViews) {
            try {
                windowManager.removeView(plate)
            } catch (e: Exception) {}
        }
        plateViews.clear()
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
