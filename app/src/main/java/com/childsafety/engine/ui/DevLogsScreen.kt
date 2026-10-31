package com.childsafety.engine.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.childsafety.engine.logging.AppLogger
import com.childsafety.engine.logging.LogEntry
import com.childsafety.engine.logging.LogLevel
import com.childsafety.engine.ui.theme.GlassPanel
import com.childsafety.engine.ui.theme.LabChip
import com.childsafety.engine.ui.theme.LabTag
import com.childsafety.engine.ui.theme.SafeFrameColors
import com.childsafety.engine.ui.theme.SafeFrameFonts
import com.childsafety.engine.ui.theme.SafeFrameTypography
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class LogFilterType {
    ALL,
    ERRORS_ONLY,
    AI_DETECTIONS,
    METRICS
}

@Immutable
private data class LogFilterSpec(val type: LogFilterType, val label: String, val accent: Color)

/**
 * Developer diagnostics: live log list with filters, copy/export/clear. Collects the log
 * flow only while this screen is composed and the activity is at least STARTED.
 */
@Composable
fun DevLogsScreen(modifier: Modifier = Modifier, contentPadding: PaddingValues = PaddingValues()) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val logs by AppLogger.logs.collectAsStateWithLifecycle()
    var selectedFilter by remember { mutableStateOf(LogFilterType.ALL) }
    val listState = rememberLazyListState()

    val filteredLogs = remember(logs, selectedFilter) {
        when (selectedFilter) {
            LogFilterType.ALL -> logs.asReversed()
            LogFilterType.ERRORS_ONLY -> logs.filter { it.level == LogLevel.ERROR || it.level == LogLevel.WARN }.asReversed()
            LogFilterType.AI_DETECTIONS -> logs.filter { it.tag.contains("SafetyEngine", ignoreCase = true) || it.tag.contains("AI", ignoreCase = true) }.asReversed()
            LogFilterType.METRICS -> logs.filter { it.level == LogLevel.METRIC || it.tag.contains("Perf", ignoreCase = true) }.asReversed()
        }
    }
    val filters = remember(logs.size) {
        listOf(
            LogFilterSpec(LogFilterType.ALL, "Mind (${logs.size})", SafeFrameColors.Cyan),
            LogFilterSpec(LogFilterType.ERRORS_ONLY, "Hibák", SafeFrameColors.Danger),
            LogFilterSpec(LogFilterType.AI_DETECTIONS, "AI Detekció", SafeFrameColors.Blue),
            LogFilterSpec(LogFilterType.METRICS, "Metrikák", SafeFrameColors.Violet)
        )
    }

    // Reading the whole log file can take a while: never on the main thread.
    fun copyAllLogs(toast: String) {
        scope.launch {
            val fullText = withContext(Dispatchers.IO) { AppLogger.readFullLogFileText() }
            copyToClipboard(context, "SafeFrame Logs", fullText)
            Toast.makeText(context, toast, Toast.LENGTH_SHORT).show()
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item(key = "header") {
            GlassPanel(modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Fejlesztői Diagnosztika", style = SafeFrameTypography.TitleM)
                        Text("${logs.size} bejegyzés a memóriában", style = SafeFrameTypography.Body.copy(fontSize = 12.sp))
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LogAction("Másolás", Icons.Default.ContentCopy, SafeFrameColors.Cyan, Modifier.weight(1f)) {
                        copyAllLogs("Teljes logfájl kimásolva!")
                    }
                    LogAction("Export", Icons.Default.Share, SafeFrameColors.Violet, Modifier.weight(1f)) {
                        scope.launch { shareLogFile(context) }
                    }
                    LogAction("Törlés", Icons.Default.Delete, SafeFrameColors.Danger, Modifier.weight(1f)) {
                        AppLogger.clear()
                        Toast.makeText(context, "Logok törölve", Toast.LENGTH_SHORT).show()
                    }
                }
                Text(
                    text = "Naplófájl: ${AppLogger.getLogFilePath()}",
                    style = SafeFrameTypography.Micro.copy(fontSize = 9.sp, letterSpacing = 0.sp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(SafeFrameColors.Glass)
                        .clickable {
                            copyToClipboard(context, "SafeFrame Log Path", AppLogger.getLogFilePath())
                            Toast.makeText(context, "Fájl útvonala másolva!", Toast.LENGTH_SHORT).show()
                        }
                        .padding(horizontal = 10.dp, vertical = 10.dp)
                )
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    filters.forEach { f ->
                        LabChip(f.label, selected = selectedFilter == f.type, onClick = { selectedFilter = f.type }, accent = f.accent)
                    }
                }
            }
        }

        if (filteredLogs.isEmpty()) {
            item(key = "empty") {
                Box(Modifier.fillMaxWidth().padding(vertical = 40.dp), contentAlignment = Alignment.Center) {
                    Text("Nincsenek megjeleníthető logok ehhez a szűrőhöz.", style = SafeFrameTypography.Body)
                }
            }
        } else {
            items(filteredLogs, key = { it.id }, contentType = { "log" }) { entry ->
                LogEntryCard(entry)
            }
        }
    }
}

@Composable
private fun LogAction(label: String, icon: ImageVector, accent: Color, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(50))
            .background(accent.copy(alpha = 0.10f))
            .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(50))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(14.dp))
        Text(label.uppercase(), style = SafeFrameTypography.Micro.copy(color = accent, fontSize = 9.sp), modifier = Modifier.padding(start = 6.dp), maxLines = 1)
    }
}

@Composable
fun LogEntryCard(entry: LogEntry) {
    val levelColor = when (entry.level) {
        LogLevel.ERROR -> SafeFrameColors.Danger
        LogLevel.WARN -> SafeFrameColors.Warn
        LogLevel.METRIC -> SafeFrameColors.Cyan
        LogLevel.INFO -> SafeFrameColors.Blue
        LogLevel.DEBUG -> SafeFrameColors.Muted
    }
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(SafeFrameColors.Glass)
            .border(1.dp, levelColor.copy(alpha = 0.18f), shape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                LabTag(entry.level.name, levelColor)
                Text("[${entry.tag}]", style = SafeFrameTypography.Micro.copy(color = SafeFrameColors.White, letterSpacing = 0.sp))
            }
            Text(entry.formattedTime, style = SafeFrameTypography.Micro.copy(letterSpacing = 0.sp))
        }
        Text(
            entry.message,
            style = SafeFrameTypography.Body.copy(color = SafeFrameColors.White, fontSize = 11.sp, lineHeight = 16.sp, fontFamily = SafeFrameFonts.SpaceMono)
        )
        if (entry.throwableString != null) {
            Text(
                entry.throwableString,
                style = SafeFrameTypography.Micro.copy(color = SafeFrameColors.Danger, letterSpacing = 0.sp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.Black.copy(alpha = 0.4f))
                    .padding(8.dp)
            )
        }
    }
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}

private suspend fun shareLogFile(context: Context) {
    try {
        val file = withContext(Dispatchers.IO) {
            AppLogger.flush()
            AppLogger.getLogFile()
        }
        if (file != null && file.exists()) {
            val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                putExtra(android.content.Intent.EXTRA_SUBJECT, "SafeFrame Log - ${file.name}")
                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(android.content.Intent.createChooser(intent, "SafeFrame Log Exportálása"))
            return
        }
    } catch (_: Exception) {
    }
    val fullText = withContext(Dispatchers.IO) { AppLogger.readFullLogFileText() }
    copyToClipboard(context, "SafeFrame Logs", fullText)
    Toast.makeText(context, "Logfájl kimásolva a vágólapra!", Toast.LENGTH_SHORT).show()
}
