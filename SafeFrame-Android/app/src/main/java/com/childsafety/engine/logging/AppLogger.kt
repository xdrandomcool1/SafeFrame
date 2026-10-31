package com.childsafety.engine.logging

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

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
    val deviceLabel: String = "",
    val throwableString: String? = null
) {
    val formattedTime: String
        get() = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault()).format(Date(timestamp))

    fun toDisplayString(): String {
        // Format: [HH:mm:ss.SSS] [METRIC] [tag] [device] message
        val devicePart = if (deviceLabel.isNotEmpty()) " [$deviceLabel]" else ""
        return "[$formattedTime] [${level.name}] [$tag]$devicePart $message"
    }
}

/**
 * Enterprise-grade, asynchronous developer logging system for SafeFrame.
 * Writes each application launch into a single dedicated log file and maintains
 * a canonical 'safeframe_current.log' for easy developer inspection and extraction.
 */
object AppLogger {

    private const val MAX_IN_MEMORY_LOGS = 600
    private const val REMOTE_QUEUE_MAX_SIZE = 2000

    private var currentSessionLogFile: File? = null
    private var canonicalCurrentLogFile: File? = null
    private var logDirectory: File? = null
    private var sessionId: String = ""

    // Device label embedded in every METRIC line: "Xiaomi 2511FPC34G (Android 16)"
    private val deviceLabel: String by lazy {
        "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})"
    }

    private var sequenceId = 0L
    private val logList = ArrayDeque<LogEntry>(MAX_IN_MEMORY_LOGS + 20)
    private val _logs = MutableStateFlow<List<LogEntry>>(emptyList())
    val logs: StateFlow<List<LogEntry>> = _logs.asStateFlow()

    // Single-threaded background worker for zero-jank asynchronous file writing
    private val diskExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "SafeFrame-LogWriter").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }

    private var fileWriter: BufferedWriter? = null
    private var canonicalFileWriter: BufferedWriter? = null

    // Remote log shipping to Proxmox server (192.168.1.231:8000 / 10.0.2.2:8000 fallback)
    private val remoteQueue = ConcurrentLinkedQueue<LogEntry>()
    private var remoteExecutor: ScheduledExecutorService? = null
    private val REMOTE_LOG_ENDPOINTS = listOf(
        "https://safeframe.xdrandom.me/api/safeframe/logs",
        "http://192.168.1.231:8000/api/safeframe/logs",
        "http://10.0.2.2:8000/api/safeframe/logs"
    )

    // Per-endpoint failure tracking: hammering an unreachable endpoint every 2s with 2.5s
    // timeouts keeps the radio awake and burns CPU/battery for minutes on end. Endpoints in
    // backoff are skipped until their cooldown expires; any success resets the state.
    private class EndpointBackoff {
        var consecutiveFailures = 0
        var skipUntilMs = 0L

        fun recordFailure(nowMs: Long) {
            consecutiveFailures++
            val delayMs = when {
                consecutiveFailures >= 4 -> 300_000L // 5 min
                consecutiveFailures == 3 -> 60_000L
                consecutiveFailures == 2 -> 30_000L
                else -> 10_000L
            }
            skipUntilMs = nowMs + delayMs
        }

        fun recordSuccess() {
            consecutiveFailures = 0
            skipUntilMs = 0L
        }

        fun isCoolingDown(nowMs: Long): Boolean = nowMs < skipUntilMs
    }

    private val endpointBackoffs = REMOTE_LOG_ENDPOINTS.associateWith { EndpointBackoff() }

    fun init(context: Context) {
        try {
            val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            sessionId = "session_$timestamp"

            // Prefer getExternalFilesDir so files can be pulled via ADB without root
            val primaryDir = context.getExternalFilesDir("logs")
            logDirectory = if (primaryDir != null && (primaryDir.exists() || primaryDir.mkdirs())) {
                primaryDir
            } else {
                File(context.filesDir, "logs").apply { if (!exists()) mkdirs() }
            }

            val dir = logDirectory ?: File(context.filesDir, "logs")

            // 1. Session-specific log file: safeframe_session_YYYYMMDD_HHmmss.log
            currentSessionLogFile = File(dir, "safeframe_${sessionId}.log")

            // 2. Canonical current log file (always fresh per launch): safeframe_current.log
            canonicalCurrentLogFile = File(dir, "safeframe_current.log")

            // Rotate older sessions: keep last 5 sessions
            rotateOldLogs(dir)

            // Open buffered writers (overwrite for canonical to ensure single clean launch log)
            fileWriter = BufferedWriter(FileWriter(currentSessionLogFile!!, false))
            canonicalFileWriter = BufferedWriter(FileWriter(canonicalCurrentLogFile!!, false))

            // Write diagnostic launch header
            writeSessionHeader(context)

            // Start background remote log shipper to Proxmox
            startRemoteLogDispatcher()

            i("AppLogger", "SafeFrame session started: $sessionId")
            i("AppLogger", "Active launch log file: ${canonicalCurrentLogFile?.absolutePath}")
            i("AppLogger", "Proxmox remote logging active -> http://192.168.1.231:8000/safeframe")
        } catch (e: Exception) {
            Log.e("AppLogger", "Failed to initialize AppLogger: ${e.message}", e)
        }
    }

    private fun rotateOldLogs(dir: File) {
        try {
            val sessionFiles = dir.listFiles { f ->
                f.isFile && f.name.startsWith("safeframe_session_") && f.name.endsWith(".log")
            }?.sortedBy { it.lastModified() } ?: return

            if (sessionFiles.size > 5) {
                val toDelete = sessionFiles.take(sessionFiles.size - 5)
                for (oldFile in toDelete) {
                    oldFile.delete()
                }
            }
        } catch (e: Exception) {
            Log.e("AppLogger", "Error rotating old logs: ${e.message}")
        }
    }

    private fun writeSessionHeader(context: Context) {
        val dateStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val runtime = Runtime.getRuntime()
        val maxMemoryMb = runtime.maxMemory() / (1024 * 1024)

        var availRamMb = 0L
        var totalRamMb = 0L
        try {
            val actMan = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            actMan?.getMemoryInfo(memInfo)
            availRamMb = memInfo.availMem / (1024 * 1024)
            totalRamMb = memInfo.totalMem / (1024 * 1024)
        } catch (_: Exception) {}

        var batteryPct = -1
        var batteryVoltsMv = 0
        try {
            val bIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = bIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = bIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            batteryPct = if (level >= 0 && scale > 0) (level * 100 / scale) else -1
            batteryVoltsMv = bIntent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
        } catch (_: Exception) {}

        val header = buildString {
            appendLine("================================================================================")
            appendLine(" SafeFrame Diagnostics & Performance Log - Launch Session")
            appendLine(" Launch Time:      $dateStr")
            appendLine(" Session ID:       $sessionId")
            appendLine(" Device:           ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})")
            appendLine(" OS Version:       Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine(" Hardware Cores:   ${Runtime.getRuntime().availableProcessors()} cores")
            appendLine(" Memory:           Total RAM: ${totalRamMb}MB | Avail: ${availRamMb}MB | JVM Max: ${maxMemoryMb}MB")
            appendLine(" Battery at Start: $batteryPct% (${batteryVoltsMv}mV)")
            appendLine(" Canonical Log:    ${canonicalCurrentLogFile?.absolutePath}")
            appendLine(" Session Log:      ${currentSessionLogFile?.absolutePath}")
            appendLine("================================================================================")
        }

        diskExecutor.execute {
            try {
                fileWriter?.write(header)
                fileWriter?.flush()
                canonicalFileWriter?.write(header)
                canonicalFileWriter?.flush()
            } catch (e: Exception) {
                Log.e("AppLogger", "Failed to write session header: ${e.message}")
            }
        }
    }

    fun getLogFilePath(): String = canonicalCurrentLogFile?.absolutePath
        ?: currentSessionLogFile?.absolutePath
        ?: "N/A"

    fun getLogFile(): File? = canonicalCurrentLogFile ?: currentSessionLogFile

    fun getSessionId(): String = sessionId

    @Synchronized
    private fun addEntry(level: LogLevel, tag: String, message: String) {
        // Only METRIC-level lines are logged. Everything else is silently discarded.
        if (level != LogLevel.METRIC) return

        val entry = LogEntry(
            id = ++sequenceId,
            timestamp = System.currentTimeMillis(),
            level = level,
            tag = tag,
            message = message,
            deviceLabel = deviceLabel
        )

        // Add to ring buffer for UI display
        if (logList.size >= MAX_IN_MEMORY_LOGS) {
            logList.removeFirst()
        }
        logList.addLast(entry)
        _logs.value = logList.toList()

        // Logcat output
        Log.i(tag, entry.toDisplayString())

        // Queue for background Proxmox remote log shipping (bounded: prolonged offline
        // periods must not grow memory indefinitely)
        if (remoteQueue.size >= REMOTE_QUEUE_MAX_SIZE) {
            remoteQueue.poll()
        }
        remoteQueue.offer(entry)

        // Asynchronous non-blocking file write
        val line = entry.toDisplayString()
        diskExecutor.execute {
            try {
                fileWriter?.write(line)
                fileWriter?.newLine()
                fileWriter?.flush()

                canonicalFileWriter?.write(line)
                canonicalFileWriter?.newLine()
                canonicalFileWriter?.flush()
            } catch (e: Exception) {
                Log.e("AppLogger", "Disk logging failed: ${e.message}")
            }
        }
    }

    private fun startRemoteLogDispatcher() {
        if (remoteExecutor != null) return
        val executor = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "SafeFrame-RemoteLogShipper").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
            }
        }
        remoteExecutor = executor
        executor.scheduleWithFixedDelay({
            flushRemoteLogs()
        }, 2, 2, TimeUnit.SECONDS)
    }

    private fun flushRemoteLogs() {
        if (remoteQueue.isEmpty()) return
        // All endpoints cooling down: leave entries queued instead of draining and losing them.
        if (endpointBackoffs.values.all { it.isCoolingDown(System.currentTimeMillis()) }) return

        val batch = mutableListOf<LogEntry>()
        while (batch.size < 60) {
            val item = remoteQueue.poll() ?: break
            batch.add(item)
        }
        if (batch.isEmpty()) return

        try {
            val json = JSONObject()
            json.put("device", "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})")
            json.put("session_id", sessionId)
            val entriesArray = JSONArray()
            for (entry in batch) {
                val obj = JSONObject()
                obj.put("timestamp", entry.formattedTime)
                obj.put("level", entry.level.name)
                obj.put("tag", entry.tag)
                obj.put("message", entry.message)
                if (entry.throwableString != null) {
                    obj.put("throwable", entry.throwableString)
                }
                entriesArray.put(obj)
            }
            json.put("entries", entriesArray)
            val payloadBytes = json.toString().toByteArray(Charsets.UTF_8)
            val nowMs = System.currentTimeMillis()

            for (endpointUrl in REMOTE_LOG_ENDPOINTS) {
                val backoff = endpointBackoffs[endpointUrl] ?: continue
                if (backoff.isCoolingDown(nowMs)) continue
                var conn: HttpURLConnection? = null
                try {
                    val url = URL(endpointUrl)
                    conn = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 2500
                        readTimeout = 2500
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    }
                    conn.outputStream.use { os ->
                        os.write(payloadBytes)
                        os.flush()
                    }
                    val code = conn.responseCode
                    if (code in 200..299) {
                        backoff.recordSuccess()
                        break
                    } else {
                        backoff.recordFailure(nowMs)
                    }
                } catch (_: Exception) {
                    backoff.recordFailure(nowMs)
                } finally {
                    conn?.disconnect()
                }
            }
        } catch (_: Exception) {}
    }

    fun d(tag: String, message: String) = addEntry(LogLevel.DEBUG, tag, message)
    fun i(tag: String, message: String) = addEntry(LogLevel.INFO, tag, message)
    fun metric(tag: String, message: String) = addEntry(LogLevel.METRIC, tag, message)
    @Suppress("UNUSED_PARAMETER")
    fun w(tag: String, message: String, throwable: Throwable? = null) = addEntry(LogLevel.WARN, tag, message)
    @Suppress("UNUSED_PARAMETER")
    fun e(tag: String, message: String, throwable: Throwable? = null) = addEntry(LogLevel.ERROR, tag, message)

    fun flush() {
        try {
            diskExecutor.submit {
                fileWriter?.flush()
                canonicalFileWriter?.flush()
            }.get(500, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {}
    }

    @Synchronized
    fun clear() {
        logList.clear()
        _logs.value = emptyList()
        diskExecutor.execute {
            try {
                fileWriter?.close()
                canonicalFileWriter?.close()
                currentSessionLogFile?.writeText("")
                canonicalCurrentLogFile?.writeText("")
                fileWriter = BufferedWriter(FileWriter(currentSessionLogFile!!, true))
                canonicalFileWriter = BufferedWriter(FileWriter(canonicalCurrentLogFile!!, true))
            } catch (e: Exception) {
                Log.e("AppLogger", "Error clearing log file: ${e.message}")
            }
        }
        i("AppLogger", "Log history cleared.")
    }

    @Synchronized
    fun getAllLogsAsText(): String {
        return logList.joinToString("\n") { it.toDisplayString() }
    }

    fun readFullLogFileText(): String {
        return try {
            canonicalCurrentLogFile?.readText() ?: getAllLogsAsText()
        } catch (e: Exception) {
            getAllLogsAsText()
        }
    }
}
