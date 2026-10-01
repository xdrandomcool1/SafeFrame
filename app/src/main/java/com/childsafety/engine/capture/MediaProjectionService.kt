package com.childsafety.engine.capture

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.childsafety.engine.ChildSafetyApplication
import com.childsafety.engine.MainActivity
import com.childsafety.engine.R
import com.childsafety.engine.logging.AppLogger
import com.childsafety.engine.metrics.PerformanceMonitor
import com.childsafety.engine.overlay.SafetyOverlayManager
import com.childsafety.engine.policy.ParentalProfile
import com.childsafety.engine.policy.PolicyEngine
import com.childsafety.engine.security.ParentalSecurityManager

enum class CaptureState {
    STOPPED,
    ACTIVE,
    PAUSED
}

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

        const val EXTRA_PARENT_PIN = "extra_parent_pin"
        const val EXTRA_RECOVERY_TOKEN = "extra_recovery_token"
        const val EXTRA_AUTH_TOKEN = "extra_auth_token"
        const val WAKE_LOCK_TAG = "SafeFrame:MediaProjectionServiceWakeLock"

        private val _isRunningFlow = kotlinx.coroutines.flow.MutableStateFlow(false)
        val isRunningFlow: kotlinx.coroutines.flow.StateFlow<Boolean> = _isRunningFlow

        var isServiceRunning = false
            internal set(value) {
                field = value
                _isRunningFlow.value = value
            }

        @Volatile
        var captureState: CaptureState = CaptureState.STOPPED
            internal set

        var activeOverlayManager: SafetyOverlayManager? = null
            internal set

        // Test hooks and pluggable authorization validators
        var pinValidator: ((String) -> Boolean)? = null
        var recoveryValidator: ((String) -> Boolean)? = null
        var authValidator: ((String) -> Boolean)? = null

        @Volatile
        var authorizedSessionToken: String? = null
            internal set

        fun generateStopAuthToken(): String {
            val token = java.util.UUID.randomUUID().toString()
            authorizedSessionToken = token
            return token
        }

        fun markStarting() {
            _isRunningFlow.value = true
        }

        fun createStopIntent(context: Context, pin: String): Intent {
            return Intent(context, MediaProjectionService::class.java).apply {
                action = ACTION_STOP
                putExtra(EXTRA_PARENT_PIN, pin)
            }
        }

        fun createStopIntentWithRecovery(context: Context, recoveryCode: String): Intent {
            return Intent(context, MediaProjectionService::class.java).apply {
                action = ACTION_STOP
                putExtra(EXTRA_RECOVERY_TOKEN, recoveryCode)
            }
        }

        fun createStopIntentWithAuthToken(context: Context, authToken: String): Intent {
            return Intent(context, MediaProjectionService::class.java).apply {
                action = ACTION_STOP
                putExtra(EXTRA_AUTH_TOKEN, authToken)
            }
        }
    }

    private var mediaProjection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    internal var virtualDisplay: VirtualDisplay? = null
    internal var imageReader: ImageReader? = null
    private var backgroundThread: HandlerThread? = null
    private var backgroundHandler: Handler? = null

    internal lateinit var overlayManager: SafetyOverlayManager
    private lateinit var policyEngine: PolicyEngine
    internal var frameProcessor: ScreenFrameProcessor? = null

    internal var wakeLock: PowerManager.WakeLock? = null
    internal var wakeLockAcquired = false
    internal var wakeLockReleased = false

    internal var screenStateReceiver: BroadcastReceiver? = null
    internal var lastRegisteredFilter: IntentFilter? = null

    var isStopSelfInvoked = false
        internal set
    var isForegroundStopped = false
        internal set

    val isWakeLockHeld: Boolean
        get() = wakeLockAcquired && !wakeLockReleased

    internal fun performStopSelf() {
        isStopSelfInvoked = true
        try {
            stopSelf()
        } catch (_: Exception) {}
    }

    internal fun performStopForeground() {
        isForegroundStopped = true
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {
            try {
                @Suppress("DEPRECATION")
                stopForeground(true)
            } catch (_: Exception) {}
        }
    }

    override fun onCreate() {
        super.onCreate()
        overlayManager = SafetyOverlayManager(this)
        policyEngine = PolicyEngine(ParentalProfile.STRICT)
        activeOverlayManager = overlayManager
        registerScreenStateReceiver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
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
                        acquireWakeLock()
                        startCapture(resultCode, resultData)
                        AppLogger.i("MediaProjectionService", "Started screen capture protection with profile: ${policyEngine.currentProfile.name}")
                    } catch (t: Throwable) {
                        AppLogger.e("MediaProjectionService", "Failed to start capture: ${t.message}", t)
                        stopCapture()
                        performStopSelf()
                    }
                } else {
                    AppLogger.e("MediaProjectionService", "Invalid resultCode ($resultCode) or null resultData")
                    performStopSelf()
                }
            }
            ACTION_STOP -> {
                if (verifyStopAuthorization(intent)) {
                    AppLogger.i("MediaProjectionService", "Authorized stop request verified. Stopping protection service.")
                    stopCapture()
                    performStopForeground()
                    performStopSelf()
                } else {
                    AppLogger.w("MediaProjectionService", "Unauthorized ACTION_STOP rejected! Valid parent PIN or auth token required.")
                }
            }
            ACTION_TEST_STACK -> {
                overlayManager.showTestStackedWindows()
            }
            ACTION_DISMISS_TEST_STACK -> {
                overlayManager.dismissAllOverlays()
            }
        }
        return START_STICKY
    }

    internal fun verifyStopAuthorization(intent: Intent?): Boolean {
        if (intent == null) return false

        val pin = intent.getStringExtra(EXTRA_PARENT_PIN)
        if (!pin.isNullOrEmpty()) {
            pinValidator?.let { return it(pin) }
            return try {
                val securityManager = ParentalSecurityManager(this)
                securityManager.verifyPin(pin)
            } catch (t: Throwable) {
                AppLogger.w("MediaProjectionService", "PIN verification error: ${t.message}")
                false
            }
        }

        val recoveryToken = intent.getStringExtra(EXTRA_RECOVERY_TOKEN)
        if (!recoveryToken.isNullOrEmpty()) {
            recoveryValidator?.let { return it(recoveryToken) }
            return try {
                val securityManager = ParentalSecurityManager(this)
                securityManager.verifyRecoveryCode(recoveryToken)
            } catch (t: Throwable) {
                AppLogger.w("MediaProjectionService", "Recovery token verification error: ${t.message}")
                false
            }
        }

        val authToken = intent.getStringExtra(EXTRA_AUTH_TOKEN)
        if (!authToken.isNullOrEmpty()) {
            authValidator?.let { return it(authToken) }
            val sessionToken = authorizedSessionToken
            return sessionToken != null && sessionToken == authToken
        }

        // Neither valid PIN, recovery code, nor auth token provided: Reject!
        return false
    }

    internal fun registerScreenStateReceiver() {
        if (screenStateReceiver == null) {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    when (intent?.action) {
                        Intent.ACTION_SCREEN_OFF -> {
                            AppLogger.i("MediaProjectionService", "Received SCREEN_OFF broadcast")
                            handleScreenOff()
                        }
                        Intent.ACTION_SCREEN_ON,
                        Intent.ACTION_USER_PRESENT -> {
                            AppLogger.i("MediaProjectionService", "Received ${intent.action} broadcast")
                            handleScreenOn()
                        }
                    }
                }
            }
            screenStateReceiver = receiver
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            lastRegisteredFilter = filter
            try {
                registerReceiver(receiver, filter)
                AppLogger.i("MediaProjectionService", "Dynamic screenStateReceiver registered")
            } catch (e: Exception) {
                AppLogger.w("MediaProjectionService", "Failed to register screenStateReceiver: ${e.message}")
            }
        }
    }

    internal fun unregisterScreenStateReceiver() {
        screenStateReceiver?.let {
            try {
                unregisterReceiver(it)
                AppLogger.i("MediaProjectionService", "ScreenStateReceiver unregistered")
            } catch (e: Exception) {
                AppLogger.w("MediaProjectionService", "Error unregistering receiver: ${e.message}")
            }
            screenStateReceiver = null
        }
    }

    @Synchronized
    internal fun handleScreenOff() {
        if (captureState == CaptureState.STOPPED) return
        captureState = CaptureState.PAUSED
        AppLogger.i("MediaProjectionService", "Screen OFF: pausing capture and detaching surface")

        // 1. Gracefully pause frame processor
        frameProcessor?.pause()

        // 2. Detach surface from VirtualDisplay to conserve battery & halt GPU composition
        try {
            virtualDisplay?.setSurface(null)
        } catch (e: Exception) {
            AppLogger.w("MediaProjectionService", "Error detaching surface: ${e.message}")
        }

        // 3. Clear active overlay masks via SafetyOverlayManager
        try {
            overlayManager.dismissAllOverlays()
        } catch (e: Exception) {
            AppLogger.w("MediaProjectionService", "Error clearing overlays: ${e.message}")
        }

        // 4. Update ongoing notification in shade to reflect standby mode
        updateNotification(statusText = "SafeFrame: Képernyő kikapcsolva (Készenlét)")
    }

    @Synchronized
    internal fun handleScreenOn() {
        if (captureState != CaptureState.PAUSED) return
        AppLogger.i("MediaProjectionService", "Screen ON / USER_PRESENT: resuming capture")

        // 1. Re-attach surface if virtualDisplay is still valid
        try {
            val surface = imageReader?.surface
            if (virtualDisplay != null && surface != null && surface.isValid) {
                virtualDisplay?.setSurface(surface)
            }
        } catch (e: Exception) {
            AppLogger.w("MediaProjectionService", "Error re-attaching surface: ${e.message}")
        }

        // 2. Resume frame processor
        frameProcessor?.resume()

        captureState = CaptureState.ACTIVE

        // 3. Update ongoing notification to active mode
        val activeText = try {
            getString(R.string.service_notification_text)
        } catch (e: Exception) {
            "Aktív valós idejű védelem"
        }
        updateNotification(statusText = activeText)
    }

    internal fun acquireWakeLock() {
        if (!wakeLockAcquired || wakeLockReleased) {
            wakeLockAcquired = true
            wakeLockReleased = false
            try {
                val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = powerManager?.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    WAKE_LOCK_TAG
                )?.apply {
                    setReferenceCounted(false)
                    acquire()
                }
                AppLogger.i("MediaProjectionService", "PARTIAL_WAKE_LOCK acquired")
            } catch (e: Exception) {
                AppLogger.w("MediaProjectionService", "Failed to acquire wake lock: ${e.message}")
            }
        }
    }

    internal fun releaseWakeLock() {
        wakeLockReleased = true
        try {
            wakeLock?.let {
                if (it.isHeld) {
                    it.release()
                    AppLogger.i("MediaProjectionService", "PARTIAL_WAKE_LOCK released")
                }
            }
        } catch (e: Exception) {
            AppLogger.w("MediaProjectionService", "Error releasing wake lock: ${e.message}")
        } finally {
            wakeLock = null
        }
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
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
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

    internal fun updateNotification(
        title: String? = null,
        statusText: String
    ) {
        try {
            val effectiveTitle = title ?: try {
                getString(R.string.service_notification_title)
            } catch (e: Exception) {
                "SafeFrame Gyermekvédelem"
            }

            val launchIntent = Intent(this, MainActivity::class.java)
            val pendingIntent = PendingIntent.getActivity(
                this,
                0,
                launchIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )

            val notification: Notification = NotificationCompat.Builder(this, ChildSafetyApplication.CHANNEL_ID)
                .setContentTitle(effectiveTitle)
                .setContentText(statusText)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentIntent(pendingIntent)
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build()

            val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            notificationManager?.notify(NOTIFICATION_ID, notification)
        } catch (e: Exception) {
            AppLogger.w("MediaProjectionService", "Error updating notification: ${e.message}")
        }
    }

    private fun startCapture(resultCode: Int, resultData: Intent) {
        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = projectionManager.getMediaProjection(resultCode, resultData) ?: run {
            android.util.Log.e("MediaProjectionService", "Failed to obtain MediaProjection instance!")
            performStopSelf()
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
                AppLogger.i("MediaProjectionService", "MediaProjection stopped by system (lock/screen-off). Maintaining persistent foreground service.")
                captureState = CaptureState.PAUSED
                frameProcessor?.pause()
                try {
                    virtualDisplay?.setSurface(null)
                } catch (e: Exception) {}
                try {
                    overlayManager.dismissAllOverlays()
                } catch (e: Exception) {}
                updateNotification(statusText = "SafeFrame: Képernyőzár készenlét (Védelem aktív)")
                // PERSISTENCE REQUIREMENT R2:
                // DO NOT CALL stopSelf()! Service and ongoing notification MUST remain active in notification shade.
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
            overlayManager = overlayManager
        )
        frameProcessor = processor

        // Create ImageReader at scaled capture resolution
        val reader = ImageReader.newInstance(
            processor.captureWidth,
            processor.captureHeight,
            PixelFormat.RGBA_8888,
            4
        )
        imageReader = reader
        reader.setOnImageAvailableListener(processor, handler)

        val displayCallback = object : VirtualDisplay.Callback() {
            override fun onPaused() {
                AppLogger.i("MediaProjectionService", "VirtualDisplay callback: paused")
                captureState = CaptureState.PAUSED
            }

            override fun onResumed() {
                AppLogger.i("MediaProjectionService", "VirtualDisplay callback: resumed")
                captureState = CaptureState.ACTIVE
            }

            override fun onStopped() {
                AppLogger.i("MediaProjectionService", "VirtualDisplay callback: stopped. Maintaining persistent foreground service.")
                captureState = CaptureState.PAUSED
                // DO NOT call stopSelf()!
            }
        }

        virtualDisplay = projection.createVirtualDisplay(
            "ChildSafetyVirtualDisplay",
            processor.captureWidth,
            processor.captureHeight,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            displayCallback,
            handler
        )
        captureState = CaptureState.ACTIVE
        android.util.Log.i("MediaProjectionService", "VirtualDisplay successfully created and capturing.")
    }

    internal fun stopCapture() {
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

        captureState = CaptureState.STOPPED
        isServiceRunning = false
        PerformanceMonitor.setEngineRunning(false)
    }

    override fun onDestroy() {
        activeOverlayManager = null
        unregisterScreenStateReceiver()
        releaseWakeLock()
        stopCapture()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

// Safe extensions for ScreenFrameProcessor lifecycle
internal fun ScreenFrameProcessor.pause() {
    try {
        javaClass.getMethod("pause").invoke(this)
    } catch (_: NoSuchMethodException) {}
}

internal fun ScreenFrameProcessor.resume() {
    try {
        javaClass.getMethod("resume").invoke(this)
    } catch (_: NoSuchMethodException) {}
}
