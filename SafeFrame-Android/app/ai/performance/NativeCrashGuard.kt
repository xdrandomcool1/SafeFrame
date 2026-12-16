package com.childsafety.engine.nativebridge

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.childsafety.engine.BuildConfig
import com.childsafety.engine.logging.AppLogger
import java.io.File

/**
 * 3.6.1: the app side of [NativeCrashBreaker] (GEMINI.md §34): the marker file, the platform's
 * exit reason, the 60 s "stable" timer and the hooks the process, the capture service and
 * `ScreenFrameProcessor` call. Every entry point swallows its own failures: the breaker must
 * never be the thing that stops the protection.
 *
 * Hooks:
 * - [onProcessStart]: first thing in `ChildSafetyApplication.onCreate`, before anything can call
 *   native code. A tripped breaker sets [SafeFrameNative.disableByCrashBreaker] for the process.
 * - [onEngineStart]: `ScreenFrameProcessor` construction (the capture pipeline opens a run).
 * - [onCleanStop]: `ScreenFrameProcessor.release` and `MediaProjectionService.stopCapture`.
 *
 * Writes happen a few times per run (start, +60 s, stop), never per frame.
 */
object NativeCrashGuard {

    /** In no-backup storage: a restored backup must never carry another phone's marker. */
    private const val MARKER_FILE = "native_crash_marker.txt"

    private var breaker: NativeCrashBreaker? = null
    private var decision: NativeCrashBreaker.Decision? = null
    private var logged = false

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }

    private val stableCheck = Runnable {
        synchronized(this) {
            try {
                breaker?.onStable()
            } catch (_: Throwable) {
            }
        }
    }

    /** Once per process, before any native call. Idempotent. */
    @Synchronized
    fun onProcessStart(context: Context) {
        if (breaker != null) return
        try {
            val app = context.applicationContext
            val b = NativeCrashBreaker(
                FileNativeCrashStore(File(app.noBackupFilesDir, MARKER_FILE)),
                { System.currentTimeMillis() },
                BuildConfig.VERSION_CODE.toLong()
            )
            breaker = b
            val exit = previousExit(app)
            val d = b.onProcessStart(exit.first, exit.second)
            decision = d
            if (d.disabled) SafeFrameNative.disableByCrashBreaker()
            scheduleStableCheck()
        } catch (_: Throwable) {
            // No marker this run: the engine stays as SafeFrameNative decided at load.
        }
    }

    /**
     * One `[METRIC] [PerfMetrics]` line (numbers only, AGENTS.md rule 5) when the engine is off
     * in this process; called after `AppLogger.init` so it reaches the log file.
     */
    fun logDecisionOnce() {
        val d = synchronized(this) {
            if (logged) return
            logged = true
            decision
        } ?: return
        if (!d.disabled) return
        val minutesLeft = ((d.disabledUntilMs - System.currentTimeMillis()) / 60_000L).coerceAtLeast(0L)
        val reason = if (d.justTripped) {
            "${NativeCrashBreaker.TRIP_AFTER} korai leállás egymás után"
        } else {
            "hűtés"
        }
        try {
            AppLogger.metric(
                "PerfMetrics",
                "Natív motor: ki ($reason), Kotlin út; vissza: $minutesLeft perc múlva vagy új verzióval"
            )
        } catch (_: Throwable) {
        }
    }

    /** The capture pipeline started: a new run for the 60 s rule. */
    @Synchronized
    fun onEngineStart() {
        val b = breaker ?: return
        try {
            b.onEngineStart()
            scheduleStableCheck()
        } catch (_: Throwable) {
        }
    }

    /** A clean stop of the capture pipeline. Idempotent and cheap when already closed. */
    @Synchronized
    fun onCleanStop() {
        val b = breaker ?: return
        try {
            mainHandler.removeCallbacks(stableCheck)
            b.onCleanStop()
        } catch (_: Throwable) {
        }
    }

    private fun scheduleStableCheck() {
        mainHandler.removeCallbacks(stableCheck)
        // A little past the limit, so the breaker's own "alive long enough" check passes.
        mainHandler.postDelayed(stableCheck, NativeCrashBreaker.STABLE_AFTER_MS + 1_000L)
    }

    /**
     * Why the app's previous main process ended (Android 11+). Only the most recent record of the
     * main process is looked at; the breaker ignores it when it is older than the previous run.
     */
    private fun previousExit(context: Context): Pair<NativeCrashBreaker.PreviousExit, Long> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return NativeCrashBreaker.PreviousExit.UNKNOWN to 0L
        return try {
            val am = context.getSystemService(ActivityManager::class.java)
                ?: return NativeCrashBreaker.PreviousExit.UNKNOWN to 0L
            val info = am.getHistoricalProcessExitReasons(context.packageName, 0, 8)
                .firstOrNull { it.processName == context.packageName }
                ?: return NativeCrashBreaker.PreviousExit.UNKNOWN to 0L
            val exit = if (info.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) {
                NativeCrashBreaker.PreviousExit.NATIVE_CRASH
            } else {
                NativeCrashBreaker.PreviousExit.OTHER
            }
            exit to info.timestamp
        } catch (_: Throwable) {
            NativeCrashBreaker.PreviousExit.UNKNOWN to 0L
        }
    }
}

/**
 * The marker as one line in a file; written to a temporary file and renamed, so a crash during
 * the write leaves the old marker or the new one, never half of one. A write survives the
 * process dying right after it (the page cache belongs to the kernel). Never throws.
 */
class FileNativeCrashStore(private val file: File) : NativeCrashStore {
    override fun load(): String? = try {
        if (file.isFile && file.length() in 1L..MAX_BYTES) file.readText(Charsets.US_ASCII) else null
    } catch (_: Throwable) {
        null
    }

    override fun save(raw: String) {
        try {
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(raw, Charsets.US_ASCII)
            if (!tmp.renameTo(file)) {
                file.writeText(raw, Charsets.US_ASCII)
                tmp.delete()
            }
        } catch (_: Throwable) {
        }
    }

    private companion object {
        const val MAX_BYTES = 256L
    }
}
