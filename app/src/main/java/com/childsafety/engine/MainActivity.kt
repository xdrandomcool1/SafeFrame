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
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import com.childsafety.engine.capture.MediaProjectionService
import com.childsafety.engine.metrics.PerformanceMonitor
import com.childsafety.engine.overlay.SafetyOverlayManager
import com.childsafety.engine.policy.ParentalProfile
import com.childsafety.engine.security.ParentalSecurityManager
import com.childsafety.engine.ui.MainScreen

class MainActivity : ComponentActivity() {

    private lateinit var securityManager: ParentalSecurityManager

    private var selectedProfile by mutableStateOf(ParentalProfile.STRICT)
    private var isServiceRunning by mutableStateOf(false)
    private var hasOverlayPermission by mutableStateOf(false)
    private var hasNotificationPermission by mutableStateOf(true)
    private var isBatteryOptimizationIgnored by mutableStateOf(true)
    private var isPinConfigured by mutableStateOf(false)

    private val mediaProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            MediaProjectionService.markStarting()
            isServiceRunning = true
            val startIntent = Intent(this, MediaProjectionService::class.java).apply {
                action = MediaProjectionService.ACTION_START
                putExtra(MediaProjectionService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(MediaProjectionService.EXTRA_RESULT_DATA, result.data)
                putExtra(MediaProjectionService.EXTRA_PROFILE_ID, selectedProfile.id)
            }
            ContextCompat.startForegroundService(this, startIntent)
            Toast.makeText(this, "🛡️ Gyermekvédelem sikeresen bekapcsolva!", Toast.LENGTH_SHORT).show()
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        hasNotificationPermission = isGranted
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT

        securityManager = ParentalSecurityManager(this)
        isPinConfigured = securityManager.isPinConfigured()

        // Set default PIN to 1234 if fresh install
        if (!isPinConfigured) {
            securityManager.setPin("1234")
            isPinConfigured = true
        }

        checkPermissions()

        setContent {
            val serviceRunningByFlow by MediaProjectionService.isRunningFlow.collectAsState()
            val effectiveServiceRunning = serviceRunningByFlow || isServiceRunning
            var lockoutSeconds by remember { mutableStateOf(0L) }
            var generatedRecoveryCode by remember { mutableStateOf<String?>(null) }

            // Periodically check lockout status
            LaunchedEffect(Unit) {
                while (true) {
                    val (isLocked, remainingSec, _) = securityManager.getLockoutStatus()
                    lockoutSeconds = if (isLocked) remainingSec else 0L
                    kotlinx.coroutines.delay(1000)
                }
            }

            val darkThemeColors = darkColorScheme(
                primary = Color(0xFF4F46E5),
                background = Color(0xFF0F1115),
                surface = Color(0xFF181A20),
                onBackground = Color.White,
                onSurface = Color.White
            )

            MaterialTheme(colorScheme = darkThemeColors) {
                MainScreen(
                    isServiceRunning = effectiveServiceRunning,
                    hasOverlayPermission = hasOverlayPermission,
                    isBatteryOptimizationIgnored = isBatteryOptimizationIgnored,
                    metricsFlow = PerformanceMonitor.metrics,
                    selectedProfile = selectedProfile,
                    isPinSet = isPinConfigured,
                    lockoutSeconds = lockoutSeconds,
                    generatedRecoveryCode = generatedRecoveryCode,
                    onProfileSelected = { profile ->
                        selectedProfile = profile
                    },
                    onRequestOverlayPermission = {
                        requestOverlayPermission()
                    },
                    onRequestBatteryOptimization = {
                        requestBatteryOptimizationExemption()
                    },
                    onStartProtection = {
                        startProtectionService()
                    },
                    onVerifyPinAndStop = { enteredPin, callback ->
                        val isValid = securityManager.verifyPin(enteredPin)
                        if (isValid) {
                            stopProtectionService()
                            callback(true)
                            Toast.makeText(this, "Védelem leállítva.", Toast.LENGTH_SHORT).show()
                        } else {
                            val (isLocked, remainingSec, _) = securityManager.getLockoutStatus()
                            lockoutSeconds = if (isLocked) remainingSec else 0L
                            callback(false)
                        }
                    },
                    onVerifyRecoveryAndStop = { code, callback ->
                        val isValid = securityManager.verifyRecoveryCode(code)
                        if (isValid) {
                            stopProtectionService()
                            callback(true)
                            Toast.makeText(this, "Védelem feloldva helyreállító kóddal.", Toast.LENGTH_LONG).show()
                        } else {
                            callback(false)
                        }
                    },
                    onSaveNewPin = { newPin ->
                        val recoveryCode = securityManager.setPin(newPin)
                        if (recoveryCode != null) {
                            isPinConfigured = true
                            generatedRecoveryCode = recoveryCode
                            Toast.makeText(this, "Új szülői PIN beállítva!", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onTriggerTestStack = {
                        triggerTestStackWindows()
                    },
                    onDismissTestStack = {
                        dismissTestStackWindows()
                    },
                    onVerifyPin = { enteredPin ->
                        val ok = securityManager.verifyPin(enteredPin)
                        if (!ok) {
                            val (isLocked, remainingSec, _) = securityManager.getLockoutStatus()
                            lockoutSeconds = if (isLocked) remainingSec else 0L
                        }
                        ok
                    }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        checkPermissions()
        if (MediaProjectionService.isServiceRunning) {
            isServiceRunning = true
        }
    }

    private fun checkPermissions() {
        hasOverlayPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.canDrawOverlays(this)
        } else {
            true
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            isBatteryOptimizationIgnored = pm?.isIgnoringBatteryOptimizations(packageName) ?: true
        } else {
            isBatteryOptimizationIgnored = true
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasNotificationPermission = ContextCompat.checkSelfPermission(
                this,
                android.Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED

            if (!hasNotificationPermission) {
                notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun requestOverlayPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } catch (e: Exception) {
                try {
                    val fallbackIntent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                    startActivity(fallbackIntent)
                } catch (e2: Exception) {
                    Toast.makeText(this, "Kérjük, engedélyezd a 'Megjelenítés más alkalmazások felett' jogot a Beállításokban!", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun requestBatteryOptimizationExemption() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            } catch (e: Exception) {
                try {
                    val fallbackIntent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                    startActivity(fallbackIntent)
                } catch (e2: Exception) {
                    Toast.makeText(this, "Állítsd az akkumulátorhasználatot 'Korlátlan'-ra a Beállításokban!", Toast.LENGTH_LONG).show()
                }
            }
        }

        // On Xiaomi/Redmi/POCO devices, also attempt to open autostart management
        val isXiaomi = Build.MANUFACTURER.equals("Xiaomi", ignoreCase = true) ||
                       Build.MANUFACTURER.equals("Redmi", ignoreCase = true) ||
                       Build.MANUFACTURER.equals("POCO", ignoreCase = true)
        if (isXiaomi) {
            try {
                val miuiIntent = Intent().apply {
                    component = android.content.ComponentName(
                        "com.miui.securitycenter",
                        "com.miui.permcenter.autostart.AutoStartManagementActivity"
                    )
                }
                startActivity(miuiIntent)
            } catch (_: Exception) {
                // Ignore if MIUI specific activity is unavailable
            }
        }
    }

    private fun startProtectionService() {
        if (!hasOverlayPermission) {
            requestOverlayPermission()
            return
        }
        if (!isBatteryOptimizationIgnored) {
            requestBatteryOptimizationExemption()
        }
        val projectionManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjectionLauncher.launch(projectionManager.createScreenCaptureIntent())
    }

    private fun stopProtectionService() {
        val stopIntent = Intent(this, MediaProjectionService::class.java).apply {
            action = MediaProjectionService.ACTION_STOP
        }
        startService(stopIntent)
        isServiceRunning = false
    }

    private var standaloneOverlayManager: SafetyOverlayManager? = null

    private fun triggerTestStackWindows() {
        if (!hasOverlayPermission) {
            requestOverlayPermission()
            return
        }
        if (MediaProjectionService.isServiceRunning) {
            val testIntent = Intent(this, MediaProjectionService::class.java).apply {
                action = MediaProjectionService.ACTION_TEST_STACK
            }
            startService(testIntent)
        } else {
            if (standaloneOverlayManager == null) {
                standaloneOverlayManager = SafetyOverlayManager(this)
            }
            standaloneOverlayManager?.attach()
            standaloneOverlayManager?.showTestStackedWindows()
        }
        Toast.makeText(this, "📚 3 blokkoló ablak megnyitva stack módban! Mozgathatod vagy szétnyithatod őket.", Toast.LENGTH_LONG).show()
    }

    private fun dismissTestStackWindows() {
        if (MediaProjectionService.isServiceRunning) {
            val dismissIntent = Intent(this, MediaProjectionService::class.java).apply {
                action = MediaProjectionService.ACTION_DISMISS_TEST_STACK
            }
            startService(dismissIntent)
        } else {
            standaloneOverlayManager?.dismissAllOverlays()
        }
        Toast.makeText(this, "Teszt ablakok bezárva.", Toast.LENGTH_SHORT).show()
    }
}
