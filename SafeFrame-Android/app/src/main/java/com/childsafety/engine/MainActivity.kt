package com.childsafety.engine

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.childsafety.engine.capture.MediaProjectionService
import com.childsafety.engine.family.AppUsage
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.location.LocationReporter
import com.childsafety.engine.sync.FamilySync
import com.childsafety.engine.sync.ParentUsage
import com.childsafety.engine.sync.SyncRunner
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.RequestReason
import com.childsafety.engine.family.SafetySignal
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SignalCategory
import com.childsafety.engine.family.TimeRequest
import com.childsafety.engine.family.TodayUsage
import com.childsafety.engine.family.UsageRepository
import com.childsafety.engine.limits.UsageGuardService
import com.childsafety.engine.metrics.EngineMetricsSnapshot
import com.childsafety.engine.metrics.PerformanceMonitor
import com.childsafety.engine.policy.ParentalProfile
import com.childsafety.engine.security.ParentalSecurityManager
import com.childsafety.engine.ui.AppActions
import com.childsafety.engine.ui.AppRoot
import com.childsafety.engine.ui.PinCheck
import com.childsafety.engine.ui.Permissions
import com.childsafety.engine.ui.theme.SafeFrameTheme
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity(), AppActions {

    // Keystore access and PBKDF2 (100k iterations) are far too slow for the main thread:
    // the manager is created and every PIN operation runs on a background dispatcher.
    private val securityManager: Deferred<ParentalSecurityManager> by lazy {
        lifecycleScope.async(Dispatchers.Default) { ParentalSecurityManager(applicationContext) }
    }
    private val usageRepository by lazy { UsageRepository(applicationContext) }

    override val permissions = MutableStateFlow(Permissions())
    override val usage = MutableStateFlow(TodayUsage(0, emptyList()))
    override val screenProtectionRunning: StateFlow<Boolean> get() = MediaProjectionService.isRunningFlow
    override val metrics: StateFlow<EngineMetricsSnapshot> get() = PerformanceMonitor.metrics

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            MediaProjectionService.markStarting()
            val startIntent = Intent(this, MediaProjectionService::class.java).apply {
                action = MediaProjectionService.ACTION_START
                putExtra(MediaProjectionService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(MediaProjectionService.EXTRA_RESULT_DATA, result.data)
                putExtra(MediaProjectionService.EXTRA_PROFILE_ID, ParentalProfile.STRICT.id)
            }
            ContextCompat.startForegroundService(this, startIntent)
            FamilyStore.update { it.copy(screenProtectionEnabled = true) }
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refresh() }

    // Child phone: precise location first; "Allow all the time" is a separate step on Android 11+.
    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        refresh()
        if (granted.values.any { it }) {
            LocationReporter.start(this)
            if (Build.VERSION.SDK_INT >= 30 && !LocationReporter.hasBackground(this)) {
                backgroundLocationLauncher.launch(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }
        }
    }

    private val backgroundLocationLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refresh(); LocationReporter.start(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        FamilyStore.init(this)
        // Parent or child launcher icon, following the role (set in onboarding or by pairing).
        lifecycleScope.launch {
            FamilyStore.state.map { it.onboarded && it.role == DeviceRole.PARENT }.distinctUntilChanged().collect { parent ->
                withContext(Dispatchers.Default) {
                    com.childsafety.engine.ui.LauncherIcon.apply(this@MainActivity, if (parent) DeviceRole.PARENT else DeviceRole.CHILD)
                }
            }
        }
        // While the app is open, sync every few seconds so requests and answers arrive at once
        // (the background WorkManager round runs at most every 15 minutes).
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    SyncRunner.run(this@MainActivity)
                    if (FamilyStore.state.value.role == DeviceRole.PARENT) {
                        usage.value = TodayUsage(ParentUsage.load(this@MainActivity), emptyList())
                    }
                    delay(if (FamilyStore.state.value.role == DeviceRole.PARENT) 5_000L else 10_000L)
                }
            }
        }
        setContent {
            SafeFrameTheme {
                AppRoot(this)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        UsageGuardService.startIfNeeded(this)
        LocationReporter.start(this)
    }

    override fun onPause() {
        super.onPause()
        com.childsafety.engine.widget.SafeFrameWidget.requestUpdate(this)
    }

    override fun refresh() {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        permissions.value = Permissions(
            usageAccess = usageRepository.hasAccess(),
            overlay = Settings.canDrawOverlays(this),
            notifications = Build.VERSION.SDK_INT < 33 ||
                ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
            keyboardEnabled = imm.enabledInputMethodList.any { it.packageName == packageName },
            batteryUnrestricted = pm?.isIgnoringBatteryOptimizations(packageName) ?: true,
            location = LocationReporter.hasForeground(this),
            locationAlways = LocationReporter.hasBackground(this),
            uninstallProtection = com.childsafety.engine.security.UninstallProtection.isActive(this)
        )
        demoUsage?.let {
            usage.value = it
            return
        }
        // The parent's own phone use means nothing here: show the child's minutes (heartbeat).
        if (FamilyStore.state.value.role == DeviceRole.PARENT) {
            usage.value = TodayUsage(ParentUsage.load(this), emptyList())
            return
        }
        lifecycleScope.launch {
            usage.value = withContext(Dispatchers.Default) { usageRepository.today() }
        }
    }

    /**
     * Debug builds only: `adb shell am start -n com.childsafety.engine/.MainActivity --ez sf_demo true`
     * shows the Figma sample state (Bence, 1 ó 24 p used, two signals, a +25 request) so the
     * screens can be compared with docs/design/figma-export side by side.
     */
    private val demoUsage: TodayUsage? by lazy {
        if (!BuildConfig.DEBUG || !intent.getBooleanExtra("sf_demo", false)) return@lazy null
        val now = System.currentTimeMillis()
        FamilyStore.update {
            it.copy(
                childName = "Bence",
                signals = listOf(
                    SafetySignal(SignalCategory.BULLYING, Severity.HIGH, now - 30 * 60_000L),
                    SafetySignal(SignalCategory.PERSONAL_DATA, Severity.MEDIUM, now - 4 * 3_600_000L)
                ),
                requests = listOf(TimeRequest(now, 25, now, reason = RequestReason.FINISH_GAME))
            )
        }
        TodayUsage(84, emptyList())
    }

    // --- PIN vault ---

    override suspend fun setPin(pin: String): String? = withContext(Dispatchers.Default) {
        securityManager.await().setPin(pin)?.also {
            // Same PIN on every family phone (sent once paired; pairing sends it as well).
            withContext(Dispatchers.IO) { com.childsafety.engine.sync.PinSync.send(this@MainActivity) }
        }
    }

    override suspend fun checkPin(pin: String): PinCheck = withContext(Dispatchers.Default) {
        val manager = securityManager.await()
        val (lockedBefore, remaining, _) = manager.getLockoutStatus()
        when {
            lockedBefore -> PinCheck.Locked(remaining)
            manager.verifyPin(pin) -> PinCheck.Ok
            else -> {
                val (locked, seconds, _) = manager.getLockoutStatus()
                if (locked) PinCheck.Locked(seconds) else PinCheck.Wrong
            }
        }
    }

    override suspend fun checkRecoveryCode(code: String): Boolean =
        withContext(Dispatchers.Default) { securityManager.await().verifyRecoveryCode(code) }

    override suspend fun launchableApps(): List<AppUsage> =
        withContext(Dispatchers.Default) { usageRepository.launchableApps() }

    // --- System settings, one permission at a time ---

    override fun openUsageAccessSettings() {
        openSettings(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:$packageName")), Settings.ACTION_USAGE_ACCESS_SETTINGS)
    }

    override fun openOverlaySettings() {
        openSettings(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")), Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
    }

    override fun openKeyboardSettings() {
        openSettings(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS), Settings.ACTION_SETTINGS)
    }

    override fun requestNotifications() {
        if (Build.VERSION.SDK_INT >= 33) notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun requestLocation() {
        when {
            !LocationReporter.hasForeground(this) -> locationPermissionLauncher.launch(
                arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION)
            )
            Build.VERSION.SDK_INT >= 30 && !LocationReporter.hasBackground(this) ->
                backgroundLocationLauncher.launch(android.Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            else -> openSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")), Settings.ACTION_SETTINGS)
        }
    }

    override fun requestUninstallProtection() {
        runCatching { startActivity(com.childsafety.engine.security.UninstallProtection.activationIntent(this)) }
    }

    override fun disableUninstallProtection() {
        com.childsafety.engine.security.UninstallProtection.deactivate(this)
        refresh()
    }

    override fun requestBatteryExemption() {
        openSettings(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")),
            Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS
        )
    }

    private fun openSettings(primary: Intent, fallbackAction: String) {
        try {
            startActivity(primary)
        } catch (_: Exception) {
            try { startActivity(Intent(fallbackAction)) } catch (_: Exception) { }
        }
    }

    // --- Screen protection (optional) ---

    override fun startScreenProtection() {
        if (!Settings.canDrawOverlays(this)) {
            openOverlaySettings()
            return
        }
        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjectionLauncher.launch(projectionManager.createScreenCaptureIntent())
    }

    override fun stopScreenProtection() {
        startService(Intent(this, MediaProjectionService::class.java).apply { action = MediaProjectionService.ACTION_STOP })
        FamilyStore.update { it.copy(screenProtectionEnabled = false) }
    }

    override fun wipeAllData() {
        stopScreenProtection()
        stopService(Intent(this, UsageGuardService::class.java))
        LocationReporter.stop(this)
        // Erasing everything also lets SafeFrame be uninstalled again.
        com.childsafety.engine.security.UninstallProtection.deactivate(this)
        lifecycleScope.launch {
            // "Minden adat törlése": the relay forgets this device, then everything local goes.
            withContext(Dispatchers.IO) { FamilySync.eraseEverywhere() }
            withContext(Dispatchers.Default) { securityManager.await().wipe() }
            FamilyStore.wipe()
            ChildSafetyApplication.clearLastCrash(this@MainActivity)
        }
    }
}
