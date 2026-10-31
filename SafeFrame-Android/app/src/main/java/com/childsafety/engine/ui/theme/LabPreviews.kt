package com.childsafety.engine.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.childsafety.engine.metrics.EngineMetricsSnapshot
import com.childsafety.engine.policy.ParentalProfile
import com.childsafety.engine.ui.components.CategoryControlCard
import com.childsafety.engine.ui.components.HeroRings
import com.childsafety.engine.ui.components.LiveProtectionCard
import com.childsafety.engine.ui.components.ProtectionHero
import kotlinx.coroutines.flow.MutableStateFlow

private val previewMetrics = MutableStateFlow(
    EngineMetricsSnapshot(
        currentFps = 4.9f, targetFps = 5, avgInferenceLatencyMs = 41.3f, tier2DeepScansTotal = 12,
        cpuUsagePercent = 18.2f, memoryUsageMb = 96f, availDeviceRamMb = 2100f, batteryWatts = 1.8f,
        batteryTempC = 33.1f, isRunning = true, activeModel = "nudenet_320n_int8.onnx"
    )
)

@Composable
private fun PreviewSurface(content: @Composable () -> Unit) {
    SafeFrameTheme {
        Column(
            Modifier
                .background(SafeFrameColors.Bg)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) { content() }
    }
}

@Preview(name = "Section header + title", widthDp = 380)
@Composable
private fun SectionHeaderPreview() = PreviewSurface {
    LabSectionHeader(1, "Protection // Élő", titleLead = "Élő", titleAccent = "védelem")
}

@Preview(name = "Buttons", widthDp = 380)
@Composable
private fun ButtonsPreview() = PreviewSurface {
    SlideButton("Védelem bekapcsolása", onClick = {}, prominent = true, modifier = Modifier.fillMaxWidth())
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MagneticToggle(running = false, label = "Indítás", onClick = {}, clock = DecorClock.Static)
        MagneticToggle(running = true, label = "Aktív", onClick = {}, clock = DecorClock.Static, size = 96.dp)
    }
}

@Preview(name = "Glow card", widthDp = 380)
@Composable
private fun GlowCardPreview() = PreviewSurface {
    LiveProtectionCard(isServiceRunning = true, metricsFlow = previewMetrics, clock = DecorClock.Static)
}

@Preview(name = "Dock + HUD", widthDp = 380)
@Composable
private fun DockPreview() = PreviewSurface {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        HudLabel("SYS // ONLINE", DecorClock.Static, caret = true)
        GlassPill { PulseDot(DecorClock.Static); Text("Szigorú védelem", style = SafeFrameTypography.Micro) }
    }
    PillDock(
        tabs = listOf(DockTab("Védelem", Icons.Default.Shield), DockTab("Metrikák", Icons.Default.Insights), DockTab("Szülői Tár", Icons.Default.Lock)),
        selectedIndex = 0,
        onSelect = {},
        modifier = Modifier.fillMaxWidth()
    )
}

@Preview(name = "Notice + categories", widthDp = 380, heightDp = 900)
@Composable
private fun CategoriesPreview() = PreviewSurface {
    LabNotice(
        "Képernyő-hozzáférés szükséges", "Szükséges a nemkívánatos képek valós idejű maszkolásához.",
        "Engedély", {}, SafeFrameColors.Warn, Icons.Default.Warning
    )
    CategoryControlCard(ParentalProfile.STRICT)
}

@Preview(name = "Hero", widthDp = 380, heightDp = 900)
@Composable
private fun HeroPreview() = SafeFrameTheme {
    AmbientBackground(clock = DecorClock.Static, showFloor = true) {
        Column(Modifier.padding(16.dp)) {
            ProtectionHero(isServiceRunning = true, metricsFlow = previewMetrics, clock = DecorClock.Static, onToggleClick = {})
        }
    }
}

@Preview(name = "Rings", widthDp = 300, heightDp = 300)
@Composable
private fun RingsPreview() = PreviewSurface {
    HeroRings(DecorClock.Static, active = true, modifier = Modifier.fillMaxWidth().padding(8.dp).then(Modifier))
}
