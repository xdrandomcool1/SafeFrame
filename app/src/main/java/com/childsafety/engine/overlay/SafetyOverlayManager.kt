package com.childsafety.engine.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import com.childsafety.engine.policy.ResolvedMaskRegion

/**
 * Manages 100% solid, zero-transparency privacy shield plates directly via WindowManager.
 * Each plate is placed exactly over the sensitive content with full 100% opacity (no FLAG_NOT_TOUCHABLE clamp).
 */
class SafetyOverlayManager(private val context: Context) {

    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val debounceFilter = DebounceFilter(persistenceMs = 300L)

    private val plateViews = mutableListOf<MaskPlateView>()
    private var fullScreenBlockView: FullScreenBlockView? = null
    private var isAttached = false

    fun canDrawOverlays(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(context)
        } else {
            true
        }
    }

    private var wasClean = true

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
        // 1. Handle Full Screen Block (100% Solid Opaque)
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
                } catch (e: Exception) {}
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

        // 2. Handle Regional Plates (100% Solid Opaque Windows)
        while (plateViews.size < masks.size) {
            val plate = MaskPlateView(context)
            plateViews.add(plate)
        }

        for (i in masks.indices) {
            val mask = masks[i]
            val plate = plateViews[i]
            plate.setRegion(mask)

            val bounds = mask.screenBounds
            val w = maxOf(60, bounds.width())
            val h = maxOf(60, bounds.height())

            val params = WindowManager.LayoutParams(
                w,
                h,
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
                x = bounds.left
                y = bounds.top
                alpha = 1.0f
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
