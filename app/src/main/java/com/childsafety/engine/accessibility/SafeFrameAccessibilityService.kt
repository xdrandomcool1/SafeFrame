package com.childsafety.engine.accessibility

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import androidx.annotation.RequiresApi
import com.childsafety.engine.logging.AppLogger
import com.childsafety.engine.parent.AlertReporter
import com.childsafety.engine.parent.DeviceStatus
import com.childsafety.engine.parent.HeartbeatWorker
import com.childsafety.engine.parent.TextGuard
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.Executors
import kotlin.coroutines.resume

/**
 * Second line of defence next to the SafeFrame keyboard:
 *  - takes alert screenshots on demand (Android 11+, no MediaProjection consent needed),
 *  - knows the foreground app (for alert context),
 *  - if the child switched to another keyboard, still scans typed text (TYPE_VIEW_TEXT_CHANGED).
 * Password fields are never read (event.isPassword).
 */
class SafeFrameAccessibilityService : AccessibilityService() {

    private val screenshotExecutor = Executors.newSingleThreadExecutor()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        HeartbeatWorker.sendNow(applicationContext)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val pkg = event.packageName?.toString() ?: return
                if (pkg != packageName && pkg != "com.android.systemui") foregroundPackage = pkg
            }
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> onTextChanged(event)
        }
    }

    private fun onTextChanged(event: AccessibilityEvent) {
        if (event.isPassword) return
        // Our own keyboard already analyzes everything it types; avoid double reports.
        if (DeviceStatus.isKeyboardSelected(this)) return
        val text = event.text?.joinToString(" ")?.takeIf { it.isNotBlank() } ?: return
        // Analyze only when a word was just completed (last char is a separator).
        val last = text.last()
        if (last.isLetterOrDigit()) return
        val completed = text.trimEnd { !it.isLetterOrDigit() }
        if (completed.isEmpty()) return
        try {
            val pkg = event.packageName?.toString() ?: foregroundPackage
            for (m in TextGuard.get(this).analyzeTail(completed)) {
                AlertReporter.reportText(this, m, completed, pkg)
            }
        } catch (e: Exception) {
            AppLogger.e(TAG, "Text analysis failed: ${e.message}", e)
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    suspend fun captureScreen(): Bitmap? = suspendCancellableCoroutine { cont ->
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, screenshotExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    val hw = result.hardwareBuffer
                    val bmp = try {
                        Bitmap.wrapHardwareBuffer(hw, result.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                    } catch (e: Exception) {
                        null
                    } finally {
                        hw.close()
                    }
                    if (cont.isActive) cont.resume(bmp)
                }

                override fun onFailure(errorCode: Int) {
                    // ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT etc: fall back to MediaProjection.
                    if (cont.isActive) cont.resume(null)
                }
            })
        } catch (e: Exception) {
            if (cont.isActive) cont.resume(null)
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance === this) instance = null
        screenshotExecutor.shutdown()
        HeartbeatWorker.sendNow(applicationContext)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "SafeFrameA11y"

        @Volatile
        var instance: SafeFrameAccessibilityService? = null
            private set

        /** Package of the app in the foreground, as last seen by the service (null if not running). */
        @Volatile
        var foregroundPackage: String? = null
            private set
    }
}
