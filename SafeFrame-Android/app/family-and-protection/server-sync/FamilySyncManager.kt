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
import com.childsafety.engine.core.sync.Household
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.HouseholdScope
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
 *
 * 2.18.0, several children on a parent phone: one family (key, outbox, cursor) per child
 * (docs/PAIRING_PROTOCOL.md §3). The first, *primary* family keeps the storage a single-child
 * phone has always used ([FAMILY], `sync/`); the others are kept in [EXTRA_FAMILIES] and
 * `sync@<familyId>/`. [family] is the selected child's, or the current [HouseholdScope]'s.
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
    /** One engine per family id, built on first use. */
    private val engines = HashMap<String, SyncEngine>()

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
        // Cold notification/SOS workers call init() without composing any profile screen. Load the
        // local parent name here so their existing SOS alias fallback is not empty in a new process.
        ParentProfile.load(app)
        // Whether a family is stored is known without decrypting it.
        _paired.value = vault.contains(FAMILY)
        Thread({
            ensureReady()
            synchronized(this) {
                _paired.value = primaryFamily != null
                _familyIds.value = families.map { it.familyId }
            }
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
        synchronized(engines) { engines.clear() }
        if (isConfigured) _api = RelayApi(BASE_URL, id)
    }

    private fun syncDir(familyId: String): File =
        if (familyId == primaryFamily?.familyId) File(app.noBackupFilesDir, "sync")
        else File(app.noBackupFilesDir, "sync@" + Household.safeName(familyId))

    private fun engineFor(familyId: String): SyncEngine? {
        val relay = _api ?: return null
        synchronized(engines) {
            return engines.getOrPut(familyId) {
                val store = FileSyncStore(syncDir(familyId))
                SyncEngine(
                    relay, checkNotNull(_identity), { secretsFor(familyId) }, store, store, store,
                    dispatcherDeviceId = dispatcherTarget.deviceId,
                    caseKeys = {
                        inFamily(familyId) { FamilyStore.state.value.dispatcherCases }.mapNotNull { c ->
                            com.childsafety.engine.core.sync.DispatcherCaseWire.decodeKey(c.key)
                                ?.let { com.childsafety.engine.core.sync.DispatcherCaseKey(c.incidentId, it) }
                        }
                    },
                    onCaseRefused = { caseId, code, opening ->
                        inFamily(familyId) { FamilyActions.dispatcherCaseRefused(caseId, code, opening) }
                    }
                )
            }
        }
    }

    /** Runs [block] on that child's own document, whichever child is selected on the screen. */
    private fun <T> inFamily(familyId: String, block: () -> T): T =
        HouseholdScope.run(HouseholdScope.Scope(familyId, household().slotOf(familyId)), block)

    /** Whether this build has a relay at all (empty base URL = offline build). */
    val isConfigured: Boolean = BASE_URL.startsWith("https://") || BASE_URL.startsWith("http://")

    /** The selected child's family, or the current [HouseholdScope]'s (a sync round). */
    val family: FamilySecrets?
        get() {
            HouseholdScope.get()?.let { return secretsFor(it.familyId) }
            val slot = FamilyStore.selectedSlot
            if (slot != Household.PRIMARY_SLOT) secretsFor(slot)?.let { return it }
            return primaryFamily
        }

    /** The first child's family: the one a single-child phone (and every child's phone) has. */
    private val primaryFamily: FamilySecrets?
        get() {
            if (familyLoaded) return familyCache
            synchronized(this) {
                if (!familyLoaded) {
                    familyCache = vault.get(FAMILY)?.let { decodeSecrets(it) }
                    familyLoaded = true
                }
                return familyCache
            }
        }

    @Volatile private var extrasLoaded = false
    @Volatile private var extrasCache: List<FamilySecrets> = emptyList()

    /** 2.18.0: the other children's families, in the order they were added. */
    private val extraFamilies: List<FamilySecrets>
        get() {
            if (extrasLoaded) return extrasCache
            synchronized(this) {
                if (!extrasLoaded) {
                    extrasCache = vault.get(EXTRA_FAMILIES)?.let { raw ->
                        runCatching {
                            val a = org.json.JSONArray(String(raw))
                            (0 until a.length()).mapNotNull { i -> decodeSecrets(a.getJSONObject(i).toString().toByteArray()) }
                        }.getOrNull()
                    }.orEmpty()
                    extrasLoaded = true
                }
                return extrasCache
            }
        }

    /** Every family this phone is in: the primary one first (one on a child's phone). */
    val families: List<FamilySecrets> get() = listOfNotNull(primaryFamily) + extraFamilies

    private fun secretsFor(familyId: String): FamilySecrets? = families.firstOrNull { it.familyId == familyId }

    /** 2.18.0: the household as the screens see it (order, selection, storage names). */
    fun household(): Household {
        val ids = families.map { it.familyId }
        val slot = FamilyStore.selectedSlot
        return Household(ids, if (slot == Household.PRIMARY_SLOT) ids.firstOrNull() else slot)
    }

    private val _familyIds = MutableStateFlow<List<String>>(emptyList())
    /** Observable for the child switcher: changes when a child is added or removed. */
    val familyIds: StateFlow<List<String>> = _familyIds.asStateFlow()

    private fun decodeSecrets(raw: ByteArray): FamilySecrets? = runCatching {
        val o = JSONObject(String(raw))
        FamilySecrets(o.getString("familyId"), WireCrypto.unb64u(o.getString("key")))
    }.getOrNull()

    private fun encodeSecrets(s: FamilySecrets): JSONObject =
        JSONObject().put("familyId", s.familyId).put("key", WireCrypto.b64u(s.familyKey))

    private fun saveExtras(list: List<FamilySecrets>) {
        if (list.isEmpty()) vault.remove(EXTRA_FAMILIES)
        else vault.put(EXTRA_FAMILIES, org.json.JSONArray().apply { list.forEach { put(encodeSecrets(it)) } }.toString().toByteArray())
        extrasCache = list
        extrasLoaded = true
        _familyIds.value = families.map { it.familyId }
    }

    /** In-memory: safe to read from composition and per-minute loops. */
    val isPaired: Boolean get() = _paired.value

    /**
     * 4.0.8: read-only pending outbox count across all families, for honest delivery UI states
     * ("Úton van…" vs "Kézbesítve"). Reads the outbox JSON files directly from disk — no
     * Keystore, no network, no engine creation — so it is safe from the main thread.
     * Returns 0 when FamilySync is not initialised yet.
     */
    fun pendingOutboxCount(): Int {
        if (!::app.isInitialized) return 0
        val dir = app.noBackupFilesDir
        // 4.3.0: messages waiting for the dispatcher do not hold back "the parents got it".
        fun pending(folder: File) = runCatching { FileSyncStore(folder).load().count { it.case == null } }.getOrDefault(0)
        var total = pending(File(dir, "sync"))
        dir.listFiles()?.filter { it.isDirectory && it.name.startsWith("sync@") }?.forEach {
            total += pending(it)
        }
        return total
    }

    /**
     * 4.0.8: true when the relay refused this phone (unknown_device / not_member) and sync is
     * paused for a family. Only already-created engines carry the state; read-only, main-thread
     * safe. Returns false when FamilySync is not initialised yet.
     */
    fun isAccessLost(): Boolean {
        if (!::app.isInitialized) return false
        synchronized(engines) {
            return engines.values.any { it.accessLost != null }
        }
    }

    @Synchronized
    fun savePairing(secrets: FamilySecrets) {
        vault.put(FAMILY, encodeSecrets(secrets).toString().toByteArray())
        familyCache = secrets
        familyLoaded = true
        // Drop any cached engine (e.g. a previous accessLost / 6h backoff or old family cursor).
        synchronized(engines) { engines.clear() }
        _familyIds.value = families.map { it.familyId }
        _paired.value = true
        Push.init(app) // re-sends the push token for this (possibly new) device identity
        SyncRunner.resetHello(app) // 2.17.0: a parent tells the (new) family what it manages
        com.childsafety.engine.service.ProtectionKeepAlive.ensureAllRunning(app)
        syncNow()
    }

    /**
     * 2.18.0, parent phone: one more child's family. The first one is stored exactly like a
     * single-child pairing ([savePairing]); a family already here only gets its key refreshed.
     */
    @Synchronized
    fun addFamily(secrets: FamilySecrets) {
        val primary = primaryFamily
        if (primary == null || primary.familyId == secrets.familyId) {
            savePairing(secrets)
            return
        }
        val rest = extraFamilies.filterNot { it.familyId == secrets.familyId }
        check(rest.size + 1 < Household.MAX_CHILDREN) { "at most ${Household.MAX_CHILDREN} children" }
        saveExtras(rest + secrets)
        synchronized(engines) { engines.remove(secrets.familyId) }
        _paired.value = true
        SyncRunner.resetHello(app)
        syncNow()
    }

    /**
     * 2.18.0, parent phone: forgets one child's family on this phone (the relay side is done by
     * ParentHousehold first). When it was the primary family the next child takes its storage.
     */
    @Synchronized
    fun forgetFamily(familyId: String) {
        val h = household()
        if (familyId !in h.familyIds) return
        val promoted = h.promotedBy(familyId)
        File(app.noBackupFilesDir, if (familyId == h.primary) "sync" else "sync@" + Household.safeName(familyId)).deleteRecursively()
        if (familyId == h.primary) {
            if (promoted != null) {
                val next = checkNotNull(secretsFor(promoted))
                File(app.noBackupFilesDir, "sync@" + Household.safeName(promoted)).renameTo(File(app.noBackupFilesDir, "sync"))
                vault.put(FAMILY, encodeSecrets(next).toString().toByteArray())
                familyCache = next
                familyLoaded = true
                saveExtras(extraFamilies.filterNot { it.familyId == promoted })
                FamilyStore.promoteToPrimary(promoted)
            } else {
                vault.remove(FAMILY)
                familyCache = null
                familyLoaded = true
                _familyIds.value = emptyList()
                _paired.value = false
                ParentSyncService.stop(app)
                FamilyStore.createSlot(Household.PRIMARY_SLOT, FamilyStore.stateOf(Household.PRIMARY_SLOT), replace = true)
            }
        } else {
            saveExtras(extraFamilies.filterNot { it.familyId == familyId })
            FamilyStore.deleteSlot(familyId)
        }
        synchronized(engines) { engines.clear() } // storage names may have moved
        // 4.0 SOS 2.0: unpairing one child must not leave stale alert suppression,
        // location opt-in state or notification slots behind for a later re-pairing.
        com.childsafety.engine.sync.Sos2ParentDedupe.clearFamily(app, familyId)
        com.childsafety.engine.sync.Sos2ParentLocationSharing.clearFamily(app, familyId)
        com.childsafety.engine.sync.Sos2NotificationSlotAllocator.clearFamily(app, familyId)
    }

    /** Runs [block] once per family, inside that child's [HouseholdScope]. */
    fun forEachFamily(block: (FamilySecrets) -> Unit) {
        val h = household()
        for (f in families) HouseholdScope.run(HouseholdScope.Scope(f.familyId, h.slotOf(f.familyId))) { block(f) }
    }

    /**
     * Queues an encrypted message. From the UI it also asks WorkManager to deliver it; the
     * SyncWorker passes deliverNow = false because it flushes right afterwards (scheduling from
     * inside the worker would loop).
     */
    fun send(type: String, body: JSONObject, deliverNow: Boolean = true) {
        if (!::app.isInitialized) return
        ensureReady()
        val f = family ?: return
        val e = engineFor(f.familyId) ?: return
        runCatching { e.send(type, body) }
        if (deliverNow) syncNow()
    }

    /** 4.3.0 (§12): the dispatcher this app was built for; the relay never gets to name another. */
    val dispatcherTarget = com.childsafety.engine.core.sync.DispatcherTarget(
        com.childsafety.engine.BuildConfig.DISPATCHER_DEVICE_ID, com.childsafety.engine.BuildConfig.DISPATCHER_X25519
    )

    /**
     * 4.3.0 (§12), child phone: opens the dispatcher's case for an SOS that is already queued for the
     * parents. The queue keeps its order, so the parents' message always leaves first.
     */
    fun openDispatcherCase(incidentId: String, caseKey: ByteArray, body: JSONObject, now: Long) {
        ensureReady()
        val f = family ?: return
        val e = engineFor(f.familyId) ?: return
        val me = checkNotNull(_identity)
        runCatching {
            val wrapped = com.childsafety.engine.core.sync.DispatcherCaseWire.wrapCaseKey(
                me.agreement, me.deviceId, dispatcherTarget, incidentId, caseKey, now
            )
            val request = com.childsafety.engine.core.sync.DispatcherCaseWire.openRequest(dispatcherTarget, incidentId, wrapped)
            e.sendCase(incidentId, caseKey, com.childsafety.engine.core.sync.DispatcherCaseWire.OPEN, body, request)
        }
        syncNow()
    }

    /** 4.3.0 (§12): queues a message of an open case, sealed with its own key. */
    fun sendToDispatcher(case: com.childsafety.engine.family.DispatcherCase, type: String, body: JSONObject) {
        ensureReady()
        val f = family ?: return
        val key = com.childsafety.engine.core.sync.DispatcherCaseWire.decodeKey(case.key) ?: return
        val e = engineFor(f.familyId) ?: return
        runCatching { e.sendCase(case.incidentId, key, type, body) }
        syncNow()
    }

    /**
     * 4.3.0 (§12), parent phone: may the selected child's SOS reach the dispatcher? Blocking: run off
     * the main thread. True only when the relay confirmed it, so the switch never shows a wish.
     */
    fun setDispatcherSharing(on: Boolean): Boolean {
        ensureReady()
        val f = family ?: return false
        val relay = _api ?: return false
        return runCatching {
            val sharing = relay.setDispatcherSharing(f.familyId, on).getBoolean("sharing")
            FamilyStore.update { s ->
                s.copy(
                    dispatcherInfo = (s.dispatcherInfo ?: com.childsafety.engine.family.DispatcherInfo(true, sharing, dispatcherTarget.deviceId))
                        .copy(sharing = sharing),
                    // The relay removes a dispatcher invited by an older app when the switch goes on.
                    dispatcherMemberId = if (sharing) null else s.dispatcherMemberId
                )
            }
            sharing == on
        }.getOrDefault(false)
    }

    /** Removes a dispatcher that an app before 4.3.0 invited with a QR code. Blocking. */
    fun removeInvitedDispatcher(): Boolean {
        ensureReady()
        val f = family ?: return false
        val relay = _api ?: return false
        val ok = runCatching { relay.removeDispatcher(f.familyId) }
            .recoverCatching { e -> if (e is com.childsafety.engine.core.sync.RelayException && e.status == 404) JSONObject() else throw e }
            .isSuccess
        if (ok) FamilyStore.update { it.copy(dispatcherMemberId = null) }
        return ok
    }

    /** 2.18.0: the same message to every child's family (the household's one family PIN). */
    fun sendToAll(type: String, body: JSONObject, deliverNow: Boolean = true) {
        ensureReady()
        for (f in families) engineFor(f.familyId)?.let { e -> runCatching { e.send(type, body) } }
        if (deliverNow) syncNow()
    }

    /**
     * Called from SyncWorker on a background thread. Every family in turn, each inside its own
     * [HouseholdScope]; one family failing (relay error, bad key) does not stop the others.
     */
    fun runSync(handle: (com.childsafety.engine.core.sync.Incoming) -> Unit): Boolean {
        ensureReady()
        if (_api == null) return true
        var ok = true
        forEachFamily { f ->
            val e = engineFor(f.familyId) ?: return@forEachFamily
            runCatching { e.flush() } // a malformed relay answer must not kill the worker
            if (!runCatching { e.pull(handle); true }.getOrDefault(false)) ok = false
            // 2.18.0: two children in one family (paired before 2.18.0): the parent app says so.
            val kids = e.childMembers
            if (kids >= 0 && FamilyStore.state.value.role == com.childsafety.engine.family.DeviceRole.PARENT &&
                FamilyStore.state.value.familyChildren != kids
            ) FamilyStore.update { it.copy(familyChildren = kids) }
            // Whether an older app invited the dispatcher, and (4.3.0) what this child's switch says.
            // Only after a successful pull, so a failed round never changes it.
            if (kids >= 0 && FamilyStore.state.value.dispatcherMemberId != e.dispatcherMemberId) {
                FamilyStore.update { it.copy(dispatcherMemberId = e.dispatcherMemberId) }
            }
            if (kids >= 0 && FamilyStore.state.value.dispatcherInfo != e.dispatcherInfo) {
                FamilyStore.update { it.copy(dispatcherInfo = e.dispatcherInfo) }
            }
        }
        return ok
    }

    /** 2.17.0: delivers what this round queued (the child's confirmation heartbeat), no pull. */
    fun flushOnly() {
        ensureReady()
        for (f in families) engineFor(f.familyId)?.let { e -> runCatching { e.flush() } }
    }

    fun register(pushToken: String? = null) {
        runCatching { api?.register("android", pushToken) }
    }

    /** "Minden adat törlése": erase on the server, then locally. */
    @Synchronized
    fun eraseEverywhere() {
        runCatching { api?.eraseDevice() }
        vault.remove(FAMILY)
        vault.remove(EXTRA_FAMILIES)
        vault.remove(IDENTITY)
        vault.remove(ParentAccount.SEALING_KEY)
        familyCache = null
        familyLoaded = true
        extrasCache = emptyList()
        extrasLoaded = true
        _familyIds.value = emptyList()
        app.noBackupFilesDir.listFiles()?.filter { it.name == "sync" || it.name.startsWith("sync@") }?.forEach { it.deleteRecursively() }
        _paired.value = false
        ParentSyncService.stop(app)
        connect()
        ready = true // a fresh identity for a new start; the old one no longer exists on the relay
        // 4.0 SOS 2.0: every erase path stops location delivery and clears all incident prefs.
        com.childsafety.engine.sync.Sos2ParentLocationSharing.stopAll(app)
        com.childsafety.engine.sync.Sos2ParentLocationSharing.clearAll(app)
        com.childsafety.engine.sync.Sos2ParentDedupe.clear(app)
        com.childsafety.engine.sync.Sos2NotificationSlotAllocator.clearAll(app)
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
    /** 2.18.0: JSON array of the other children's {familyId, key}. */
    private const val EXTRA_FAMILIES = "families_extra"
    private const val IDENTITY = "identity"
}
