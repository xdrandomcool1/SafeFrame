package com.childsafety.engine

import com.childsafety.engine.nativebridge.SafeFrameNative
import com.childsafety.engine.text.TextNormalizer
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The Rust normalizer runs on phones, the Kotlin one is the fallback: every character must be
 * treated the same way, or a symbol or number glued to a word gets past one of the engines.
 */
class TextNormalizerParityTest {

    private companion object {
        /** Non-spacing in the JDK's Unicode 13, spacing marks from Unicode 14 (the Rust tables). */
        val RECLASSIFIED = setOf(0x1734, 0x1171E)
    }

    @Test
    fun everyAssignedCharacterIsNormalizedTheSameByBothEngines() {
        org.junit.Assume.assumeTrue(SafeFrameNative.enabled)
        val differences = ArrayList<String>()
        var count = 0
        for (cp in 0x20..0x2FFFF) {
            // Unassigned code points differ only by the Unicode version of the JDK and the crate.
            if (cp in 0xD800..0xDFFF || Character.getType(cp) == Character.UNASSIGNED.toInt()) continue
            if (cp in RECLASSIFIED) continue
            val ch = String(Character.toChars(cp))
            val input = "ab${ch}cd $ch$ch 1$ch"
            val rust = TextNormalizer.normalize(input)
            SafeFrameNative.bypassForBenchmark = true
            val kotlin = try {
                TextNormalizer.normalize(input)
            } finally {
                SafeFrameNative.bypassForBenchmark = false
            }
            if (kotlin != rust) {
                count++
                if (differences.size < 20) differences.add("U+%04X kotlin='%s' rust='%s'".format(cp, kotlin, rust))
            }
        }
        assertEquals(differences.joinToString("\n"), 0, count)
    }
}
