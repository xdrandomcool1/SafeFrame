package com.childsafety.engine.sync

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.childsafety.engine.R
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure PCM synthesis for the parent's SOS alert sound — a deep, warm, drawn-out, yet unmistakably
 * noticeable 44.1 kHz harmonic two-note rising chime (D4 -> G4, 2.0 s loop). Smooth 55-60 ms
 * raised-cosine attacks and long natural exponential decay avoid startle/harshness while remaining
 * clear on smartphone speakers across a room and cutting through Do Not Disturb.
 * Kept free of Android framework imports so unit tests verify the waveform and bundled WAV asset.
 */
object SosBuzzSynth {
    const val SAMPLE_RATE = 44_100
    const val LOOP_DURATION_MS = 2_000
    const val ALERT_DURATION_MS = 5_000L

    private fun chimeNote(
        t: Double,
        startSec: Double,
        freqHz: Double,
        amp: Double,
        attackSec: Double,
        decaySec: Double
    ): Double {
        if (t < startSec) return 0.0
        val dt = t - startSec
        val attack = if (dt < attackSec) 0.5 * (1.0 - cos(PI * dt / attackSec)) else 1.0
        return amp * attack * exp(-dt / decaySec) * sin(2.0 * PI * freqHz * dt)
    }

    /**
     * Generates a seamlessly loopable 44.1 kHz 16-bit mono PCM deep warm chime buffer with clean
     * headroom (no clipping or harsh buzzer harmonics) and an exact zero-crossing loop boundary.
     */
    fun generateBuzzLoopPcm(sampleRate: Int = SAMPLE_RATE, durationMs: Int = LOOP_DURATION_MS): ShortArray {
        val count = ((sampleRate.toLong() * durationMs) / 1_000L).toInt().coerceAtLeast(1)
        val raw = DoubleArray(count)
        var mean = 0.0
        for (i in 0 until count) {
            val t = i.toDouble() / sampleRate.toDouble()
            // Deep, warm, drawn-out two-note rising chime (D4 -> G4) with gentle phone-speaker harmonic body.
            var sample =
                chimeNote(t, 0.030, 293.66, 1.00, 0.055, 0.55) +
                chimeNote(t, 0.030, 220.00, 0.25, 0.060, 0.52) +
                chimeNote(t, 0.030, 587.33, 0.22, 0.045, 0.28) +
                chimeNote(t, 0.420, 392.00, 1.00, 0.060, 0.68) +
                chimeNote(t, 0.420, 196.00, 0.22, 0.065, 0.65) +
                chimeNote(t, 0.420, 246.94, 0.15, 0.065, 0.58) +
                chimeNote(t, 0.420, 783.99, 0.14, 0.045, 0.16)

            // Smooth raised-cosine fade to exact silence before loop wrap so there is never a click.
            val fade = when {
                t >= 1.970 -> 0.0
                t > 1.720 -> 0.5 * (1.0 + cos(PI * (t - 1.720) / 0.250))
                else -> 1.0
            }
            sample *= fade
            raw[i] = sample
            mean += sample
        }
        mean /= count.toDouble()

        var peak = 0.0
        for (i in 0 until count) {
            val centered = raw[i] - mean
            raw[i] = centered
            val a = abs(centered)
            if (a > peak) peak = a
        }

        val scale = if (peak > 1e-9) (Short.MAX_VALUE * 0.82) / peak else 0.0
        return ShortArray(count) { i ->
            (raw[i] * scale).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    /** Encodes mono 16-bit PCM into a standard little-endian RIFF/WAVE byte array. */
    fun encodeWavBytes(pcm: ShortArray = generateBuzzLoopPcm(), sampleRate: Int = SAMPLE_RATE): ByteArray {
        val dataBytes = pcm.size * 2
        val out = ByteArrayOutputStream(44 + dataBytes)
        fun writeAscii(s: String) = s.forEach { out.write(it.code) }
        fun writeIntLe(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }
        fun writeShortLe(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }
        writeAscii("RIFF")
        writeIntLe(36 + dataBytes)
        writeAscii("WAVE")
        writeAscii("fmt ")
        writeIntLe(16)
        writeShortLe(1) // PCM
        writeShortLe(1) // mono
        writeIntLe(sampleRate)
        writeIntLe(sampleRate * 2) // byte rate
        writeShortLe(2) // block align
        writeShortLe(16) // bits per sample
        writeAscii("data")
        writeIntLe(dataBytes)
        for (s in pcm) writeShortLe(s.toInt())
        return out.toByteArray()
    }
}

/**
 * 3.7.1: Plays the 5-second unmistakable SOS alert on the parent's phone simultaneously across:
 * 1. Alarm stream ([AudioAttributes.USAGE_ALARM] — bypasses Do Not Disturb & routes to speaker)
 * 2. Media / app stream ([AudioAttributes.USAGE_MEDIA])
 * 3. Notification stream ([AudioAttributes.USAGE_NOTIFICATION])
 * together with continuous maximum-amplitude physical vibration ([VibrationAttributes.USAGE_ALARM]),
 * temporarily unmuting and raising each stream to maximum volume and restoring the original levels
 * afterwards.
 *
 * Each stream plays the bundled 44.1 kHz WAV asset ([R.raw.sf_sos_alert]) via [MediaPlayer], with
 * an automatic per-stream streaming [AudioTrack] (`MODE_STREAM`) fallback and a last-resort system
 * alarm [Ringtone] fallback so audio can never silently drop while vibration runs.
 */
object SosAlertPlayer {
    private val pcm: ShortArray by lazy { SosBuzzSynth.generateBuzzLoopPcm() }

    private val sessionLock = Object()
    private var playing = false
    private var stopRequested = false
    private var activeUntilElapsedMs = 0L
    private var activeThread: Thread? = null

    /** True while the 5-second SOS alarm is actively sounding/vibrating (read by parent widget). */
    val isPlaying: Boolean
        get() = synchronized(sessionLock) { playing && !stopRequested }

    private data class SavedStream(val volume: Int, val wasMuted: Boolean)

    private class StreamingTrackHandle(
        private val track: AudioTrack,
        private val stopFlag: AtomicBoolean,
        private val feeder: Thread
    ) {
        fun stopAndRelease() {
            stopFlag.set(true)
            runCatching { track.pause() }
            runCatching { track.flush() }
            runCatching { track.stop() }
            feeder.interrupt()
            runCatching { feeder.join(400L) }
            runCatching { track.release() }
        }
    }

    /**
     * Immediately starts (or extends) the 5-second alert on a high-priority worker thread while
     * holding a partial WakeLock, returning right away to the caller.
     */
    fun startAsync(context: Context, durationMs: Long = SosBuzzSynth.ALERT_DURATION_MS) {
        val app = context.applicationContext
        val ms = durationMs.coerceAtLeast(1_000L)
        val shouldLaunch = claimOrExtend(app, ms)
        if (!shouldLaunch) return
        val wakeLock = acquireWakeLock(app, ms + 4_000L)
        Thread({ runAlertSession(app, wakeLock) }, "SafeFrame-SosAlertAudio").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    /**
     * Immediately silences an active SOS alert (sound on all 3 streams + vibration) before the
     * 5-second window finishes, restoring saved stream volumes right away.
     */
    fun stopNow(context: Context) {
        val threadToWake: Thread?
        synchronized(sessionLock) {
            stopRequested = true
            activeUntilElapsedMs = 0L
            threadToWake = activeThread
            sessionLock.notifyAll()
        }
        threadToWake?.interrupt()
        stopVibration(context.applicationContext)
    }

    /**
     * Runs the 5-second alert synchronously until completion, or—if an alert is already playing—
     * waits until the active session (including any extension) finishes. Used by [SosAlertService]
     * so its foreground lifetime matches the exact alert duration without double-playing.
     */
    fun ensurePlayingAndAwait(context: Context, durationMs: Long = SosBuzzSynth.ALERT_DURATION_MS) {
        val app = context.applicationContext
        val ms = durationMs.coerceAtLeast(1_000L)
        val shouldRunHere = synchronized(sessionLock) {
            if (playing) {
                false
            } else {
                val deadline = SystemClock.elapsedRealtime() + ms
                if (deadline > activeUntilElapsedMs) activeUntilElapsedMs = deadline
                stopRequested = false
                playing = true
                true
            }
        }
        if (shouldRunHere) {
            val wakeLock = acquireWakeLock(app, ms + 4_000L)
            runAlertSession(app, wakeLock)
        } else {
            awaitFinished(60_000L)
        }
    }

    /** Synchronous entry point kept for callers that want to run directly on their own thread. */
    fun playBlocking(context: Context, durationMs: Long = SosBuzzSynth.ALERT_DURATION_MS) {
        val app = context.applicationContext
        val ms = durationMs.coerceAtLeast(1_000L)
        if (claimOrExtend(app, ms)) {
            val wakeLock = acquireWakeLock(app, ms + 4_000L)
            runAlertSession(app, wakeLock)
        } else {
            awaitFinished(60_000L)
        }
    }

    private fun claimOrExtend(app: Context, durationMs: Long): Boolean {
        val now = SystemClock.elapsedRealtime()
        val deadline = now + durationMs
        synchronized(sessionLock) {
            stopRequested = false
            if (deadline > activeUntilElapsedMs) activeUntilElapsedMs = deadline
            if (playing) {
                startContinuousVibration(app)
                return false
            }
            playing = true
            return true
        }
    }

    private fun awaitFinished(maxWaitMs: Long) {
        val stopAt = SystemClock.elapsedRealtime() + maxWaitMs
        synchronized(sessionLock) {
            while (playing) {
                val left = stopAt - SystemClock.elapsedRealtime()
                if (left <= 0L) break
                try {
                    sessionLock.wait(left.coerceAtMost(500L))
                } catch (_: InterruptedException) {
                    break
                }
            }
        }
    }

    private fun runAlertSession(app: Context, wakeLock: PowerManager.WakeLock?) {
        val audioManager = app.getSystemService(AudioManager::class.java)
        val savedVolumes = LinkedHashMap<Int, SavedStream>()
        val mediaPlayers = ArrayList<MediaPlayer>(3)
        val fallbackTracks = ArrayList<StreamingTrackHandle>(3)
        var fallbackRingtone: Ringtone? = null
        var focusRequest: AudioFocusRequest? = null
        var torchBlinker: TorchBlinkHandle? = null

        synchronized(sessionLock) { activeThread = Thread.currentThread() }
        try {
            if (audioManager != null) {
                focusRequest = requestAlarmFocus(audioManager)
                maximizeStreams(audioManager, savedVolumes)
            }

            // Play across Alarm, Media, and Notification streams with zero offset and balanced
            // gain so the warm chime stays clean (no comb-filter echo) while remaining audible
            // even if one or two streams are muted or Do Not Disturb is enabled.
            val streamSpecs = arrayOf(
                Triple(AudioAttributes.USAGE_ALARM, AudioAttributes.CONTENT_TYPE_SONIFICATION, 0.55f),
                Triple(AudioAttributes.USAGE_MEDIA, AudioAttributes.CONTENT_TYPE_MUSIC, 0.35f),
                Triple(AudioAttributes.USAGE_NOTIFICATION, AudioAttributes.CONTENT_TYPE_SONIFICATION, 0.35f)
            )
            for ((usage, contentType, gain) in streamSpecs) {
                if (synchronized(sessionLock) { stopRequested }) break
                val mp = startLoopingMediaPlayer(app, usage, contentType, gain)
                if (mp != null) {
                    mediaPlayers += mp
                } else {
                    val trackHandle = startStreamingAudioTrack(usage, contentType, gain)
                    if (trackHandle != null) fallbackTracks += trackHandle
                }
            }

            // Last-resort safety net: if both MediaPlayer and AudioTrack failed on every stream,
            // play the device's default alarm tone on USAGE_ALARM so the parent still hears sound.
            if (!synchronized(sessionLock) { stopRequested } && mediaPlayers.isEmpty() && fallbackTracks.isEmpty()) {
                fallbackRingtone = startFallbackRingtone(app)
            }

            if (!synchronized(sessionLock) { stopRequested }) {
                startContinuousVibration(app)
                torchBlinker = startTorchBlink(app)
            }

            synchronized(sessionLock) {
                while (!stopRequested) {
                    val remaining = activeUntilElapsedMs - SystemClock.elapsedRealtime()
                    if (remaining <= 0L) break
                    try {
                        sessionLock.wait(remaining.coerceAtMost(250L))
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            }
        } finally {
            mediaPlayers.forEach { mp ->
                runCatching { if (mp.isPlaying) mp.stop() }
                runCatching { mp.release() }
            }
            fallbackTracks.forEach { handle -> handle.stopAndRelease() }
            fallbackRingtone?.let { rt -> runCatching { rt.stop() } }
            torchBlinker?.stopAndTurnOff()
            stopVibration(app)
            if (audioManager != null) {
                restoreStreams(audioManager, savedVolumes)
                focusRequest?.let { req -> runCatching { audioManager.abandonAudioFocusRequest(req) } }
            }
            releaseWakeLock(wakeLock)
            synchronized(sessionLock) {
                playing = false
                stopRequested = false
                activeUntilElapsedMs = 0L
                activeThread = null
                sessionLock.notifyAll()
            }
            runCatching { com.childsafety.engine.widget.SafeFrameWidget.requestUpdate(app) }
        }
    }

    private fun maximizeStreams(audioManager: AudioManager, saved: MutableMap<Int, SavedStream>) {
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
                val target = ceil(max * 0.75).toInt().coerceIn(1, max)
                val muted = runCatching { audioManager.isStreamMute(stream) }.getOrDefault(false)
                if (max > 0 && (current < target || muted)) {
                    if (muted) {
                        runCatching { audioManager.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0) }
                    }
                    audioManager.setStreamVolume(stream, target, 0)
                    saved[stream] = SavedStream(current, muted)
                }
            }
        }
    }

    private fun restoreStreams(audioManager: AudioManager, saved: Map<Int, SavedStream>) {
        if (audioManager.isVolumeFixed) return
        for ((stream, prev) in saved) {
            runCatching { audioManager.setStreamVolume(stream, prev.volume, 0) }
            if (prev.wasMuted && prev.volume > 0) {
                runCatching { audioManager.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, 0) }
            }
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

    private fun startLoopingMediaPlayer(
        app: Context,
        usage: Int,
        contentType: Int,
        gain: Float
    ): MediaPlayer? {
        var mp: MediaPlayer? = null
        return runCatching {
            val attrs = AudioAttributes.Builder()
                .setUsage(usage)
                .setContentType(contentType)
                .build()
            mp = MediaPlayer().apply {
                setAudioAttributes(attrs)
                setWakeMode(app, PowerManager.PARTIAL_WAKE_LOCK)
                app.resources.openRawResourceFd(R.raw.sf_sos_alert).use { afd ->
                    setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                }
                isLooping = true
                val v = gain.coerceIn(0.1f, 1.0f)
                setVolume(v, v)
                prepare()
                start()
            }
            mp
        }.onFailure {
            runCatching { mp?.release() }
        }.getOrNull()
    }

    /**
     * Streaming [AudioTrack] fallback (`MODE_STREAM` at 44.1 kHz). Unlike `MODE_STATIC`, a
     * streaming track is immediately `STATE_INITIALIZED` on build and requires no `setLoopPoints`.
     */
    private fun startStreamingAudioTrack(
        usage: Int,
        contentType: Int,
        gain: Float
    ): StreamingTrackHandle? {
        var track: AudioTrack? = null
        return runCatching {
            val samples = pcm
            val minBuf = AudioTrack.getMinBufferSize(
                SosBuzzSynth.SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) return null
            val bufferBytes = maxOf(minBuf * 2, 16_384)
            val attrs = AudioAttributes.Builder()
                .setUsage(usage)
                .setContentType(contentType)
                .build()
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SosBuzzSynth.SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
            track = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            if (track!!.state != AudioTrack.STATE_INITIALIZED) {
                track!!.release()
                return null
            }
            track!!.setVolume(AudioTrack.getMaxVolume() * gain.coerceIn(0.1f, 1.0f))
            track!!.play()
            val stopFlag = AtomicBoolean(false)
            val activeTrack = track!!
            val feeder = Thread({
                var pos = 0
                val chunkSize = 2_048
                while (!stopFlag.get() && !Thread.currentThread().isInterrupted) {
                    val count = minOf(chunkSize, samples.size - pos)
                    val written = runCatching {
                        activeTrack.write(samples, pos, count, AudioTrack.WRITE_BLOCKING)
                    }.getOrDefault(-1)
                    if (written <= 0) break
                    pos = (pos + written) % samples.size
                }
            }, "SafeFrame-SosTrack-$usage").apply {
                isDaemon = true
                priority = Thread.MAX_PRIORITY
                start()
            }
            StreamingTrackHandle(activeTrack, stopFlag, feeder)
        }.onFailure {
            runCatching { track?.release() }
        }.getOrNull()
    }

    private fun startFallbackRingtone(app: Context): Ringtone? = runCatching {
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            ?: return null
        RingtoneManager.getRingtone(app, uri)?.apply {
            audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            isLooping = true
            play()
        }
    }.getOrNull()

    private fun vibrator(context: Context): Vibrator? = runCatching {
        if (Build.VERSION.SDK_INT >= 31) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }?.takeIf { it.hasVibrator() }
    }.getOrNull()

    /**
     * Gentle rhythmic double-pulse vibration synchronized with the 2.0 s two-note chime loop,
     * repeating smoothly until [stopVibration] cancels it after the 5-second alert window.
     */
    private fun startContinuousVibration(context: Context) {
        val v = vibrator(context) ?: return
        runCatching {
            val timings = longArrayOf(30L, 220L, 170L, 320L, 1_260L)
            val effect = if (v.hasAmplitudeControl()) {
                VibrationEffect.createWaveform(timings, intArrayOf(0, 150, 0, 190, 0), 0)
            } else {
                VibrationEffect.createWaveform(timings, 0)
            }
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

    private class TorchBlinkHandle(
        private val stopFlag: AtomicBoolean,
        private val worker: Thread,
        private val turnOff: () -> Unit
    ) {
        fun stopAndTurnOff() {
            stopFlag.set(true)
            worker.interrupt()
            runCatching { worker.join(400L) }
            runCatching { turnOff() }
        }
    }

    /**
     * Blinks the rear camera LED flashlight in a gentle double-flash rhythm synchronized with the
     * 2.0 s SOS chime. Best-effort: silently no-ops on devices without a rear flash or when the
     * camera is busy, and always guarantees the torch is switched off when stopped.
     */
    private fun startTorchBlink(context: Context): TorchBlinkHandle? {
        val cm = runCatching { context.getSystemService(CameraManager::class.java) }.getOrNull() ?: return null
        val cameraId = runCatching {
            var fallbackId: String? = null
            for (id in cm.cameraIdList) {
                val chars = cm.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                if (!hasFlash) continue
                if (fallbackId == null) fallbackId = id
                if (chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK) {
                    return@runCatching id
                }
            }
            fallbackId
        }.getOrNull() ?: return null

        val stopFlag = AtomicBoolean(false)
        val turnOff = { runCatching { cm.setTorchMode(cameraId, false) }; Unit }
        val pattern = arrayOf(
            true to 220L,
            false to 160L,
            true to 260L,
            false to 1_360L
        )
        val worker = Thread({
            try {
                var idx = 0
                while (!stopFlag.get() && !Thread.currentThread().isInterrupted) {
                    val (on, durationMs) = pattern[idx]
                    runCatching { cm.setTorchMode(cameraId, on) }
                    try {
                        Thread.sleep(durationMs)
                    } catch (_: InterruptedException) {
                        break
                    }
                    idx = (idx + 1) % pattern.size
                }
            } finally {
                turnOff()
            }
        }, "SafeFrame-SosTorch").apply {
            isDaemon = true
            start()
        }
        return TorchBlinkHandle(stopFlag, worker, turnOff)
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
