package com.childsafety.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.childsafety.engine.ai.FrameTiling
import com.childsafety.engine.ai.GridRegions
import com.childsafety.engine.ai.LetterboxGeometry
import com.childsafety.engine.ai.ModelRuntime
import com.childsafety.engine.ai.OrtSessionOptions
import com.childsafety.engine.ai.TilePack
import com.childsafety.engine.capture.ScreenFrameProcessor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Device benchmark: what frame copy + region scale + getPixels + CHW pack cost next to one ORT run,
 * using the app's production capture/region geometry. It measures the Kotlin scale/getPixels +
 * `TilePack` path (`TilePack` can use native ARGB→CHW); it does not measure the fused
 * `nativePackBitmapTile` shortcut or two-lane wall time. Use PerfMetrics for the end-to-end path.
 *
 * [gridRegions640x1424CopyScalePackVsOrt] is the current production path (grid scheduler on by
 * default since 3.5.9): a 1080x2400 phone captures at 640x1424
 * ([ScreenFrameProcessor.captureSizeFor]) and the live frame is analysed as [GridRegions.COUNT] =
 * 11 true squares (3 big + 8 small, [GridRegions.bounds]), every one scaled into the same
 * zero-padding 320x320 input ([LetterboxGeometry], `prepareGeometry(INPUT_SIZE, INPUT_SIZE)` in
 * `ScreenContentDetector.detectGridFrame`) and packed with [TilePack].
 *
 * [twoTile640x1424SchedulerOffFallback] covers the current `"scheduler": 0` relay fallback with
 * the same 640x1424 capture, two overlapping 55 % tiles and tall tiles stretched to 320x320.
 *
 * The per-pixel pack loop (the old `PreciseSpatialDetector.packTile` loop) is timed next to the
 * row-bulk [TilePack] and checked bit-identical on the device, per region. Results go to logcat
 * (`adb logcat -s PackBench`); nothing is asserted on speed. Warmup plus a small sample count
 * keeps the device run short.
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

    /** One ORT session over [buf] (the buffer the production pack writes into). */
    private class OrtRig(buf: FloatBuffer) : AutoCloseable {
        private val env = OrtEnvironment.getEnvironment()
        private val model: ByteBuffer
        val session: OrtSession
        private val tensor: OnnxTensor
        val feed: Map<String, OnnxTensor>

        init {
            val ctx = InstrumentationRegistry.getInstrumentation().targetContext
            val bytes = ctx.assets.open(ModelRuntime.MODEL_ASSET).use { it.readBytes() }
            model = ByteBuffer.allocateDirect(bytes.size).put(bytes).also { it.flip() }
            session = OrtSessionOptions.build(2, false).use { env.createSession(model, it) }
            tensor = OnnxTensor.createTensor(
                env, buf,
                longArrayOf(1, 3, ModelRuntime.INPUT_SIZE.toLong(), ModelRuntime.INPUT_SIZE.toLong())
            )
            feed = mapOf(session.inputNames.first() to tensor)
        }

        override fun close() {
            tensor.close()
            session.close()
        }
    }

    /**
     * Current production geometry: 640x1424 capture, all 11 grid squares, the same
     * LetterboxGeometry/TilePack path as `ScreenContentDetector`. Per-region and aggregate
     * copy/scale/getPixels/pack/ORT timings are logged; only bit parity is asserted.
     */
    @Test
    fun gridRegions640x1424CopyScalePackVsOrt() {
        val cap = ScreenFrameProcessor.captureSizeFor(1080, 2400)
        val w = cap[0]
        val h = cap[1]
        assertArrayEquals("the production geometry this benchmark measures",
            intArrayOf(640, 1424), cap)

        val frame = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val plane0 = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        val rnd = java.util.Random(1)
        for (i in 0 until w * h) plane0.putInt(i * 4, rnd.nextInt() or (0xFF shl 24))

        // All 11 regions are true squares, so one zero-padding 320x320 geometry serves every
        // region (ScreenContentDetector.detectGridFrame: prepareGeometry(INPUT_SIZE, INPUT_SIZE)).
        val g = LetterboxGeometry(size, size, size)
        assertEquals(size, g.drawWidth)
        assertEquals(size, g.drawHeight)
        assertEquals(0, g.padX)
        assertEquals(0, g.padY)

        val box = IntArray(4)
        val rects = Array(GridRegions.COUNT) { region ->
            GridRegions.bounds(region, 0, 0, w, h, box)
            Rect(box[0], box[1], box[2], box[3])
        }
        for ((region, r) in rects.withIndex()) {
            assertEquals("region ${GridRegions.name(region)} must be a true square",
                r.width(), r.height())
        }

        val content = Bitmap.createBitmap(g.drawWidth, g.drawHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(content)
        val contentRect = Rect(0, 0, g.drawWidth, g.drawHeight)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val pixels = IntArray(plane)
        val bufLoop = ByteBuffer.allocateDirect(3 * plane * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        val bufPack = ByteBuffer.allocateDirect(3 * plane * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        val rowR = FloatArray(g.drawWidth)
        val rowG = FloatArray(g.drawWidth)
        val rowB = FloatArray(g.drawWidth)

        // Warmup plus a small sample count: 6 sweeps x 11 regions = 66 region runs in total.
        val warmupSweeps = 1
        val measuredSweeps = 5
        val totalSweeps = warmupSweeps + measuredSweeps

        val scale = Array(GridRegions.COUNT) { LongArray(measuredSweeps) }
        val get = Array(GridRegions.COUNT) { LongArray(measuredSweeps) }
        val loopTimes = Array(GridRegions.COUNT) { LongArray(measuredSweeps) }
        val packTimes = Array(GridRegions.COUNT) { LongArray(measuredSweeps) }
        val ortTimes = Array(GridRegions.COUNT) { LongArray(measuredSweeps) }
        val copyTimes = LongArray(measuredSweeps)
        val aggScale = LongArray(GridRegions.COUNT * measuredSweeps)
        val aggGet = LongArray(GridRegions.COUNT * measuredSweeps)
        val aggLoop = LongArray(GridRegions.COUNT * measuredSweeps)
        val aggPack = LongArray(GridRegions.COUNT * measuredSweeps)
        val aggOrt = LongArray(GridRegions.COUNT * measuredSweeps)

        OrtRig(bufPack).use { rig ->
            for (sweep in 0 until totalSweeps) {
                val measured = sweep >= warmupSweeps
                val idx = sweep - warmupSweeps

                // One frame copy per sweep, as ScreenFrameProcessor.copyImageToBitmap does per
                // accepted frame (also the ones later skipped as unchanged).
                var t = System.nanoTime()
                plane0.rewind()
                frame.copyPixelsFromBuffer(plane0)
                val tCopy = System.nanoTime() - t
                if (measured) copyTimes[idx] = tCopy

                for (region in 0 until GridRegions.COUNT) {
                    val r = rects[region]
                    // ScreenContentDetector.packTile's Kotlin path: direct getPixels when the
                    // region already matches the draw size, otherwise Canvas scale + getPixels.
                    val direct = r.width() == g.drawWidth && r.height() == g.drawHeight &&
                        r.left >= 0 && r.top >= 0 && r.right <= w && r.bottom <= h

                    t = System.nanoTime()
                    if (!direct) canvas.drawBitmap(frame, r, contentRect, paint)
                    val tScale = System.nanoTime() - t

                    t = System.nanoTime()
                    if (direct) {
                        frame.getPixels(pixels, 0, g.drawWidth, r.left, r.top, g.drawWidth, g.drawHeight)
                    } else {
                        content.getPixels(pixels, 0, g.drawWidth, 0, 0, g.drawWidth, g.drawHeight)
                    }
                    val tGet = System.nanoTime() - t

                    t = System.nanoTime()
                    packLoop(pixels, g, bufLoop)
                    val tLoop = System.nanoTime() - t

                    t = System.nanoTime()
                    TilePack.pack(pixels, g.drawWidth, g.drawHeight, g.padX, g.padY, size,
                        bufPack, lut, rowR, rowG, rowB)
                    val tPack = System.nanoTime() - t

                    // Bit parity, once per region on the warmup sweep: the row-bulk pack must
                    // produce the same tensor as the per-pixel loop, bit for bit.
                    if (sweep == 0) {
                        var same = true
                        for (k in 0 until 3 * plane) {
                            if (bufLoop.get(k).toRawBits() != bufPack.get(k).toRawBits()) {
                                same = false
                                break
                            }
                        }
                        assertTrue("row-bulk pack differs from the per-pixel pack in region " +
                            GridRegions.name(region), same)
                    }

                    t = System.nanoTime()
                    rig.session.run(rig.feed).close()
                    val tOrt = System.nanoTime() - t

                    if (measured) {
                        scale[region][idx] = tScale
                        get[region][idx] = tGet
                        loopTimes[region][idx] = tLoop
                        packTimes[region][idx] = tPack
                        ortTimes[region][idx] = tOrt
                        val a = region * measuredSweeps + idx
                        aggScale[a] = tScale
                        aggGet[a] = tGet
                        aggLoop[a] = tLoop
                        aggPack[a] = tPack
                        aggOrt[a] = tOrt
                    }
                }
                Thread.sleep(50)
            }
        }

        Log.i(tag, "device ${android.os.Build.MODEL} ${android.os.Build.SUPPORTED_ABIS.first()}, " +
            "capture ${w}x$h (1080x2400 phone), ${GridRegions.COUNT} grid squares -> ${size}x${size} " +
            "input, Kotlin scale/getPixels + TilePack (not fused nativePackBitmapTile), " +
            "warmup $warmupSweeps + measured $measuredSweeps sweeps")
        for (region in 0 until GridRegions.COUNT) {
            val r = rects[region]
            Log.i(tag, ("%-3s %-22s %dx%d -> %dx%d: scale %.3f getPixels %.3f packLoop %.3f " +
                "packRows %.3f ort %.3f ms (p50 of %d)").format(
                    GridRegions.name(region), r.toShortString(), r.width(), r.height(),
                    g.drawWidth, g.drawHeight,
                    p(scale[region], 50), p(get[region], 50), p(loopTimes[region], 50),
                    p(packTimes[region], 50), p(ortTimes[region], 50), measuredSweeps))
        }
        for ((name, a) in listOf(
            "copy" to copyTimes, "scale" to aggScale, "getPixels" to aggGet,
            "packLoop" to aggLoop, "packRows" to aggPack, "ortRun" to aggOrt
        )) {
            Log.i(tag, "AGG %-9s p50 %.3f ms p90 %.3f ms (n=%d)".format(name, p(a, 50), p(a, 90), a.size))
        }
        // Production runs two regions per slot on the two lanes in parallel, so a slot's wall
        // time is about max(pair), not the sum; the aggregate below is per region run.
        val pre = p(aggScale, 50) + p(aggGet, 50) + p(aggPack, 50)
        val runMs = pre + p(aggOrt, 50)
        Log.i(tag, ("AGG scale+getPixels+packRows p50 %.3f ms = %.1f %% of scale+getPixels+pack+ORT " +
            "(%.3f ms), per region run").format(pre, 100 * pre / runMs, runMs))
        Log.i(tag, ("AGG packRows vs packLoop p50: %.3f -> %.3f ms, tensor bit-identical per region " +
            "(asserted)").format(p(aggLoop, 50), p(aggPack, 50)))
    }

    /**
     * Current `"scheduler": 0` fallback (the relay config's kill switch back to the whole-screen
     * tile path): the same production 640x1424 capture as two overlapping 55 % tiles, tall tiles
     * stretched to 320x320. This is not the default grid path and not the historical 360x800 capture.
     */
    @Test
    fun twoTile640x1424SchedulerOffFallback() {
        val cap = ScreenFrameProcessor.captureSizeFor(1080, 2400)
        assertArrayEquals("the current fallback uses the production capture size",
            intArrayOf(640, 1424), cap)
        val w = cap[0]
        val h = cap[1]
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

        // Shorter than the original 300-sample run: warmup 10 + 60 measured iterations.
        val warmup = 10
        val n = 60
        val copy = LongArray(n)
        val draw = LongArray(n)
        val get = LongArray(n)
        val loop = LongArray(n)
        val bulk = LongArray(n)
        val ort = LongArray(n)
        OrtRig(bufB).use { rig ->
            for (i in -warmup until n) {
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
                TilePack.pack(pixels, g.drawWidth, g.drawHeight, g.padX, g.padY, size,
                    bufB, lut, rowR, rowG, rowB)
                val tBulk = System.nanoTime() - t

                t = System.nanoTime()
                rig.session.run(rig.feed).close()
                val tOrt = System.nanoTime() - t

                if (i >= 0) {
                    copy[i] = tCopy; draw[i] = tDraw; get[i] = tGet
                    loop[i] = tLoop; bulk[i] = tBulk; ort[i] = tOrt
                }
                Thread.sleep(20)
            }
        }
        // The row-bulk variant must produce the same tensor, bit for bit.
        var same = true
        for (k in 0 until 3 * plane) {
            if (bufA.get(k).toRawBits() != bufB.get(k).toRawBits()) { same = false; break }
        }
        Log.i(tag, "FALLBACK scheduler=0 fallback: device ${android.os.Build.MODEL} " +
            "${android.os.Build.SUPPORTED_ABIS.first()}, frame ${w}x$h, tile $tileRect -> " +
            "${g.drawWidth}x${g.drawHeight}")
        for ((name, a) in listOf("copy" to copy, "draw" to draw, "getPixels" to get,
            "packLoop" to loop, "packRows" to bulk, "ortRun" to ort)) {
            Log.i(tag, "FALLBACK %-9s p50 %.3f ms p90 %.3f ms".format(name, p(a, 50), p(a, 90)))
        }
        val pre = p(copy, 50) + p(draw, 50) + p(get, 50) + p(loop, 50)
        val frameMs = pre + p(ort, 50)
        Log.i(tag, "FALLBACK copy+scale+pack p50 %.3f ms = %.1f %% of copy+scale+pack+ORT (%.3f ms)".format(
            pre, 100 * pre / frameMs, frameMs))
        Log.i(tag, "FALLBACK packRows vs packLoop p50: %.3f -> %.3f ms, tensor bit-identical: $same".format(
            p(loop, 50), p(bulk, 50)))
        assertTrue("row-bulk pack differs from the per-pixel pack", same)
    }

    private fun p(a: LongArray, q: Int): Double {
        val s = a.sortedArray()
        return s[(s.size - 1) * q / 100] / 1e6
    }

    /** `PreciseSpatialDetector.packTile`'s old per-pixel loop, verbatim. */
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
}
