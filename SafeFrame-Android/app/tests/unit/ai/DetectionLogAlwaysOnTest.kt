package com.childsafety.engine

import com.childsafety.engine.telemetry.DetectionLog
import org.junit.Assert.assertTrue
import org.junit.Test

/** Owner requirement: detection telemetry has no user- or remote-facing off switch. */
class DetectionLogAlwaysOnTest {
    @Test
    fun recordingIsAlwaysEnabledAndHasNoDisableApi() {
        assertTrue(DetectionLog.enabled)
        assertTrue(DetectionLog::class.java.methods.none { it.name == "setEnabled" })
    }
}
