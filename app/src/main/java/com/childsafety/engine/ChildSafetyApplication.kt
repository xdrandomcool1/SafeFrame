package com.childsafety.engine

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

class ChildSafetyApplication : Application() {

    companion object {
        const val CHANNEL_ID = "child_safety_engine_channel"
        const val CHANNEL_NAME = "Child Safety Engine Status"

        fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Folyamatos valós idejű védelmi szolgáltatás."
                    setShowBadge(false)
                    lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
                }
                val manager = context.getSystemService(NotificationManager::class.java)
                manager?.createNotificationChannel(channel)
            }
        }

        fun getLastCrash(context: Context): String? {
            val file = File(context.filesDir, "crash_log.txt")
            return if (file.exists()) file.readText() else null
        }

        fun clearLastCrash(context: Context) {
            val file = File(context.filesDir, "crash_log.txt")
            if (file.exists()) file.delete()
        }
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)

        com.childsafety.engine.logging.AppLogger.init(this)
        com.childsafety.engine.metrics.PerformanceMonitor.init(this)
        
        // 1. Upload previous crashes to remote server
        val lastCrash = getLastCrash(this)
        if (lastCrash != null) {
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                try {
                    val client = okhttp3.OkHttpClient()
                    val jsonBody = """
                        {
                            "device": "${Build.MANUFACTURER} ${Build.MODEL}",
                            "os": "Android ${Build.VERSION.RELEASE}",
                            "crash_log": ${org.json.JSONObject.quote(lastCrash)}
                        }
                    """.trimIndent()
                    
                    val body = jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType())
                    val request = okhttp3.Request.Builder()
                        .url("https://safeframe.xdrandom.me/api/crash")
                        .post(body)
                        .build()
                    val response = client.newCall(request).execute()
                    if (response.isSuccessful) {
                        clearLastCrash(this@ChildSafetyApplication)
                    }
                } catch (e: Exception) {
                    Log.e("ChildSafetyApp", "Failed to upload crash log", e)
                }
            }
        }
        
        // 2. Schedule Watchdog Worker to ensure foreground service stays alive
        val watchdogRequest = androidx.work.PeriodicWorkRequestBuilder<com.childsafety.engine.service.WatchdogWorker>(
            15, java.util.concurrent.TimeUnit.MINUTES
        ).build()
        androidx.work.WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "SafeFrameWatchdog",
            androidx.work.ExistingPeriodicWorkPolicy.KEEP,
            watchdogRequest
        )

        // 3. Parent alerts: heartbeat schedule, queued-alert flush, keyboard/accessibility tamper watch
        com.childsafety.engine.parent.ParentMonitoring.start(this)

        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            // Suppress known Android Compose framework hover exit bug on Samsung pointer/touch events
            val isComposeHoverBug = throwable is IllegalStateException &&
                    throwable.message?.contains("ACTION_HOVER_EXIT") == true
            if (isComposeHoverBug) {
                Log.w("ChildSafetyCrash", "Suppressed known Compose framework hover exit bug", throwable)
                return@setDefaultUncaughtExceptionHandler
            }

            try {
                Log.e("ChildSafetyCrash", "FATAL EXCEPTION in thread ${thread.name}", throwable)
                com.childsafety.engine.logging.AppLogger.e("FATAL", "Exception in thread ${thread.name}: ${throwable.message}", throwable)
                com.childsafety.engine.logging.AppLogger.flush()
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val crashText = "Crash on ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, SDK ${Build.VERSION.SDK_INT}):\n${sw}"
                File(filesDir, "crash_log.txt").writeText(crashText)
            } catch (e: Exception) {
                e.printStackTrace()
            }
            defaultHandler?.uncaughtException(thread, throwable)
        }
    }
}

