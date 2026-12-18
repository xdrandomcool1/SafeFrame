package com.childsafety.engine.sync

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tanh

/**
 * 3.7.0: Pure PCM synthesis for the parent's SOS alert sound — a raw, unmistakably loud continuous
 * vibration-like buzz (no melody, no siren sweep, just a plain heavy phone vibration sound). Kept
 * free of Android framework imports so unit tests verify the waveform directly.
 */
object SosBuzzSynth {
    const val SAMPLE_RATE = 22_050
    const val LOOP_DURATION_MS = 1_000
    const val ALERT_DURATION_MS = 5_000L

    /** Fundamental vibration motor frequency (Hz). Exact integer cycles per second → seamless loop. */
    private const val FUNDAMENTAL_HZ = 160.0

    /** Mechanical rattle modulation (Hz). Exact integer cycles per second → seamless loop. */
    private const val RATTLE_HZ = 20.0

    /**
     * Harmonic weights spanning the phone vibration fundamental (160 Hz) through the smartphone
     * micro-speaker's peak loudness band (480–2560 Hz).
     */
    private val HARMONICS = arrayOf(
        1 to 1.00,
        2 to 0.90,
        3 to 0.85,
        4 to 0.78,
        5 to 0.72,
        6 to 0.65,
        7 to 0.58,
        8 to 0.52,
        9 to 0.46,
        10 to 0.40,
        12 to 0.34,
        14 to 0.28,
        16 to 0.22
    )

    /**
     * Generates a seamlessly loopable 16-bit mono PCM buzz buffer normalized close to full scale
     * for maximum acoustic loudness on phone speakers.
     */
    fun generateBuzzLoopPcm(sampleRate: Int = SAMPLE_RATE, durationMs: Int = LOOP_DURATION_MS): ShortArray {
        val count = ((sampleRate.toLong() * durationMs) / 1_000L).toInt().coerceAtLeast(1)
        val raw = DoubleArray(count)
        val twoPi = 2.0 * PI
        var mean = 0.0
        for (i in 0 until count) {
            val t = i.toDouble() / sampleRate.toDouble()
            var sample = 0.0
            for ((harmonic, weight) in HARMONICS) {
                sample += weight * sin(twoPi * FUNDAMENTAL_HZ * harmonic * t)
            }
            // Subtle mechanical flutter gives the unmistakable "heavy phone buzzing" texture.
            val rattle = 0.84 + 0.16 * sin(twoPi * RATTLE_HZ * t)
            val shaped = tanh(0.62 * sample) * rattle
            raw[i] = shaped
            mean += shaped
        }
        mean /= count.toDouble()

        var peak = 0.0
        for (i in 0 until count) {
            val centered = raw[i] - mean
            raw[i] = centered
            val a = abs(centered)
            if (a > peak) peak = a
        }

        val scale = if (peak > 1e-9) (Short.MAX_VALUE * 0.98) / peak else 0.0
        return ShortArray(count) { i ->
            (raw[i] * scale).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }
}

/**
 * 3.7.0: Plays the 5-second unmistakable SOS alert on the parent's phone simultaneously across:
 * 1. Notification stream ([AudioAttributes.USAGE_NOTIFICATION])
 * 2. Media / app stream ([AudioAttributes.USAGE_MEDIA])
 * 3. Alarm stream ([AudioAttributes.USAGE_ALARM])
 * together with continuous maximum-amplitude physical vibration ([VibrationAttributes.USAGE_ALARM]),
 * temporarily raising each stream to maximum volume and restoring the original levels afterwards.
 *
 * Works both when the app is open and when woken in the background (with a short partial WakeLock).
 */
object SosAlertPlayer {
    private val pcm: ShortArray by lazy { SosBuzzSynth.generateBuzzLoopPcm() }

    private val sessionLock = Any()
    private var playing = false
    private var activeUntilElapsedMs = 0L

    /**
     * Runs the 5-second alert synchronously until completion (extending the window cleanly if a
     * second SOS arrives while already sounding, without corrupting the saved pre-SOS volumes).
     */
    fun playBlocking(context: Context, durationMs: Long = SosBuzzSynth.ALERT_DURATION_MS) {
        val app = context.applicationContext
        val now = SystemClock.elapsedRealtime()
        val deadline = now + durationMs.coerceAtLeast(1_000L)
        synchronized(sessionLock) {
            if (deadline > activeUntilElapsedMs) activeUntilElapsedMs = deadline
            if (playing) {
                // Already sounding: refresh vibration so the extended window keeps vibrating.
                startVibration(app, activeUntilElapsedMs - now)
                return
            }
            playing = true
        }

        val audioManager = app.getSystemService(AudioManager::class.java)
        val wakeLock = acquireWakeLock(app, durationMs + 3_000L)
        val savedVolumes = LinkedHashMap<Int, Int>()
        val tracks = ArrayList<AudioTrack>(3)
        var focusRequest: AudioFocusRequest? = null

        try {
            if (audioManager != null) {
                focusRequest = requestAlarmFocus(audioManager)
                maximizeStreams(audioManager, savedVolumes)
            }
            // Start all three audio streams simultaneously so muting any one (or two) cannot hide an SOS.
            createLoopingTrack(AudioAttributes.USAGE_ALARM, AudioAttributes.CONTENT_TYPE_SONIFICATION)?.let { tracks += it }
            createLoopingTrack(AudioAttributes.USAGE_MEDIA, AudioAttributes.CONTENT_TYPE_MUSIC)?.let { tracks += it }
            createLoopingTrack(AudioAttributes.USAGE_NOTIFICATION, AudioAttributes.CONTENT_TYPE_SONIFICATION)?.let { tracks += it }
            tracks.forEach { track -> runCatching { track.play() } }

            startVibration(app, durationMs)

            while (true) {
                val remaining = synchronized(sessionLock) { activeUntilElapsedMs - SystemClock.elapsedRealtime() }
                if (remaining <= 0L) break
                try {
                    Thread.sleep(remaining.coerceAtMost(250L))
                } catch (_: InterruptedException) {
                    break
                }
            }
        } finally {
            tracks.forEach { track ->
                runCatching { track.stop() }
                runCatching { track.release() }
            }
            stopVibration(app)
            if (audioManager != null) {
                restoreStreams(audioManager, savedVolumes)
                focusRequest?.let { req -> runCatching { audioManager.abandonAudioFocusRequest(req) } }
            }
            releaseWakeLock(wakeLock)
            synchronized(sessionLock) {
                playing = false
                activeUntilElapsedMs = 0L
            }
        }
    }

    private fun maximizeStreams(audioManager: AudioManager, saved: MutableMap<Int, Int>) {
        if (audioManager.isVolumeFixed) return
        val streams = intArrayOf(
            AudioManager.STREAM_ALARM,
            AudioManager.STREAM_MUSIC,
            AudioManager.STREAM_NOTIFICATION
        )
        for (stream in streams) {
            runCatching {
                val current = audioManager.getStreamVolume(stream)
                val max = audioManager.getStreamMaxVolume(stream)
                if (max > 0 && current < max) {
                    audioManager.setStreamVolume(stream, max, 0)
                    saved[stream] = current
                }
            }
        }
    }

    private fun restoreStreams(audioManager: AudioManager, saved: Map<Int, Int>) {
        if (audioManager.isVolumeFixed) return
        for ((stream, prev) in saved) {
            runCatching { audioManager.setStreamVolume(stream, prev, 0) }
        }
    }

    private fun requestAlarmFocus(audioManager: AudioManager): AudioFocusRequest? = runCatching {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attrs)
            .setWillPauseWhenDucked(false)
            .build()
        audioManager.requestAudioFocus(req)
        req
    }.getOrNull()

    private fun createLoopingTrack(usage: Int, contentType: Int): AudioTrack? = runCatching {
        val samples = pcm
        val bytes = samples.size * 2
        val attrs = AudioAttributes.Builder()
            .setUsage(usage)
            .setContentType(contentType)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SosBuzzSynth.SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val track = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(format)
            .setBufferSizeInBytes(bytes)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            return null
        }
        val written = track.write(samples, 0, samples.size)
        if (written <= 0) {
            track.release()
            return null
        }
        track.setLoopPoints(0, samples.size, -1)
        track.setVolume(AudioTrack.getMaxVolume())
        track
    }.getOrNull()

    private fun vibrator(context: Context): Vibrator? = runCatching {
        if (Build.VERSION.SDK_INT >= 31) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }?.takeIf { it.hasVibrator() }
    }.getOrNull()

    private fun startVibration(context: Context, durationMs: Long) {
        val v = vibrator(context) ?: return
        val ms = durationMs.coerceAtLeast(1_000L)
        runCatching {
            val amplitude = if (v.hasAmplitudeControl()) 255 else VibrationEffect.DEFAULT_AMPLITUDE
            val effect = VibrationEffect.createOneShot(ms, amplitude)
            if (Build.VERSION.SDK_INT >= 33) {
                val attrs = VibrationAttributes.Builder()
                    .setUsage(VibrationAttributes.USAGE_ALARM)
                    .build()
                v.vibrate(effect, attrs)
            } else {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                @Suppress("DEPRECATION")
                v.vibrate(effect, attrs)
            }
        }
    }

    private fun stopVibration(context: Context) {
        runCatching { vibrator(context)?.cancel() }
    }

    private fun acquireWakeLock(context: Context, timeoutMs: Long): PowerManager.WakeLock? = runCatching {
        val pm = context.getSystemService(PowerManager::class.java) ?: return null
        pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SafeFrame:SosAlert").apply {
            setReferenceCounted(false)
            acquire(timeoutMs)
        }
    }.getOrNull()

    private fun releaseWakeLock(wl: PowerManager.WakeLock?) {
        runCatching { if (wl?.isHeld == true) wl.release() }
    }
}
