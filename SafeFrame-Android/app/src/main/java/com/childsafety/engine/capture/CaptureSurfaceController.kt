package com.childsafety.engine.capture

import com.childsafety.engine.family.ScanFrequency

/**
 * Platform operations executed by [CaptureSurfaceController] on the capture handler thread.
 * Pure JVM interface so the surface lifecycle state machine is unit-tested without Android.
 */
internal interface CaptureSurfaceOps {
    /** Attaches the current ImageReader surface to the VirtualDisplay (`setSurface(surface)`). */
    fun attachSurface(): Boolean

    /** Detaches the VirtualDisplay surface (`setSurface(null)`) and drains any queued image. */
    fun detachSurface(): Boolean

    /** Applies the target compositor frame-rate hint (`Surface.setFrameRate`) to the active surface. */
    fun applyFrameRate(fps: Float): Boolean

    /**
     * Resizes the capture pipeline for new captured content dimensions: creates a resized
     * ImageReader (when capture dimensions changed), updates the processor, resizes the
     * VirtualDisplay, attaches the new surface if [attachAfter] is true, and closes the old reader.
     */
    fun resizeSurface(
        contentWidth: Int,
        contentHeight: Int,
        captureWidth: Int,
        captureHeight: Int,
        attachAfter: Boolean
    ): Boolean
}

/**
 * Pure-JVM state machine controlling VirtualDisplay surface attachment (`setSurface(null)` /
 * restore), `Surface.setFrameRate` hints, and `onCapturedContentResize` transitions.
 *
 * Called exclusively on the capture handler thread. Every platform callback in [ops] is guarded
 * against `Throwable` so an OEM quirk or OOM on the capture path can never crash the process or
 * leave the capture stuck blind.
 */
internal class CaptureSurfaceController(
    private val ops: CaptureSurfaceOps,
    initialContentWidth: Int,
    initialContentHeight: Int,
    initialCaptureWidth: Int,
    initialCaptureHeight: Int,
    initialFrequency: ScanFrequency = ScanFrequency.REALTIME,
    initialScreenOff: Boolean = false,
    private val sizeFor: (Int, Int) -> IntArray
) {

    enum class Transition {
        NONE,
        ATTACHED,
        DETACHED,
        ATTACH_FAILED
    }

    var contentWidth: Int = initialContentWidth
        private set
    var contentHeight: Int = initialContentHeight
        private set
    var captureWidth: Int = initialCaptureWidth
        private set
    var captureHeight: Int = initialCaptureHeight
        private set

    var frequency: ScanFrequency = initialFrequency
        private set

    var attached: Boolean = !initialScreenOff
        private set

    var screenOff: Boolean = initialScreenOff
        private set
    var deviceIdle: Boolean = false
        private set
    var paused: Boolean = false
        private set
    var contentHidden: Boolean = false
        private set
    var gatedOut: Boolean = false
        private set

    /**
     * Flips false permanently if the platform rejects `setSurface(null)` (throws or returns false),
     * keeping the surface attached (fail closed) instead of risking a half-detached display.
     */
    var detachSupported: Boolean = true
        private set

    var framesSinceAttach: Long = 0L
        private set

    private var lastAppliedFps: Float = -1f
    private var needsWatchdogNudge: Boolean = false

    /**
     * True when the surface should be attached to the VirtualDisplay. Fail-closed if detaching
     * is not supported on this device.
     */
    fun shouldBeAttached(): Boolean {
        if (!detachSupported) return true
        return !screenOff && !deviceIdle && !paused && !contentHidden && !gatedOut
    }

    /**
     * Synchronizes initial surface state right after `createVirtualDisplay`. Applies the initial
     * `Surface.setFrameRate` hint when attached, or detaches if started while the screen is off.
     */
    fun initialize(initiallyAttached: Boolean): Transition {
        attached = initiallyAttached
        lastAppliedFps = -1f
        if (attached && shouldBeAttached()) {
            applyFrameRateIfNeeded()
            return Transition.NONE
        }
        return reconcile()
    }

    /** Screen off / on (`ACTION_SCREEN_OFF`, `ACTION_SCREEN_ON`, `ACTION_USER_PRESENT`). */
    fun setScreenOff(off: Boolean): Transition {
        screenOff = off
        if (!off) {
            // Fail closed on wake: clear stale idle/hidden flags in case an OEM dropped the
            // matching visibility or idle-exit callback while the device was asleep.
            deviceIdle = false
            contentHidden = false
        }
        return reconcile()
    }

    /** Device Doze / idle mode (`ACTION_DEVICE_IDLE_MODE_CHANGED`). */
    fun setDeviceIdle(idle: Boolean): Transition {
        deviceIdle = idle
        return reconcile()
    }

    /** Explicit protection pause state. */
    fun setPaused(isPaused: Boolean): Transition {
        paused = isPaused
        return reconcile()
    }

    /** Android 14+ `MediaProjection.Callback.onCapturedContentVisibilityChanged`. */
    fun setContentVisible(visible: Boolean): Transition {
        contentHidden = !visible
        return reconcile()
    }

    /**
     * Unwatched app or SafeFrame's own screen. Detaching is only permitted when [canDetach] is
     * true (UsageStatsManager is actually available and identified the foreground app, or
     * protection is disabled); otherwise stays fail-closed attached.
     */
    fun setGatedOut(isGatedOut: Boolean, canDetach: Boolean): Transition {
        gatedOut = isGatedOut && canDetach
        return reconcile()
    }

    /** Updates the parent's `ScanFrequency` and adjusts `Surface.setFrameRate` when attached. */
    fun setFrequency(newFrequency: ScanFrequency) {
        frequency = newFrequency
        if (attached) {
            applyFrameRateIfNeeded()
        }
    }

    /** Records that a real frame arrived on the current attachment, disarming the watchdog. */
    fun onFrameReceived() {
        framesSinceAttach++
        needsWatchdogNudge = false
    }

    /**
     * One-shot watchdog after re-attaching (`null -> surface`): if zero frames arrived, nudges
     * `setSurface(reader.surface)` and `setFrameRate` once without recreating the VirtualDisplay.
     * Returns true when a nudge was attempted.
     */
    fun onReattachWatchdog(): Boolean {
        if (!attached || !needsWatchdogNudge || framesSinceAttach > 0L) return false
        needsWatchdogNudge = false
        safeOp { ops.attachSurface() }
        lastAppliedFps = -1f
        applyFrameRateIfNeeded()
        return true
    }

    /**
     * Handles Android 14+ `MediaProjection.Callback.onCapturedContentResize(width, height)`.
     * Ignores invalid or unchanged dimensions. Returns true when a resize was applied.
     */
    fun onCapturedContentResize(newContentWidth: Int, newContentHeight: Int): Boolean {
        if (newContentWidth <= 0 || newContentHeight <= 0) return false
        val next = try {
            sizeFor(newContentWidth, newContentHeight)
        } catch (_: Throwable) {
            return false
        }
        if (next.size < 2 || next[0] <= 0 || next[1] <= 0) return false
        val nextCapW = next[0]
        val nextCapH = next[1]
        if (newContentWidth == contentWidth &&
            newContentHeight == contentHeight &&
            nextCapW == captureWidth &&
            nextCapH == captureHeight
        ) {
            return false
        }

        val attachAfter = shouldBeAttached()
        val resized = safeOp {
            ops.resizeSurface(newContentWidth, newContentHeight, nextCapW, nextCapH, attachAfter)
        }
        if (!resized) return false

        contentWidth = newContentWidth
        contentHeight = newContentHeight
        captureWidth = nextCapW
        captureHeight = nextCapH
        // New ImageReader means a new Surface: always re-apply setFrameRate when attached.
        lastAppliedFps = -1f
        if (attachAfter) {
            attached = true
            framesSinceAttach = 0L
            needsWatchdogNudge = true
            applyFrameRateIfNeeded()
        } else {
            attached = false
            needsWatchdogNudge = false
        }
        return true
    }

    private fun reconcile(): Transition {
        val wantAttached = shouldBeAttached()
        if (wantAttached && !attached) {
            val ok = safeOp { ops.attachSurface() }
            if (!ok) return Transition.ATTACH_FAILED
            attached = true
            framesSinceAttach = 0L
            needsWatchdogNudge = true
            // Some OEMs reset surface frame-rate metadata across detach/re-attach.
            lastAppliedFps = -1f
            applyFrameRateIfNeeded()
            return Transition.ATTACHED
        }
        if (!wantAttached && attached) {
            val ok = safeOp { ops.detachSurface() }
            if (!ok) {
                // Fail closed: keep the surface attached rather than risking an orphaned display.
                detachSupported = false
                return Transition.NONE
            }
            attached = false
            needsWatchdogNudge = false
            return Transition.DETACHED
        }
        if (wantAttached && attached) {
            applyFrameRateIfNeeded()
        }
        return Transition.NONE
    }

    private fun applyFrameRateIfNeeded() {
        val desired = targetSurfaceFrameRate(frequency)
        if (desired == lastAppliedFps) return
        if (safeOp { ops.applyFrameRate(desired) }) {
            lastAppliedFps = desired
        }
    }

    private inline fun safeOp(block: () -> Boolean): Boolean = try {
        block()
    } catch (_: Throwable) {
        false
    }

    companion object {
        /**
         * Target `Surface.setFrameRate` hint for a parent-chosen [ScanFrequency].
         *
         * Keyed to the frequency ceiling rather than dynamic 2 FPS still mode so transitioning
         * from a still screen to motion never waits for a throttled compositor tick, while still
         * cutting 90-120 Hz VirtualDisplay composition down to at most 12 Hz.
         */
        fun targetSurfaceFrameRate(frequency: ScanFrequency): Float = when (frequency) {
            ScanFrequency.REALTIME -> 12f
            ScanFrequency.BALANCED -> 4f
            ScanFrequency.SAVER -> 2f
            ScanFrequency.LOW -> 1f
        }
    }
}
