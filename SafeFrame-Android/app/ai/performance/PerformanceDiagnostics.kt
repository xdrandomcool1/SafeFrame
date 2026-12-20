package com.childsafety.engine.metrics

import com.childsafety.engine.nativebridge.SafeFrameNative

/**
 * Privacy-safe execution state shared by the performance screen and the copied support report.
 * It contains no package names, device identifiers, images or detection content.
 */
enum class NativeEngineStatus(val wire: String) {
    ACTIVE("rust-active"),
    CRASH_BREAKER("kotlin-crash-breaker"),
    UNAVAILABLE("kotlin-unavailable"),
    FALLBACK("kotlin-fallback");

    companion object {
        /** Pure mapping, unit-tested independently of Android and JNI loading. */
        fun of(isAvailable: Boolean, disabledByCrashBreaker: Boolean, enabled: Boolean): NativeEngineStatus = when {
            disabledByCrashBreaker -> CRASH_BREAKER
            !isAvailable -> UNAVAILABLE
            enabled -> ACTIVE
            else -> FALLBACK
        }

        fun current(): NativeEngineStatus = of(
            isAvailable = SafeFrameNative.isAvailable,
            disabledByCrashBreaker = SafeFrameNative.disabledByCrashBreaker,
            enabled = SafeFrameNative.enabled
        )
    }
}
