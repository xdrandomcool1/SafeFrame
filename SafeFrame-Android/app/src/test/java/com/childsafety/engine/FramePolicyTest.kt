package com.childsafety.engine

import com.childsafety.engine.ai.CaptureSize
import com.childsafety.engine.ai.ChangeDetector
import com.childsafety.engine.ai.ContentCrop
import com.childsafety.engine.ai.EngineChoice
import com.childsafety.engine.ai.SafetyCascadeEngine
import com.childsafety.engine.ai.ScanPolicy
import com.childsafety.engine.ai.SkinGate
import com.childsafety.engine.ai.ThermalGuard
import com.childsafety.engine.ai.TileCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FramePolicyTest {

    // --- CaptureSize ---

    @Test
    fun captureIsCappedAt800OnTheLongSideAndAligned() {
        val (w, h) = CaptureSize.of(1080, 2400)
        assertEquals(0, w % CaptureSize.ALIGN)
        assertTrue(h <= CaptureSize.MAX_LONG_SIDE)
        // A tile (55% of the long side) must still have at least 320 px to scale down from.
        assertTrue(h * 0.55f >= 320f)
        assertEquals(1080f / 2400f, w.toFloat() / h, 0.01f)
    }

    @Test
    fun smallScreensStayAtHalfSize() {
        val (w, h) = CaptureSize.of(720, 1600)
        assertTrue(w <= 360 && h <= 800)
        assertTrue(w >= 336)
    }

    @Test
    fun landscapeCaptureKeepsItsOrientation() {
        val (w, h) = CaptureSize.of(2400, 1080)
        assertTrue(w > h)
        assertTrue(w <= CaptureSize.MAX_LONG_SIDE)
    }

    // --- ContentCrop ---

    private fun rows(n: Int, content: IntRange) = IntArray(n) { if (it in content) 200 else 0 }

    @Test
    fun letterboxBarsAreCutWithOneCellMargin() {
        val c = ContentCrop(36, 64)
        // A 16:9 video in the middle of a portrait screen: rows 24..39 of 64 hold content.
        // Cutting is a shrink, so it waits until the same crop was seen SHRINK_AFTER times.
        repeat(ContentCrop.SHRINK_AFTER - 1) { c.update(rows(64, 24..39), IntArray(36) { 200 }) }
        assertTrue(c.isFull)
        assertTrue(c.update(rows(64, 24..39), IntArray(36) { 200 }))
        assertEquals(23, c.top)
        assertEquals(41, c.bottom)
        assertEquals(0, c.left)
        assertEquals(36, c.right)
    }

    @Test
    fun smallBarsAreNotWorthACut() {
        val c = ContentCrop(36, 64)
        c.update(rows(64, 3..61), IntArray(36) { 200 })
        assertTrue(c.isFull)
    }

    @Test
    fun allBlackFrameIsAnalysedWhole() {
        val c = ContentCrop(36, 64)
        c.update(IntArray(64), IntArray(36))
        assertTrue(c.isFull)
    }

    @Test
    fun cropExpandsAtOnceAndShrinksOnlyWhenStable() {
        val c = ContentCrop(36, 64)
        val cols = IntArray(36) { 200 }
        repeat(ContentCrop.SHRINK_AFTER) { c.update(rows(64, 24..39), cols) }
        assertEquals(23, c.top)
        // Content grows: taken at once.
        c.update(rows(64, 10..50), cols)
        assertEquals(9, c.top)
        assertEquals(52, c.bottom)
        // Content shrinks back: held until seen SHRINK_AFTER times.
        for (i in 1 until ContentCrop.SHRINK_AFTER) {
            c.update(rows(64, 24..39), cols)
            assertEquals(9, c.top)
        }
        c.update(rows(64, 24..39), cols)
        assertEquals(23, c.top)
    }

    @Test
    fun shiftedCropCoversBothUntilStable() {
        val c = ContentCrop(36, 64)
        val cols = IntArray(36) { 200 }
        repeat(ContentCrop.SHRINK_AFTER) { c.update(rows(64, 10..30), cols) }
        assertEquals(9, c.top)
        c.update(rows(64, 30..50), cols)
        assertEquals(9, c.top)
        assertEquals(52, c.bottom)
    }

    // --- SkinGate / ScanPolicy ---

    @Test
    fun colourfulFrameWithoutSkinIsSkippedGrayOneNever() {
        assertTrue(SkinGate.skip(0.001f, 0.10f))
        assertFalse(SkinGate.skip(0.05f, 0.10f))
        // Mostly gray (UI, black-and-white photo): the skin rule cannot decide, always analysed.
        assertFalse(SkinGate.skip(0.0f, 0.60f))
    }

    @Test
    fun lowPowerOnlyEverRaisesTheFloor() {
        assertEquals(0L, ScanPolicy.minIntervalMs(0L, powerSave = false, batteryPct = 80f, charging = false))
        assertEquals(1_000L, ScanPolicy.minIntervalMs(0L, powerSave = true, batteryPct = 80f, charging = false))
        assertEquals(1_000L, ScanPolicy.minIntervalMs(500L, powerSave = false, batteryPct = 15f, charging = false))
        // Charging or unknown level: unchanged. A slower parent choice is never shortened.
        assertEquals(0L, ScanPolicy.minIntervalMs(0L, powerSave = false, batteryPct = 15f, charging = true))
        assertEquals(0L, ScanPolicy.minIntervalMs(0L, powerSave = false, batteryPct = 0f, charging = false))
        assertEquals(2_000L, ScanPolicy.minIntervalMs(2_000L, powerSave = true, batteryPct = 10f, charging = false))
    }

    // --- EngineChoice ---

    @Test
    fun engineChoiceRoundTripsAndRejectsGarbage() {
        val c = EngineChoice("models/nudenet_320n_int8.onnx", EngineChoice.Provider.XNNPACK, 41)
        assertEquals(c, EngineChoice.parse(c.format()))
        assertNull(EngineChoice.parse(null))
        assertNull(EngineChoice.parse("x|NOPE|3"))
        assertNull(EngineChoice.parse("x|DEFAULT"))
        assertNull(EngineChoice.parse("|DEFAULT|3"))
        assertTrue(EngineChoice.key("google/x/y:14", 54).endsWith("#54"))
    }

    @Test
    fun xnnpackMustBeClearlyFaster() {
        assertTrue(EngineChoice.prefer(60, 40))
        assertFalse(EngineChoice.prefer(60, 55))
        assertFalse(EngineChoice.prefer(60, -1))
    }

    // --- ThermalGuard forecast ---

    private fun ThermalGuard.feed(ms: Long) = repeat(ThermalGuard.WINDOW) { addLatency(ms, 2) }

    @Test
    fun thermalForecastDropsATileBeforeTheBatteryIsHot() {
        val g = ThermalGuard()
        g.feed(60)
        assertEquals(1, g.update(33f, headroom = 0.9f))
        // Cool battery and fast, but the forecast is still not comfortable: stay on one.
        assertEquals(1, g.update(33f, headroom = 0.75f))
        assertEquals(2, g.update(33f, headroom = 0.5f))
        assertEquals(1, g.update(33f, status = 2))
        assertEquals(2, g.update(33f, status = 1))
        // Unknown forecast (NaN, -1) decides nothing.
        assertEquals(2, g.update(33f, Float.NaN, -1))
    }

    @Test
    fun noMotionBoostWhileTheForecastIsWarm() {
        assertEquals(8, SafetyCascadeEngine.recommendedFps(0, 33f, 0.3f))
        assertEquals(5, SafetyCascadeEngine.recommendedFps(0, 33f, 0.8f))
        assertEquals(8, SafetyCascadeEngine.recommendedFps(0, 33f, Float.NaN))
    }

    // --- ChangeDetector statistics ---

    private fun frame(w: Int, h: Int, color: (Int, Int) -> Int) = IntArray(w * h) { color(it % w, it / w) }

    @Test
    fun changeDetectorReportsBarsSkinAndChangedRegions() {
        val d = ChangeDetector(lowResWidth = 16, lowResHeight = 32, changeThreshold = 0.8f)
        val skin = 0xFFE0AC90.toInt()
        val gray = 0xFF808080.toInt()
        // Top 8 and bottom 8 rows black, gray content in between.
        val first = frame(16, 32) { _, y -> if (y < 8 || y >= 24) 0xFF000000.toInt() else gray }
        d.evaluatePixels(first)
        assertEquals(0, d.rowMaxLuma[0])
        assertTrue(d.rowMaxLuma[10] > 100)
        assertEquals(0f, d.skinShare, 0.0001f)
        assertTrue(d.grayShare > 0.99f) // black counts as gray too
        assertTrue(d.regionChanged(0f, 0f, 1f, 1f)) // first frame: everything is new

        // Only the bottom content rows turn skin-coloured.
        val second = frame(16, 32) { _, y -> when { y < 8 || y >= 24 -> 0xFF000000.toInt(); y >= 20 -> skin; else -> gray } }
        assertTrue(d.evaluatePixels(second))
        assertTrue(d.skinShare > 0.1f)
        assertFalse(d.regionChanged(0f, 0f, 1f, 0.5f))
        assertTrue(d.regionChanged(0f, 0.5f, 1f, 1f))
        assertTrue(d.changedShare in 0.01f..0.5f)
    }

    // --- TileCache ---

    @Test
    fun tileCacheRestoresOnlyForTheSameTileYoungEnough() {
        val c = TileCache(2, 8)
        val s = floatArrayOf(0.5f, 0.6f, 0.7f, 0f, 0f, 0f, 0f, 0f)
        val l = FloatArray(8) { it * 0.1f }
        val cls = IntArray(8) { it }
        c.saveRect(1, 0, 100, 50, 200, 2, now = 1_000, from = 1, to = 3, s, l, l, l, l, cls, s)
        assertTrue(c.validRect(1, 0, 100, 50, 200, 2, now = 2_000, maxAgeMs = 2_000))
        assertFalse(c.validRect(1, 0, 100, 50, 201, 2, now = 2_000, maxAgeMs = 2_000))
        assertFalse(c.validRect(1, 0, 100, 50, 200, 1, now = 2_000, maxAgeMs = 2_000))
        assertFalse(c.validRect(1, 0, 100, 50, 200, 2, now = 3_100, maxAgeMs = 2_000))
        assertFalse(c.validRect(0, 0, 100, 50, 200, 2, now = 2_000, maxAgeMs = 2_000))

        val outS = FloatArray(8); val outL = FloatArray(8); val outC = IntArray(8)
        val n = c.restore(1, 5, outS, outL, outL, outL, outL, outC, outS, max = 8)
        assertEquals(7, n)
        assertEquals(0.6f, outS[5], 0f)
        assertEquals(2, outC[6])
        // Capacity respected.
        assertEquals(8, c.restore(1, 7, outS, outL, outL, outL, outL, outC, outS, max = 8))
        c.invalidate()
        assertFalse(c.validRect(1, 0, 100, 50, 200, 2, now = 2_000, maxAgeMs = 2_000))
    }
}
