package com.childsafety.engine

import com.childsafety.engine.sync.ParentSyncService
import com.childsafety.engine.sync.SosBuzzSynth
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

class SosAlertTest {

    @Test
    fun alertSynthGeneratesLoudSeamlessFiveSecondAlertLoop() {
        assertEquals(44_100, SosBuzzSynth.SAMPLE_RATE)
        assertEquals(5_000L, SosBuzzSynth.ALERT_DURATION_MS)
        val pcm = SosBuzzSynth.generateBuzzLoopPcm()
        assertEquals(SosBuzzSynth.SAMPLE_RATE, pcm.size)

        var peak = 0
        var sum = 0.0
        var sq = 0.0
        for (s in pcm) {
            val v = s.toInt()
            val a = abs(v)
            if (a > peak) peak = a
            sum += v
            sq += v.toDouble() * v.toDouble()
        }
        val mean = sum / pcm.size
        val rms = sqrt(sq / pcm.size)

        assertTrue("peak should be near full scale (was $peak)", peak > 30_000)
        assertTrue("RMS should be extremely loud for phone speakers (was $rms)", rms > 20_000.0)
        assertTrue("DC offset should be negligible (was $mean)", abs(mean) < 5.0)

        // Seamless loop: step from last sample back to first should match a typical adjacent step.
        val wrapDelta = abs(pcm.first().toInt() - pcm.last().toInt())
        val maxStep = (1 until pcm.size).maxOf { abs(pcm[it].toInt() - pcm[it - 1].toInt()) }
        assertTrue("loop wrap ($wrapDelta) should not click worse than max intra-loop step ($maxStep)", wrapDelta <= maxStep)
    }

    @Test
    fun bundledSosWavResourceMatchesSynthOutputExactly() {
        val expected = SosBuzzSynth.encodeWavBytes()
        assertEquals("RIFF", String(expected, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(expected, 8, 4, Charsets.US_ASCII))
        assertEquals(44 + SosBuzzSynth.SAMPLE_RATE * 2, expected.size)

        val wavFile = File("android-resources/res/raw/sf_sos_alert.wav")
        assertTrue("Bundled SOS WAV resource missing at ${wavFile.absolutePath}", wavFile.isFile)
        val actual = wavFile.readBytes()
        assertEquals("Bundled WAV size mismatch", expected.size, actual.size)
        // Verify WAV header matches byte-for-byte and PCM samples stay within ±1 LSB across platforms.
        assertArrayEquals("WAV header mismatch", expected.copyOfRange(0, 44), actual.copyOfRange(0, 44))
        var maxSampleDiff = 0
        for (i in 44 until expected.size step 2) {
            val e = (expected[i].toInt() and 0xFF) or (expected[i + 1].toInt() shl 8)
            val a = (actual[i].toInt() and 0xFF) or (actual[i + 1].toInt() shl 8)
            val diff = abs(e.toShort().toInt() - a.toShort().toInt())
            if (diff > maxSampleDiff) maxSampleDiff = diff
        }
        assertTrue("Bundled WAV drifted from synth (maxSampleDiff=$maxSampleDiff)", maxSampleDiff <= 1)
    }

    @Test
    fun parentBackgroundPollIntervalStaysWithinRelayRateLimit() {
        assertEquals(5_000L, ParentSyncService.pollIntervalMs(0))
        assertEquals(5_000L, ParentSyncService.pollIntervalMs(1))
        assertEquals(6_000L, ParentSyncService.pollIntervalMs(2))
        assertEquals(24_000L, ParentSyncService.pollIntervalMs(8))
        for (families in 1..8) {
            val interval = ParentSyncService.pollIntervalMs(families)
            // Each pull does 2 HTTP requests per family; stay well under the relay's 120 req/min cap.
            val reqsPerMin = families * 2.0 * (60_000.0 / interval)
            assertTrue("families=$families interval=$interval -> $reqsPerMin req/min", reqsPerMin <= 60.0)
        }
    }
}
