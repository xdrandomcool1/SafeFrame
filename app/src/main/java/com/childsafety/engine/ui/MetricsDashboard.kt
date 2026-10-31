package com.childsafety.engine.ui

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.metrics.EngineMetricsSnapshot
import com.childsafety.engine.ui.theme.Glassmorphism
import kotlinx.coroutines.flow.StateFlow

/**
 * Clean metrics dashboard with a 2x2 grid layout.
 * Collects the metrics flow internally so the 1 Hz telemetry updates only
 * recompose this card instead of the whole screen.
 */
@Composable
fun MetricsDashboard(metricsFlow: StateFlow<EngineMetricsSnapshot>, modifier: Modifier = Modifier) {
    val metrics by metricsFlow.collectAsStateWithLifecycle()
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = Glassmorphism.ObsidianSurface,
        border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.06f))
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Rendszer & AI Telemetria",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White
                    )
                    Text(
                        text = "Valós idejű hardver és neurális modell diagnosztika",
                        fontSize = 12.sp,
                        color = Color(0xFF94A3B8)
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = if (metrics.isRunning) Glassmorphism.CyberLime.copy(alpha = 0.08f)
                            else Glassmorphism.ObsidianMuted
                ) {
                    Text(
                        text = if (metrics.isRunning) "● Élő" else "○ Szünetel",
                        color = if (metrics.isRunning) Glassmorphism.CyberLime else Color(0xFF94A3B8),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            HorizontalDivider(color = Color.White.copy(alpha = 0.06f))

            // 2x2 Grid
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MetricTile(
                        icon = Icons.Default.Memory,
                        iconColor = Glassmorphism.ElectricCyan,
                        label = "CPU",
                        value = "${metrics.cpuUsagePercent}%",
                        subtext = "App terheltség",
                        progress = (metrics.cpuUsagePercent / 100f).coerceIn(0f, 1f),
                        progressColor = Glassmorphism.ElectricCyan,
                        modifier = Modifier.weight(1f)
                    )
                    MetricTile(
                        icon = Icons.Default.Storage,
                        iconColor = Glassmorphism.NeonViolet,
                        label = "RAM",
                        value = "${metrics.memoryUsageMb} MB",
                        subtext = "Szabad: ${metrics.availDeviceRamMb.toInt()} MB",
                        progress = (metrics.memoryUsageMb / (metrics.memoryUsageMb + metrics.availDeviceRamMb.coerceAtLeast(1f))).coerceIn(0f, 1f),
                        progressColor = Glassmorphism.NeonViolet,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MetricTile(
                        icon = Icons.Default.Bolt,
                        iconColor = Glassmorphism.SunsetOrange,
                        label = "Akku",
                        value = "${metrics.batteryWatts} W",
                        subtext = "${metrics.batteryVoltageMv} mV • ${metrics.batteryPct.toInt()}%",
                        progress = (metrics.batteryWatts / 10f).coerceIn(0f, 1f),
                        progressColor = Glassmorphism.SunsetOrange,
                        modifier = Modifier.weight(1f)
                    )
                    MetricTile(
                        icon = Icons.Default.Speed,
                        iconColor = Glassmorphism.CyberLime,
                        label = "AI FPS",
                        value = "${metrics.currentFps} FPS",
                        subtext = "Válaszidő: ${metrics.avgInferenceLatencyMs} ms",
                        progress = (metrics.currentFps / metrics.targetFps.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f),
                        progressColor = Glassmorphism.CyberLime,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            
            // Benchmark Controls
            val context = androidx.compose.ui.platform.LocalContext.current
            var isBenchmarking by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(com.childsafety.engine.metrics.BenchmarkSessionLogger.isRecording()) }
            var exportPath by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
            
            HorizontalDivider(color = Color.White.copy(alpha = 0.06f))
            
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Benchmark & Fogyasztás",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White
                    )
                    Text(
                        text = if (isBenchmarking) "Adatgyűjtés folyamatban..." else (exportPath ?: "CSV exportálás SafeFramePower taggel"),
                        fontSize = 11.sp,
                        color = if (isBenchmarking) Glassmorphism.CyberLime else Color(0xFF94A3B8),
                        maxLines = 2
                    )
                }
                
                Button(
                    onClick = {
                        if (isBenchmarking) {
                            exportPath = "Mentve: ${com.childsafety.engine.metrics.BenchmarkSessionLogger.stopSessionAndExport()}"
                            isBenchmarking = false
                        } else {
                            com.childsafety.engine.metrics.BenchmarkSessionLogger.startSession()
                            isBenchmarking = true
                            exportPath = null
                        }
                    },
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isBenchmarking) Glassmorphism.SunsetOrange else Glassmorphism.ElectricCyan
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.height(32.dp)
                ) {
                    Text(
                        text = if (isBenchmarking) "Leállítás & Mentés" else "Új Mérés",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isBenchmarking) Color.White else Color.Black
                    )
                }
            }
        }
    }
}

/**
 * Individual metric tile with icon, value, and progress bar.
 */
@Composable
fun MetricTile(
    icon: ImageVector,
    iconColor: Color,
    label: String,
    value: String,
    subtext: String,
    progress: Float,
    progressColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = Glassmorphism.ObsidianElevated,
        border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.04f))
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = iconColor.copy(alpha = 0.10f),
                    modifier = Modifier.size(30.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = iconColor,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                Text(
                    text = label,
                    fontSize = 11.sp,
                    color = Color(0xFF94A3B8),
                    fontWeight = FontWeight.Medium
                )
            }

            Text(
                text = value,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )

            // Progress bar
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color.White.copy(alpha = 0.06f))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(2.dp))
                        .background(progressColor)
                )
            }

            Text(
                text = subtext,
                fontSize = 11.sp,
                color = Color(0xFF64748B),
                lineHeight = 14.sp
            )
        }
    }
}

// Keep old function name for backward compat (BentoMetricTile)
@Suppress("UNUSED_PARAMETER")
@Composable
fun BentoMetricTile(
    icon: ImageVector,
    iconGradient: androidx.compose.ui.graphics.Brush,
    iconTint: Color,
    label: String,
    value: String,
    subtext: String,
    progress: Float,
    progressColor: Color,
    modifier: Modifier = Modifier
) {
    MetricTile(
        icon = icon,
        iconColor = progressColor,
        label = label,
        value = value,
        subtext = subtext,
        progress = progress,
        progressColor = progressColor,
        modifier = modifier
    )
}
