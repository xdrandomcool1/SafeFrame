package com.childsafety.engine.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.metrics.EngineMetricsSnapshot
import com.childsafety.engine.ui.theme.GlassCard

@Composable
fun MetricsDashboard(metrics: EngineMetricsSnapshot, modifier: Modifier = Modifier) {
    GlassCard(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(26.dp)
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        text = "Rendszer és Hardver Diagnosztika",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White
                    )
                    Text(
                        text = "Valós idejű CPU, RAM és fogyasztásmérés",
                        fontSize = 12.sp,
                        color = Color(0xFF94A3B8)
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (metrics.isRunning) Color(0xFF0F2E22) else Color(0xFF1E2433))
                        .border(
                            1.dp,
                            if (metrics.isRunning) Color(0xFF1E523E) else Color(0xFF2E374D),
                            RoundedCornerShape(8.dp)
                        )
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = if (metrics.isRunning) "● AKTÍV" else "○ SZÜNETEL",
                        color = if (metrics.isRunning) Color(0xFF6EE7B7) else Color(0xFF94A3B8),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.5.sp
                    )
                }
            }

            HorizontalDivider(color = Color.White.copy(alpha = 0.08f))

            // Row 1: CPU and RAM
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                GlassMetricItem(
                    label = "Processzor (CPU)",
                    value = "${metrics.cpuUsagePercent}%",
                    subtext = "App terheltség"
                )
                GlassMetricItem(
                    label = "Memória (RAM)",
                    value = "${metrics.memoryUsageMb} MB",
                    subtext = "Szabad: ${metrics.availDeviceRamMb.toInt()} MB"
                )
            }

            // Row 2: Battery Power (Watts) and Battery Status
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                GlassMetricItem(
                    label = "Akkufogyasztás",
                    value = "${metrics.batteryWatts} W",
                    subtext = "${metrics.batteryVoltageMv} mV • ${metrics.batteryCurrentMa.toInt()} mA"
                )
                GlassMetricItem(
                    label = "Akkumulátor",
                    value = "${metrics.batteryPct.toInt()}%",
                    subtext = "Hőm: ${metrics.batteryTempC}°C"
                )
            }

            // Row 3: Frame Rate and Inference Latency
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                GlassMetricItem(
                    label = "Feldolgozás (FPS)",
                    value = "${metrics.currentFps} FPS",
                    subtext = "Cél: ${metrics.targetFps} FPS (Skip: ${metrics.skipRatioPercent}%)"
                )
                GlassMetricItem(
                    label = "AI Válaszidő",
                    value = "${metrics.avgInferenceLatencyMs} ms",
                    subtext = "YOLOv8 On-Device NPU/CPU"
                )
            }
        }
    }
}

@Composable
fun GlassMetricItem(
    label: String,
    value: String,
    subtext: String,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .width(148.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color.White.copy(alpha = 0.04f))
            .border(
                1.dp,
                Color.White.copy(alpha = 0.08f),
                RoundedCornerShape(16.dp)
            )
            .padding(12.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = label,
                fontSize = 11.sp,
                color = Color(0xFF94A3B8),
                fontWeight = FontWeight.Normal
            )
            Text(
                text = value,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White
            )
            Text(
                text = subtext,
                fontSize = 10.sp,
                color = Color(0xFF64748B),
                lineHeight = 13.sp
            )
        }
    }
}
