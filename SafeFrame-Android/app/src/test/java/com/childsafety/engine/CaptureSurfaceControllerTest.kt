package com.childsafety.engine

import com.childsafety.engine.capture.CaptureSurfaceController
import com.childsafety.engine.capture.CaptureSurfaceController.Transition
import com.childsafety.engine.capture.CaptureSurfaceOps
import com.childsafety.engine.family.ScanFrequency
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-JVM tests for [CaptureSurfaceController]: setFrameRate, setSurface(null), resize, crash-proofing. */
class CaptureSurfaceControllerTest {

    private class FakeOps : CaptureSurfaceOps {
        var attachCalls = 0
        var detachCalls = 0
        val appliedFps = mutableListOf<Float>()
        val resizes = mutableListOf<ResizeCall>()

        var attachResult = true
        var detachResult = true
        var frameRateResult = true
        var resizeResult = true

        var attachError: Throwable? = null
        var detachError: Throwable? = null
        var frameRateError: Throwable? = null
        var resizeError: Throwable? = null

        data class ResizeCall(
            val contentW: Int,
            val contentH: Int,
            val capW: Int,
            val capH: Int,
            val attachAfter: Boolean
        )

        override fun attachSurface(): Boolean {
            attachCalls++
            attachError?.let { throw it }
            return attachResult
        }

        override fun detachSurface(): Boolean {
            detachCalls++
            detachError?.let { throw it }
            return detachResult
        }

        override fun applyFrameRate(fps: Float): Boolean {
            frameRateError?.let { throw it }
            if (frameRateResult) appliedFps.add(fps)
            return frameRateResult
        }

        override fun resizeSurface(
            contentWidth: Int,
            contentHeight: Int,
            captureWidth: Int,
            captureHeight: Int,
            attachAfter: Boolean
        ): Boolean {
            resizeError?.let { throw it }
            resizes.add(ResizeCall(contentWidth, contentHeight, captureWidth, captureHeight, attachAfter))
            return resizeResult
        }
    }

    private fun simpleSize(w: Int, h: Int): IntArray = intArrayOf(w / 3, h / 3)

    private fun newController(
        ops: FakeOps,
        freq: ScanFrequency = ScanFrequency.REALTIME,
        screenOff: Boolean = false
    ) = CaptureSurfaceController(
        ops = ops,
        initialContentWidth = 1080,
        initialContentHeight = 2400,
        initialCaptureWidth = 360,
        initialCaptureHeight = 800,
        initialFrequency = freq,
        initialScreenOff = screenOff,
        sizeFor = ::simpleSize
    )

    @Test
    fun targetFrameRatesMatchScanFrequencies() {
        assertEquals(12f, CaptureSurfaceController.targetSurfaceFrameRate(ScanFrequency.REALTIME), 0f)
        assertEquals(4f, CaptureSurfaceController.targetSurfaceFrameRate(ScanFrequency.BALANCED), 0f)
        assertEquals(2f, CaptureSurfaceController.targetSurfaceFrameRate(ScanFrequency.SAVER), 0f)
        assertEquals(1f, CaptureSurfaceController.targetSurfaceFrameRate(ScanFrequency.LOW), 0f)
    }

    @Test
    fun initializeAppliesInitialFrameRateOnceAndDeduplicatesUpdates() {
        val ops = FakeOps()
        val ctrl = newController(ops, freq = ScanFrequency.REALTIME)
        assertEquals(Transition.NONE, ctrl.initialize(initiallyAttached = true))
        assertEquals(listOf(12f), ops.appliedFps)

        // Setting the same frequency again is a no-op.
        ctrl.setFrequency(ScanFrequency.REALTIME)
        assertEquals(listOf(12f), ops.appliedFps)

        // Switching to BALANCED and SAVER applies each new rate once.
        ctrl.setFrequency(ScanFrequency.BALANCED)
        ctrl.setFrequency(ScanFrequency.SAVER)
        assertEquals(listOf(12f, 4f, 2f), ops.appliedFps)
    }

    @Test
    fun screenOffAndPauseDetachAndRestoreCleanlyWithFrameRateReapplied() {
        val ops = FakeOps()
        val ctrl = newController(ops)
        ctrl.initialize(initiallyAttached = true)
        assertTrue(ctrl.attached)

        // Screen off detaches surface.
        assertEquals(Transition.DETACHED, ctrl.setScreenOff(true))
        assertFalse(ctrl.attached)
        assertEquals(1, ops.detachCalls)

        // Frequency change while detached waits until re-attach.
        ctrl.setFrequency(ScanFrequency.BALANCED)
        assertEquals(listOf(12f), ops.appliedFps)

        // Pausing while already detached does not call detach again.
        assertEquals(Transition.NONE, ctrl.setPaused(true))
        assertEquals(1, ops.detachCalls)

        // Turning screen back on while still paused stays detached.
        assertEquals(Transition.NONE, ctrl.setScreenOff(false))
        assertFalse(ctrl.attached)
        assertEquals(0, ops.attachCalls)

        // Unpausing restores surface and applies the updated frame rate.
        assertEquals(Transition.ATTACHED, ctrl.setPaused(false))
        assertTrue(ctrl.attached)
        assertEquals(1, ops.attachCalls)
        assertEquals(listOf(12f, 4f), ops.appliedFps)
    }

    @Test
    fun gatedOutDetachesOnlyWhenUsageAccessAllowsFailClosed() {
        val ops = FakeOps()
        val ctrl = newController(ops)
        ctrl.initialize(initiallyAttached = true)

        // Without usage access (canDetach = false), gatedOut must NOT detach (fail closed).
        assertEquals(Transition.NONE, ctrl.setGatedOut(isGatedOut = true, canDetach = false))
        assertTrue(ctrl.attached)
        assertEquals(0, ops.detachCalls)

        // With usage access (canDetach = true), gatedOut detaches cleanly.
        assertEquals(Transition.DETACHED, ctrl.setGatedOut(isGatedOut = true, canDetach = true))
        assertFalse(ctrl.attached)
        assertEquals(1, ops.detachCalls)

        // Returning to a watched app restores surface immediately.
        assertEquals(Transition.ATTACHED, ctrl.setGatedOut(isGatedOut = false, canDetach = true))
        assertTrue(ctrl.attached)
        assertEquals(1, ops.attachCalls)
    }

    @Test
    fun contentVisibilityAndDeviceIdleDetachAndWakeClearsStaleFlags() {
        val ops = FakeOps()
        val ctrl = newController(ops)
        ctrl.initialize(initiallyAttached = true)

        assertEquals(Transition.DETACHED, ctrl.setContentVisible(false))
        assertFalse(ctrl.attached)
        assertEquals(Transition.ATTACHED, ctrl.setContentVisible(true))
        assertTrue(ctrl.attached)

        // Device idle + hidden while screen goes off; waking screen clears stale idle/hidden flags fail-closed.
        ctrl.setDeviceIdle(true)
        ctrl.setContentVisible(false)
        ctrl.setScreenOff(true)
        assertFalse(ctrl.attached)

        assertEquals(Transition.ATTACHED, ctrl.setScreenOff(false))
        assertTrue(ctrl.attached)
        assertFalse(ctrl.deviceIdle)
        assertFalse(ctrl.contentHidden)
    }

    @Test
    fun reattachWatchdogNudgesOnceWhenNoFramesArriveAndSkipsAfterFrame() {
        val ops = FakeOps()
        val ctrl = newController(ops)
        ctrl.initialize(initiallyAttached = true)

        ctrl.setScreenOff(true)
        ctrl.setScreenOff(false)
        assertEquals(1, ops.attachCalls)

        // 0 frames arrived -> watchdog nudges once and re-applies frame rate.
        assertTrue(ctrl.onReattachWatchdog())
        assertEquals(2, ops.attachCalls)
        assertEquals(listOf(12f, 12f, 12f), ops.appliedFps)

        // Second watchdog call is a no-op (never loops).
        assertFalse(ctrl.onReattachWatchdog())
        assertEquals(2, ops.attachCalls)

        // If a frame arrives before the watchdog fires, watchdog is disarmed.
        ctrl.setScreenOff(true)
        ctrl.setScreenOff(false)
        ctrl.onFrameReceived()
        assertFalse(ctrl.onReattachWatchdog())
        assertEquals(3, ops.attachCalls)
    }

    @Test
    fun capturedContentResizeUpdatesDimensionsReappliesFrameRateAndRespectsDetachedState() {
        val ops = FakeOps()
        val ctrl = newController(ops)
        ctrl.initialize(initiallyAttached = true)

        // Invalid dimensions are ignored.
        assertFalse(ctrl.onCapturedContentResize(0, 1080))
        assertFalse(ctrl.onCapturedContentResize(2400, -1))
        assertTrue(ops.resizes.isEmpty())

        // Duplicate dimensions are ignored.
        assertFalse(ctrl.onCapturedContentResize(1080, 2400))
        assertTrue(ops.resizes.isEmpty())

        // Rotation to landscape resizes and re-applies frame rate on the new surface.
        assertTrue(ctrl.onCapturedContentResize(2400, 1080))
        assertEquals(2400, ctrl.contentWidth)
        assertEquals(1080, ctrl.contentHeight)
        assertEquals(800, ctrl.captureWidth)
        assertEquals(360, ctrl.captureHeight)
        assertEquals(1, ops.resizes.size)
        assertTrue(ops.resizes[0].attachAfter)
        assertEquals(listOf(12f, 12f), ops.appliedFps)

        // Resize while detached keeps surface detached (attachAfter = false).
        ctrl.setScreenOff(true)
        assertTrue(ctrl.onCapturedContentResize(1080, 2400))
        assertFalse(ctrl.attached)
        assertEquals(2, ops.resizes.size)
        assertFalse(ops.resizes[1].attachAfter)
    }

    @Test
    fun throwablesFromPlatformOpsNeverEscapeAndFailClosedOnDetachError() {
        val ops = FakeOps()
        val ctrl = newController(ops)
        ctrl.initialize(initiallyAttached = true)

        // OutOfMemoryError / Error during setSurface(null) must not throw and must disable detach (fail closed).
        ops.detachError = OutOfMemoryError("simulated binder OOM")
        assertEquals(Transition.NONE, ctrl.setScreenOff(true))
        assertTrue(ctrl.attached)
        assertFalse(ctrl.detachSupported)

        // Subsequent detach attempts do not even call detachSurface again.
        val detachCountAfterFailure = ops.detachCalls
        assertEquals(Transition.NONE, ctrl.setPaused(true))
        assertEquals(detachCountAfterFailure, ops.detachCalls)
        assertTrue(ctrl.attached)

        // Errors in setFrameRate and resizeSurface are swallowed cleanly without corrupting state.
        ops.frameRateError = IllegalStateException("surface abandoned")
        ctrl.setFrequency(ScanFrequency.LOW)
        ops.resizeError = AssertionError("oem resize failure")
        assertFalse(ctrl.onCapturedContentResize(2400, 1080))
        assertEquals(1080, ctrl.contentWidth)
        assertEquals(2400, ctrl.contentHeight)
    }
}
