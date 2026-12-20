package com.childsafety.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.childsafety.engine.ai.PlateMemory
import com.childsafety.engine.ai.SafetyCascadeEngine
import com.childsafety.engine.config.SteadyPlateTuning
import com.childsafety.engine.overlay.MaskPlateView
import com.childsafety.engine.overlay.SafetyOverlayManager
import com.childsafety.engine.policy.MaskAction
import com.childsafety.engine.policy.ResolvedMaskRegion
import com.childsafety.engine.policy.SafetyCategory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 4.0.1 device checks of the drawn plate (emulator; harmless pixels only). The friendly artwork is
 * steady-flag-gated (default OFF): these tests inject [SteadyPlateTuning.ALL_ON] explicitly.
 *
 *   ./gradlew :app:connectedDebugAndroidTest \
 *     -Pandroid.testInstrumentationRunnerArguments.class=com.childsafety.engine.PlateArtRenderTest
 */
@RunWith(AndroidJUnit4::class)
class PlateArtRenderTest {

    @Before
    fun injectFriendlyArtOn() {
        SteadyPlateTuning.current = SteadyPlateTuning.ALL_ON
    }

    @After
    fun resetSteadyFlag() {
        SteadyPlateTuning.current = SteadyPlateTuning.DEFAULT
    }

    /** Default OFF: the exact legacy 8d0900d rendering — a solid black plate, no artwork. */
    @Test
    fun legacyBlackPlateWhenFriendlyArtIsOff() {
        SteadyPlateTuning.current = SteadyPlateTuning.DEFAULT
        try {
            val bmp = render(400, 300)
            assertEquals("legacy background is pure black", Color.BLACK, bmp.getPixel(1, 1))
            assertEquals("legacy background is pure black", Color.BLACK, bmp.getPixel(398, 298))
            assertEquals("legacy background is pure black", Color.BLACK, bmp.getPixel(1, 298))
        } finally {
            SteadyPlateTuning.current = SteadyPlateTuning.DEFAULT
        }
    }
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun render(w: Int, h: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        instrumentation.runOnMainSync {
            val v = MaskPlateView(context)
            v.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
            )
            v.layout(0, 0, w, h)
            v.draw(Canvas(bmp))
        }
        return bmp
    }

    /**
     * The plate memory must recognise the drawn plate as ours from the capture: for every plate
     * size and for small boxes anywhere on it, at the capture's reduced resolution.
     */
    @Test
    fun theDrawnPlateStillCountsAsOurDarkPlate() {
        var worst = 1f
        var where = ""
        val sides = intArrayOf(32, 60, 90, 116, 140, 200, 280, 360, 480, 700, 1000)
        for (w in sides) for (h in sides) {
            val full = render(w, h)
            val scale = 640f / context.resources.displayMetrics.widthPixels.coerceAtMost(1440)
            val cap = Bitmap.createScaledBitmap(
                full, (w * scale).toInt().coerceAtLeast(2), (h * scale).toInt().coerceAtLeast(2), true
            )
            // The whole box (its middle 70 %), and half-size boxes of a merged plate at 25 places.
            val probes = ArrayList<RectF>()
            probes.add(RectF(0.2f, 0.2f, 0.8f, 0.8f))
            for (j in 0..4) for (i in 0..4) {
                val l = 0.05f + 0.1375f * i
                val t = 0.05f + 0.1375f * j
                probes.add(RectF(l, t, l + 0.35f, t + 0.35f))
            }
            for (p in probes) {
                val share = SafetyCascadeEngine.blackShare(cap, p)
                if (share < worst) { worst = share; where = "${w}x$h $p" }
            }
        }
        assertTrue("only ${(worst * 100).toInt()} % dark on $where", worst >= PlateMemory.MIN_BLACK + 0.05f)
    }

    /** The real model over a full grid sweep must find nothing to mask on our own drawing. */
    @Test
    fun theModelFindsNothingOnThePlates() {
        val engine = SafetyCascadeEngine(context)
        try {
            assertTrue("model not loaded", engine.warmUp())
            val frame = Bitmap.createBitmap(640, 1424, Bitmap.Config.ARGB_8888)
            for (background in intArrayOf(Color.WHITE, Color.rgb(90, 110, 100))) {
                val canvas = Canvas(frame)
                canvas.drawColor(background)
                // Screen-sized plates (1080 px wide screen) as the capture shows them.
                val scale = 640f / 1080f
                for (p in arrayOf(
                    intArrayOf(40, 60, 420, 420), intArrayOf(520, 80, 200, 170), intArrayOf(760, 60, 260, 520),
                    intArrayOf(60, 640, 960, 620), intArrayOf(80, 1340, 300, 900), intArrayOf(440, 1360, 560, 420),
                    intArrayOf(460, 1860, 90, 90), intArrayOf(620, 1850, 380, 380)
                )) {
                    val plate = render(p[2], p[3])
                    canvas.drawBitmap(
                        plate, null,
                        RectF(p[0] * scale, p[1] * scale, (p[0] + p[2]) * scale, (p[1] + p[3]) * scale), null
                    )
                }
                engine.onAppChanged()
                var sweeps = 0
                do {
                    val result = engine.processFrame(frame)
                    assertTrue("inference failed", !result.inferenceFailed)
                    assertTrue("masked our own plate: ${result.detections}", result.detections.isEmpty())
                } while (engine.needsFollowUp && ++sweeps < 40)
                assertTrue("sweep not finished", !engine.sweepPending)
            }
        } finally {
            engine.close()
        }
    }

    @Test
    fun everyPixelOfThePlateIsOpaque() {
        val bmp = render(400, 300)
        for (y in 0 until 300) for (x in 0 until 400) assertTrue(bmp.getPixel(x, y) ushr 24 == 0xFF)
    }

    /** The blinking itself: one update, then a still screen (no further frame, no further update). */
    @Test
    fun aPlateStaysOnAStillScreenAndGoesWhenTheAnalysisDropsIt() {
        instrumentation.uiAutomation
            .executeShellCommand("appops set ${context.packageName} SYSTEM_ALERT_WINDOW allow").close()
        SystemClock.sleep(500)
        val dm = context.resources.displayMetrics
        val box = Rect(dm.widthPixels / 4, dm.heightPixels / 3, dm.widthPixels * 3 / 4, dm.heightPixels / 2)
        val manager = SafetyOverlayManager(context)
        manager.attach()
        try {
            manager.updateMasks(
                listOf(ResolvedMaskRegion(SafetyCategory.NUDITY, MaskAction.MASK_SOLID_SHIELD, box, 0.9f)), false
            )
            SystemClock.sleep(300)
            assertTrue("plate did not appear", manager.plateRegions != null)
            val until = SystemClock.elapsedRealtime() + 5_000
            while (SystemClock.elapsedRealtime() < until) {
                assertTrue("plate came down on a still screen", manager.plateRegions != null)
                SystemClock.sleep(20)
            }
            // The analysis no longer reports it: it must go, even without further updates.
            manager.updateMasks(emptyList(), false)
            SystemClock.sleep(1_200)
            assertTrue("plate stuck after it was dropped", manager.plateRegions == null)
        } finally {
            manager.dismissAllOverlays()
            manager.detach()
        }
    }
}
