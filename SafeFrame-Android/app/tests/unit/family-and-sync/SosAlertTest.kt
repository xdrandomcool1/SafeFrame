package com.childsafety.engine

import com.childsafety.engine.sync.ParentSyncService
import com.childsafety.engine.sync.SosBuzzSynth
import com.childsafety.engine.sync.SosMapTiles
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

class SosAlertTest {

    @Test
    fun alertSynthGeneratesGentleNoticeableSeamlessAlertLoop() {
        assertEquals(44_100, SosBuzzSynth.SAMPLE_RATE)
        assertEquals(2_000, SosBuzzSynth.LOOP_DURATION_MS)
        assertEquals(5_000L, SosBuzzSynth.ALERT_DURATION_MS)
        val expectedSamples = (SosBuzzSynth.SAMPLE_RATE.toLong() * SosBuzzSynth.LOOP_DURATION_MS / 1_000L).toInt()
        val pcm = SosBuzzSynth.generateBuzzLoopPcm()
        assertEquals(expectedSamples, pcm.size)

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

        assertTrue("peak should stay clear without clipping (was $peak)", peak in 24_000..28_500)
        assertTrue("RMS should be gentle yet clearly audible (was $rms)", rms in 4_000.0..10_000.0)
        assertTrue("DC offset should be negligible (was $mean)", abs(mean) < 5.0)

        // Seamless loop: tail fades to silence so wrap-around produces zero click.
        val wrapDelta = abs(pcm.first().toInt() - pcm.last().toInt())
        assertTrue("loop wrap ($wrapDelta) should be click-free", wrapDelta <= 2)
    }

    @Test
    fun bundledSosWavResourceMatchesSynthOutputExactly() {
        val expected = SosBuzzSynth.encodeWavBytes()
        assertEquals("RIFF", String(expected, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(expected, 8, 4, Charsets.US_ASCII))
        val expectedSamples = (SosBuzzSynth.SAMPLE_RATE.toLong() * SosBuzzSynth.LOOP_DURATION_MS / 1_000L).toInt()
        assertEquals(44 + expectedSamples * 2, expected.size)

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

    @Test
    fun sosMapTileMathComputesValidOpenStreetMapSlippyTiles() {
        // Equator / prime meridian sits at the exact center of the tile grid at any zoom.
        val origin = SosMapTiles.latLonToTile(0.0, 0.0, zoom = 16)
        assertEquals(32_768.0, origin.x, 1e-6)
        assertEquals(32_768.0, origin.y, 1e-6)

        // Budapest (47.4979 N, 19.0402 E) at zoom 16 -> expected tile (36234, 22917).
        val bp = SosMapTiles.latLonToTile(47.4979, 19.0402, zoom = 16)
        assertEquals(36_234, bp.x.toInt())
        assertEquals(22_917, bp.y.toInt())
        assertEquals("https://tile.openstreetmap.org/16/36234/22917.png", SosMapTiles.tileUrl(16, 36_234, 22_917))

        // Wrap-around across the antimeridian stays in [0, 2^zoom).
        assertEquals(65_535, SosMapTiles.wrapTileX(-1, 16))
        assertEquals(0, SosMapTiles.wrapTileX(65_536, 16))
    }
}
