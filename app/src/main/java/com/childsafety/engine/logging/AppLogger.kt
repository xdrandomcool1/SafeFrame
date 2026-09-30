package com.childsafety.engine.logging

import android.content.Context
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileWriter
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class LogLevel {
    DEBUG,
    INFO,
    METRIC,
    WARN,
    ERROR
}

data class LogEntry(
    val id: Long,
    val timestamp: Long,
    val level: LogLevel,
    val tag: String,
    val message: String,
    val throwableString: String? = null
) {
    val formattedTime: String
        get() = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date(timestamp))

    fun toDisplayString(): String {
        val base = "[$formattedTime] [${level.name}] [$tag] $message"
        return if (throwableString != null) "$base\n$throwableString" else base
    }
}

/**
 * High-performance, memory-safe in-app and on-disk developer logging system.
 * Keeps latest in-memory logs for UI dashboard and persists to disk for debugging.
 */
object AppLogger {

    private const val MAX_IN_MEMORY_LOGS = 500
    private const val MAX_LOG_FILE_SIZE_BYTES = 2 * 1024 * 1024L // 2 MB

    private var logFile: File? = null
    private var sequenceId = 0L

    private val logList = ArrayDeque<LogEntry>(MAX_IN_MEMORY_LOGS + 10)
    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    fun init(context: Context) {
        try {
            val logDir = File(context.filesDir, "logs")
            if (!logDir.exists()) {
                logDir.mkdirs()
            }
            logFile = File(logDir, "safeframe_dev.log")
            i("AppLogger", "SafeFrame logging system initialized. File: ${logFile?.absolutePath}")
        } catch (e: Exception) {
            Log.e("AppLogger", "Failed to init log file: ${e.message}", e)
        }
    }

    fun getLogFilePath(): String = logFile?.absolutePath ?: "N/A"

    @Synchronized
    private fun addEntry(level: LogLevel, tag: String, message: String, throwable: Throwable? = null) {
        val stackTrace = throwable?.let {
            val sw = StringWriter()
            it.printStackTrace(PrintWriter(sw))
            sw.toString()
        }

        val entry = LogEntry(
            id = ++sequenceId,
            timestamp = System.currentTimeMillis(),
            level = level,
            tag = tag,
            message = message,
            throwableString = stackTrace
        )

        // Add to ring buffer
        if (logList.size >= MAX_IN_MEMORY_LOGS) {
            logList.removeFirst()
        }
        logList.addLast(entry)
        _logs.value = logList.toList()

        // Android logcat output
        when (level) {
            LogLevel.DEBUG -> Log.d(tag, message)
            LogLevel.INFO, LogLevel.METRIC -> Log.i(tag, message)
            LogLevel.WARN -> Log.w(tag, message, throwable)
            LogLevel.ERROR -> Log.e(tag, message, throwable)
        }

        // Append to file asynchronously / safely
        writeToFile(entry)
    }

    private fun writeToFile(entry: LogEntry) {
        val file = logFile ?: return
        try {
            // Trim file if too big
            if (file.exists() && file.length() > MAX_LOG_FILE_SIZE_BYTES) {
                val lines = file.readLines()
                val keepLines = lines.takeLast(lines.size / 2)
                file.writeText(keepLines.joinToString("\n") + "\n")
            }

            FileWriter(file, true).use { writer ->
                writer.append(entry.toDisplayString()).append("\n")
            }
        } catch (e: Exception) {
            Log.e("AppLogger", "Failed writing to log file: ${e.message}")
        }
    }

    fun d(tag: String, message: String) {
        addEntry(LogLevel.DEBUG, tag, message)
    }

    fun i(tag: String, message: String) {
        addEntry(LogLevel.INFO, tag, message)
    }

    fun metric(tag: String, message: String) {
        addEntry(LogLevel.METRIC, tag, message)
    }

    fun w(tag: String, message: String, throwable: Throwable? = null) {
        addEntry(LogLevel.WARN, tag, message, throwable)
    }

    fun e(tag: String, message: String, throwable: Throwable? = null) {
        addEntry(LogLevel.ERROR, tag, message, throwable)
    }

    @Synchronized
    fun clear() {
        logList.clear()
        _logs.value = emptyList()
        try {
            logFile?.let {
                if (it.exists()) it.writeText("")
            }
        } catch (e: Exception) {
            Log.e("AppLogger", "Error clearing log file: ${e.message}")
        }
        i("AppLogger", "Log history cleared.")
    }

    @Synchronized
    fun getAllLogsAsText(): String {
        return logList.joinToString("\n") { it.toDisplayString() }
    }
}
