package com.childsafety.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.childsafety.engine.ai.FrameTiling
import com.childsafety.engine.ai.LetterboxGeometry
import com.childsafety.engine.ai.ModelRuntime
import com.childsafety.engine.ai.OrtSessionOptions
import com.childsafety.engine.ai.TilePack
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * 3.4.0 (#6): how much of a frame the copy + tile scale + CHW pack take next to one ORT run, on the
 * device it runs on, with the app's own geometry (capture = screen / 3, two tiles of 55 %, tall
 * tiles stretched to 320x320) and the same calls as `ScreenFrameProcessor.copyImageToBitmap` and
 * `PreciseSpatialDetector.packTile`: the 3.3.0 per-pixel loop next to the 3.4.0 row-bulk
 * [TilePack] (three plane rows, then one bulk put each), checked bit-identical on the device.
 * Results go to logcat (`adb logcat -s PackBench`); nothing is asserted on speed.
 *
 *   ./gradlew :app:connectedDebugAndroidTest \
 *     -Pandroid.testInstrumentationRunnerArguments.class=com.childsafety.engine.PackBenchTest
 */
@RunWith(AndroidJUnit4::class)
class PackBenchTest {

    private val tag = "PackBench"
    private val size = ModelRuntime.INPUT_SIZE
    private val plane = ModelRuntime.PLANE
    private val lut = FloatArray(256) { it * (1.0f / 255.0f) }

    @Test
    fun copyScalePackVsOrt() {
        // A 1080x2400 phone captured at a third: 360x800 (ScreenFrameProcessor.CAPTURE_SCALE).
        val w = 360
        val h = 800
        val frame = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val plane0 = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        val rnd = java.util.Random(1)
        for (i in 0 until w * h) plane0.putInt(i * 4, rnd.nextInt() or (0xFF shl 24))

        val box = IntArray(4)
        FrameTiling.tileBounds(0, 0, w, h, 2, 0, box)
        val tileRect = Rect(box[0], box[1], box[2], box[3])
        val tileH = box[3] - box[1]
        val g = if (FrameTiling.stretchesTiles(2, w, h)) LetterboxGeometry(tileH, tileH, size)
        else LetterboxGeometry(box[2] - box[0], tileH, size)
        val content = Bitmap.createBitmap(g.drawWidth, g.drawHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(content)
        val contentRect = Rect(0, 0, g.drawWidth, g.drawHeight)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val pixels = IntArray(plane)
        val bufA = ByteBuffer.allocateDirect(3 * plane * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        val bufB = ByteBuffer.allocateDirect(3 * plane * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        val rowR = FloatArray(g.drawWidth)
        val rowG = FloatArray(g.drawWidth)
        val rowB = FloatArray(g.drawWidth)

        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val bytes = ctx.assets.open(ModelRuntime.MODEL_ASSET).use { it.readBytes() }
        val model = ByteBuffer.allocateDirect(bytes.size).put(bytes).also { it.flip() }
        val env = OrtEnvironment.getEnvironment()
        val session = OrtSessionOptions.build(2, false).use { env.createSession(model, it) }
        val tensor = OnnxTensor.createTensor(env, bufA, longArrayOf(1, 3, size.toLong(), size.toLong()))
        val feed = mapOf(session.inputNames.first() to tensor)

        val n = 300
        val copy = LongArray(n)
        val draw = LongArray(n)
        val get = LongArray(n)
        val loop = LongArray(n)
        val bulk = LongArray(n)
        val ort = LongArray(n)
        try {
            for (i in -20 until n) {
                var t = System.nanoTime()
                plane0.rewind()
                frame.copyPixelsFromBuffer(plane0)
                val tCopy = System.nanoTime() - t

                t = System.nanoTime()
                canvas.drawBitmap(frame, tileRect, contentRect, paint)
                val tDraw = System.nanoTime() - t

                t = System.nanoTime()
                content.getPixels(pixels, 0, g.drawWidth, 0, 0, g.drawWidth, g.drawHeight)
                val tGet = System.nanoTime() - t

                t = System.nanoTime()
                packLoop(pixels, g, bufA)
                val tLoop = System.nanoTime() - t

                t = System.nanoTime()
                packRows(pixels, g, bufB, rowR, rowG, rowB)
                val tBulk = System.nanoTime() - t

                t = System.nanoTime()
                session.run(feed).close()
                val tOrt = System.nanoTime() - t

                if (i >= 0) {
                    copy[i] = tCopy; draw[i] = tDraw; get[i] = tGet; loop[i] = tLoop; bulk[i] = tBulk; ort[i] = tOrt
                }
                Thread.sleep(20)
            }
            // The row-bulk variant must produce the same tensor, bit for bit.
            var same = true
            for (k in 0 until 3 * plane) if (bufA.get(k).toRawBits() != bufB.get(k).toRawBits()) { same = false; break }
            Log.i(tag, "device ${android.os.Build.MODEL} ${android.os.Build.SUPPORTED_ABIS.first()}, frame ${w}x$h, tile $tileRect -> ${g.drawWidth}x${g.drawHeight}")
            for ((name, a) in listOf("copy" to copy, "draw" to draw, "getPixels" to get, "packLoop" to loop, "packRows" to bulk, "ortRun" to ort)) {
                Log.i(tag, "%-9s p50 %.3f ms p90 %.3f ms".format(name, p(a, 50), p(a, 90)))
            }
            // Per frame: one copy, and per lane draw + getPixels + pack next to that lane's run
            // (the lanes run in parallel, so one lane is the frame's critical path).
            val pre = p(copy, 50) + p(draw, 50) + p(get, 50) + p(loop, 50)
            val frameMs = pre + p(ort, 50)
            Log.i(tag, "copy+scale+pack p50 %.3f ms = %.1f %% of copy+scale+pack+ORT (%.3f ms); gate 15 %%".format(pre, 100 * pre / frameMs, frameMs))
            Log.i(tag, "packRows vs packLoop p50: %.3f -> %.3f ms, tensor bit-identical: $same".format(p(loop, 50), p(bulk, 50)))
            assertTrue("row-bulk pack differs from the per-pixel pack", same)
        } finally {
            tensor.close()
            session.close()
        }
    }

    private fun p(a: LongArray, q: Int): Double {
        val s = a.sortedArray()
        return s[(s.size - 1) * q / 100] / 1e6
    }

    /** `PreciseSpatialDetector.packTile`'s loop, verbatim. */
    private fun packLoop(pixels: IntArray, g: LetterboxGeometry, buf: FloatBuffer) {
        val dw = g.drawWidth
        var src = 0
        for (y in 0 until g.drawHeight) {
            var dst = (y + g.padY) * size + g.padX
            for (x in 0 until dw) {
                val px = pixels[src++]
                buf.put(dst, lut[(px shr 16) and 0xFF])
                buf.put(plane + dst, lut[(px shr 8) and 0xFF])
                buf.put(2 * plane + dst, lut[px and 0xFF])
                dst++
            }
        }
    }

    /** The app's row-bulk pack (3.4.0, [TilePack]). */
    private fun packRows(pixels: IntArray, g: LetterboxGeometry, buf: FloatBuffer, r: FloatArray, gr: FloatArray, b: FloatArray) =
        TilePack.pack(pixels, g.drawWidth, g.drawHeight, g.padX, g.padY, size, buf, lut, r, gr, b)
}
