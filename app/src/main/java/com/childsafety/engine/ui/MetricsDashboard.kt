package com.childsafety.engine.ui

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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.metrics.EngineMetricsSnapshot
import com.childsafety.engine.ui.theme.GlassCard
import com.childsafety.engine.ui.theme.Glassmorphism

/**
 * Gorgeous Bento Grid Hardware & AI Telemetry Dashboard.
 * Inspired by Dashboard.tsx with vibrant gradient icon squircle badges,
 * high-contrast values, and live performance metrics.
 */
@Composable
fun MetricsDashboard(metrics: EngineMetricsSnapshot, modifier: Modifier = Modifier) {
    GlassCard(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(26.dp)
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Header Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Rendszer & AI Telemetria",
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        letterSpacing = (-0.3).sp
                    )
                    Text(
                        text = "Valós idejű hardver és neurális modell diagnosztika",
                        fontSize = 12.sp,
                        color = Color(0xFF94A3B8)
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            if (metrics.isRunning) Glassmorphism.CyberLime.copy(alpha = 0.12f)
                            else Color.White.copy(alpha = 0.05f)
                        )
                        .border(
                            1.dp,
                            if (metrics.isRunning) Glassmorphism.CyberLime.copy(alpha = 0.40f)
                            else Color.White.copy(alpha = 0.10f),
                            RoundedCornerShape(8.dp)
                        )
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = if (metrics.isRunning) "● ÉLŐ MÉRÉS" else "○ SZÜNETEL",
                        color = if (metrics.isRunning) Glassmorphism.CyberLime else Color(0xFF94A3B8),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 0.8.sp
                    )
                }
            }

            HorizontalDivider(color = Color.White.copy(alpha = 0.08f))

            // 2x2 Bento Box Grid
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // Row 1: CPU + RAM
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    BentoMetricTile(
                        icon = Icons.Default.Memory,
                        iconGradient = Brush.linearGradient(listOf(Color(0xFF38BDF8), Color(0xFF2563EB))),
                        iconTint = Color.White,
                        label = "Processzor (CPU)",
                        value = "${metrics.cpuUsagePercent}%",
                        subtext = "App terheltség",
                        progress = (metrics.cpuUsagePercent / 100f).coerceIn(0f, 1f),
                        progressColor = Glassmorphism.ElectricCyan,
                        modifier = Modifier.weight(1f)
                    )

                    BentoMetricTile(
                        icon = Icons.Default.Storage,
                        iconGradient = Brush.linearGradient(listOf(Color(0xFFA855F7), Color(0xFF7C3AED))),
                        iconTint = Color.White,
                        label = "Memória (RAM)",
                        value = "${metrics.memoryUsageMb} MB",
                        subtext = "Szabad: ${metrics.availDeviceRamMb.toInt()} MB",
                        progress = (metrics.memoryUsageMb / (metrics.memoryUsageMb + metrics.availDeviceRamMb.coerceAtLeast(1f))).coerceIn(0f, 1f),
                        progressColor = Glassmorphism.NeonViolet,
                        modifier = Modifier.weight(1f)
                    )
                }

                // Row 2: Battery Watts + AI FPS
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    BentoMetricTile(
                        icon = Icons.Default.Bolt,
                        iconGradient = Brush.linearGradient(listOf(Color(0xFFFF9966), Color(0xFFFF5E62))),
                        iconTint = Color.White,
                        label = "Akkufogyasztás",
                        value = "${metrics.batteryWatts} W",
                        subtext = "${metrics.batteryVoltageMv} mV • ${metrics.batteryPct.toInt()}%",
                        progress = (metrics.batteryWatts / 10f).coerceIn(0f, 1f),
                        progressColor = Glassmorphism.SunsetCoral,
                        modifier = Modifier.weight(1f)
                    )

                    BentoMetricTile(
                        icon = Icons.Default.Speed,
                        iconGradient = Brush.linearGradient(listOf(Glassmorphism.CyberLime, Color(0xFF10B981))),
                        iconTint = Glassmorphism.CyberLimeDark,
                        label = "Képkocka & AI",
                        value = "${metrics.currentFps} FPS",
                        subtext = "Válaszidő: ${metrics.avgInferenceLatencyMs} ms",
                        progress = (metrics.currentFps / metrics.targetFps.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f),
                        progressColor = Glassmorphism.CyberLime,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

/**
 * Individual Bento Grid Tile with a glowing gradient icon box and progress bar.
 */
@Composable
fun BentoMetricTile(
    icon: ImageVector,
    iconGradient: Brush,
    iconTint: Color,
    label: String,
    value: String,
    subtext: String,
    progress: Float,
    progressColor: Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(Color.White.copy(alpha = 0.04f))
            .border(
                1.dp,
                Brush.linearGradient(
                    listOf(
                        Color.White.copy(alpha = 0.15f),
                        Color.White.copy(alpha = 0.03f)
                    )
                ),
                RoundedCornerShape(18.dp)
            )
            .padding(14.dp)
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Icon squircle badge
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(iconGradient),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(18.dp)
                    )
                }

                Text(
                    text = label,
                    fontSize = 11.sp,
                    color = Color(0xFF94A3B8),
                    fontWeight = FontWeight.Medium
                )
            }

            // Big high-contrast value
            Text(
                text = value,
                fontSize = 20.sp,
                fontWeight = FontWeight.ExtraBold,
                color = Color.White,
                letterSpacing = (-0.5).sp
            )

            // Progress bar
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color.White.copy(alpha = 0.08f))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(2.dp))
                        .background(progressColor)
                )
            }

            // Subtext
            Text(
                text = subtext,
                fontSize = 11.sp,
                color = Color(0xFF64748B),
                lineHeight = 14.sp
            )
        }
    }
}
