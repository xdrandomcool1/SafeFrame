package com.childsafety.engine.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import com.childsafety.engine.ui.theme.GlassCard

enum class LogFilterType {
    ALL,
    ERRORS_ONLY,
    AI_DETECTIONS,
    METRICS
}

@Composable
fun DevLogsScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val logs by AppLogger.logs.collectAsState()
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
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header Card with Actions
        GlassCard(
            shape = RoundedCornerShape(20.dp),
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
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Text(
                            text = "${logs.size} bejegyzés a memóriában",
                            fontSize = 12.sp,
                            color = Color(0xFF94A3B8)
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(
                            onClick = {
                                val fullText = AppLogger.readFullLogFileText()
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                val clip = ClipData.newPlainText("SafeFrame Logs", fullText)
                                cm.setPrimaryClip(clip)
                                Toast.makeText(context, "Teljes logfájl kimásolva!", Toast.LENGTH_SHORT).show()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB)),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(3.dp))
                            Text("Másolás", fontSize = 11.sp)
                        }

                        Button(
                            onClick = {
                                shareLogFile(context)
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0D9488)),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(3.dp))
                            Text("Megosztás", fontSize = 11.sp)
                        }

                        OutlinedButton(
                            onClick = {
                                AppLogger.clear()
                                Toast.makeText(context, "Logok törölve", Toast.LENGTH_SHORT).show()
                            },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFEF4444)),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(3.dp))
                            Text("Törlés", fontSize = 11.sp)
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.White.copy(alpha = 0.05f))
                        .clickable {
                            val path = AppLogger.getLogFilePath()
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val clip = ClipData.newPlainText("SafeFrame Log Path", path)
                            cm.setPrimaryClip(clip)
                            Toast.makeText(context, "Fájl útvonala másolva!", Toast.LENGTH_SHORT).show()
                        }
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "Naplófájl (indításonként külön): ${AppLogger.getLogFilePath()}",
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = Color(0xFF94A3B8)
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
                        onClick = { selectedFilter = LogFilterType.ALL }
                    )
                    LogFilterChip(
                        label = "Hibák",
                        selected = selectedFilter == LogFilterType.ERRORS_ONLY,
                        onClick = { selectedFilter = LogFilterType.ERRORS_ONLY }
                    )
                    LogFilterChip(
                        label = "AI Detekció",
                        selected = selectedFilter == LogFilterType.AI_DETECTIONS,
                        onClick = { selectedFilter = LogFilterType.AI_DETECTIONS }
                    )
                    LogFilterChip(
                        label = "Metrikák",
                        selected = selectedFilter == LogFilterType.METRICS,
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
                verticalArrangement = Arrangement.spacedBy(8.dp)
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
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) Color(0xFF3B82F6).copy(alpha = 0.25f) else Color.White.copy(alpha = 0.05f))
            .border(
                1.dp,
                if (selected) Color(0xFF60A5FA) else Color.White.copy(alpha = 0.10f),
                RoundedCornerShape(8.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) Color(0xFF93C5FD) else Color(0xFF94A3B8)
        )
    }
}

@Composable
fun LogEntryCard(entry: LogEntry) {
    val levelColor = when (entry.level) {
        LogLevel.ERROR -> Color(0xFFEF4444)
        LogLevel.WARN -> Color(0xFFF59E0B)
        LogLevel.METRIC -> Color(0xFF10B981)
        LogLevel.INFO -> Color(0xFF3B82F6)
        LogLevel.DEBUG -> Color(0xFF64748B)
    }

    val bgColor = when (entry.level) {
        LogLevel.ERROR -> Color(0xFF450A0A).copy(alpha = 0.5f)
        LogLevel.WARN -> Color(0xFF451A03).copy(alpha = 0.5f)
        LogLevel.METRIC -> Color(0xFF064E3B).copy(alpha = 0.4f)
        else -> Color(0xFF111827).copy(alpha = 0.6f)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(bgColor)
            .border(1.dp, levelColor.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
            .padding(10.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(levelColor.copy(alpha = 0.20f))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = entry.level.name,
                            color = levelColor,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Text(
                        text = "[${entry.tag}]",
                        color = Color(0xFFCBD5E1),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold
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
                color = Color(0xFFF1F5F9),
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                lineHeight = 16.sp
            )

            if (entry.throwableString != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.4f))
                        .padding(8.dp)
                ) {
                    Text(
                        text = entry.throwableString,
                        color = Color(0xFFFCA5A5),
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace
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
