package com.childsafety.engine.ui

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.childsafety.engine.logging.AppLogger
import com.childsafety.engine.logging.LogEntry
import com.childsafety.engine.logging.LogLevel
import com.childsafety.engine.ui.theme.Glassmorphism

enum class LogFilterType {
    ALL,
    ERRORS_ONLY,
    AI_DETECTIONS,
    METRICS
}

/**
 * Clean developer diagnostics screen with live filtering and log cards.
 */
@Composable
fun DevLogsScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val logs by AppLogger.logs.collectAsStateWithLifecycle()
    var selectedFilter by remember { mutableStateOf(LogFilterType.ALL) }
    val listState = rememberLazyListState()

    val filteredLogs = remember(logs, selectedFilter) {
        when (selectedFilter) {
            LogFilterType.ALL -> logs.reversed()
            LogFilterType.ERRORS_ONLY -> logs.filter { it.level == LogLevel.ERROR || it.level == LogLevel.WARN }.reversed()
            LogFilterType.AI_DETECTIONS -> logs.filter { it.tag.contains("SafetyEngine", ignoreCase = true) || it.tag.contains("AI", ignoreCase = true) }.reversed()
            LogFilterType.METRICS -> logs.filter { it.level == LogLevel.METRIC || it.tag.contains("Perf", ignoreCase = true) }.reversed()
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header Card
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Glassmorphism.ObsidianSurface,
            border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.06f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "Fejlesztői Diagnosztika",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White
                        )
                        Text(
                            text = "${logs.size} bejegyzés a memóriában",
                            fontSize = 12.sp,
                            color = Color(0xFF94A3B8)
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilledTonalButton(
                            onClick = {
                                val fullText = AppLogger.readFullLogFileText()
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                val clip = ClipData.newPlainText("SafeFrame Logs", fullText)
                                cm.setPrimaryClip(clip)
                                Toast.makeText(context, "Teljes logfájl kimásolva!", Toast.LENGTH_SHORT).show()
                            },
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = Glassmorphism.ElectricCyan.copy(alpha = 0.12f),
                                contentColor = Glassmorphism.ElectricCyan
                            )
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Másolás", fontSize = 11.sp, fontWeight = FontWeight.Medium)
                        }

                        FilledTonalButton(
                            onClick = { shareLogFile(context) },
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = Glassmorphism.CyberLime.copy(alpha = 0.10f),
                                contentColor = Glassmorphism.CyberLime
                            )
                        ) {
                            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Export", fontSize = 11.sp, fontWeight = FontWeight.Medium)
                        }

                        FilledTonalButton(
                            onClick = {
                                AppLogger.clear()
                                Toast.makeText(context, "Logok törölve", Toast.LENGTH_SHORT).show()
                            },
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = Glassmorphism.SunsetCoral.copy(alpha = 0.10f),
                                contentColor = Glassmorphism.SunsetCoral
                            )
                        ) {
                            Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Törlés", fontSize = 11.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }

                // Log file path
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = Glassmorphism.ObsidianElevated,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            val path = AppLogger.getLogFilePath()
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val clip = ClipData.newPlainText("SafeFrame Log Path", path)
                            cm.setPrimaryClip(clip)
                            Toast.makeText(context, "Fájl útvonala másolva!", Toast.LENGTH_SHORT).show()
                        }
                ) {
                    Text(
                        text = "Naplófájl: ${AppLogger.getLogFilePath()}",
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = Color(0xFF94A3B8),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                }

                // Filter Chips
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    LogFilterChip(
                        label = "Mind (${logs.size})",
                        selected = selectedFilter == LogFilterType.ALL,
                        activeColor = Glassmorphism.ElectricCyan,
                        onClick = { selectedFilter = LogFilterType.ALL }
                    )
                    LogFilterChip(
                        label = "Hibák",
                        selected = selectedFilter == LogFilterType.ERRORS_ONLY,
                        activeColor = Glassmorphism.SunsetCoral,
                        onClick = { selectedFilter = LogFilterType.ERRORS_ONLY }
                    )
                    LogFilterChip(
                        label = "AI Detekció",
                        selected = selectedFilter == LogFilterType.AI_DETECTIONS,
                        activeColor = Glassmorphism.CyberLime,
                        onClick = { selectedFilter = LogFilterType.AI_DETECTIONS }
                    )
                    LogFilterChip(
                        label = "Metrikák",
                        selected = selectedFilter == LogFilterType.METRICS,
                        activeColor = Glassmorphism.NeonViolet,
                        onClick = { selectedFilter = LogFilterType.METRICS }
                    )
                }
            }
        }

        // Logs List
        if (filteredLogs.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Nincsenek megjeleníthető logok ehhez a szűrőhöz.",
                    color = Color(0xFF94A3B8),
                    fontSize = 14.sp
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(filteredLogs, key = { it.id }) { entry ->
                    LogEntryCard(entry)
                }
            }
        }
    }
}

@Composable
fun LogFilterChip(
    label: String,
    selected: Boolean,
    activeColor: Color,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (selected) activeColor.copy(alpha = 0.10f) else Glassmorphism.ObsidianElevated,
        border = if (selected) androidx.compose.foundation.BorderStroke(1.dp, activeColor.copy(alpha = 0.25f))
               else androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = 0.04f)),
        modifier = Modifier.clickable { onClick() }
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            color = if (selected) activeColor else Color(0xFF94A3B8),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
        )
    }
}

@Composable
fun LogEntryCard(entry: LogEntry) {
    val levelColor = when (entry.level) {
        LogLevel.ERROR -> Glassmorphism.SunsetCoral
        LogLevel.WARN -> Glassmorphism.AmberWarning
        LogLevel.METRIC -> Glassmorphism.CyberLime
        LogLevel.INFO -> Glassmorphism.ElectricCyan
        LogLevel.DEBUG -> Color(0xFF64748B)
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = when (entry.level) {
            LogLevel.ERROR -> Color(0xFF450A0A).copy(alpha = 0.4f)
            LogLevel.WARN -> Color(0xFF451A03).copy(alpha = 0.4f)
            LogLevel.METRIC -> Color(0xFF032810).copy(alpha = 0.4f)
            else -> Glassmorphism.ObsidianElevated
        },
        border = androidx.compose.foundation.BorderStroke(1.dp, levelColor.copy(alpha = 0.12f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = levelColor.copy(alpha = 0.12f)
                    ) {
                        Text(
                            text = entry.level.name,
                            color = levelColor,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }

                    Text(
                        text = "[${entry.tag}]",
                        color = Color(0xFFE2E8F0),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                Text(
                    text = entry.formattedTime,
                    color = Color(0xFF64748B),
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace
                )
            }

            Text(
                text = entry.message,
                color = Color(0xFFF8FAFC),
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                lineHeight = 16.sp
            )

            if (entry.throwableString != null) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = Color.Black.copy(alpha = 0.4f),
                    border = androidx.compose.foundation.BorderStroke(1.dp, Glassmorphism.SunsetCoral.copy(alpha = 0.15f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = entry.throwableString,
                        color = Glassmorphism.SunsetCoral,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(8.dp)
                    )
                }
            }
        }
    }
}

private fun shareLogFile(context: Context) {
    try {
        AppLogger.flush()
        val file = AppLogger.getLogFile()
        if (file != null && file.exists()) {
            val uri = androidx.core.content.FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                putExtra(android.content.Intent.EXTRA_SUBJECT, "SafeFrame Log - ${file.name}")
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(android.content.Intent.createChooser(intent, "SafeFrame Log Exportálása"))
        } else {
            val fullText = AppLogger.readFullLogFileText()
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText("SafeFrame Logs", fullText)
            cm.setPrimaryClip(clip)
            Toast.makeText(context, "Logfájl kimásolva a vágólapra!", Toast.LENGTH_SHORT).show()
        }
    } catch (e: Exception) {
        val fullText = AppLogger.readFullLogFileText()
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText("SafeFrame Logs", fullText)
        cm.setPrimaryClip(clip)
        Toast.makeText(context, "Logfájl kimásolva a vágólapra!", Toast.LENGTH_SHORT).show()
    }
}
