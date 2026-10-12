package com.childsafety.engine.metrics

import android.content.Context
import android.os.Environment
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

object BenchmarkSessionLogger {
    private const val TAG = "SafeFramePower"
    
    private var isRecording = false
    private var sessionStartTime = 0L
    private var startBatteryPct = 0f
    private var startTempC = 0f
    
    private var totalSnapshots = 0
    private var sumLatency = 0f
    private var sumWatts = 0f
    private var sumMa = 0f
    
    private val csvLines = mutableListOf<String>()
    private var loggingJob: Job? = null
    private var periodicUploadJob: Job? = null
    
    fun startSession() {
        if (isRecording) return
        isRecording = true
        sessionStartTime = System.currentTimeMillis()
        totalSnapshots = 0
        sumLatency = 0f
        sumWatts = 0f
        sumMa = 0f
        csvLines.clear()
        
        // CSV Header
        csvLines.add("Timestamp,FPS,Latency(ms),CPU(%),RAM(MB),Watts(W),Current(mA),Temp(C),Battery(%)")
        Log.i(TAG, "=== Benchmark Session STARTED ===")
        
        // Keep initial battery stats from the latest snapshot if available
        val initialSnapshot = PerformanceMonitor.metrics.value
        startBatteryPct = initialSnapshot.batteryPct
        startTempC = initialSnapshot.batteryTempC
        
        loggingJob = CoroutineScope(Dispatchers.IO).launch {
            PerformanceMonitor.metrics.collectLatest { snapshot ->
                if (isRecording && snapshot.isRunning) {
                    processSnapshot(snapshot)
                }
            }
        }
        
        periodicUploadJob = CoroutineScope(Dispatchers.IO).launch {
            while (isActive && isRecording) {
                delay(10 * 60 * 1000L) // 10 minutes
                if (isRecording) {
                    Log.i(TAG, "10-minute tick: flushing benchmark chunk...")
                    flushCurrentChunk()
                }
            }
        }
    }
    
    private fun processSnapshot(snapshot: EngineMetricsSnapshot) {
        totalSnapshots++
        sumLatency += snapshot.avgInferenceLatencyMs
        sumWatts += snapshot.batteryWatts
        sumMa += snapshot.batteryCurrentMa
        
        if (totalSnapshots == 1) {
            startBatteryPct = snapshot.batteryPct
            startTempC = snapshot.batteryTempC
        }
        
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val line = "$timestamp,${snapshot.currentFps},${snapshot.avgInferenceLatencyMs}," +
                "${snapshot.cpuUsagePercent},${snapshot.memoryUsageMb}," +
                "${snapshot.batteryWatts},${snapshot.batteryCurrentMa}," +
                "${snapshot.batteryTempC},${snapshot.batteryPct}"
        
        csvLines.add(line)
        Log.d(TAG, "Sample: FPS=${snapshot.currentFps}, Watts=${snapshot.batteryWatts}W, Temp=${snapshot.batteryTempC}C")
    }
    
    fun stopSessionAndExport(): String {
        if (!isRecording) return ""
        isRecording = false
        loggingJob?.cancel()
        periodicUploadJob?.cancel()
        
        val path = flushCurrentChunk()
        Log.i(TAG, "=== Benchmark Session STOPPED ===")
        return path
    }
    
    private fun flushCurrentChunk(): String {
        if (totalSnapshots == 0) return ""
        
        val durationMs = System.currentTimeMillis() - sessionStartTime
        val durationHours = durationMs / (1000f * 60 * 60)
        
        val avgLatency = sumLatency / totalSnapshots
        val avgWatts = sumWatts / totalSnapshots
        val avgMa = sumMa / totalSnapshots
        
        val endSnapshot = PerformanceMonitor.metrics.value
        val endBatteryPct = endSnapshot.batteryPct
        val endTempC = endSnapshot.batteryTempC
        
        val batteryDrainPct = startBatteryPct - endBatteryPct
        val drainPerHour = if (durationHours > 0) batteryDrainPct / durationHours else 0f
        val tempDelta = endTempC - startTempC
        
        Log.i(TAG, "Chunk Duration: ${durationMs / 1000} seconds")
        Log.i(TAG, "Chunk Avg Power: ${String.format(Locale.US, "%.2f", avgWatts)} W")
        
        return try {
            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (!downloadsDir.exists()) downloadsDir.mkdirs()
            
            val file = File(downloadsDir, "safeframe_benchmark.csv")
            // Append if it already exists from previous chunks
            val isNewFile = !file.exists() || file.length() == 0L
            val writer = FileWriter(file, true)
            
            if (isNewFile) {
                writer.append("--- Benchmark Session Summary ---\n")
                // Simplified summary since it's chunked
                writer.append("Note: Session is chunked into 10 min intervals.\n\n")
            }
            
            val csvChunkData = StringBuilder()
            csvLines.forEach { line ->
                val row = line + "\n"
                writer.append(row)
                csvChunkData.append(row)
            }
            writer.flush()
            writer.close()
            
            // Upload chunk to server
            uploadToServer(
                durationS = durationMs / 1000,
                avgLatency = avgLatency,
                avgWatts = avgWatts,
                avgMa = avgMa,
                drainPerHour = drainPerHour,
                tempDelta = tempDelta,
                csvContent = csvChunkData.toString()
            )
            
            // Reset counters for next chunk
            sessionStartTime = System.currentTimeMillis()
            totalSnapshots = 0
            sumLatency = 0f
            sumWatts = 0f
            sumMa = 0f
            csvLines.clear()
            startBatteryPct = endBatteryPct
            startTempC = endTempC
            
            file.absolutePath
        } catch (e: Exception) {
            Log.e(TAG, "Failed to flush chunk", e)
            "Hiba történt a mentés során."
        }
    }
    
    private fun uploadToServer(
        durationS: Long,
        avgLatency: Float,
        avgWatts: Float,
        avgMa: Float,
        drainPerHour: Float,
        tempDelta: Float,
        csvContent: String
    ) {
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val client = okhttp3.OkHttpClient()
                val jsonBody = """
                    {
                        "duration_s": $durationS,
                        "avg_latency_ms": $avgLatency,
                        "avg_power_w": $avgWatts,
                        "avg_current_ma": $avgMa,
                        "battery_drain_per_hour": $drainPerHour,
                        "temp_delta_c": $tempDelta,
                        "csv_data": ${org.json.JSONObject.quote(csvContent)}
                    }
                """.trimIndent()
                
                val body = jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType())
                
                val request = okhttp3.Request.Builder()
                    .url("https://safeframe.xdrandom.me/api/benchmark")
                    .post(body)
                    .build()
                    
                val response = client.newCall(request).execute()
                if (response.isSuccessful) {
                    Log.i(TAG, "Successfully uploaded benchmark to safeframe.xdrandom.me")
                } else {
                    Log.e(TAG, "Failed to upload benchmark: ${response.code}")
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error uploading benchmark to server", e)
            }
        }
    }
    
    fun isRecording() = isRecording
}
