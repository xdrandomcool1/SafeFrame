package com.childsafety.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtProvider
import ai.onnxruntime.OrtSession
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.childsafety.engine.ai.ModelRuntime
import com.childsafety.engine.ai.OrtSessionOptions
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max

/**
 * 3.4.0 (#5): CPU EP vs XNNPACK EP on the device it runs on, with the app's exact session options
 * ([OrtSessionOptions]) and the app's two-lane pattern (two sessions, one tile each, in parallel).
 * Pairs alternate CPU, XNNPACK, XNNPACK, CPU, ... so drift hits both sides alike. Results go to
 * logcat (`adb logcat -s OrtEpBench`); only the output agreement is asserted, never a speed.
 *
 *   ./gradlew :app:connectedDebugAndroidTest \
 *     -Pandroid.testInstrumentationRunnerArguments.class=com.childsafety.engine.OrtEpBenchTest
 *
 * A benchmark, not a safety test: it reads the shipped model and a synthetic input only.
 */
@RunWith(AndroidJUnit4::class)
class OrtEpBenchTest {

    private val tag = "OrtEpBench"
    private val plane = ModelRuntime.PLANE
    private val outSize = ModelRuntime.NUM_CHANNELS * ModelRuntime.NUM_ANCHORS

    private class Side(val name: String, val sessions: Array<OrtSession>, val input: OnnxTensor) {
        val wall = ArrayList<Double>()
        fun runOne(i: Int): FloatArray = sessions[i].run(mapOf(sessions[i].inputNames.first() to input)).use {
            val fb = (it[0] as OnnxTensor).floatBuffer
            FloatArray(fb.remaining()).also { a -> fb.get(a) }
        }
    }

    @Test
    fun cpuVsXnnpack() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val bytes = ctx.assets.open(ModelRuntime.MODEL_ASSET).use { it.readBytes() }
        val model = ByteBuffer.allocateDirect(bytes.size).put(bytes).also { it.flip() }
        val env = OrtEnvironment.getEnvironment()
        val providers = OrtEnvironment.getAvailableProviders()
        Log.i(tag, "ORT ${env.version}, providers $providers, ABI ${android.os.Build.SUPPORTED_ABIS.first()}, ${android.os.Build.MODEL}")
        assertTrue("XNNPACK EP missing from this runtime", OrtProvider.XNNPACK in providers)

        val threads = 2
        val input = ByteBuffer.allocateDirect(3 * plane * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        val rnd = java.util.Random(0)
        for (i in 0 until 3 * plane) input.put(i, rnd.nextFloat())
        val tensor = OnnxTensor.createTensor(env, input, longArrayOf(1, 3, 320, 320))

        fun lanes(xnnpack: Boolean) = Array(2) {
            OrtSessionOptions.build(threads, xnnpack).use { o -> env.createSession(model.duplicate(), o) }
        }
        val cpu = Side("cpu", lanes(false), tensor)
        val xnn = Side("xnnpack", lanes(true), tensor)
        val sides = arrayOf(cpu, xnn)
        try {
            repeat(10) { for (s in sides) { s.runOne(0); s.runOne(1) } }

            // Output agreement on the same input (XNNPACK may order float sums differently).
            val a = cpu.runOne(0)
            val b = xnn.runOne(0)
            var maxBox = 0f
            var maxScore = 0f
            val boxEnd = 4 * ModelRuntime.NUM_ANCHORS
            for (i in 0 until outSize) {
                val d = abs(a[i] - b[i])
                if (i < boxEnd) maxBox = max(maxBox, d) else maxScore = max(maxScore, d)
            }
            Log.i(tag, "outputs: max |diff| boxes $maxBox px, class scores $maxScore")

            val pairs = 200
            for (p in 0 until pairs) {
                val order = if (p % 2 == 0) sides else arrayOf(xnn, cpu)
                for (s in order) {
                    val t0 = System.nanoTime()
                    val th = Thread { s.runOne(1) }
                    th.start()
                    s.runOne(0)
                    th.join()
                    s.wall += (System.nanoTime() - t0) / 1e6
                    Thread.sleep(50)
                }
            }
            for (s in sides) {
                val w = s.wall.sorted()
                Log.i(tag, "%-8s pair wall p50 %.2f ms p90 %.2f ms (n=%d)".format(s.name, w[w.size / 2], w[(w.size - 1) * 9 / 10], w.size))
            }
            val c = cpu.wall.sorted()
            val x = xnn.wall.sorted()
            Log.i(tag, "xnnpack vs cpu: p50 %+.1f %%, p90 %+.1f %%".format(
                100 * (x[x.size / 2] / c[c.size / 2] - 1), 100 * (x[(x.size - 1) * 9 / 10] / c[(c.size - 1) * 9 / 10] - 1)
            ))
            assertTrue("class scores differ by $maxScore", maxScore < 1e-3f)
        } finally {
            for (s in sides) s.sessions.forEach { it.close() }
            tensor.close()
        }
    }
}
