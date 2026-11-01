package com.childsafety.engine.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.childsafety.engine.BuildConfig
import com.childsafety.engine.core.crypto.WireCrypto
import com.childsafety.engine.core.sync.DeviceIdentity
import com.childsafety.engine.core.sync.FamilySecrets
import com.childsafety.engine.core.sync.FileSyncStore
import com.childsafety.engine.core.sync.RelayApi
import com.childsafety.engine.core.sync.SyncEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The only networking in the app (INTERNET is declared for this alone): an end-to-end encrypted
 * outbox/inbox to the relay. Envelopes are sealed with the family key before they are queued.
 */
object FamilySync {
    private lateinit var app: Context
    private lateinit var vault: SecureVault
    lateinit var identity: DeviceIdentity
        private set
    var api: RelayApi? = null
        private set
    private var engine: SyncEngine? = null

    @Synchronized
    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        vault = SecureVault(app)
        connect()
        _paired.value = family != null
        schedulePeriodic()
    }

    private val _paired = MutableStateFlow(false)
    /** Observable for the UI: without a pairing the app shows only the pairing screen. */
    val paired: StateFlow<Boolean> = _paired.asStateFlow()

    private fun connect() {
        identity = loadOrCreateIdentity()
        val base = BuildConfig.SAFEFRAME_API_BASE_URL
        if (base.startsWith("https://") || base.startsWith("http://")) {
            val relay = RelayApi(base, identity)
            api = relay
            val store = FileSyncStore(File(app.noBackupFilesDir, "sync"))
            engine = SyncEngine(relay, identity, { family }, store, store)
        }
    }

    val isConfigured: Boolean get() = engine != null

    val family: FamilySecrets?
        get() = vault.get(FAMILY)?.let { raw ->
            runCatching {
                val o = JSONObject(String(raw))
                FamilySecrets(o.getString("familyId"), WireCrypto.unb64u(o.getString("key")))
            }.getOrNull()
        }

    val isPaired: Boolean get() = family != null

    fun savePairing(secrets: FamilySecrets) {
        vault.put(FAMILY, JSONObject().put("familyId", secrets.familyId).put("key", WireCrypto.b64u(secrets.familyKey)).toString().toByteArray())
        _paired.value = true
        Push.init(app) // re-sends the push token for this (possibly new) device identity
        syncNow()
    }

    /**
     * Queues an encrypted message. From the UI it also asks WorkManager to deliver it; the
     * SyncWorker passes deliverNow = false because it flushes right afterwards (scheduling from
     * inside the worker would loop).
     */
    fun send(type: String, body: JSONObject, deliverNow: Boolean = true) {
        val e = engine ?: return
        if (family == null) return
        runCatching { e.send(type, body) }
        if (deliverNow) syncNow()
    }

    /** Called from SyncWorker on a background thread. */
    fun runSync(handle: (com.childsafety.engine.core.sync.Incoming) -> Unit): Boolean {
        val e = engine ?: return true
        e.flush()
        if (family == null) return true
        return runCatching { e.pull(handle); true }.getOrDefault(false)
    }

    fun register(pushToken: String? = null) {
        runCatching { api?.register("android", pushToken) }
    }

    /** "Minden adat törlése": erase on the server, then locally. */
    @Synchronized
    fun eraseEverywhere() {
        runCatching { api?.eraseDevice() }
        vault.remove(FAMILY)
        vault.remove(IDENTITY)
        File(app.noBackupFilesDir, "sync").deleteRecursively()
        _paired.value = false
        connect() // a fresh identity for a new start; the old one no longer exists on the relay
    }

    fun syncNow() {
        if (!isConfigured) return
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
            .build()
        // Chain after a running sync instead of cancelling it mid-flush.
        WorkManager.getInstance(app).enqueueUniqueWork("safeframe-sync-now", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    private fun schedulePeriodic() {
        if (!isConfigured) return
        val request = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(app).enqueueUniquePeriodicWork("safeframe-sync", ExistingPeriodicWorkPolicy.KEEP, request)
    }

    private fun loadOrCreateIdentity(): DeviceIdentity {
        vault.get(IDENTITY)?.let { raw ->
            runCatching {
                val o = JSONObject(String(raw))
                return DeviceIdentity(
                    WireCrypto.SigningKey(WireCrypto.unb64u(o.getString("seed"))),
                    WireCrypto.AgreementKey(WireCrypto.unb64u(o.getString("x25519")))
                )
            }
        }
        val id = DeviceIdentity.generate()
        vault.put(IDENTITY, JSONObject().put("seed", WireCrypto.b64u(id.signing.seed)).put("x25519", WireCrypto.b64u(id.agreement.privateKey)).toString().toByteArray())
        return id
    }

    private const val FAMILY = "family"
    private const val IDENTITY = "identity"
}
