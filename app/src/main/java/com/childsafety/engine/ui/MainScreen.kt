package com.childsafety.engine.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.childsafety.engine.BuildConfig
import com.childsafety.engine.metrics.EngineMetricsSnapshot
import com.childsafety.engine.policy.ParentalProfile
import com.childsafety.engine.ui.components.CategoryControlCard
import com.childsafety.engine.ui.components.LiveProtectionCard
import com.childsafety.engine.ui.components.ParentVaultCard
import com.childsafety.engine.ui.components.PinDialogMode
import com.childsafety.engine.ui.components.PinPadDialog
import com.childsafety.engine.ui.components.ProtectionHero
import com.childsafety.engine.ui.theme.AmbientBackground
import com.childsafety.engine.ui.theme.DecorClock
import com.childsafety.engine.ui.theme.DockTab
import com.childsafety.engine.ui.theme.GlassPanel
import com.childsafety.engine.ui.theme.GlassPill
import com.childsafety.engine.ui.theme.LabChip
import com.childsafety.engine.ui.theme.LabNotice
import com.childsafety.engine.ui.theme.LabSectionHeader
import com.childsafety.engine.ui.theme.LabTag
import com.childsafety.engine.ui.theme.PillDock
import com.childsafety.engine.ui.theme.PulseDot
import com.childsafety.engine.ui.theme.SafeFrameColors
import com.childsafety.engine.ui.theme.SafeFrameFonts
import com.childsafety.engine.ui.theme.SafeFrameSpacing
import com.childsafety.engine.ui.theme.SafeFrameTypography
import com.childsafety.engine.ui.theme.SlideButton
import com.childsafety.engine.ui.theme.labReveal
import com.childsafety.engine.ui.theme.rememberDecorClock
import kotlinx.coroutines.flow.StateFlow

enum class AppNavTab {
    PROTECTION,
    METRICS,
    VAULT
}

private val DockTabs = listOf(
    DockTab("Védelem", Icons.Default.Shield),
    DockTab("Metrikák", Icons.Default.Insights),
    DockTab("Szülői Tár", Icons.Default.Lock)
)

/** Space reserved under scrolling content for the floating dock. */
private val DockClearance = 104.dp

@Composable
fun MainScreen(
    isServiceRunning: Boolean,
    hasOverlayPermission: Boolean,
    isBatteryOptimizationIgnored: Boolean = true,
    metricsFlow: StateFlow<EngineMetricsSnapshot>,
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
    var selectedTab by rememberSaveable { mutableStateOf(AppNavTab.PROTECTION) }
    var showPinDialog by remember { mutableStateOf(false) }
    var pinDialogMode by remember { mutableStateOf(PinDialogMode.AUTHENTICATE_TO_STOP) }
    var pinErrorMessage by remember { mutableStateOf<String?>(null) }
    // Always sourced from BuildConfig so the UI can never drift from the Gradle versionName.
    val appVersionTag = "v${BuildConfig.VERSION_NAME}"

    // One shared decor clock; only the home tab animates, Metrics/Vault stay still.
    val clock = rememberDecorClock(active = selectedTab == AppNavTab.PROTECTION && !showPinDialog)

    val onToggle = {
        if (isServiceRunning) {
            pinDialogMode = PinDialogMode.AUTHENTICATE_TO_STOP
            pinErrorMessage = null
            showPinDialog = true
        } else if (!hasOverlayPermission) {
            onRequestOverlayPermission()
        } else {
            onStartProtection()
        }
    }

    AmbientBackground(
        clock = clock,
        showFloor = selectedTab == AppNavTab.PROTECTION,
        calm = selectedTab != AppNavTab.PROTECTION
    ) {
        Column(Modifier.fillMaxSize()) {
            TopBar(isServiceRunning, selectedProfile, appVersionTag, clock)

            Box(
                Modifier
                    .weight(1f)
                    .drawWithContent {
                        drawContent()
                        // Soft scrim under the header instead of a hard clip line (no offscreen layer)
                        drawRect(
                            Brush.verticalGradient(listOf(SafeFrameColors.Bg, Color.Transparent), endY = 28.dp.toPx()),
                            size = Size(size.width, 28.dp.toPx())
                        )
                    }
            ) {
                val contentPadding = PaddingValues(
                    start = SafeFrameSpacing.Gutter, end = SafeFrameSpacing.Gutter, top = 24.dp, bottom = DockClearance
                )
                when (selectedTab) {
                    AppNavTab.PROTECTION -> ScrollTab(contentPadding) {
                        PermissionNotices(
                            hasOverlayPermission, isBatteryOptimizationIgnored,
                            onRequestOverlayPermission, onRequestBatteryOptimization
                        )
                        ProtectionHero(
                            isServiceRunning = isServiceRunning,
                            metricsFlow = metricsFlow,
                            clock = clock,
                            onToggleClick = onToggle
                        )
                        Spacer(Modifier.height(SafeFrameSpacing.Section))
                        LabSectionHeader(1, "Protection // Élő", Modifier.labReveal(7), "Élő", "védelem")
                        LiveProtectionCard(isServiceRunning, metricsFlow, clock, Modifier.labReveal(8))
                        Spacer(Modifier.height(SafeFrameSpacing.Section))
                        LabSectionHeader(2, "Categories // Szabályok", Modifier.labReveal(9), "Védelmi", "kategóriák")
                        ProfileSelector(selectedProfile = selectedProfile, onProfileSelected = onProfileSelected)
                        CategoryControlCard(currentProfile = selectedProfile)
                        Footer(appVersionTag)
                    }

                    AppNavTab.METRICS -> MetricsTab(metricsFlow, contentPadding)

                    AppNavTab.VAULT -> ScrollTab(contentPadding) {
                        LabSectionHeader(3, "Parent vault // Tár", Modifier.labReveal(0), "Szülői", "tár")
                        ParentVaultCard(
                            isPinConfigured = isPinSet,
                            lockoutSeconds = lockoutSeconds,
                            recoveryCode = generatedRecoveryCode,
                            onChangePinClick = {
                                pinDialogMode = PinDialogMode.SETUP_NEW_PIN
                                pinErrorMessage = null
                                showPinDialog = true
                            },
                            modifier = Modifier.labReveal(1)
                        )
                        WindowStackingCard(onTriggerTestStack, onDismissTestStack, Modifier.labReveal(2))
                        Footer(appVersionTag)
                    }
                }
            }
        }

        PillDock(
            tabs = DockTabs,
            selectedIndex = selectedTab.ordinal,
            onSelect = { selectedTab = AppNavTab.entries[it] },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = SafeFrameSpacing.Gutter, vertical = 12.dp)
                .widthIn(max = 480.dp)
                .fillMaxWidth()
        )
    }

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

@Composable
private fun ScrollTab(contentPadding: PaddingValues, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding),
        verticalArrangement = Arrangement.spacedBy(SafeFrameSpacing.Gap)
    ) {
        content()
    }
}

@Composable
private fun TopBar(isServiceRunning: Boolean, profile: ParentalProfile, version: String, clock: DecorClock) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = SafeFrameSpacing.Gutter, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // nav__mark: conic-gradient tile (static; one less infinite animation on screen)
            Box(
                Modifier
                    .size(26.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(
                        Brush.sweepGradient(
                            listOf(SafeFrameColors.Violet, SafeFrameColors.Cyan, SafeFrameColors.White, SafeFrameColors.Violet)
                        )
                    )
            )
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("SAFE", style = SafeFrameTypography.TitleM.copy(fontSize = 15.sp))
                    Text("/", style = SafeFrameTypography.TitleM.copy(fontSize = 15.sp, color = SafeFrameColors.Violet))
                    Text("FRAME", style = SafeFrameTypography.TitleM.copy(fontSize = 15.sp))
                    Text(
                        version,
                        style = SafeFrameTypography.Micro.copy(fontSize = 9.sp, letterSpacing = 0.sp),
                        modifier = Modifier
                            .padding(start = 8.dp)
                            .clip(RoundedCornerShape(50))
                            .border(1.dp, SafeFrameColors.Line, RoundedCornerShape(50))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Text(
                    (if (isServiceRunning) "Védve • On-Device AI" else "Védelem készenlétben").uppercase(),
                    style = SafeFrameTypography.Micro.copy(
                        fontSize = 9.sp,
                        color = if (isServiceRunning) SafeFrameColors.Cyan else SafeFrameColors.Muted
                    )
                )
            }
        }
        GlassPill {
            PulseDot(clock, active = isServiceRunning)
            Text(profile.name, style = SafeFrameTypography.Micro.copy(color = SafeFrameColors.White, letterSpacing = 0.04.em), maxLines = 1)
        }
    }
}

@Composable
private fun PermissionNotices(
    hasOverlayPermission: Boolean,
    isBatteryOptimizationIgnored: Boolean,
    onRequestOverlayPermission: () -> Unit,
    onRequestBatteryOptimization: () -> Unit
) {
    if (!hasOverlayPermission) {
        LabNotice(
            title = "Képernyő-hozzáférés szükséges",
            body = "Szükséges a nemkívánatos képek valós idejű maszkolásához.",
            actionLabel = "Engedély",
            onAction = onRequestOverlayPermission,
            accent = SafeFrameColors.Warn,
            icon = Icons.Default.Warning
        )
    }
    // Critical for Xiaomi / HyperOS / Samsung background persistence
    if (!isBatteryOptimizationIgnored) {
        LabNotice(
            title = "Háttérben futás leállhat!",
            body = "A Xiaomi / Samsung akkumulátorkímélő leállítja a védelmet. Engedélyezd a 'Korlátlan' futást!",
            actionLabel = "Feloldás",
            onAction = onRequestBatteryOptimization,
            accent = SafeFrameColors.Danger,
            icon = Icons.Default.BatteryAlert
        )
    }
}

@Composable
private fun MetricsTab(metricsFlow: StateFlow<EngineMetricsSnapshot>, contentPadding: PaddingValues) {
    var showLogs by rememberSaveable { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        MetricsEcho(Modifier.align(Alignment.CenterStart).padding(start = 8.dp))
        Column(Modifier.fillMaxSize()) {
            Column(
                Modifier.padding(horizontal = SafeFrameSpacing.Gutter).padding(top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(SafeFrameSpacing.Gap)
            ) {
                LabSectionHeader(4, "Metrics // Telemetria", Modifier.labReveal(0), "Rendszer", "metrikák")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LabChip("Telemetria", selected = !showLogs, onClick = { showLogs = false })
                    LabChip("Fejlesztői naplók", selected = showLogs, onClick = { showLogs = true }, accent = SafeFrameColors.Cyan)
                }
            }
            val innerPadding = PaddingValues(
                start = contentPadding.calculateLeftPadding(androidx.compose.ui.unit.LayoutDirection.Ltr),
                end = contentPadding.calculateRightPadding(androidx.compose.ui.unit.LayoutDirection.Ltr),
                top = 12.dp,
                bottom = contentPadding.calculateBottomPadding()
            )
            if (showLogs) {
                // LazyColumn: owns its scrolling; collects logs only while visible
                DevLogsScreen(Modifier.weight(1f), contentPadding = innerPadding)
            } else {
                Column(
                    Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState())
                        .padding(innerPadding),
                    verticalArrangement = Arrangement.spacedBy(SafeFrameSpacing.Gap)
                ) {
                    MetricsDashboard(metricsFlow = metricsFlow, modifier = Modifier.labReveal(1))
                }
            }
        }
    }
}

@Composable
private fun Footer(version: String) {
    Text(
        text = "SafeFrame $version • 100% on-device AI • Zéró adatgyűjtés".uppercase(),
        style = SafeFrameTypography.Micro.copy(fontSize = 9.sp, color = SafeFrameColors.Faint),
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 20.dp, bottom = 6.dp)
    )
}

@Composable
fun WindowStackingCard(
    onTriggerTest: () -> Unit,
    onDismissTest: () -> Unit,
    modifier: Modifier = Modifier
) {
    GlassPanel(modifier = modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Több ablak & Stackelés", style = SafeFrameTypography.TitleM.copy(fontSize = 15.sp))
                Text("Párhuzamos lebegő védelmi ablakok", style = SafeFrameTypography.Body.copy(fontSize = 12.sp))
            }
            LabTag("Aktív")
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            StackFeatureRow("01", "Több különálló ablak minden kényes tartalomhoz")
            StackFeatureRow("02", "Ujjal mozgatható (Drag & Drop) és egymásra halmozható")
            StackFeatureRow("03", "Kártyaköteg (Stack) mód: z-order rétegzettség és átlapozhatóság")
        }
        SlideButton("Teszt: 3 ablak & Stack", onClick = onTriggerTest, accent = SafeFrameColors.Cyan, modifier = Modifier.fillMaxWidth())
        SlideButton("Bezárás", onClick = onDismissTest, accent = SafeFrameColors.Blue, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun StackFeatureRow(index: String, text: String) {
    Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(index, style = SafeFrameTypography.Micro.copy(color = SafeFrameColors.Violet, fontFamily = SafeFrameFonts.SpaceMono))
        Text(text, style = SafeFrameTypography.Body.copy(fontSize = 12.sp, lineHeight = 18.sp))
    }
}
