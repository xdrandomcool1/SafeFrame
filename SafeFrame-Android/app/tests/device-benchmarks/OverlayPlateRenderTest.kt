package com.childsafety.engine

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.childsafety.engine.overlay.SafetyOverlayManager
import com.childsafety.engine.policy.MaskAction
import com.childsafety.engine.policy.ResolvedMaskRegion
import com.childsafety.engine.policy.SafetyCategory
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Device check (emulator CI, not a unit test): a mask handed to [SafetyOverlayManager] must end up
 * as a black window on the real screen, at the place it was asked for. Reads only the device's own
 * screenshot; no content, no network.
 *
 *   ./gradlew :app:connectedDebugAndroidTest \
 *     -Pandroid.testInstrumentationRunnerArguments.class=com.childsafety.engine.OverlayPlateRenderTest
 */
@RunWith(AndroidJUnit4::class)
class OverlayPlateRenderTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val tag = "OverlayPlateRenderTest"

    @Before
    fun grantOverlay() {
        instrumentation.uiAutomation
            .executeShellCommand("appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow")
            .close()
        SystemClock.sleep(500)
    }

    @Test
    fun maskBecomesBlackPlateOnScreen() {
        assertTrue("overlay permission not granted", Settings.canDrawOverlays(context))
        val dm = context.resources.displayMetrics
        val w = dm.widthPixels
        val h = dm.heightPixels
        val box = Rect(w / 4, h / 3, w * 3 / 4, h * 2 / 3)

        // A white backdrop first, so a dark launcher or wallpaper can never pass for the plate.
        val wm = context.getSystemService(android.content.Context.WINDOW_SERVICE) as android.view.WindowManager
        var backdrop: android.view.View? = null
        instrumentation.runOnMainSync {
            backdrop = android.view.View(context).apply { setBackgroundColor(Color.WHITE) }
            wm.addView(
                backdrop,
                android.view.WindowManager.LayoutParams(
                    android.view.WindowManager.LayoutParams.MATCH_PARENT,
                    android.view.WindowManager.LayoutParams.MATCH_PARENT,
                    android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                    android.graphics.PixelFormat.OPAQUE
                )
            )
        }
        SystemClock.sleep(800)

        val manager = SafetyOverlayManager(context)
        manager.attach()
        val before = instrumentation.uiAutomation.takeScreenshot()
        val darkBefore = before?.let { darkShare(it, box) } ?: -1f
        assertTrue("backdrop not shown: the box is already ${(darkBefore * 100).toInt()} % dark", darkBefore in 0f..0.1f)
        val startMs = SystemClock.elapsedRealtime()
        // Keep feeding the mask like the frame loop does, so the plate never expires mid-check.
        var darkShare = 0f
        var shownAfterMs = -1L
        while (SystemClock.elapsedRealtime() - startMs < 3_000) {
            manager.updateMasks(
                listOf(ResolvedMaskRegion(SafetyCategory.NUDITY, MaskAction.MASK_SOLID_SHIELD, box, 0.9f)),
                isFullScreenBlocked = false
            )
            SystemClock.sleep(120)
            val shot = instrumentation.uiAutomation.takeScreenshot() ?: continue
            darkShare = darkShare(shot, box)
            if (darkShare >= 0.7f) {
                shownAfterMs = SystemClock.elapsedRealtime() - startMs
                break
            }
        }
        Log.i(tag, "screen ${w}x$h box $box darkBefore=$darkBefore darkAfter=$darkShare shownAfterMs=$shownAfterMs")
        manager.dismissAllOverlays()
        manager.detach()
        instrumentation.runOnMainSync { backdrop?.let { runCatching { wm.removeView(it) } } }
        assertTrue("plate not visible: only ${(darkShare * 100).toInt()} % of the box is dark", darkShare >= 0.7f)
    }

    /** Share of sampled pixels inside [box] (inset by 10 %) with luma under 40. */
    private fun darkShare(shot: Bitmap, box: Rect): Float {
        val sx = shot.width.toFloat() / context.resources.displayMetrics.widthPixels
        val sy = shot.height.toFloat() / context.resources.displayMetrics.heightPixels
        val insetX = box.width() / 10
        val insetY = box.height() / 10
        var dark = 0
        var total = 0
        for (j in 0 until 12) for (i in 0 until 12) {
            val x = ((box.left + insetX + (box.width() - 2 * insetX) * i / 11) * sx).toInt().coerceIn(0, shot.width - 1)
            val y = ((box.top + insetY + (box.height() - 2 * insetY) * j / 11) * sy).toInt().coerceIn(0, shot.height - 1)
            val c = shot.getPixel(x, y)
            val luma = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
            if (luma < 40) dark++
            total++
        }
        return dark.toFloat() / total
    }
}
