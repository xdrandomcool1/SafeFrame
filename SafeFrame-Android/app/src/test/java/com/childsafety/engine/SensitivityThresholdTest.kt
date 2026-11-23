package com.childsafety.engine

import com.childsafety.engine.ai.PreciseSpatialDetector
import org.junit.Assert.assertEquals
import org.junit.Test

/** Per-class thresholds as in AGENTS.md §4 (owner's values; the 0.95 try in 2.2.1 masked nothing). */
class SensitivityThresholdTest {
    @Test
    fun perClassThresholds() {
        val expected = mapOf(
            4 to 0.30f, 14 to 0.30f, 6 to 0.30f,
            3 to 0.32f, 2 to 0.32f,
            0 to 0.35f, 15 to 0.35f,
            16 to 0.38f, 17 to 0.38f,
            5 to 0.50f,
            13 to 0.55f
        )
        expected.forEach { (cls, t) -> assertEquals("class $cls", t, PreciseSpatialDetector.getPerClassThreshold(cls), 0f) }
    }
}
