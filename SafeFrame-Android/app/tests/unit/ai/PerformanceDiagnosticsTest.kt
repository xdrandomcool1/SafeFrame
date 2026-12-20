package com.childsafety.engine

import com.childsafety.engine.metrics.NativeEngineStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class PerformanceDiagnosticsTest {
    @Test
    fun nativeStateMappingKeepsFallbackReasonsDistinct() {
        assertEquals(
            NativeEngineStatus.ACTIVE,
            NativeEngineStatus.of(isAvailable = true, disabledByCrashBreaker = false, enabled = true)
        )
        assertEquals(
            NativeEngineStatus.CRASH_BREAKER,
            NativeEngineStatus.of(isAvailable = true, disabledByCrashBreaker = true, enabled = false)
        )
        assertEquals(
            NativeEngineStatus.UNAVAILABLE,
            NativeEngineStatus.of(isAvailable = false, disabledByCrashBreaker = false, enabled = false)
        )
        assertEquals(
            NativeEngineStatus.FALLBACK,
            NativeEngineStatus.of(isAvailable = true, disabledByCrashBreaker = false, enabled = false)
        )
    }

    @Test
    fun reportTokensAreStableAndUnique() {
        assertEquals(
            setOf("rust-active", "kotlin-crash-breaker", "kotlin-unavailable", "kotlin-fallback"),
            NativeEngineStatus.values().map { it.wire }.toSet()
        )
    }
}
