package com.childsafety.engine

import com.childsafety.engine.family.ChildLocation
import com.childsafety.engine.family.ChildLocation.Motion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Same speed bands as the iOS app (SafeFrameKit ChildLocation). */
class ChildLocationTest {
    private fun at(speed: Double) = ChildLocation(47.5, 19.0, 10.0, speed, 0)

    @Test fun speedBands() {
        assertNull(at(-1.0).kmh)
        assertEquals(Motion.UNKNOWN, at(-1.0).motion)
        assertEquals(Motion.STILL, at(0.3).motion)
        assertEquals(Motion.WALKING, at(1.4).motion)   // 5 km/h
        assertEquals(Motion.CYCLING, at(5.0).motion)   // 18 km/h
        assertEquals(18, at(5.0).kmh)
        assertEquals(Motion.VEHICLE, at(14.0).motion)  // 50 km/h
    }

    @Test fun outOfRangeIsInvalid() {
        assertFalse(ChildLocation(123.0, 19.0, 5.0, 0.0, 0).isValid)
        assertFalse(ChildLocation(47.0, 19.0, -1.0, 0.0, 0).isValid)
        assertFalse(ChildLocation(Double.NaN, 19.0, 5.0, 0.0, 0).isValid)
    }
}
