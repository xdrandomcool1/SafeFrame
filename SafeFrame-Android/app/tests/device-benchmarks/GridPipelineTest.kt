package com.childsafety.engine

import android.graphics.BitmapFactory
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.childsafety.engine.ai.DetectionTuning
import com.childsafety.engine.ai.SafetyCascadeEngine
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 4.3.5: the shipped detector, model and grid scheduler on harmless capture-sized screens, once with
 * the 4.3.4 behaviour (`scaleCheck` and `skinFirst` off) and once as shipped. Every mask is a false
 * one, except on `face_*`-style screens, which this test does not use.
 *
 * `tools/eval/grid_eval.py --export DIR` writes the screens (`<kind>_<n>.png`, 640x1424); push them to
 * the app's external files directory, folder `grid`. Without them the test is skipped. Results go to
 * logcat, tag GridPipeline: per screen type the number with a mask, and the time of one step.
 */
@RunWith(AndroidJUnit4::class)
class GridPipelineTest {

    private val tag = "GridPipeline"

    private class Tally {
        val screens = sortedMapOf<String, Int>()
        val masked = sortedMapOf<String, Int>()
        val stepNanos = ArrayList<Long>()
    }

    @Test
    fun harmlessScreensBeforeAndAfter() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val files = File(ctx.getExternalFilesDir(null), "grid").listFiles { f -> f.name.endsWith(".png") }
            ?.sortedBy { it.name }.orEmpty()
        assumeTrue("no screens pushed", files.isNotEmpty())

        val engine = SafetyCascadeEngine(ctx)
        assertTrue("model did not load", engine.warmUp())
        val before = DetectionTuning.current
        val sides = listOf(
            "4.3.4" to DetectionTuning.DEFAULT.copy(scaleCheck = 0, skinFirst = 0),
            "4.3.5" to DetectionTuning.DEFAULT
        )
        val tallies = sides.map { Tally() }
        try {
            for (f in files) {
                val kind = f.name.substringBeforeLast('_')
                val bmp = BitmapFactory.decodeFile(f.path) ?: continue
                for ((i, side) in sides.withIndex()) {
                    DetectionTuning.current = side.second
                    engine.onAppChanged()
                    var masked = false
                    for (step in 0 until STEPS) {
                        val t0 = System.nanoTime()
                        val r = engine.processFrame(bmp)
                        if (r.frameSkippedDueToNoChange) break
                        tallies[i].stepNanos.add(System.nanoTime() - t0)
                        masked = masked || r.detections.isNotEmpty()
                    }
                    tallies[i].screens.merge(kind, 1, Int::plus)
                    if (masked) tallies[i].masked.merge(kind, 1, Int::plus)
                }
                bmp.recycle()
            }
        } finally {
            DetectionTuning.current = before
        }
        for ((i, side) in sides.withIndex()) {
            val t = tallies[i]
            t.stepNanos.sort()
            val ms = { q: Int -> t.stepNanos[(t.stepNanos.size - 1) * q / 100] / 1e6 }
            Log.i(tag, "%s: %d/%d screens masked, step p50 %.1f ms p90 %.1f ms (n=%d)".format(
                side.first, t.masked.values.sum(), t.screens.values.sum(), ms(50), ms(90), t.stepNanos.size
            ))
            for ((kind, n) in t.screens) Log.i(tag, "%s   %-18s %d/%d".format(side.first, kind, t.masked[kind] ?: 0, n))
        }
        assertTrue(
            "the cross-scale check may only take masks away",
            tallies[1].masked.values.sum() <= tallies[0].masked.values.sum()
        )
    }

    private companion object {
        /** Two full sweeps of the 11 squares and the confirmations; a settled screen stops earlier. */
        const val STEPS = 16
    }
}
