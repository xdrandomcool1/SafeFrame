package com.childsafety.engine.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.automirrored.filled.ListAlt
import androidx.compose.material.icons.automirrored.outlined.ListAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.metrics.EngineMetricsSnapshot
import com.childsafety.engine.policy.ParentalProfile
import com.childsafety.engine.ui.components.CategoryControlCard
import com.childsafety.engine.ui.components.GlassStatusHero
import com.childsafety.engine.ui.components.ParentVaultCard
import com.childsafety.engine.ui.components.PinDialogMode
import com.childsafety.engine.ui.components.PinPadDialog
import com.childsafety.engine.ui.theme.FullscreenGlassBackground
import com.childsafety.engine.ui.theme.GlassCard
import com.childsafety.engine.ui.theme.Glassmorphism

enum class AppNavTab {
    PROTECTION,
    RULES,
    VAULT
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    isServiceRunning: Boolean,
    hasOverlayPermission: Boolean,
    isBatteryOptimizationIgnored: Boolean = true,
    metrics: EngineMetricsSnapshot,
    selectedProfile: ParentalProfile,
    isPinSet: Boolean,
    lockoutSeconds: Long = 0L,
    generatedRecoveryCode: String? = null,
    onProfileSelected: (ParentalProfile) -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onRequestBatteryOptimization: () -> Unit = {},
    onStartProtection: () -> Unit,
    onVerifyPinAndStop: (String, (Boolean) -> Unit) -> Unit,
    onVerifyRecoveryAndStop: (String, (Boolean) -> Unit) -> Unit,
    onSaveNewPin: (String) -> Unit,
    onTriggerTestStack: () -> Unit = {},
    onDismissTestStack: () -> Unit = {}
) {
    var selectedTab by remember { mutableStateOf(AppNavTab.PROTECTION) }
    var showPinDialog by remember { mutableStateOf(false) }
    var pinDialogMode by remember { mutableStateOf(PinDialogMode.AUTHENTICATE_TO_STOP) }
    var pinErrorMessage by remember { mutableStateOf<String?>(null) }

    FullscreenGlassBackground(
        isServiceRunning = isServiceRunning,
        modifier = Modifier.fillMaxSize()
    ) {
        Scaffold(
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                // Clean, minimal header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        // Simple rounded icon
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isServiceRunning) Glassmorphism.CyberLime.copy(alpha = 0.10f)
                                    else Glassmorphism.ObsidianMuted,
                            border = androidx.compose.foundation.BorderStroke(
                                1.dp,
                                if (isServiceRunning) Glassmorphism.CyberLime.copy(alpha = 0.25f)
                                else Color.White.copy(alpha = 0.08f)
                            ),
                            modifier = Modifier.size(38.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Default.Shield,
                                    contentDescription = null,
                                    tint = if (isServiceRunning) Glassmorphism.CyberLime else Color(0xFF94A3B8),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }

                        Column {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    "SafeFrame",
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White
                                )
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = Glassmorphism.ObsidianMuted
                                ) {
                                    Text(
                                        "v0.1.6",
                                        fontSize = 10.sp,
                                        color = Color(0xFF94A3B8),
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            Text(
                                if (isServiceRunning) "Védve • On-Device AI" else "Védelem készenlétben",
                                fontSize = 11.sp,
                                color = if (isServiceRunning) Glassmorphism.CyberLime else Color(0xFF64748B)
                            )
                        }
                    }

                    // Simple profile tag
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = Glassmorphism.ObsidianMuted,
                        border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.06f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(if (isServiceRunning) Glassmorphism.CyberLime else Color(0xFF64748B))
                            )
                            Text(
                                text = selectedProfile.name,
                                fontSize = 11.sp,
                                color = Color(0xFFCBD5E1),
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            },
            bottomBar = {
                // Clean bottom navigation bar
                NavigationBar(
                    containerColor = Glassmorphism.ObsidianSurface,
                    tonalElevation = 0.dp,
                    modifier = Modifier
                        .navigationBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .border(1.dp, Color.White.copy(alpha = 0.06f), RoundedCornerShape(20.dp))
                ) {
                    NavigationBarItem(
                        selected = selectedTab == AppNavTab.PROTECTION,
                        onClick = { selectedTab = AppNavTab.PROTECTION },
                        icon = {
                            Icon(
                                if (selectedTab == AppNavTab.PROTECTION) Icons.Filled.Shield else Icons.Outlined.Shield,
                                contentDescription = "Védelem",
                                modifier = Modifier.size(22.dp)
                            )
                        },
                        label = { Text("Védelem", fontSize = 11.sp) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Glassmorphism.CyberLime,
                            selectedTextColor = Glassmorphism.CyberLime,
                            unselectedIconColor = Color(0xFF64748B),
                            unselectedTextColor = Color(0xFF64748B),
                            indicatorColor = Glassmorphism.CyberLime.copy(alpha = 0.10f)
                        )
                    )
                    NavigationBarItem(
                        selected = selectedTab == AppNavTab.RULES,
                        onClick = { selectedTab = AppNavTab.RULES },
                        icon = {
                            Icon(
                                if (selectedTab == AppNavTab.RULES) Icons.Filled.Tune else Icons.Outlined.Tune,
                                contentDescription = "Szabályok",
                                modifier = Modifier.size(22.dp)
                            )
                        },
                        label = { Text("Szabályok", fontSize = 11.sp) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Glassmorphism.ElectricCyan,
                            selectedTextColor = Glassmorphism.ElectricCyan,
                            unselectedIconColor = Color(0xFF64748B),
                            unselectedTextColor = Color(0xFF64748B),
                            indicatorColor = Glassmorphism.ElectricCyan.copy(alpha = 0.10f)
                        )
                    )
                    NavigationBarItem(
                        selected = selectedTab == AppNavTab.VAULT,
                        onClick = { selectedTab = AppNavTab.VAULT },
                        icon = {
                            Icon(
                                if (selectedTab == AppNavTab.VAULT) Icons.Filled.Lock else Icons.Outlined.Lock,
                                contentDescription = "Szülői Tár",
                                modifier = Modifier.size(22.dp)
                            )
                        },
                        label = { Text("Szülői Tár", fontSize = 11.sp) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Glassmorphism.NeonViolet,
                            selectedTextColor = Glassmorphism.NeonViolet,
                            unselectedIconColor = Color(0xFF64748B),
                            unselectedTextColor = Color(0xFF64748B),
                            indicatorColor = Glassmorphism.NeonViolet.copy(alpha = 0.10f)
                        )
                    )
                }
            }
        ) { paddingValues ->
            val scrollState = rememberScrollState()
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .verticalScroll(scrollState)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Permission Warning
                if (!hasOverlayPermission) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = Glassmorphism.AmberWarning.copy(alpha = 0.08f),
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp, Glassmorphism.AmberWarning.copy(alpha = 0.25f)
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = Glassmorphism.AmberWarning.copy(alpha = 0.12f),
                                modifier = Modifier.size(36.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Warning,
                                        contentDescription = null,
                                        tint = Glassmorphism.AmberWarning,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Képernyő-hozzáférés szükséges",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 14.sp,
                                    color = Color.White
                                )
                                Text(
                                    text = "Szükséges a nemkívánatos képek valós idejű maszkolásához.",
                                    fontSize = 11.sp,
                                    color = Color(0xFF94A3B8)
                                )
                            }
                            Button(
                                onClick = onRequestOverlayPermission,
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Glassmorphism.AmberWarning),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                            ) {
                                Text("Engedély", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color.Black)
                            }
                        }
                    }
                }

                // Battery Optimization Warning (Critical for Xiaomi / HyperOS / Samsung background persistence)
                if (!isBatteryOptimizationIgnored) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = Glassmorphism.SunsetCoral.copy(alpha = 0.08f),
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp, Glassmorphism.SunsetCoral.copy(alpha = 0.35f)
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = Glassmorphism.SunsetCoral.copy(alpha = 0.15f),
                                modifier = Modifier.size(36.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Warning,
                                        contentDescription = null,
                                        tint = Glassmorphism.SunsetCoral,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Háttérben futás leállhat!",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 14.sp,
                                    color = Color.White
                                )
                                Text(
                                    text = "A Xiaomi / Samsung akkumulátorkímélő leállítja a védelmet. Engedélyezd a 'Korlátlan' futást!",
                                    fontSize = 11.sp,
                                    color = Color(0xFFCBD5E1)
                                )
                            }
                            Button(
                                onClick = onRequestBatteryOptimization,
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Glassmorphism.SunsetCoral),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                            ) {
                                Text("Feloldás", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                            }
                        }
                    }
                }

                // Tab content
                when (selectedTab) {
                    AppNavTab.PROTECTION -> {
                        GlassStatusHero(
                            isServiceRunning = isServiceRunning,
                            onToggleClick = {
                                if (isServiceRunning) {
                                    pinDialogMode = PinDialogMode.AUTHENTICATE_TO_STOP
                                    pinErrorMessage = null
                                    showPinDialog = true
                                } else {
                                    if (!hasOverlayPermission) {
                                        onRequestOverlayPermission()
                                    } else {
                                        onStartProtection()
                                    }
                                }
                            }
                        )

                        Spacer(modifier = Modifier.height(2.dp))

                        MetricsDashboard(metrics = metrics)
                    }

                    AppNavTab.RULES -> {
                        ProfileSelector(
                            selectedProfile = selectedProfile,
                            onProfileSelected = onProfileSelected
                        )

                        CategoryControlCard(currentProfile = selectedProfile)

                        WindowStackingCard(
                            onTriggerTest = onTriggerTestStack,
                            onDismissTest = onDismissTestStack
                        )
                    }

                    AppNavTab.VAULT -> {
                        ParentVaultCard(
                            isPinConfigured = isPinSet,
                            lockoutSeconds = lockoutSeconds,
                            recoveryCode = generatedRecoveryCode,
                            onChangePinClick = {
                                pinDialogMode = PinDialogMode.SETUP_NEW_PIN
                                pinErrorMessage = null
                                showPinDialog = true
                            }
                        )
                    }
                }

                Text(
                    text = "SafeFrame v0.1.6 • 100% on-device AI • Zéró adatgyűjtés",
                    fontSize = 11.sp,
                    color = Color(0xFF475569),
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp, bottom = 6.dp)
                )
            }
        }

        // PIN dialog
        if (showPinDialog) {
            PinPadDialog(
                mode = pinDialogMode,
                errorMessage = pinErrorMessage,
                lockoutSeconds = lockoutSeconds,
                newRecoveryCode = generatedRecoveryCode,
                onPinSubmitted = { enteredPin ->
                    when (pinDialogMode) {
                        PinDialogMode.AUTHENTICATE_TO_STOP -> {
                            onVerifyPinAndStop(enteredPin) { isSuccess ->
                                if (isSuccess) {
                                    showPinDialog = false
                                    pinErrorMessage = null
                                } else {
                                    pinErrorMessage = "Hibás PIN kód!"
                                }
                            }
                        }
                        PinDialogMode.SETUP_NEW_PIN -> {
                            onSaveNewPin(enteredPin)
                            showPinDialog = false
                            pinErrorMessage = null
                        }
                        else -> {}
                    }
                },
                onRecoverySubmitted = { recoveryCode ->
                    onVerifyRecoveryAndStop(recoveryCode) { isSuccess ->
                        if (isSuccess) {
                            showPinDialog = false
                            pinErrorMessage = null
                        } else {
                            pinErrorMessage = "Érvénytelen helyreállító kód!"
                        }
                    }
                },
                onDismiss = {
                    showPinDialog = false
                    pinErrorMessage = null
                }
            )
        }
    }
}

/**
 * Clean bottom nav item - no gradient, just subtle highlight.
 */
@Composable
fun GradientDockItem(
    selected: Boolean,
    title: String,
    icon: ImageVector,
    gradientColors: List<Color>,
    activeContentColor: Color,
    onClick: () -> Unit
) {
    // Kept for API compatibility but no longer used in the new bottom nav.
    // The MainScreen now uses NavigationBar directly.
}

@Composable
fun WindowStackingCard(
    onTriggerTest: () -> Unit,
    onDismissTest: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = Glassmorphism.ObsidianSurface,
        border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.06f))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = Glassmorphism.ElectricCyan.copy(alpha = 0.10f),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Layers,
                                contentDescription = null,
                                tint = Glassmorphism.ElectricCyan,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                    Column {
                        Text(
                            text = "Több ablak & Stackelés",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White
                        )
                        Text(
                            text = "Párhuzamos lebegő védelmi ablakok",
                            fontSize = 12.sp,
                            color = Color(0xFF94A3B8)
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Glassmorphism.ElectricCyan.copy(alpha = 0.10f)
                ) {
                    Text(
                        text = "Aktív",
                        fontSize = 11.sp,
                        color = Glassmorphism.ElectricCyan,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            HorizontalDivider(color = Color.White.copy(alpha = 0.06f))

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                StackFeatureRow("🛡️", "Több különálló ablak minden kényes tartalomhoz")
                StackFeatureRow("🖐️", "Ujjal mozgatható (Drag & Drop) és egymásra halmozható")
                StackFeatureRow("📚", "Kártyaköteg (Stack) mód: z-order rétegzettség és átlapozhatóság")
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onTriggerTest,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Glassmorphism.ElectricCyan)
                ) {
                    Text("🧪 Teszt: 3 ablak & Stack", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = Color.White)
                }

                OutlinedButton(
                    onClick = onDismissTest,
                    shape = RoundedCornerShape(10.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.12f))
                ) {
                    Text("Bezárás", fontSize = 12.sp, color = Color(0xFFCBD5E1))
                }
            }
        }
    }
}

@Composable
private fun StackFeatureRow(emoji: String, text: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(emoji, fontSize = 14.sp)
        Text(
            text = text,
            color = Color(0xFFCBD5E1),
            fontSize = 12.sp
        )
    }
}
