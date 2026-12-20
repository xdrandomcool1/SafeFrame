package com.childsafety.engine.capture

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.childsafety.engine.ChildSafetyApplication
import com.childsafety.engine.MainActivity
import com.childsafety.engine.R
import com.childsafety.engine.family.ScanFrequency
import com.childsafety.engine.logging.AppLogger
import com.childsafety.engine.metrics.PerformanceMonitor
import com.childsafety.engine.overlay.SafetyOverlayManager
import com.childsafety.engine.policy.ParentalProfile
import com.childsafety.engine.policy.PolicyEngine
import kotlin.math.roundToInt

class MediaProjectionService : Service() {

    companion object {
        const val ACTION_START = "com.childsafety.engine.action.START"
        const val ACTION_STOP = "com.childsafety.engine.action.STOP"
        const val EXTRA_RESULT_CODE = "extra_result_code"
        const val EXTRA_RESULT_DATA = "extra_result_data"
        const val ACTION_TEST_STACK = "com.childsafety.engine.action.TEST_STACK"
        const val ACTION_DISMISS_TEST_STACK = "com.childsafety.engine.action.DISMISS_TEST_STACK"
        const val EXTRA_PROFILE_ID = "extra_profile_id"
        private const val NOTIFICATION_ID = 1001
        /** 2.8.0 (idea 107): how often the ongoing notification text is refreshed. */
        private const val NOTIFICATION_UPDATE_MS = 30_000L
        /** Placeholder for a value the engine has not measured yet. */
        private const val UNKNOWN_VALUE = "–"
        /** 2.8.0 (idea 95): retry delays for the reminder after a system-ended capture. */
        private val REMIND_RETRY_DELAYS_MS = longArrayOf(30_000L, 120_000L)
        /** Shared main-looper handler for the reminder retries (holds no service reference). */
        private val retryHandler = Handler(android.os.Looper.getMainLooper())

        private val _isRunningFlow = kotlinx.coroutines.flow.MutableStateFlow(false)
        val isRunningFlow: kotlinx.coroutines.flow.StateFlow<Boolean> = _isRunningFlow

        var isServiceRunning = false
            private set(value) {
                field = value
                _isRunningFlow.value = value
            }

        var activeOverlayManager: SafetyOverlayManager? = null
            private set

        fun markStarting() {
            _isRunningFlow.value = true
        }
    }

    private var mediaProjection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var backgroundThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null

    private lateinit var overlayManager: SafetyOverlayManager
    private lateinit var policyEngine: PolicyEngine
    private var frameProcessor: ScreenFrameProcessor? = null

    private val screenReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    AppLogger.i("MediaProjectionService", "Screen OFF: pausing frame processing to save battery")
                    frameProcessor?.isPaused = true
                    // 2.8.0 (idea 55/56): with the screen off there is nothing to capture, so the
                    // partial wake lock is let go instead of keeping the CPU awake for a black
                    // surface (and instead of a 24 h timeout that silently expires mid-run).
                    releaseWakeLock()
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    AppLogger.i("MediaProjectionService", "Screen ON: resuming frame processing")
                    frameProcessor?.isPaused = false
                    acquireWakeLock()
                }
            }
        }
    }

    private var wakeLock: android.os.PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        com.childsafety.engine.family.FamilyStore.init(this)
        overlayManager = SafetyOverlayManager(this)
        policyEngine = PolicyEngine(ParentalProfile.STRICT)
        activeOverlayManager = overlayManager

        // WakeLock to prevent aggressive OEM (Xiaomi/Samsung) background process kill while the
        // phone is actually in use. Not reference counted, so acquire/release are idempotent; the
        // lock is taken in startCapture() and on every screen-on, and released on screen-off and
        // in onDestroy(), so it is never held without a matching release. MediaProjection capture
        // is meaningless with the screen off: the compositor produces black frames and the
        // detector finds nothing, so holding the CPU awake then only burns battery.
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            wakeLock = pm?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "SafeFrame::ServiceWakeLock")?.apply {
                setReferenceCounted(false)
            }
        } catch (e: Exception) {
            AppLogger.w("MediaProjectionService", "Failed creating WakeLock: ${e.message}")
        }

        val filter = android.content.IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        registerReceiver(screenReceiver, filter)
    }

    /** Acquires the partial wake lock only while the screen is interactive (idea 55/56). */
    private fun acquireWakeLock() {
        val lock = wakeLock ?: return
        // Nothing to keep awake before the capture is up: a service that failed to start must not
        // hold a wake lock until the next screen event.
        if (frameProcessor == null) return
        if ((getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)?.isInteractive != true) return
        try {
            // No timeout on purpose: a timeout is exactly the silent expiry this replaces. The
            // lock cannot outlive the process, and screen-off / onDestroy always release it.
            if (!lock.isHeld) lock.acquire()
        } catch (e: Exception) {
            AppLogger.w("MediaProjectionService", "Failed acquiring WakeLock: ${e.message}")
        }
    }

    private fun releaseWakeLock() {
        val lock = wakeLock ?: return
        try {
            if (lock.isHeld) lock.release()
        } catch (e: Exception) {
            // Ignore a release racing the system taking the lock away
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                stopRequested = false
                ProtectionController.cancelReminder(this)
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
                val resultData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
                }
                val profileId = intent.getStringExtra(EXTRA_PROFILE_ID)

                profileId?.let { id ->
                    ParentalProfile.ALL_PROFILES.firstOrNull { it.id == id }?.let {
                        policyEngine.currentProfile = it
                    }
                }

                if (resultCode != 0 && resultData != null) {
                    try {
                        // A second grant while capture is already up: release the old projection,
                        // display, reader and processor first — startCapture would overwrite them.
                        if (isServiceRunning) stopCapture()
                        startForegroundWithNotification()
                        startCapture(resultCode, resultData)
                        AppLogger.i("MediaProjectionService", "Started screen capture protection with profile: ${policyEngine.currentProfile.name}")
                    } catch (t: Throwable) {
                        AppLogger.e("MediaProjectionService", "Failed to start capture: ${t.message}", t)
                        stopCapture()
                        stopSelf()
                    }
                } else {
                    AppLogger.e("MediaProjectionService", "Invalid resultCode ($resultCode) or null resultData")
                    stopSelf()
                }
            }
            ACTION_STOP -> {
                stopRequested = true
                AppLogger.i("MediaProjectionService", "Stopping protection service")
                stopCapture()
                stopSelf()
            }
            ACTION_TEST_STACK -> {
                overlayManager.showTestStackedWindows()
            }
            ACTION_DISMISS_TEST_STACK -> {
                overlayManager.dismissAllOverlays()
            }
            else -> if (!isServiceRunning) {
                // A restart without the user's screen-capture grant cannot capture anything:
                // ask the child's phone to allow it again instead of running an empty service.
                ProtectionController.remindIfNeeded(this)
                stopSelf()
            }
        }
        // The capture grant is single-use, so a system restart could not resume capturing.
        return START_NOT_STICKY
    }

    private fun startForegroundWithNotification() {
        ChildSafetyApplication.ensureChannel(this)

        val notification = buildNotification()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        isServiceRunning = true
        PerformanceMonitor.setEngineRunning(true)
    }

    private fun buildNotification(): Notification {
        val launchIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, ChildSafetyApplication.CHANNEL_ID)
            .setContentTitle(getString(R.string.service_notification_title))
            .setContentText(stateText() ?: getString(R.string.service_notification_text))
            .setSmallIcon(R.drawable.ic_stat_safeframe)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    /**
     * 2.8.0 (idea 107): the ongoing notification says what the engine is actually doing: how often
     * the parent asked it to look, how many tiles the last analysed frame used (and how many the
     * thermal guard allows) and the battery temperature. Null until the first frame is measured, so
     * the plain text shows meanwhile.
     */
    private fun stateText(): String? {
        val metrics = PerformanceMonitor.metrics.value
        if (metrics.tilesUsed <= 0 && metrics.batteryTempC <= 0f) return null
        val frequency = com.childsafety.engine.family.FamilyStore.state.value.protection.frequency
        // The same labels the parent picked on the AI protection screen (strings.xml).
        val frequencyLabel = getString(
            when (frequency) {
                ScanFrequency.REALTIME -> R.string.ai_freq_realtime
                ScanFrequency.BALANCED -> R.string.ai_freq_balanced
                ScanFrequency.SAVER -> R.string.ai_freq_saver
                ScanFrequency.LOW -> R.string.ai_freq_low
            }
        )
        val tiles = if (metrics.tilesUsed > 0) "${metrics.tilesUsed}/${metrics.tilesAllowed}" else UNKNOWN_VALUE
        val temperature = if (metrics.batteryTempC > 0f) "${metrics.batteryTempC.roundToInt()} °C" else UNKNOWN_VALUE
        return getString(R.string.service_notification_state, frequencyLabel, tiles, temperature)
    }

    /**
     * Refreshes the notification text at most every [NOTIFICATION_UPDATE_MS] on the capture
     * background thread. Never per frame: the metrics snapshot changes every minute at most.
     */
    private val notificationUpdater = object : Runnable {
        override fun run() {
            if (!notificationUpdatesActive) return
            try {
                androidx.core.app.NotificationManagerCompat.from(this@MediaProjectionService)
                    .notify(NOTIFICATION_ID, buildNotification())
            } catch (e: Exception) {
                // No notification permission: the foreground notification is already up.
            }
            // Re-posts only while the capture is still up, so a stopped service leaves no timer.
            if (notificationUpdatesActive) backgroundHandler?.postDelayed(this, NOTIFICATION_UPDATE_MS)
        }
    }

    // Set false in stopCapture() before the background thread is quit, so an update already
    // running cannot schedule itself again onto a dead handler.
    @Volatile
    private var notificationUpdatesActive = false

    private fun startCapture(resultCode: Int, resultData: Intent) {
        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = projectionManager.getMediaProjection(resultCode, resultData) ?: run {
            stopSelf()
            return
        }
        mediaProjection = projection

        // Background thread for ImageReader callbacks
        val thread = HandlerThread("ScreenCaptureCallbackThread").apply { start() }
        backgroundThread = thread
        val handler = Handler(thread.looper)
        backgroundHandler = handler

        // CRITICAL FOR ANDROID 14+ (API 34):
        // Must register MediaProjection.Callback BEFORE calling createVirtualDisplay()
        val callback = object : MediaProjection.Callback() {
            override fun onStop() {
                // The system ended the capture ("Stop sharing", another app took the projection,
                // or the OS revoked it). The virtual display is dead, so tear down instead of
                // pretending to protect, tell the parent, and ask the child to allow it again.
                if (stopRequested) return
                mainHandler.post { onCaptureEndedBySystem() }
            }
        }
        projectionCallback = callback
        projection.registerCallback(callback, handler)

        // 3.6.0 / 3.6.3: size the capture surface from the real physical display dimensions
        // (WindowManager.maximumWindowMetrics on API 30+, Display.getRealSize fallback on API 29)
        // so the mirrored display fills the full capture width and plates align pixel-accurately.
        val displayMetrics = resources.displayMetrics
        var width = 0
        var height = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val bounds = (getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager)
                    ?.maximumWindowMetrics?.bounds
                if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                    width = bounds.width()
                    height = bounds.height()
                }
            } catch (_: Exception) {
            }
        }
        if (width <= 0 || height <= 0) {
            val realSize = android.graphics.Point(displayMetrics.widthPixels, displayMetrics.heightPixels)
            try {
                @Suppress("DEPRECATION")
                (getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)
                    ?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
                    ?.getRealSize(realSize)
            } catch (_: Exception) {
            }
            width = if (realSize.x > 0) realSize.x else displayMetrics.widthPixels
            height = if (realSize.y > 0) realSize.y else displayMetrics.heightPixels
        }
        val density = displayMetrics.densityDpi

        // Attach overlay window
        overlayManager.attach()

        // Frame processor
        val processor = ScreenFrameProcessor(
            context = this,
            screenWidth = width,
            screenHeight = height,
            densityDpi = density,
            policyEngine = policyEngine,
            overlayManager = overlayManager,
            captureHandler = handler
        )
        frameProcessor = processor

        // Create ImageReader with a depth of 3 (2.8.0, idea 35: was 4). The processor already
        // drops a frame when one is in flight (acquireLatestImage + isProcessing), so one queued
        // frame is all that is ever useful; 3 buffers is 3 x capture size instead of 4 x, and
        // still leaves one for the compositor while the current one is read and one is queued.
        val reader = ImageReader.newInstance(
            processor.captureWidth,
            processor.captureHeight,
            PixelFormat.RGBA_8888,
            3
        )
        imageReader = reader
        reader.setOnImageAvailableListener(processor, handler)

        virtualDisplay = projection.createVirtualDisplay(
            "ChildSafetyVirtualDisplay",
            processor.captureWidth,
            processor.captureHeight,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            handler
        )

        // Wake lock and the periodic notification refresh follow the screen: both only make sense
        // while the phone is in use (the screen receiver handles the transitions).
        acquireWakeLock()
        notificationUpdatesActive = true
        handler.postDelayed(notificationUpdater, NOTIFICATION_UPDATE_MS)
    }

    private val mainHandler = Handler(android.os.Looper.getMainLooper())

    // Set when SafeFrame itself stops capture (parent's "off", PIN-protected stop, wipe).
    @Volatile
    private var stopRequested = false

    private fun onCaptureEndedBySystem() {
        if (stopRequested || !isServiceRunning) return
        AppLogger.i("MediaProjectionService", "Capture ended by the system")
        stopCapture()
        val interactive = (getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)?.isInteractive == true
        if (ProtectionController.wanted()) {
            // Only a stop while the phone is in use is news for the parent (not a screen lock).
            if (interactive) {
                com.childsafety.engine.family.FamilyStore.recordSignal(
                    com.childsafety.engine.family.SignalCategory.SCREEN_PROTECTION_OFF,
                    com.childsafety.engine.family.Severity.HIGH
                )
            }
            // 2.8.0 / 3.7.10: immediately ensure the ongoing reminder is posted and, when the
            // screen is interactive & unlocked with overlay permission, prompt to resume capture.
            ProtectionController.ensureOrPrompt(this, autoLaunch = interactive, forceRemind = true)
            scheduleReminderRetries(applicationContext)
            // The signal and "not running" reach the parent now, not at the next 15-minute round.
            com.childsafety.engine.sync.FamilySync.syncNow()
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /**
     * Retries the "allow screen capture" reminder after a capture the system ended (idea 95).
     * The posted Runnables hold the application context and the shared handler, never the service
     * instance, so they cannot keep a stopped service alive. Each attempt is a no-op when the
     * protection came back meanwhile or the 10-minute limit in ProtectionController applies.
     */
    private fun scheduleReminderRetries(context: Context) {
        for (delayMs in REMIND_RETRY_DELAYS_MS) {
            retryHandler.postDelayed({
                runCatching { ProtectionController.remindIfNeeded(context) }
            }, delayMs)
        }
    }

    private fun stopCapture() {
        // The notification refresher and the wake lock die with the capture (they are tied to it).
        notificationUpdatesActive = false
        try {
            backgroundHandler?.removeCallbacks(notificationUpdater)
        } catch (e: Exception) {}
        releaseWakeLock()

        try {
            projectionCallback?.let { cb ->
                mediaProjection?.unregisterCallback(cb)
            }
        } catch (e: Exception) {
            // Ignore unregister callback error during shutdown
        }
        projectionCallback = null

        try {
            virtualDisplay?.release()
        } catch (e: Exception) {}
        virtualDisplay = null

        try {
            imageReader?.close()
        } catch (e: Exception) {}
        imageReader = null

        try {
            mediaProjection?.stop()
        } catch (e: Exception) {}
        mediaProjection = null

        try {
            frameProcessor?.release()
        } catch (e: Exception) {}
        frameProcessor = null
        // 3.6.1: a stop through this path is clean for the native crash breaker (idempotent).
        com.childsafety.engine.nativebridge.NativeCrashGuard.onCleanStop()

        try {
            overlayManager.detach()
        } catch (e: Exception) {}

        try {
            backgroundThread?.quitSafely()
        } catch (e: Exception) {}
        backgroundThread = null
        backgroundHandler = null

        isServiceRunning = false
        PerformanceMonitor.setEngineRunning(false)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 3.7.10: closing SafeFrame from recents keeps capture running. Arm a fast restart check in
        // case an aggressive OEM task killer tears the process down right after onTaskRemoved.
        if (!stopRequested && ProtectionController.wanted()) {
            com.childsafety.engine.service.ProtectionKeepAlive.scheduleImmediateRestart(applicationContext)
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        val unexpectedStop = !stopRequested && ProtectionController.wanted()
        activeOverlayManager = null
        try {
            unregisterReceiver(screenReceiver)
        } catch (e: Exception) {}
        // onDestroy can run without stopCapture() (or after it), so both release the lock; the
        // lock is not reference counted and isHeld is checked, so a second release is a no-op.
        releaseWakeLock()
        wakeLock = null
        stopCapture()
        if (unexpectedStop) {
            com.childsafety.engine.service.ProtectionKeepAlive.scheduleImmediateRestart(applicationContext)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
