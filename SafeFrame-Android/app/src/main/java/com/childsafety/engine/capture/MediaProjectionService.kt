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
import com.childsafety.engine.logging.AppLogger
import com.childsafety.engine.metrics.PerformanceMonitor
import com.childsafety.engine.overlay.SafetyOverlayManager
import com.childsafety.engine.policy.ParentalProfile
import com.childsafety.engine.policy.PolicyEngine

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
                    // Nothing is analysed while the screen is off: let the CPU sleep (2.6.0). The
                    // foreground service keeps the process alive; the wake lock never did that.
                    releaseWakeLock()
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    AppLogger.i("MediaProjectionService", "Screen ON: resuming frame processing")
                    acquireWakeLock()
                    frameProcessor?.isPaused = false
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

        // WakeLock while the screen is on, so OEM (Xiaomi/Samsung) power managers do not freeze the
        // analysis thread mid-use; released while the screen is off (2.6.0).
        acquireWakeLock()

        val filter = android.content.IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        registerReceiver(screenReceiver, filter)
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

        val launchIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification: Notification = NotificationCompat.Builder(this, ChildSafetyApplication.CHANNEL_ID)
            .setContentTitle(getString(R.string.service_notification_title))
            .setContentText(getString(R.string.service_notification_text))
            .setSmallIcon(R.drawable.ic_stat_safeframe)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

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

        val displayMetrics = resources.displayMetrics
        val width = displayMetrics.widthPixels
        val height = displayMetrics.heightPixels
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
            handler = handler,
            // Outside the watched apps nothing is composed into the capture (2.6.0).
            setCaptureAttached = { attached ->
                try { virtualDisplay?.setSurface(if (attached) imageReader?.surface else null) } catch (_: Exception) {}
            }
        )
        frameProcessor = processor

        // Create ImageReader with buffer depth of 4 (prevents buffer starvation or frame drop)
        val reader = ImageReader.newInstance(
            processor.captureWidth,
            processor.captureHeight,
            PixelFormat.RGBA_8888,
            4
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
    }

    private val mainHandler = Handler(android.os.Looper.getMainLooper())

    private fun acquireWakeLock() {
        try {
            val lock = wakeLock ?: (getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)
                ?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "SafeFrame::ServiceWakeLock")
                ?.apply { setReferenceCounted(false) }
            wakeLock = lock
            // Re-armed on every screen-on; a forgotten lock still ends after 4 hours.
            lock?.acquire(4 * 60 * 60 * 1000L)
        } catch (e: Exception) {
            AppLogger.w("MediaProjectionService", "Failed acquiring WakeLock: ${e.message}")
        }
    }

    private fun releaseWakeLock() {
        try { wakeLock?.let { if (it.isHeld) it.release() } } catch (_: Exception) {}
    }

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
            ProtectionController.remind(this)
            // The signal and "not running" reach the parent now, not at the next 15-minute round.
            com.childsafety.engine.sync.FamilySync.syncNow()
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopCapture() {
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

    override fun onDestroy() {
        activeOverlayManager = null
        try {
            unregisterReceiver(screenReceiver)
        } catch (e: Exception) {}
        try {
            wakeLock?.let {
                if (it.isHeld) it.release()
            }
        } catch (e: Exception) {}
        wakeLock = null
        stopCapture()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
