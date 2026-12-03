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
    // First: isConfigured below is initialised from it.
    private val BASE_URL = BuildConfig.SAFEFRAME_API_BASE_URL
    private lateinit var app: Context
    private lateinit var vault: SecureVault

    // Identity, relay client and engine need the Keystore (hundreds of ms on a cold start), so
    // they are built once on first use, normally by the background thread init() starts. The
    // main thread only ever touches the in-memory state below.
    private var ready = false
    private var _identity: DeviceIdentity? = null
    private var _api: RelayApi? = null
    private var engine: SyncEngine? = null

    // The decrypted family secrets, cached: every send, sync round and UI check used to
    // decrypt them through the Keystore again.
    @Volatile private var familyLoaded = false
    @Volatile private var familyCache: FamilySecrets? = null

    val identity: DeviceIdentity
        get() { ensureReady(); return _identity!! }

    val api: RelayApi?
        get() { ensureReady(); return _api }

    /** Cheap: set up only the app reference and the pairing flag; the Keystore work runs on a worker. */
    @Synchronized
    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        vault = SecureVault(app)
        // Whether a family is stored is known without decrypting it.
        _paired.value = vault.contains(FAMILY)
        Thread({
            ensureReady()
            _paired.value = family != null
            schedulePeriodic()
        }, "SafeFrame-SyncInit").apply { priority = Thread.NORM_PRIORITY - 1 }.start()
    }

    private val _paired = MutableStateFlow(false)
    /** Observable for the UI: without a pairing the app shows only the pairing screen. */
    val paired: StateFlow<Boolean> = _paired.asStateFlow()

    @Synchronized
    private fun ensureReady() {
        if (ready) return
        connect()
        ready = true
    }

    private fun connect() {
        val id = loadOrCreateIdentity()
        _identity = id
        _api = null
        engine = null
        if (isConfigured) {
            val relay = RelayApi(BASE_URL, id)
            _api = relay
            val store = FileSyncStore(File(app.noBackupFilesDir, "sync"))
            engine = SyncEngine(relay, id, { family }, store, store)
        }
    }

    /** Whether this build has a relay at all (empty base URL = offline build). */
    val isConfigured: Boolean = BASE_URL.startsWith("https://") || BASE_URL.startsWith("http://")

    val family: FamilySecrets?
        get() {
            if (familyLoaded) return familyCache
            synchronized(this) {
                if (!familyLoaded) {
                    familyCache = vault.get(FAMILY)?.let { raw ->
                        runCatching {
                            val o = JSONObject(String(raw))
                            FamilySecrets(o.getString("familyId"), WireCrypto.unb64u(o.getString("key")))
                        }.getOrNull()
                    }
                    familyLoaded = true
                }
                return familyCache
            }
        }

    /** In-memory: safe to read from composition and per-minute loops. */
    val isPaired: Boolean get() = _paired.value

    fun savePairing(secrets: FamilySecrets) {
        vault.put(FAMILY, JSONObject().put("familyId", secrets.familyId).put("key", WireCrypto.b64u(secrets.familyKey)).toString().toByteArray())
        familyCache = secrets
        familyLoaded = true
        _paired.value = true
        Push.init(app) // re-sends the push token for this (possibly new) device identity
        SyncRunner.resetHello(app) // 2.17.0: a parent tells the (new) family what it manages
        syncNow()
    }

    /**
     * Queues an encrypted message. From the UI it also asks WorkManager to deliver it; the
     * SyncWorker passes deliverNow = false because it flushes right afterwards (scheduling from
     * inside the worker would loop).
     */
    fun send(type: String, body: JSONObject, deliverNow: Boolean = true) {
        ensureReady()
        val e = engine ?: return
        if (family == null) return
        runCatching { e.send(type, body) }
        if (deliverNow) syncNow()
    }

    /** Called from SyncWorker on a background thread. */
    fun runSync(handle: (com.childsafety.engine.core.sync.Incoming) -> Unit): Boolean {
        ensureReady()
        val e = engine ?: return true
        runCatching { e.flush() } // a malformed relay answer must not kill the worker
        if (family == null) return true
        return runCatching { e.pull(handle); true }.getOrDefault(false)
    }

    /** 2.17.0: delivers what this round queued (the child's confirmation heartbeat), no pull. */
    fun flushOnly() {
        ensureReady()
        val e = engine ?: return
        if (family == null) return
        runCatching { e.flush() }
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
        familyCache = null
        familyLoaded = true
        File(app.noBackupFilesDir, "sync").deleteRecursively()
        _paired.value = false
        connect()
        ready = true // a fresh identity for a new start; the old one no longer exists on the relay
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
