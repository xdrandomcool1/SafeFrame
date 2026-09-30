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
                // High-End Frosted Glass Obsidian Header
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
                        // Glowing Obsidian Squircle Badge
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (isServiceRunning) Glassmorphism.CyberLime.copy(alpha = 0.15f)
                                    else Color.White.copy(alpha = 0.06f)
                                )
                                .border(
                                    1.dp,
                                    if (isServiceRunning) Glassmorphism.CyberLime.copy(alpha = 0.50f)
                                    else Color.White.copy(alpha = 0.15f),
                                    RoundedCornerShape(12.dp)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Shield,
                                contentDescription = null,
                                tint = if (isServiceRunning) Glassmorphism.CyberLime else Color(0xFF818CF8),
                                modifier = Modifier.size(22.dp)
                            )
                        }

                        Column {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    "SafeFrame",
                                    fontSize = 17.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    letterSpacing = (-0.3).sp
                                )
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(Glassmorphism.CyberLime.copy(alpha = 0.15f))
                                        .border(1.dp, Glassmorphism.CyberLime.copy(alpha = 0.35f), RoundedCornerShape(6.dp))
                                        .padding(horizontal = 6.dp, vertical = 1.dp)
                                ) {
                                    Text("v0.0.6", fontSize = 10.sp, color = Glassmorphism.CyberLime, fontWeight = FontWeight.Bold)
                                }
                            }
                            Text(
                                if (isServiceRunning) "● Védve • On-Device AI" else "○ Védelem készenlétben",
                                fontSize = 11.sp,
                                color = if (isServiceRunning) Glassmorphism.CyberLime else Color(0xFF94A3B8),
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }

                    // Floating Glass Profile Tag
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color.White.copy(alpha = 0.05f))
                            .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(18.dp))
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(if (isServiceRunning) Glassmorphism.CyberLime else Color(0xFF64748B))
                            )
                            Text(
                                text = selectedProfile.name,
                                fontSize = 11.sp,
                                color = Color.White,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            },
            bottomBar = {
                // Floating Frosted Glass Capsule Dock (Directly inspired by gradient-menu-inline.tsx)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    GlassCard(
                        shape = RoundedCornerShape(36.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(68.dp),
                        borderBrush = Brush.linearGradient(
                            listOf(
                                Color.White.copy(alpha = 0.25f),
                                Color.White.copy(alpha = 0.05f),
                                Color.White.copy(alpha = 0.15f)
                            )
                        )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 8.dp),
                            horizontalArrangement = Arrangement.SpaceAround,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            // 1. Protection Tab (Cyber Lime -> Emerald)
                            GradientDockItem(
                                selected = selectedTab == AppNavTab.PROTECTION,
                                title = "Védelem",
                                icon = if (selectedTab == AppNavTab.PROTECTION) Icons.Filled.Shield else Icons.Outlined.Shield,
                                gradientColors = listOf(Color(0xFFBFF549), Color(0xFF10B981)),
                                activeContentColor = Color(0xFF031603),
                                onClick = { selectedTab = AppNavTab.PROTECTION }
                            )

                            // 2. Rules Tab (Electric Cyan -> Royal Blue)
                            GradientDockItem(
                                selected = selectedTab == AppNavTab.RULES,
                                title = "Szabályok",
                                icon = if (selectedTab == AppNavTab.RULES) Icons.Filled.Tune else Icons.Outlined.Tune,
                                gradientColors = listOf(Color(0xFF56CCF2), Color(0xFF2F80ED)),
                                activeContentColor = Color.White,
                                onClick = { selectedTab = AppNavTab.RULES }
                            )

                            // 3. Vault Tab (Neon Purple -> Magenta)
                            GradientDockItem(
                                selected = selectedTab == AppNavTab.VAULT,
                                title = "Szülői Tár",
                                icon = if (selectedTab == AppNavTab.VAULT) Icons.Filled.Lock else Icons.Outlined.Lock,
                                gradientColors = listOf(Color(0xFFA955FF), Color(0xFFEA51FF)),
                                activeContentColor = Color.White,
                                onClick = { selectedTab = AppNavTab.VAULT }
                            )

                            // 4. Logs Tab (Sunset Orange -> Flame Coral)
                            GradientDockItem(
                                selected = selectedTab == AppNavTab.LOGS,
                                title = "Logok",
                                icon = if (selectedTab == AppNavTab.LOGS) Icons.AutoMirrored.Filled.ListAlt else Icons.AutoMirrored.Outlined.ListAlt,
                                gradientColors = listOf(Color(0xFFFF9966), Color(0xFFFF5E62)),
                                activeContentColor = Color.White,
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
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Permission Warning (Translucent Frosted Banner)
                if (!hasOverlayPermission) {
                    GlassCard(
                        shape = RoundedCornerShape(20.dp),
                        borderBrush = Brush.linearGradient(
                            listOf(Glassmorphism.AmberWarning.copy(alpha = 0.7f), Color.White.copy(alpha = 0.1f))
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Glassmorphism.AmberWarning.copy(alpha = 0.15f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Warning,
                                    contentDescription = null,
                                    tint = Glassmorphism.AmberWarning,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Képernyő-hozzáférés szükséges",
                                    fontWeight = FontWeight.Bold,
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
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Glassmorphism.AmberWarning),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                            ) {
                                Text("Engedély", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.Black)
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

                    AppNavTab.LOGS -> {
                        DevLogsScreen()
                    }
                }

                if (selectedTab != AppNavTab.LOGS) {
                    Text(
                        text = "SafeFrame v0.0.6 • 100% on-device AI • Zéró adatgyűjtés",
                        fontSize = 11.sp,
                        color = Color(0xFF475569),
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp, bottom = 6.dp)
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

/**
 * Capsule Dock Item with vibrant active gradient and smooth pill expansion.
 * Faithfully matches the visual physics of gradient-menu-inline.tsx.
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
    val gradientBrush = Brush.linearGradient(gradientColors)

    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(24.dp))
            .then(
                if (selected) {
                    Modifier
                        .background(gradientBrush)
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                } else {
                    Modifier
                        .clickable(onClick = onClick)
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = title,
                tint = if (selected) activeContentColor else Color(0xFF94A3B8),
                modifier = Modifier.size(20.dp)
            )

            AnimatedVisibility(
                visible = selected,
                enter = fadeIn(tween(200)) + expandHorizontally(tween(200)),
                exit = fadeOut(tween(150)) + shrinkHorizontally(tween(150))
            ) {
                Text(
                    text = title,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = activeContentColor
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Glassmorphism.ElectricCyan.copy(alpha = 0.15f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Layers,
                            contentDescription = null,
                            tint = Glassmorphism.ElectricCyan,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Column {
                        Text(
                            text = "Több ablak & Stackelés",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Text(
                            text = "Párhuzamos lebegő védelmi ablakok",
                            fontSize = 12.sp,
                            color = Color(0xFF94A3B8)
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(Glassmorphism.ElectricCyan.copy(alpha = 0.12f))
                        .border(1.dp, Glassmorphism.ElectricCyan.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "Aktív",
                        fontSize = 11.sp,
                        color = Glassmorphism.ElectricCyan,
                        fontWeight = FontWeight.SemiBold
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
