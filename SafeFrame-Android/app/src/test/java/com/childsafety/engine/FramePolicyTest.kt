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
}
