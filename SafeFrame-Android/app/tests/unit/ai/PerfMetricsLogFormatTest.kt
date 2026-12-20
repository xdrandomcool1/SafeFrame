package com.childsafety.engine

import com.childsafety.engine.metrics.PerformanceMonitor
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 3.7.12: the PerfMetrics battery/thermal segments. Known values must keep the exact legacy
 * format (existing parsers rely on it); a sensor the phone did not provide logs the stable
 * unknown token `?` instead of a fabricated number or a plausible-looking zero.
 */
class PerfMetricsLogFormatTest {

    @Test
    fun knownValuesKeepTheLegacyFormat() {
        assertEquals(
            "Akku: 1.23W (3850mV, 420mA, 32.5°C) | ",
            PerformanceMonitor.batterySegment(1.23f, 3850, 420.4f, 32.5f, true, true, true, true)
        )
        assertEquals(
            "Akku: 0.38W (3700mV, 100mA, 31.0°C) | ",
            PerformanceMonitor.batterySegment(0.38f, 3700, 100f, 31f, true, true, true, true)
        )
        assertEquals("Termál: 2 | ", PerformanceMonitor.thermalSegment(2, true, false))
        assertEquals("Termál: 1 | Takarékos | ", PerformanceMonitor.thermalSegment(1, true, true))
    }

    @Test
    fun unavailableCurrentAndPowerLogTheUnknownToken() {
        // No current shunt (emulator): voltage and temperature are real, current and power are not.
        assertEquals(
            "Akku: ?W (3850mV, ?mA, 32.5°C) | ",
            PerformanceMonitor.batterySegment(-1f, 3850, -1f, 32.5f, true, false, false, true)
        )
    }

    @Test
    fun unavailableVoltageMeansPowerUnknownEvenWithCurrent() {
        assertEquals(
            "Akku: ?W (?mV, 420mA, 32.5°C) | ",
            PerformanceMonitor.batterySegment(-1f, 0, 420f, 32.5f, false, true, false, true)
        )
        assertEquals(
            "Akku: ?W (?mV, ?mA, ?°C) | ",
            PerformanceMonitor.batterySegment(-1f, 0, -1f, 0f, false, false, false, false)
        )
    }

    @Test
    fun unavailableTemperatureNeverLooksLikeAZeroDegreeMeasurement() {
        assertEquals(
            "Akku: 0.38W (3700mV, 100mA, ?°C) | ",
            PerformanceMonitor.batterySegment(0.38f, 3700, 100f, 0f, true, true, true, false)
        )
    }

    @Test
    fun unknownThermalStatusLogsTheUnknownToken() {
        assertEquals("Termál: ? | ", PerformanceMonitor.thermalSegment(0, false, false))
        assertEquals("Termál: ? | Takarékos | ", PerformanceMonitor.thermalSegment(0, false, true))
    }
}
