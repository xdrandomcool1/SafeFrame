package com.childsafety.engine.parent

import android.content.Context
import android.content.SharedPreferences
import com.childsafety.engine.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Pairing state of this device with a parent server. Stored in app-private preferences. */
data class ParentLink(
    val serverUrl: String,
    val deviceId: String,
    val deviceToken: String,
    val childName: String,
    /** Set when the server answered 401: the parent revoked this device. */
    val revoked: Boolean
)

class ParentLinkStore private constructor(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _link = MutableStateFlow(read())
    val link: StateFlow<ParentLink?> = _link

    val current: ParentLink? get() = _link.value
    val isPaired: Boolean get() = _link.value?.revoked == false

    /** Last server URL typed on the pairing screen (kept after unpairing for convenience). */
    var lastServerUrl: String
        get() = prefs.getString(KEY_LAST_URL, null) ?: BuildConfig.PARENT_SERVER_URL
        set(value) { prefs.edit().putString(KEY_LAST_URL, value).apply() }

    private fun read(): ParentLink? {
        val token = prefs.getString(KEY_TOKEN, null) ?: return null
        return ParentLink(
            serverUrl = prefs.getString(KEY_URL, "")!!,
            deviceId = prefs.getString(KEY_DEVICE_ID, "")!!,
            deviceToken = token,
            childName = prefs.getString(KEY_CHILD, "")!!,
            revoked = prefs.getBoolean(KEY_REVOKED, false)
        )
    }

    @Synchronized
    fun save(link: ParentLink) {
        prefs.edit()
            .putString(KEY_URL, link.serverUrl)
            .putString(KEY_DEVICE_ID, link.deviceId)
            .putString(KEY_TOKEN, link.deviceToken)
            .putString(KEY_CHILD, link.childName)
            .putBoolean(KEY_REVOKED, link.revoked)
            .putString(KEY_LAST_URL, link.serverUrl)
            .commit()
        _link.value = read()
    }

    @Synchronized
    fun markRevoked() {
        prefs.edit().putBoolean(KEY_REVOKED, true).commit()
        _link.value = read()
    }

    @Synchronized
    fun clear() {
        prefs.edit()
            .remove(KEY_URL).remove(KEY_DEVICE_ID).remove(KEY_TOKEN).remove(KEY_CHILD).remove(KEY_REVOKED)
            .commit()
        _link.value = null
    }

    companion object {
        private const val PREFS = "parent_link_v1"
        private const val KEY_URL = "server_url"
        private const val KEY_LAST_URL = "last_server_url"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_TOKEN = "device_token"
        private const val KEY_CHILD = "child_name"
        private const val KEY_REVOKED = "revoked"

        @Volatile private var instance: ParentLinkStore? = null

        fun get(context: Context): ParentLinkStore =
            instance ?: synchronized(this) {
                instance ?: ParentLinkStore(context).also { instance = it }
            }
    }
}
