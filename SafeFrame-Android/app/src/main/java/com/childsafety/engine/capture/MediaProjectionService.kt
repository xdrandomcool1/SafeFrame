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
import android.os.PowerManager
import android.view.Surface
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
        /** Buffer depth for ImageReader (1 active + 1 queued + 1 compositor). */
        private const val IMAGE_READER_MAX_IMAGES = 3
        /** Lightweight foreground-app poll while the surface is detached for an unwatched app. */
        private const val GATED_OUT_WATCH_MS = ForegroundAppTracker.DETACHED_POLL_MS
        /** One-shot watchdog after re-attaching the VirtualDisplay surface (`null -> surface`). */
        private const val REATTACH_WATCHDOG_MS = 200L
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
    private var surfaceController: CaptureSurfaceController? = null

    private lateinit var overlayManager: SafetyOverlayManager
    private lateinit var policyEngine: PolicyEngine
    private var frameProcessor: ScreenFrameProcessor? = null

    private val screenReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            try {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        AppLogger.i("MediaProjectionService", "Screen OFF: pausing frame processing and detaching surface")
                        frameProcessor?.isPaused = true
                        // 2.8.0 (idea 55/56): with the screen off there is nothing to capture, so the
                        // partial wake lock is let go instead of keeping the CPU awake for a black
                        // surface (and instead of a 24 h timeout that silently expires mid-run).
                        releaseWakeLock()
                        postToCapture {
                            stopGatedOutWatcher()
                            cancelReattachWatchdog()
                            surfaceController?.setScreenOff(true)
                        }
                    }
                    Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                        AppLogger.i("MediaProjectionService", "Screen ON: resuming frame processing and restoring surface")
                        frameProcessor?.isPaused = false
                        acquireWakeLock()
                        postToCapture {
                            val ctrl = surfaceController ?: return@postToCapture
                            val tr = ctrl.setScreenOff(false)
                            handleSurfaceTransition(tr)
                            if (ctrl.gatedOut && !ctrl.attached) {
                                scheduleGatedOutWatcher()
                            }
                        }
                    }
                    PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED -> {
                        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                        val idle = pm?.isDeviceIdleMode == true || pm?.isInteractive == false
                        postToCapture {
                            val ctrl = surfaceController ?: return@postToCapture
                            val tr = ctrl.setDeviceIdle(idle)
                            handleSurfaceTransition(tr)
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        try {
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
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SafeFrame::ServiceWakeLock")?.apply {
                    setReferenceCounted(false)
                }
            } catch (t: Throwable) {
                AppLogger.w("MediaProjectionService", "Failed creating WakeLock: ${t.message}")
            }

            val filter = android.content.IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
            }
            registerReceiver(screenReceiver, filter)
        } catch (t: Throwable) {
            AppLogger.e("MediaProjectionService", "Failed in onCreate: ${t.message}", t)
        }
    }

    private fun isScreenInteractive(): Boolean = try {
        (getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive == true
    } catch (_: Throwable) {
        true
    }

    /** Acquires the partial wake lock only while the screen is interactive (idea 55/56). */
    private fun acquireWakeLock() {
        val lock = wakeLock ?: return
        // Nothing to keep awake before the capture is up: a service that failed to start must not
        // hold a wake lock until the next screen event.
        if (frameProcessor == null) return
        if (!isScreenInteractive()) return
        try {
            // No timeout on purpose: a timeout is exactly the silent expiry this replaces. The
            // lock cannot outlive the process, and screen-off / onDestroy always release it.
            if (!lock.isHeld) lock.acquire()
        } catch (t: Throwable) {
            AppLogger.w("MediaProjectionService", "Failed acquiring WakeLock: ${t.message}")
        }
    }

    private fun releaseWakeLock() {
        val lock = wakeLock ?: return
        try {
            if (lock.isHeld) lock.release()
        } catch (_: Throwable) {
            // Ignore a release racing the system taking the lock away
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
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
                    if (::overlayManager.isInitialized) overlayManager.showTestStackedWindows()
                }
                ACTION_DISMISS_TEST_STACK -> {
                    if (::overlayManager.isInitialized) overlayManager.dismissAllOverlays()
                }
                else -> if (!isServiceRunning) {
                    // A restart without the user's screen-capture grant cannot capture anything:
                    // ask the child's phone to allow it again instead of running an empty service.
                    ProtectionController.remindIfNeeded(this)
                    stopSelf()
                }
            }
        } catch (t: Throwable) {
            AppLogger.e("MediaProjectionService", "Unhandled error in onStartCommand: ${t.message}", t)
            stopCapture()
            try { stopSelf() } catch (_: Throwable) {}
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
            } catch (_: Throwable) {
                // No notification permission or binder error: keep capture running.
            }
            // Re-posts only while the capture is still up, so a stopped service leaves no timer.
            if (notificationUpdatesActive) {
                try { backgroundHandler?.postDelayed(this, NOTIFICATION_UPDATE_MS) } catch (_: Throwable) {}
            }
        }
    }

    /**
     * Polls foreground app while the VirtualDisplay surface is detached (`setSurface(null)`) for
     * an unwatched app or SafeFrame's own screen. Restores the surface as soon as the child moves
     * back to a watched app or usage access is revoked.
     */
    private val gatedOutWatcher = object : Runnable {
        override fun run() {
            try {
                if (!notificationUpdatesActive) return
                val ctrl = surfaceController ?: return
                val processor = frameProcessor ?: return
                if (!ctrl.gatedOut || ctrl.screenOff) return

                if (processor.pollWhileGatedOut()) {
                    val tr = ctrl.setGatedOut(isGatedOut = false, canDetach = false)
                    handleSurfaceTransition(tr)
                } else if (notificationUpdatesActive && ctrl.gatedOut && !ctrl.screenOff) {
                    backgroundHandler?.postDelayed(this, GATED_OUT_WATCH_MS)
                }
            } catch (_: Throwable) {
                // Fail closed on unexpected error: attempt to re-attach surface.
                try {
                    val tr = surfaceController?.setGatedOut(isGatedOut = false, canDetach = false)
                    handleSurfaceTransition(tr)
                } catch (_: Throwable) {
                }
            }
        }
    }

    /**
     * One-shot watchdog after re-attaching (`null -> surface`) or resizing while attached: if zero
     * frames arrived within [REATTACH_WATCHDOG_MS], nudges `setSurface(reader.surface)` once.
     */
    private val reattachWatchdog = Runnable {
        try {
            if (!notificationUpdatesActive) return@Runnable
            surfaceController?.onReattachWatchdog()
        } catch (_: Throwable) {
        }
    }

    // Set false in stopCapture() before the background thread is quit, so an update already
    // running cannot schedule itself again onto a dead handler.
    @Volatile
    private var notificationUpdatesActive = false

    private fun postToCapture(action: () -> Unit) {
        val handler = backgroundHandler ?: return
        try {
            handler.post {
                try {
                    if (notificationUpdatesActive) action()
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun handleSurfaceTransition(transition: CaptureSurfaceController.Transition?) {
        when (transition) {
            CaptureSurfaceController.Transition.ATTACHED -> {
                stopGatedOutWatcher()
                scheduleReattachWatchdog()
            }
            CaptureSurfaceController.Transition.DETACHED -> {
                cancelReattachWatchdog()
                val ctrl = surfaceController
                if (ctrl != null && ctrl.gatedOut && !ctrl.screenOff) {
                    scheduleGatedOutWatcher()
                } else {
                    stopGatedOutWatcher()
                }
            }
            CaptureSurfaceController.Transition.ATTACH_FAILED -> {
                scheduleReattachWatchdog()
            }
            CaptureSurfaceController.Transition.NONE, null -> Unit
        }
    }

    private fun scheduleGatedOutWatcher() {
        val handler = backgroundHandler ?: return
        if (!notificationUpdatesActive) return
        try {
            handler.removeCallbacks(gatedOutWatcher)
            handler.postDelayed(gatedOutWatcher, GATED_OUT_WATCH_MS)
        } catch (_: Throwable) {
        }
    }

    private fun stopGatedOutWatcher() {
        try {
            backgroundHandler?.removeCallbacks(gatedOutWatcher)
        } catch (_: Throwable) {
        }
    }

    private fun scheduleReattachWatchdog() {
        val handler = backgroundHandler ?: return
        if (!notificationUpdatesActive) return
        try {
            handler.removeCallbacks(reattachWatchdog)
            handler.postDelayed(reattachWatchdog, REATTACH_WATCHDOG_MS)
        } catch (_: Throwable) {
        }
    }

    private fun cancelReattachWatchdog() {
        try {
            backgroundHandler?.removeCallbacks(reattachWatchdog)
        } catch (_: Throwable) {
        }
    }

    /**
     * Applies `Surface.setFrameRate` on API 30+ so SurfaceFlinger does not composite the
     * VirtualDisplay at 90-120 Hz when SafeFrame scans at most 1-8 FPS. Uses
     * `CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS` on API 31+ to avoid disrupting the physical panel.
     */
    private fun applySurfaceFrameRate(surface: Surface?, fps: Float): Boolean {
        if (surface == null) return false
        return try {
            if (!surface.isValid) return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                surface.setFrameRate(
                    fps,
                    Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                    Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                surface.setFrameRate(fps, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun buildSurfaceOps(): CaptureSurfaceOps = object : CaptureSurfaceOps {
        override fun attachSurface(): Boolean {
            val vd = virtualDisplay ?: return false
            val reader = imageReader ?: return false
            val surface = reader.surface ?: return false
            if (!surface.isValid) return false
            vd.setSurface(surface)
            frameProcessor?.resetThrottle()
            return true
        }

        override fun detachSurface(): Boolean {
            val vd = virtualDisplay ?: return false
            vd.setSurface(null)
            try {
                imageReader?.acquireLatestImage()?.close()
            } catch (_: Throwable) {
            }
            return true
        }

        override fun applyFrameRate(fps: Float): Boolean =
            applySurfaceFrameRate(imageReader?.surface, fps)

        override fun resizeSurface(
            contentWidth: Int,
            contentHeight: Int,
            captureWidth: Int,
            captureHeight: Int,
            attachAfter: Boolean
        ): Boolean {
            val vd = virtualDisplay ?: return false
            val processor = frameProcessor ?: return false
            val handler = backgroundHandler ?: return false
            val oldReader = imageReader
            val captureSizeChanged = oldReader == null ||
                oldReader.width != captureWidth ||
                oldReader.height != captureHeight
            val density = try {
                resources.displayMetrics.densityDpi
            } catch (_: Throwable) {
                processor.densityDpi
            }

            if (!captureSizeChanged) {
                processor.updateDimensions(contentWidth, contentHeight, captureWidth, captureHeight)
                return true
            }

            val newReader = ImageReader.newInstance(
                captureWidth,
                captureHeight,
                PixelFormat.RGBA_8888,
                IMAGE_READER_MAX_IMAGES
            )
            try {
                newReader.setOnImageAvailableListener(processor, handler)
                processor.updateDimensions(contentWidth, contentHeight, captureWidth, captureHeight)
                // Detach old surface before resizing so compositor never writes a mismatched size.
                vd.setSurface(null)
                vd.resize(captureWidth, captureHeight, density)
                imageReader = newReader
                if (attachAfter) {
                    vd.setSurface(newReader.surface)
                }
            } catch (_: Throwable) {
                try { newReader.setOnImageAvailableListener(null, null) } catch (_: Throwable) {}
                try { newReader.close() } catch (_: Throwable) {}
                if (oldReader != null && imageReader !== oldReader) {
                    imageReader = oldReader
                }
                if (attachAfter && oldReader != null) {
                    try { vd.setSurface(oldReader.surface) } catch (_: Throwable) {}
                }
                return false
            }

            if (oldReader != null && oldReader !== newReader) {
                try { oldReader.setOnImageAvailableListener(null, null) } catch (_: Throwable) {}
                try { oldReader.acquireLatestImage()?.close() } catch (_: Throwable) {}
                try { oldReader.close() } catch (_: Throwable) {}
            }
            return true
        }
    }

    private fun startCapture(resultCode: Int, resultData: Intent) {
        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = projectionManager.getMediaProjection(resultCode, resultData) ?: run {
            stopSelf()
            return
        }
        mediaProjection = projection

        // Background thread for ImageReader and MediaProjection callbacks.
        val thread = HandlerThread("ScreenCaptureCallbackThread").apply { start() }
        backgroundThread = thread
        val handler = Handler(thread.looper)
        backgroundHandler = handler

        // CRITICAL FOR ANDROID 14+ (API 34):
        // Must register MediaProjection.Callback BEFORE calling createVirtualDisplay().
        // Do not call super on API 34 methods so API 29-33 devices stay safe (AOSP defaults are empty).
        val callback = object : MediaProjection.Callback() {
            override fun onStop() {
                try {
                    // The system ended the capture ("Stop sharing", another app took the projection,
                    // or the OS revoked it). The virtual display is dead, so tear down instead of
                    // pretending to protect, tell the parent, and ask the child to allow it again.
                    if (stopRequested) return
                    mainHandler.post { onCaptureEndedBySystem() }
                } catch (_: Throwable) {
                }
            }

            override fun onCapturedContentResize(width: Int, height: Int) {
                try {
                    if (stopRequested || !isServiceRunning) return
                    val ctrl = surfaceController ?: return
                    if (ctrl.onCapturedContentResize(width, height) && ctrl.attached) {
                        scheduleReattachWatchdog()
                    }
                } catch (_: Throwable) {
                }
            }

            override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
                try {
                    if (stopRequested || !isServiceRunning) return
                    val ctrl = surfaceController ?: return
                    val tr = ctrl.setContentVisible(isVisible)
                    handleSurfaceTransition(tr)
                } catch (_: Throwable) {
                }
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

        // Frame processor: callbacks run on backgroundHandler (capture thread).
        val processor = ScreenFrameProcessor(
            context = this,
            screenWidth = width,
            screenHeight = height,
            densityDpi = density,
            policyEngine = policyEngine,
            overlayManager = overlayManager,
            captureHandler = handler,
            onTargetFrequencyChanged = { freq ->
                surfaceController?.setFrequency(freq)
            },
            onGatedOutChanged = { gatedOut, canDetach ->
                val tr = surfaceController?.setGatedOut(gatedOut, canDetach)
                handleSurfaceTransition(tr)
            },
            onFrameArrived = {
                surfaceController?.onFrameReceived()
            }
        )
        frameProcessor = processor

        // Create ImageReader with a depth of 3 (2.8.0, idea 35: was 4).
        val reader = ImageReader.newInstance(
            processor.captureWidth,
            processor.captureHeight,
            PixelFormat.RGBA_8888,
            IMAGE_READER_MAX_IMAGES
        )
        imageReader = reader
        reader.setOnImageAvailableListener(processor, handler)

        val interactive = isScreenInteractive()
        if (!interactive) {
            processor.isPaused = true
        }
        val initialFrequency = com.childsafety.engine.family.FamilyStore.state.value.protection.frequency
        if (interactive) {
            applySurfaceFrameRate(
                reader.surface,
                CaptureSurfaceController.targetSurfaceFrameRate(initialFrequency)
            )
        }
        val controller = CaptureSurfaceController(
            ops = buildSurfaceOps(),
            initialContentWidth = width,
            initialContentHeight = height,
            initialCaptureWidth = processor.captureWidth,
            initialCaptureHeight = processor.captureHeight,
            initialFrequency = initialFrequency,
            initialScreenOff = !interactive,
            sizeFor = ScreenFrameProcessor::captureSizeFor
        )
        surfaceController = controller

        virtualDisplay = projection.createVirtualDisplay(
            "ChildSafetyVirtualDisplay",
            processor.captureWidth,
            processor.captureHeight,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            if (interactive) reader.surface else null,
            null,
            handler
        )

        // Wake lock and the periodic notification refresh follow the screen: both only make sense
        // while the phone is in use (the screen receiver handles the transitions).
        acquireWakeLock()
        notificationUpdatesActive = true
        handler.post {
            try {
                if (notificationUpdatesActive) {
                    val tr = controller.initialize(initiallyAttached = interactive)
                    handleSurfaceTransition(tr)
                }
            } catch (_: Throwable) {
            }
        }
        handler.postDelayed(notificationUpdater, NOTIFICATION_UPDATE_MS)
    }

    private val mainHandler = Handler(android.os.Looper.getMainLooper())

    // Set when SafeFrame itself stops capture (parent's "off", PIN-protected stop, wipe).
    @Volatile
    private var stopRequested = false

    private fun onCaptureEndedBySystem() {
        try {
            if (stopRequested || !isServiceRunning) return
            AppLogger.i("MediaProjectionService", "Capture ended by the system")
            stopCapture()
            val interactive = isScreenInteractive()
            if (ProtectionController.wanted()) {
                // Only a stop while the phone is in use is news for the parent (not a screen lock).
                if (interactive) {
                    runCatching {
                        com.childsafety.engine.family.FamilyStore.recordSignal(
                            com.childsafety.engine.family.SignalCategory.SCREEN_PROTECTION_OFF,
                            com.childsafety.engine.family.Severity.HIGH
                        )
                    }
                }
                // 2.8.0 (idea 95): one shot was easy to miss (a notification arriving exactly while
                // the child was unlocking, or a system that refused the post once). The first attempt
                // is immediate; the retries follow on the main looper with the application context, so
                // a destroyed service is not kept alive by them. ProtectionController's 10-minute limit
                // means a successful post is never repeated - the retries only matter when the first
                // post did not go through.
                ProtectionController.remind(this)
                scheduleReminderRetries(applicationContext)
                // The signal and "not running" reach the parent now, not at the next 15-minute round.
                runCatching { com.childsafety.engine.sync.FamilySync.syncNow() }
            }
            try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Throwable) {}
            try { stopSelf() } catch (_: Throwable) {}
        } catch (_: Throwable) {
        }
    }

    /**
     * Retries the "allow screen capture" reminder after a capture the system ended (idea 95).
     * The posted Runnables hold the application context and the shared handler, never the service
     * instance, so they cannot keep a stopped service alive. Each attempt is a no-op when the
     * protection came back meanwhile or the 10-minute limit in ProtectionController applies.
     */
    private fun scheduleReminderRetries(context: Context) {
        for (delayMs in REMIND_RETRY_DELAYS_MS) {
            try {
                retryHandler.postDelayed({
                    runCatching { ProtectionController.remindIfNeeded(context) }
                }, delayMs)
            } catch (_: Throwable) {
            }
        }
    }

    private fun stopCapture() {
        // The notification refresher, watchers, and wake lock die with the capture.
        notificationUpdatesActive = false
        try {
            backgroundHandler?.removeCallbacks(notificationUpdater)
            backgroundHandler?.removeCallbacks(gatedOutWatcher)
            backgroundHandler?.removeCallbacks(reattachWatchdog)
        } catch (_: Throwable) {}
        releaseWakeLock()

        try {
            projectionCallback?.let { cb ->
                mediaProjection?.unregisterCallback(cb)
            }
        } catch (_: Throwable) {
            // Ignore unregister callback error during shutdown
        }
        projectionCallback = null

        try {
            virtualDisplay?.setSurface(null)
        } catch (_: Throwable) {}
        try {
            virtualDisplay?.release()
        } catch (_: Throwable) {}
        virtualDisplay = null

        try {
            imageReader?.setOnImageAvailableListener(null, null)
        } catch (_: Throwable) {}
        try {
            imageReader?.close()
        } catch (_: Throwable) {}
        imageReader = null
        surfaceController = null

        try {
            mediaProjection?.stop()
        } catch (_: Throwable) {}
        mediaProjection = null

        try {
            frameProcessor?.release()
        } catch (_: Throwable) {}
        frameProcessor = null

        try {
            if (::overlayManager.isInitialized) overlayManager.detach()
        } catch (_: Throwable) {}

        try {
            backgroundThread?.quitSafely()
        } catch (_: Throwable) {}
        backgroundThread = null
        backgroundHandler = null

        isServiceRunning = false
        try { PerformanceMonitor.setEngineRunning(false) } catch (_: Throwable) {}
    }

    override fun onDestroy() {
        activeOverlayManager = null
        try {
            unregisterReceiver(screenReceiver)
        } catch (_: Throwable) {}
        // onDestroy can run without stopCapture() (or after it), so both release the lock; the
        // lock is not reference counted and isHeld is checked, so a second release is a no-op.
        releaseWakeLock()
        wakeLock = null
        stopCapture()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
