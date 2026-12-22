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
            com.childsafety.engine.capture.ProtectionController.cancelReminder(this)
        }
    }

    // Set by the "turn on screen protection" notification; acted on once the activity is resumed.
    private var pendingProtectionStart = false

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
        // Trigger the debug demo seed now (before the sync loop's first round) so DemoMode.active
        // is already true when the loop below first checks it.
        demoSeeded
        takeChild(intent)
        // A pairing link tapped in a message ("Link küldése" on the child's phone) opens pairing.
        takeInvite(intent)
        takeProtectionStart(intent)
        takeDestination(intent)
        // While the app is open, sync every few seconds so requests and answers arrive at once
        // (the background WorkManager round runs at most every 15 minutes). Demo mode skips the
        // network entirely: the scenario switches are pure in-memory state mutations.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    if (!com.childsafety.engine.ui.DemoMode.active) {
                        SyncRunner.run(this@MainActivity)
                        if (FamilyStore.state.value.role == DeviceRole.PARENT) {
                            usage.value = TodayUsage(ParentUsage.load(this@MainActivity), emptyList())
                        }
                    }
                    delay(if (FamilyStore.state.value.role == DeviceRole.PARENT) 5_000L else 10_000L)
                }
            }
        }
        setContent {
            SafeFrameTheme {
                AppRoot(this)
                com.childsafety.engine.ui.UpdatePrompt()
                // 4.0.8: the demo scenario selector (debug, sf_demo); no-op when demo is off.
                com.childsafety.engine.ui.DemoScenarioOverlay()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        if (pendingProtectionStart) {
            pendingProtectionStart = false
            if (com.childsafety.engine.capture.ProtectionController.wanted() && !MediaProjectionService.isServiceRunning) {
                startScreenProtection()
            }
        }
        com.childsafety.engine.service.ProtectionKeepAlive.ensureAllRunning(this)
        // Opening the app looks for a newer SafeFrame on our relay (update/AppUpdater.kt).
        com.childsafety.engine.update.AppUpdater.inForeground = true
        com.childsafety.engine.update.AppUpdater.onAppOpened(this)
    }

    override fun onPause() {
        super.onPause()
        com.childsafety.engine.update.AppUpdater.inForeground = false
        com.childsafety.engine.widget.SafeFrameWidget.requestUpdate(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeChild(intent)
        takeInvite(intent)
        takeProtectionStart(intent)
        takeDestination(intent)
    }

    /** 3.7.2: notifications (SOS map) and home-screen widgets open the right tab/sub-page directly. */
    private fun takeDestination(intent: Intent?) {
        val dest = intent?.getStringExtra(com.childsafety.engine.sync.SyncNotifications.EXTRA_DESTINATION) ?: return
        val signalAt = intent.getLongExtra(com.childsafety.engine.sync.SyncNotifications.EXTRA_SIGNAL_AT, 0L).takeIf { it > 0L }
        // 4.0: SOS 2.0 incident deep link carries the incident id.
        val incidentId = intent.getStringExtra(com.childsafety.engine.sync.SyncNotifications.EXTRA_SOS_INCIDENT_ID)
        intent.removeExtra(com.childsafety.engine.sync.SyncNotifications.EXTRA_DESTINATION)
        intent.removeExtra(com.childsafety.engine.sync.SyncNotifications.EXTRA_SIGNAL_AT)
        intent.removeExtra(com.childsafety.engine.sync.SyncNotifications.EXTRA_SOS_INCIDENT_ID)
        val parsed = when (dest) {
            com.childsafety.engine.sync.SyncNotifications.DEST_LOCATION -> com.childsafety.engine.ui.AppDestination.LOCATION
            com.childsafety.engine.sync.SyncNotifications.DEST_SIGNALS -> com.childsafety.engine.ui.AppDestination.SIGNALS
            com.childsafety.engine.sync.SyncNotifications.DEST_TODAY -> com.childsafety.engine.ui.AppDestination.TODAY
            // 4.0: SOS 2.0 incident detail / list.
            com.childsafety.engine.sync.SyncNotifications.DEST_SOS_INCIDENT ->
                if (incidentId != null) com.childsafety.engine.ui.AppDestination.SOS_INCIDENT
                else com.childsafety.engine.ui.AppDestination.SOS_INCIDENT_LIST
            else -> com.childsafety.engine.ui.AppShortcutPlan.destinationFor(dest) // 3.7.6: shortcuts, digest
        }
        if (parsed != null) com.childsafety.engine.ui.PendingNavigation.open(parsed, signalAt, incidentId)
    }

    private fun takeProtectionStart(intent: Intent?) {
        if (intent?.getBooleanExtra(com.childsafety.engine.capture.ProtectionController.EXTRA_START_PROTECTION, false) == true) {
            intent.removeExtra(com.childsafety.engine.capture.ProtectionController.EXTRA_START_PROTECTION)
            pendingProtectionStart = true
        }
    }

    /** 2.18.0: a notification about one of several children opens that child. */
    private fun takeChild(intent: Intent?) {
        val familyId = intent?.getStringExtra(com.childsafety.engine.sync.SyncNotifications.EXTRA_FAMILY) ?: return
        intent.removeExtra(com.childsafety.engine.sync.SyncNotifications.EXTRA_FAMILY)
        com.childsafety.engine.sync.ParentHousehold.select(familyId)
    }

    private fun takeInvite(intent: Intent?) {
        val uri = intent?.data?.toString() ?: return
        // 4.1.0 dispatcher demo: the dashboard's invite opens the parent's dispatcher sheet.
        if (com.childsafety.engine.core.sync.DispatcherInvite.looksLikeInvite(uri)) {
            com.childsafety.engine.ui.parent.PendingDispatcherInvite.value = uri
            return
        }
        com.childsafety.engine.core.sync.PairingInvite.parse(uri)?.let { com.childsafety.engine.ui.pairing.PendingInvite.value = it }
    }

    /**
     * The launcher icon follows the role, but only once the app has left the screen: switching the
     * enabled launcher alias while the app is in front makes several launchers (Samsung One UI and
     * others) close the app right away, which looked like a crash after pairing or "Minden adat törlése".
     */
    override fun onStop() {
        super.onStop()
        val s = FamilyStore.state.value
        val role = if (s.onboarded && s.role == DeviceRole.PARENT) DeviceRole.PARENT else DeviceRole.CHILD
        val app = applicationContext
        Thread { com.childsafety.engine.ui.LauncherIcon.apply(app, role) }.start()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // 3.7.11: system dialogs like the input-method picker do not pause MainActivity, so
        // onResume() does not run when they close. Refreshing on focus regain updates the
        // "Billentyűzet véglegesítése" checkmark immediately.
        if (hasFocus) refresh()
    }

    override fun refresh() {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        val keyboardEnabled = imm.enabledInputMethodList.any { it.packageName == packageName }
        val defaultIme = runCatching {
            Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        }.getOrNull()
        val keyboardSelected = keyboardEnabled && isDefaultInputMethod(defaultIme, packageName)
        permissions.value = Permissions(
            usageAccess = usageRepository.hasAccess(),
            overlay = Settings.canDrawOverlays(this),
            notifications = Build.VERSION.SDK_INT < 33 ||
                ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED,
            keyboardEnabled = keyboardEnabled,
            keyboardSelected = keyboardSelected,
            batteryUnrestricted = pm?.isIgnoringBatteryOptimizations(packageName) ?: true,
            location = LocationReporter.hasForeground(this),
            locationAlways = LocationReporter.hasBackground(this),
            uninstallProtection = com.childsafety.engine.security.UninstallProtection.isActive(this)
        )
        // Demo mode (debug, sf_demo): the scenario's sample minutes, never the real usage feed.
        if (demoSeeded && com.childsafety.engine.ui.DemoMode.active) {
            usage.value = TodayUsage(com.childsafety.engine.ui.DemoMode.demoUsageMinutes, emptyList())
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
     * seeds the demo family (Bence) and shows the scenario-selector overlay ([DemoScenarioOverlay]).
     * 4.0.8: the seed and every scenario switch are in-memory only ([FamilyStore.updateMemoryOnly]),
     * so nothing reaches SharedPreferences and a restart returns to the real family state.
     * `--es sf_role child` demos the child role instead of the parent one.
     */
    private val demoSeeded: Boolean by lazy {
        if (!BuildConfig.DEBUG || !intent.getBooleanExtra("sf_demo", false)) return@lazy false
        com.childsafety.engine.ui.DemoMode.demoRole =
            if (intent.getStringExtra("sf_role") == "child") DeviceRole.CHILD else DeviceRole.PARENT
        com.childsafety.engine.ui.DemoMode.active = true
        com.childsafety.engine.ui.DemoMode.applyScenario(com.childsafety.engine.ui.DemoMode.Scenario.CALM)
        true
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

    override fun openKeyboardPicker() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        val enabled = imm?.enabledInputMethodList?.any { it.packageName == packageName } == true
        if (!enabled) {
            // SafeFrame must be enabled in system IME settings before it appears in the picker.
            openKeyboardSettings()
            return
        }
        try {
            imm?.showInputMethodPicker()
        } catch (_: Exception) {
            openKeyboardSettings()
        }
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
        // Android 14+ offers "a single app" in the dialog; the protection needs the whole screen.
        val captureIntent = if (Build.VERSION.SDK_INT >= 34) {
            projectionManager.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            projectionManager.createScreenCaptureIntent()
        }
        try {
            mediaProjectionLauncher.launch(captureIntent)
        } catch (_: Exception) {
            // No system dialog available (very rare OEM builds): nothing to start.
        }
    }

    override fun stopScreenProtection() {
        com.childsafety.engine.capture.ProtectionController.stop(this)
    }

    override fun wipeAllData() {
        com.childsafety.engine.service.ProtectionKeepAlive.cancelAlarms(this)
        stopScreenProtection()
        UsageGuardService.stop(this)
        com.childsafety.engine.sync.ParentSyncService.stop(this)
        runCatching {
            startService(Intent(this, com.childsafety.engine.dns.FamilyDnsService::class.java).setAction(com.childsafety.engine.dns.FamilyDnsService.ACTION_STOP))
        }.onFailure {
            runCatching { stopService(Intent(this, com.childsafety.engine.dns.FamilyDnsService::class.java)) }
        }
        LocationReporter.stop(this)
        // 4.0 (SOS 2.0 review fix): stop any active parent→child location sharing and clear all
        // SOS 2.0 dedupe + opt-in + notification slot state so a wipe never leaves stale
        // suppression, a running location listener, or allocated notification slots behind.
        // Never silently resumes after re-pairing.
        com.childsafety.engine.sync.Sos2ParentLocationSharing.stopAll(this)
        com.childsafety.engine.sync.Sos2ParentLocationSharing.clearAll(this)
        com.childsafety.engine.sync.Sos2ParentDedupe.clear(this)
        com.childsafety.engine.sync.Sos2NotificationSlotAllocator.clearAll(this)
        // Erasing everything also lets SafeFrame be uninstalled again.
        com.childsafety.engine.security.UninstallProtection.deactivate(this)
        // On the application scope: an activity-scoped coroutine would be cancelled if the user
        // leaves mid-wipe, leaving admin off but the family key and signals still on the phone.
        (application as ChildSafetyApplication).appScope.launch {
            // "Minden adat törlése": the relay forgets this device, then everything local goes.
            withContext(Dispatchers.IO) { FamilySync.eraseEverywhere() }
            runCatching { securityManager.await().wipe() } // the activity's deferred may be cancelled
                .onFailure { com.childsafety.engine.security.ParentalSecurityManager(applicationContext).wipe() }
            FamilyStore.wipe()
            withContext(Dispatchers.IO) { com.childsafety.engine.family.LocalDataWipe.run(applicationContext) }
            ChildSafetyApplication.clearLastCrash(applicationContext)
        }
    }

    companion object {
        /**
         * 3.7.11: Pure check (unit-tested) whether `Settings.Secure.DEFAULT_INPUT_METHOD` points
         * to this app's package (e.g. `com.childsafety.engine/.keyboard.SafeFrameKeyboardService`).
         */
        fun isDefaultInputMethod(defaultIme: String?, packageName: String): Boolean {
            if (defaultIme.isNullOrBlank() || packageName.isBlank()) return false
            return defaultIme.substringBefore('/') == packageName
        }
    }
}
