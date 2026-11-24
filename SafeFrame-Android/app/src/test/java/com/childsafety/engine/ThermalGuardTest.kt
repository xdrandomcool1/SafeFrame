package com.childsafety.engine

import com.childsafety.engine.ai.ThermalGuard
import org.junit.Assert.assertEquals
import org.junit.Test

class ThermalGuardTest {

    private fun ThermalGuard.feed(ms: Long, tiles: Int, n: Int = ThermalGuard.WINDOW) = repeat(n) { addLatency(ms, tiles) }

    @Test
    fun startsWithTwoTilesAndStaysWhileCoolAndFast() {
        val g = ThermalGuard()
        assertEquals(2, g.tiles)
        g.feed(60, 2)
        assertEquals(2, g.update(33f))
    }

    @Test
    fun hotBatteryDropsToOneTileAndHysteresisHolds() {
        val g = ThermalGuard()
        g.feed(60, 2)
        assertEquals(1, g.update(38.5f))
        // Between 35 and 38 °C: no change in either direction.
        assertEquals(1, g.update(36.9f))
        assertEquals(1, g.update(35.0f))
        // Under 35 °C and fast: back to two.
        assertEquals(2, g.update(34.9f))
        assertEquals(2, g.update(37.5f))
        assertEquals(1, g.update(38.1f))
    }

    @Test
    fun slowAnalysisDropsToOneTile() {
        val g = ThermalGuard()
        g.feed(180, 2)
        assertEquals(1, g.update(30f))
        assertEquals(180L, g.p90Ms)
    }

    @Test
    fun oneTileIsMeasuredAsTwoSoItDoesNotFlap() {
        val g = ThermalGuard()
        g.feed(180, 2)
        assertEquals(1, g.update(30f))
        // With one tile the frame takes 90 ms: as two tiles that is 180 ms, still slow.
        g.feed(90, 1)
        assertEquals(1, g.update(30f))
        // 140 ms with two-tile cost: between 130 and 170, hold.
        g.feed(70, 1)
        assertEquals(1, g.update(30f))
        // Fast enough for two again.
        g.feed(60, 1)
        assertEquals(2, g.update(30f))
    }

    @Test
    fun p90IgnoresAFewSpikes() {
        val g = ThermalGuard()
        g.feed(50, 2, 27)
        g.feed(500, 2, 3)
        // 3 of 30 samples slow: the p90 is the 27th of 30, still fast.
        assertEquals(50L, g.p90())
        assertEquals(2, g.update(30f))
    }

    @Test
    fun unknownTemperatureLetsTheLatencyDecide() {
        val g = ThermalGuard()
        g.feed(60, 2)
        assertEquals(2, g.update(0f))
        g.feed(190, 2)
        assertEquals(1, g.update(0f))
        g.feed(40, 2)
        assertEquals(2, g.update(0f))
    }

    @Test
    fun tooFewSamplesDoNotDecide() {
        val g = ThermalGuard()
        g.feed(500, 2, ThermalGuard.MIN_SAMPLES - 1)
        assertEquals(-1L, g.p90())
        assertEquals(2, g.update(30f))
        // ...but a hot battery does.
        assertEquals(1, g.update(39f))
        // and with too few samples it cannot prove "fast", so it stays at one.
        assertEquals(1, g.update(30f))
    }

    @Test
    fun realPhoneOnOneTileGoesBackToTwo() {
        // Xiaomi 2511FPC34G, 2.5.0 log of 2026-11-24: one tile, p90 52 ms, battery 30.7 °C.
        // 2.5.0 kept it on one tile for good (104 ms two-tile equivalent never under 80).
        val g = ThermalGuard()
        g.feed(130, 2)
        g.update(39f)
        assertEquals(1, g.tiles)
        g.feed(52, 1)
        assertEquals(2, g.update(30.7f))
    }
}
