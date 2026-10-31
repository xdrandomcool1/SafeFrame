package com.childsafety.engine.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.metrics.BenchmarkSessionLogger
import com.childsafety.engine.metrics.EngineMetricsSnapshot
import com.childsafety.engine.ui.theme.GlassPanel
import com.childsafety.engine.ui.theme.LabGrid
import com.childsafety.engine.ui.theme.LabMeter
import com.childsafety.engine.ui.theme.LabTag
import com.childsafety.engine.ui.theme.SafeFrameColors
import com.childsafety.engine.ui.theme.SafeFrameFonts
import com.childsafety.engine.ui.theme.SafeFrameTypography
import com.childsafety.engine.ui.theme.SlideButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class MetricCell(
    val icon: ImageVector,
    val color: Color,
    val label: String,
    val value: String,
    val subtext: String,
    val progress: Float
)

/**
 * Telemetry grid (CPU / RAM / battery / AI FPS) + benchmark controls. Collects the metrics
 * flow itself, lifecycle-aware, so 1 Hz updates recompose only this card.
 */
@Composable
fun MetricsDashboard(metricsFlow: StateFlow<EngineMetricsSnapshot>, modifier: Modifier = Modifier) {
    val metrics by metricsFlow.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    GlassPanel(modifier = modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Rendszer & AI Telemetria", style = SafeFrameTypography.TitleM)
                Text("Valós idejű hardver és neurális modell diagnosztika", style = SafeFrameTypography.Body.copy(fontSize = 12.sp))
            }
            LabTag(if (metrics.isRunning) "● Élő" else "○ Szünetel", if (metrics.isRunning) SafeFrameColors.Cyan else SafeFrameColors.Muted)
        }

        val cells = listOf(
            MetricCell(Icons.Default.Memory, SafeFrameColors.Cyan, "CPU", "${metrics.cpuUsagePercent}%", "App terheltség",
                metrics.cpuUsagePercent / 100f),
            MetricCell(Icons.Default.Storage, SafeFrameColors.Violet, "RAM", "${metrics.memoryUsageMb} MB", "Szabad: ${metrics.availDeviceRamMb.toInt()} MB",
                metrics.memoryUsageMb / (metrics.memoryUsageMb + metrics.availDeviceRamMb.coerceAtLeast(1f))),
            MetricCell(Icons.Default.Bolt, SafeFrameColors.Warn, "Akku", "${metrics.batteryWatts} W",
                "${metrics.batteryVoltageMv} mV • ${metrics.batteryPct.toInt()}% • ${metrics.batteryTempC} °C", metrics.batteryWatts / 10f),
            MetricCell(Icons.Default.Speed, SafeFrameColors.Blue, "AI FPS", "${metrics.currentFps} FPS", "Válaszidő: ${metrics.avgInferenceLatencyMs} ms",
                metrics.currentFps / metrics.targetFps.coerceAtLeast(1).toFloat())
        )
        LabGrid(items = cells, columns = 2) { index, cell ->
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("M/${(index + 1).toString().padStart(2, '0')}", style = SafeFrameTypography.Micro.copy(color = SafeFrameColors.Violet, fontSize = 9.sp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(cell.icon, contentDescription = null, tint = cell.color, modifier = Modifier.size(14.dp))
                        Text(cell.label.uppercase(), style = SafeFrameTypography.Micro.copy(fontSize = 9.sp), modifier = Modifier.offset(x = 4.dp))
                    }
                }
                Text(cell.value, style = SafeFrameTypography.ValueS, maxLines = 1, overflow = TextOverflow.Ellipsis)
                LabMeter(cell.progress, color = cell.color)
                Text(cell.subtext, style = SafeFrameTypography.Body.copy(fontSize = 10.sp, lineHeight = 14.sp))
            }
        }

        Text(
            "Modell: ${metrics.activeModel.ifEmpty { "—" }} • Kihagyás: ${metrics.skipRatioPercent}% • Cél: ${metrics.targetFps} FPS".uppercase(),
            style = SafeFrameTypography.Micro.copy(fontSize = 9.sp)
        )

        // Benchmark controls (CSV export runs off the main thread)
        var isBenchmarking by remember { mutableStateOf(BenchmarkSessionLogger.isRecording()) }
        var exportPath by remember { mutableStateOf<String?>(null) }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Benchmark & Fogyasztás", style = SafeFrameTypography.BodyStrong.copy(fontSize = 13.sp))
            Text(
                if (isBenchmarking) "Adatgyűjtés folyamatban..." else (exportPath ?: "CSV exportálás SafeFramePower taggel"),
                style = SafeFrameTypography.Body.copy(fontSize = 11.sp, color = if (isBenchmarking) SafeFrameColors.Cyan else SafeFrameColors.Muted),
                maxLines = 2
            )
            SlideButton(
                text = if (isBenchmarking) "Leállítás & Mentés" else "Új Mérés",
                accent = if (isBenchmarking) SafeFrameColors.Warn else SafeFrameColors.Violet,
                onClick = {
                    if (isBenchmarking) {
                        isBenchmarking = false
                        scope.launch {
                            val path = withContext(Dispatchers.IO) { BenchmarkSessionLogger.stopSessionAndExport() }
                            exportPath = "Mentve: $path"
                        }
                    } else {
                        BenchmarkSessionLogger.startSession()
                        isBenchmarking = true
                        exportPath = null
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/** Very low-contrast outline "echo" word behind the metrics screen (static, no marquee). */
@Composable
fun MetricsEcho(modifier: Modifier = Modifier) {
    Box(modifier = modifier) {
        Text(
            "TELEMETRY",
            style = SafeFrameTypography.DisplayXL.copy(
                fontFamily = SafeFrameFonts.Unbounded,
                fontSize = 110.sp,
                lineHeight = 110.sp,
                color = SafeFrameColors.Violet.copy(alpha = 0.10f),
                drawStyle = Stroke(width = 2f)
            ),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip,
            modifier = Modifier.wrapContentWidth(unbounded = true, align = Alignment.Start)
        )
    }
}
