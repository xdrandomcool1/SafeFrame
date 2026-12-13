package com.childsafety.engine.sync

import android.content.Context
import com.childsafety.engine.BuildConfig
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.runBlocking
import kotlin.concurrent.thread

/**
 * Optional instant delivery through FCM. The relay sends a data-only wake-up (family id and a
 * cursor, never plaintext); the app then runs a normal sync round and posts the notification
 * itself. Off unless the Firebase project values are set at build time (docs/OPERATIONS_AND_DEPLOY_GUIDE.md); without
 * them the app keeps polling as before.
 */
object Push {
    val isConfigured: Boolean
        get() = BuildConfig.FCM_APP_ID.isNotBlank() && BuildConfig.FCM_PROJECT_ID.isNotBlank() &&
            BuildConfig.FCM_API_KEY.isNotBlank() && BuildConfig.FCM_SENDER_ID.isNotBlank()

    @Synchronized
    fun init(context: Context) {
        if (!isConfigured) return
        val app = context.applicationContext
        val firebase = FirebaseApp.getApps(app).firstOrNull() ?: runCatching {
            FirebaseApp.initializeApp(
                app,
                FirebaseOptions.Builder()
                    .setApplicationId(BuildConfig.FCM_APP_ID)
                    .setProjectId(BuildConfig.FCM_PROJECT_ID)
                    .setApiKey(BuildConfig.FCM_API_KEY)
                    .setGcmSenderId(BuildConfig.FCM_SENDER_ID)
                    .build()
            )
        }.getOrNull() ?: return
        runCatching {
            val messaging = firebase.get(FirebaseMessaging::class.java)
            messaging.isAutoInitEnabled = true
            messaging.token.addOnSuccessListener { register(app, it) }
        }
    }

    /** Hands the token to the relay (network, so off the main thread). */
    fun register(context: Context, token: String) {
        thread(name = "SafeFrame-PushToken") {
            FamilySync.init(context.applicationContext)
            FamilySync.register(token)
        }
    }
}

class PushService : FirebaseMessagingService() {
    override fun onNewToken(token: String) = Push.register(applicationContext, token)

    /** Runs on a background thread with ~20 s to finish: enough for one sync round. */
    override fun onMessageReceived(message: RemoteMessage) {
        runBlocking { SyncRunner.run(applicationContext) }
    }
}
