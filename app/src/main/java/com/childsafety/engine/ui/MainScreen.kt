package com.childsafety.engine.ui

import androidx.compose.animation.*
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
import androidx.compose.ui.graphics.Brush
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
    VAULT,
    LOGS
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    isServiceRunning: Boolean,
    hasOverlayPermission: Boolean,
    metrics: EngineMetricsSnapshot,
    selectedProfile: ParentalProfile,
    isPinSet: Boolean,
    lockoutSeconds: Long = 0L,
    generatedRecoveryCode: String? = null,
    onProfileSelected: (ParentalProfile) -> Unit,
    onRequestOverlayPermission: () -> Unit,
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
                // Frosted Translucent Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.08f))
                                .border(1.dp, Color.White.copy(alpha = 0.20f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Shield,
                                contentDescription = null,
                                tint = if (isServiceRunning) Color(0xFF34D399) else Color(0xFF818CF8),
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    "SafeFrame",
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White
                                )
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Color.White.copy(alpha = 0.12f))
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text("v0.0.2", fontSize = 10.sp, color = Color(0xFF38BDF8), fontWeight = FontWeight.Bold)
                                }
                            }
                            Text(
                                if (isServiceRunning) "Készülék védve • On-Device" else "Védelem készenlétben",
                                fontSize = 11.sp,
                                color = Color(0xFF94A3B8)
                            )
                        }
                    }

                    // Floating Glass Profile Tag
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color.White.copy(alpha = 0.07f))
                            .border(1.dp, Color.White.copy(alpha = 0.15f), RoundedCornerShape(16.dp))
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(if (isServiceRunning) Color(0xFF34D399) else Color(0xFF94A3B8))
                            )
                            Text(
                                text = selectedProfile.name,
                                fontSize = 11.sp,
                                color = Color.White,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            },
            bottomBar = {
                // Floating Frosted Glass Navigation Dock
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 24.dp, vertical = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    GlassCard(
                        shape = RoundedCornerShape(32.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(64.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxSize(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            GlassDockItem(
                                selected = selectedTab == AppNavTab.PROTECTION,
                                label = "Védelem",
                                icon = if (selectedTab == AppNavTab.PROTECTION) Icons.Filled.Shield else Icons.Outlined.Shield,
                                activeColor = Color(0xFF34D399),
                                onClick = { selectedTab = AppNavTab.PROTECTION }
                            )
                            GlassDockItem(
                                selected = selectedTab == AppNavTab.RULES,
                                label = "Szabályok",
                                icon = if (selectedTab == AppNavTab.RULES) Icons.Filled.Tune else Icons.Outlined.Tune,
                                activeColor = Color(0xFF818CF8),
                                onClick = { selectedTab = AppNavTab.RULES }
                            )
                            GlassDockItem(
                                selected = selectedTab == AppNavTab.VAULT,
                                label = "Szülői Tár",
                                icon = if (selectedTab == AppNavTab.VAULT) Icons.Filled.Lock else Icons.Outlined.Lock,
                                activeColor = Color(0xFFFBBF24),
                                onClick = { selectedTab = AppNavTab.VAULT }
                            )
                            GlassDockItem(
                                selected = selectedTab == AppNavTab.LOGS,
                                label = "Logok",
                                icon = if (selectedTab == AppNavTab.LOGS) Icons.AutoMirrored.Filled.ListAlt else Icons.AutoMirrored.Outlined.ListAlt,
                                activeColor = Color(0xFF38BDF8),
                                onClick = { selectedTab = AppNavTab.LOGS }
                            )
                        }
                    }
                }
            }
        ) { paddingValues ->
            val scrollState = rememberScrollState()
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .then(if (selectedTab != AppNavTab.LOGS) Modifier.verticalScroll(scrollState) else Modifier)
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Permission Warning (Translucent Frosted Banner)
                if (!hasOverlayPermission) {
                    GlassCard(
                        shape = RoundedCornerShape(20.dp),
                        borderBrush = Brush.linearGradient(
                            listOf(Color(0xFFF59E0B).copy(alpha = 0.6f), Color.White.copy(alpha = 0.1f))
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Warning,
                                contentDescription = null,
                                tint = Color(0xFFF59E0B),
                                modifier = Modifier.size(22.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Képernyő-hozzáférés szükséges",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp,
                                    color = Color.White
                                )
                                Text(
                                    text = "Szükséges a nemkívánatos képek maszkolásához.",
                                    fontSize = 11.sp,
                                    color = Color(0xFF94A3B8)
                                )
                            }
                            Button(
                                onClick = onRequestOverlayPermission,
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD97706)),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text("Engedély", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }

                // Dynamic Tab View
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

                        Spacer(modifier = Modifier.height(4.dp))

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

                    AppNavTab.LOGS -> {
                        DevLogsScreen()
                    }
                }

                if (selectedTab != AppNavTab.LOGS) {
                    Text(
                        text = "SafeFrame v0.0.2 • 100% on-device AI • Zéró adatgyűjtés",
                        fontSize = 11.sp,
                        color = Color(0xFF64748B),
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp, bottom = 4.dp)
                    )
                }
            }
        }

        // Parental PIN Pad Modal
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

@Composable
fun GlassDockItem(
    selected: Boolean,
    label: String,
    icon: ImageVector,
    activeColor: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(if (selected) Color.White.copy(alpha = 0.10f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (selected) activeColor else Color(0xFF64748B),
                modifier = Modifier.size(19.dp)
            )
            if (selected) {
                Text(
                    text = label,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color.White
                )
            }
        }
    }
}

@Composable
fun WindowStackingCard(
    onTriggerTest: () -> Unit,
    onDismissTest: () -> Unit,
    modifier: Modifier = Modifier
) {
    GlassCard(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(26.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Több ablak & Stackelés",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White
                    )
                    Text(
                        text = "Párhuzamos védelmi ablakok lebegő kártyakötegben",
                        fontSize = 12.sp,
                        color = Color(0xFF94A3B8)
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF38BDF8).copy(alpha = 0.15f))
                        .border(1.dp, Color(0xFF38BDF8).copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "Aktív",
                        fontSize = 11.sp,
                        color = Color(0xFF38BDF8),
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            HorizontalDivider(color = Color.White.copy(alpha = 0.08f))

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("🛡️", fontSize = 14.sp)
                    Text(
                        text = "Több különálló ablak minden kényes tartalomhoz",
                        color = Color(0xFFCBD5E1),
                        fontSize = 12.sp
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("🖐️", fontSize = 14.sp)
                    Text(
                        text = "Ujjal mozgatható (Drag & Drop) és egymásra halmozható",
                        color = Color(0xFFCBD5E1),
                        fontSize = 12.sp
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("📚", fontSize = 14.sp)
                    Text(
                        text = "Kártyaköteg (Stack) mód: z-order rétegzettség és átlapozhatóság",
                        color = Color(0xFFCBD5E1),
                        fontSize = 12.sp
                    )
                }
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
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4F46E5))
                ) {
                    Text("🧪 Teszt: 3 ablak & Stack", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }

                OutlinedButton(
                    onClick = onDismissTest,
                    shape = RoundedCornerShape(12.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.2f))
                ) {
                    Text("Bezárás", fontSize = 12.sp, color = Color(0xFFCBD5E1))
                }
            }
        }
    }
}

