package com.childsafety.engine.sync

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Looper
import androidx.core.content.ContextCompat
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.HouseholdScope
import com.childsafety.engine.family.SosIncidentStatus
import com.childsafety.engine.family.SosLocationShare
import java.util.concurrent.Executors

/**
 * 4.0 (SOS 2.0): parent → child location sharing for one active incident, strictly opt-in.
 *
 * Rules (docs/PAIRING_PROTOCOL.md §10, SosIncidentModels.kt):
 * - Only ever starts from an explicit per-incident opt-in by the parent ([recordOptIn]).
 * - Only while the incident is ACTIVE; [syncWithIncidents] stops the moment it resolves.
 * - [expiresAt] is always set and capped by [SosLocationShare.MAX_TTL_MS] (1 h); the parent may
 *   choose less, never more. Latest fix only — no history is kept or sent.
 * - Stops immediately on opt-out ([recordOptOut]) or resolve.
 * - Foreground location permission is requested at the moment of opt-in, with an explanation.
 *   When background permission ("Allow all the time") is unavailable, sharing runs only while the
 *   app is in the foreground and the UI labels that limitation honestly — background reliability
 *   is never claimed without a real-device test. Background permission is never requested or
 *   relied on merely because it exists.
 *
 * **Family-scoped (review fix):** opt-in and throttle keys are prefixed with the family id so
 * unpairing one child clears only that child's state, and one family's opt-in never leaks into
 * another family's incident list.
 *
 * **Thread safety (review fix):** the [LocationListener] is registered on the main looper (the
 * system delivers fixes there), but [onFix] dispatches the encrypt+send work to a single
 * background executor — crypto and network queuing never run on the main thread.
 *
 * The pure decision rules live in [Sos2LocationShareRules] so unit tests verify them.
 */
object Sos2ParentLocationSharing {

    private const val PREFS = "safeframe_sos2_location"
    private const val KEY_OPTED_IN_PREFIX = "opted_in@"     // + familyKey + "@" + incidentId
    private const val KEY_LAST_FIX_PREFIX = "last_fix_at@"  // + familyKey + "@" + incidentId

    /** Single-thread executor for encrypt+send off the main thread. */
    private val sendExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "SafeFrame-Sos2LocationSend").apply { isDaemon = true }
    }

    // --- family scoping (same pattern as Sos2ParentDedupe) ---

    private fun familyKey(): String {
        val scoped = HouseholdScope.get()?.familyId
        if (!scoped.isNullOrBlank()) return scoped
        val active = runCatching { FamilySync.household().active }.getOrNull()
        return if (!active.isNullOrBlank()) active else Sos2ParentDedupe.UNSCOPED_KEY
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun optInKey(familyKey: String, incidentId: String) =
        "$KEY_OPTED_IN_PREFIX$familyKey@$incidentId"

    private fun throttleKey(familyKey: String, incidentId: String) =
        "$KEY_LAST_FIX_PREFIX$familyKey@$incidentId"

    // --- opt-in state (per incident, per family) ---

    fun isOptedIn(context: Context, incidentId: String, familyId: String? = null): Boolean {
        val fk = if (!familyId.isNullOrBlank()) familyId else familyKey()
        return prefs(context).getBoolean(optInKey(fk, incidentId), false)
    }

    /** Records the explicit opt-in. Does NOT start sharing; call [start] after permissions. */
    fun recordOptIn(context: Context, incidentId: String, familyId: String? = null) {
        val fk = if (!familyId.isNullOrBlank()) familyId else familyKey()
        prefs(context).edit().putBoolean(optInKey(fk, incidentId), true).apply()
    }

    fun recordOptOut(context: Context, incidentId: String, familyId: String? = null) {
        val app = context.applicationContext
        val fk = if (!familyId.isNullOrBlank()) familyId else familyKey()
        // Opt-out is a lifecycle operation, not just a preference write: a listener or an
        // already queued fix must not remain able to share after the parent taps opt-out.
        synchronized(lock) {
            if (activeIncidentId == incidentId && activeFamilyKey == fk) stopLocked(app)
        }
        val p = prefs(app)
        p.edit()
            .remove(optInKey(fk, incidentId))
            .remove(throttleKey(fk, incidentId))
            .apply()
    }

    /** Clears one family's opt-in + throttle state (unpair / remove child). Also stops sharing. */
    fun clearFamily(context: Context, familyId: String) {
        // Only stop this family's listener; removing one child must not interrupt another
        // child's explicitly opted-in emergency share.
        val ownsActiveShare = synchronized(lock) { activeFamilyKey == familyId }
        if (ownsActiveShare) stopAll(context)
        val p = prefs(context)
        val optInPrefix = "$KEY_OPTED_IN_PREFIX$familyId@"
        val throttlePrefix = "$KEY_LAST_FIX_PREFIX$familyId@"
        val editor = p.edit()
        p.all.keys.filter { it.startsWith(optInPrefix) || it.startsWith(throttlePrefix) }
            .forEach { editor.remove(it) }
        editor.apply()
    }

    /** Clears all opt-in + throttle state (full wipe). Also stops sharing. */
    fun clearAll(context: Context) {
        stopAll(context)
        prefs(context).edit().clear().apply()
    }

    // --- permission state ---

    fun hasForegroundPermission(context: Context): Boolean =
        granted(context, Manifest.permission.ACCESS_FINE_LOCATION) ||
            granted(context, Manifest.permission.ACCESS_COARSE_LOCATION)

    fun hasBackgroundPermission(context: Context): Boolean =
        hasForegroundPermission(context) && granted(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION)

    private fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /** What the UI should honestly label: background, foreground-only, or not permitted. */
    fun sharingMode(context: Context): Sos2LocationShareRules.SharingMode =
        Sos2LocationShareRules.modeFor(
            hasForeground = hasForegroundPermission(context),
            hasBackground = hasBackgroundPermission(context)
        )

    // --- active sharing session ---

    private val lock = Any()
    private var activeIncidentId: String? = null
    private var activeFamilyKey: String? = null
    private var listener: LocationListener? = null
    private var locationManager: LocationManager? = null

    /** The incident this phone is currently sharing its position for, if any. */
    fun activeIncident(): String? = synchronized(lock) { activeIncidentId }

    fun isSharing(incidentId: String, familyId: String? = null): Boolean = synchronized(lock) {
        activeIncidentId == incidentId && (familyId.isNullOrBlank() || activeFamilyKey == familyId)
    }

    /**
     * Starts sharing this phone's position with the child for [incidentId]. No-op unless the
     * parent explicitly opted in (in this family), the incident is still ACTIVE, and at least
     * foreground location permission is granted. When only foreground permission is held, fixes
     * flow only while the app process is alive and the UI says so; Android delivers background
     * fixes only with "Allow all the time" — which this code never requests on its own.
     */
    @SuppressLint("MissingPermission") // permission checked via hasForegroundPermission
    fun start(context: Context, incidentId: String, familyId: String? = null) {
        val app = context.applicationContext
        val fk = if (!familyId.isNullOrBlank()) familyId else familyKey()
        val household = runCatching { FamilySync.household() }.getOrNull() ?: return
        if (fk !in household.familyIds) return
        // Read the incident from the share's own family, not whichever child happens to be
        // selected in the parent UI.
        val state = FamilyStore.stateOf(household.slotOf(fk))
        if (state.role != DeviceRole.PARENT) return
        if (!isOptedIn(app, incidentId, fk)) return
        val incident = state.sosIncidents.firstOrNull { it.incident.id == incidentId }
        if (incident == null || incident.incident.status != SosIncidentStatus.ACTIVE) return
        if (!hasForegroundPermission(app)) return

        synchronized(lock) {
            if (activeIncidentId == incidentId && activeFamilyKey == fk && listener != null) return
            stopLocked(app)
            val lm = app.getSystemService(LocationManager::class.java) ?: return
            locationManager = lm
            activeIncidentId = incidentId
            activeFamilyKey = fk
            // The system delivers fixes on the main looper; onFix dispatches the encrypt+send
            // to sendExecutor so crypto and network queuing never run on the main thread.
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    onFix(app, incidentId, fk, location)
                }
                @Deprecated("Deprecated in Java")
                override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
                override fun onProviderEnabled(provider: String) {}
                override fun onProviderDisabled(provider: String) {}
            }
            this.listener = listener
            // Use the long-standing provider/interval/distance/Looper overload. The
            // LocationRequest + Looper combination does not exist on every supported API level.
            // Track actual registration: no provider or a failed request must not leave a
            // seemingly active share (or send a last-known fix) behind.
            var registered = false
            runCatching {
                if (Build.VERSION.SDK_INT >= 31 && LocationManager.FUSED_PROVIDER in lm.allProviders) {
                    lm.requestLocationUpdates(
                        LocationManager.FUSED_PROVIDER,
                        Sos2LocationShareRules.FIX_INTERVAL_MS,
                        Sos2LocationShareRules.MIN_DISTANCE_M,
                        listener,
                        Looper.getMainLooper()
                    )
                    registered = true
                } else {
                    listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
                        .filter { it in lm.allProviders }
                        .forEach { p ->
                            lm.requestLocationUpdates(
                                p,
                                Sos2LocationShareRules.FIX_INTERVAL_MS,
                                Sos2LocationShareRules.MIN_DISTANCE_M,
                                listener,
                                Looper.getMainLooper()
                            )
                            registered = true
                        }
                }
            }.onFailure {
                stopLocked(app)
            }
            if (!registered || this.listener == null) {
                stopLocked(app)
                return
            }
            // Send the last known fix immediately only while this session is still registered.
            runCatching {
                val best = lm.getLastKnownLocation(LocationManager.FUSED_PROVIDER)
                    ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
                    ?: lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                if (best != null) onFix(app, incidentId, fk, best)
            }
        }
    }

    /** Stops sharing for [incidentId] (opt-out or resolve). No-op for other incidents/families. */
    fun stop(context: Context, incidentId: String, familyId: String? = null) {
        val app = context.applicationContext
        synchronized(lock) {
            if (activeIncidentId != incidentId) return
            if (!familyId.isNullOrBlank() && activeFamilyKey != familyId) return
            stopLocked(app)
        }
    }

    /** Stops whatever is running (wipe, unpair, role change). Removes the listener. */
    fun stopAll(context: Context) {
        val app = context.applicationContext
        synchronized(lock) { stopLocked(app) }
    }

    private fun stopLocked(app: Context) {
        val lm = locationManager
        val l = listener
        if (lm != null && l != null) runCatching { lm.removeUpdates(l) }
        listener = null
        locationManager = null
        activeIncidentId = null
        activeFamilyKey = null
    }

    /**
     * Reconciles running shares with the incident list **of the share's own family** (not the
     * currently selected one — review finding D2). A non-selected family's active share must not
     * be stopped or sent under the selected family. Called after every sync round and on resume.
     * Never silently resumes sharing — only an explicit [start] after a fresh opt-in begins it.
     */
    fun syncWithIncidents(context: Context) {
        val app = context.applicationContext
        val (active, fk) = synchronized(lock) { activeIncidentId to activeFamilyKey }
        if (active == null || fk == null) return
        // Look at the share's OWN family state, not the selected family's. FamilyStore.state
        // follows the selection; stateOf(slot) reads the specific family's document.
        val household = runCatching { FamilySync.household() }.getOrNull()
        if (household == null) {
            // If family state cannot be verified, fail closed rather than leaving GPS/radio
            // active indefinitely. A later explicit opt-in/start is required to resume.
            stopAll(app)
            return
        }
        if (fk !in household.familyIds) {
            // The family was unpaired since the share started: stop and clean up.
            stopAll(app)
            clearFamily(app, fk)
            return
        }
        val slot = household.slotOf(fk)
        val state = FamilyStore.stateOf(slot)
        if (state.role != DeviceRole.PARENT) {
            stopAll(app)
            return
        }
        val incident = state.sosIncidents.firstOrNull { it.incident.id == active }
        val stillActive = incident?.incident?.status == SosIncidentStatus.ACTIVE
        val stillOptedIn = isOptedIn(app, active, fk)
        if (!stillActive || !stillOptedIn) {
            if (!stillOptedIn) recordOptOut(app, active, fk)
            stop(app, active)
        }
    }

    /**
     * Handles one location fix. Called on the main looper by the system; the actual
     * encrypt+send is dispatched to [sendExecutor]. Re-checks every gate (role, opt-in, active
     * incident) against the share's OWN family state (review finding D2) before sending.
     */
    private fun onFix(app: Context, incidentId: String, familyKey: String, fix: Location) {
        // A system callback can arrive after removeUpdates(), and a last-known fix can be
        // delivered while start() is tearing down a failed registration. Never accept either
        // unless this exact family/incident session is still active.
        val sessionActive = synchronized(lock) {
            activeIncidentId == incidentId && activeFamilyKey == familyKey && listener != null
        }
        if (!sessionActive) return
        // Resolve the share's own family state, not the selected family's.
        val household = runCatching { FamilySync.household() }.getOrNull()
        if (household == null || familyKey !in household.familyIds) {
            // Family unpaired since the share started: stop everything for it.
            stopAll(app)
            clearFamily(app, familyKey)
            return
        }
        val state = FamilyStore.stateOf(household.slotOf(familyKey))
        // Review finding E: on role mismatch, unregister the listener — do not merely return and
        // leave a location listener registered with no purpose.
        if (state.role != DeviceRole.PARENT) { stopAll(app); return }
        if (!isOptedIn(app, incidentId, familyKey)) { stop(app, incidentId); return }
        val incident = state.sosIncidents.firstOrNull { it.incident.id == incidentId }
        if (incident == null || incident.incident.status != SosIncidentStatus.ACTIVE) {
            stop(app, incidentId)
            return
        }
        if (!fix.hasAccuracy() || fix.accuracy > Sos2LocationShareRules.MAX_ACCURACY_M) return
        val now = System.currentTimeMillis()
        val at = fix.time.takeIf { it > 0L } ?: now
        // Latest-only throttle check (SharedPreferences read is fast, no network).
        val p = prefs(app)
        val tKey = throttleKey(familyKey, incidentId)
        val lastAt = p.getLong(tKey, 0L)
        if (lastAt > 0L && now - lastAt < Sos2LocationShareRules.MIN_SEND_INTERVAL_MS) return
        p.edit().putLong(tKey, now).apply()
        val lat = fix.latitude
        val lon = fix.longitude
        val acc = fix.accuracy.toDouble()
        // Encrypt+send off the main thread: FamilySync.send does crypto and network queuing.
        sendExecutor.execute {
            runCatching {
                // The session may have been stopped while this fix waited in the executor.
                // Check it again at the actual send instant, not only on the main looper.
                val sessionStillActive = synchronized(lock) {
                    activeIncidentId == incidentId && activeFamilyKey == familyKey && listener != null
                }
                if (!sessionStillActive) return@runCatching
                // Re-verify the incident is still active in the share's OWN family before
                // sending (it may have resolved while this task was queued). Also re-verify
                // the family still exists (unpair during the queue window).
                val h = FamilySync.household()
                if (familyKey !in h.familyIds) return@runCatching
                val current = FamilyStore.stateOf(h.slotOf(familyKey))
                // Opt-out, role change, or resolve may have happened while this fix was queued.
                // Re-check every gate at the actual send instant, not only on the main looper.
                if (current.role != DeviceRole.PARENT) return@runCatching
                if (!isOptedIn(app, incidentId, familyKey)) return@runCatching
                val stillActive = current.sosIncidents.firstOrNull { it.incident.id == incidentId }
                    ?.incident?.status == SosIncidentStatus.ACTIVE
                if (!stillActive) return@runCatching
                // Send inside the share's family scope so the envelope lands in the right family.
                HouseholdScope.run(HouseholdScope.Scope(familyKey, h.slotOf(familyKey))) {
                    FamilyActions.sosShareLocation(
                        incidentId = incidentId,
                        latitude = lat,
                        longitude = lon,
                        accuracy = acc,
                        atMillis = at,
                        ttlMs = Sos2LocationShareRules.shareTtlMs(),
                        now = System.currentTimeMillis()
                    )
                }
            }
        }
    }
}

/**
 * Pure rules for parent → child SOS 2.0 location sharing, Android-free so unit tests verify them.
 */
object Sos2LocationShareRules {

    enum class SharingMode { BACKGROUND, FOREGROUND_ONLY, NOT_PERMITTED }

    /** How often a fix is requested while sharing (light: an SOS share is short-lived). */
    const val FIX_INTERVAL_MS = 30_000L
    /** At most one fix sent this often (the wire carries latest-only anyway). */
    const val MIN_SEND_INTERVAL_MS = 20_000L
    /** Fixes worse than this are not shared (metres). */
    const val MAX_ACCURACY_M = 500f
    /** Minimum movement between requested fixes (metres). */
    const val MIN_DISTANCE_M = 20f
    /** A share lives at most this long; the protocol caps at [SosLocationShare.MAX_TTL_MS]. */
    const val SHARE_TTL_MS = 10 * 60_000L // 10 minutes per share; re-shared on the next fix

    /** What the UI may honestly claim, from the permissions actually held. */
    fun modeFor(hasForeground: Boolean, hasBackground: Boolean): SharingMode = when {
        !hasForeground -> SharingMode.NOT_PERMITTED
        hasBackground -> SharingMode.BACKGROUND
        else -> SharingMode.FOREGROUND_ONLY
    }

    /** The TTL each outgoing share carries; always within the protocol cap. */
    fun shareTtlMs(): Long = SHARE_TTL_MS.coerceAtMost(SosLocationShare.MAX_TTL_MS)

    /**
     * May this phone share right now? Every gate is explicit: role, opt-in, active incident,
     * permission. Fail closed — any "no" means no share.
     */
    fun mayShare(
        isParent: Boolean,
        optedIn: Boolean,
        incidentActive: Boolean,
        hasForegroundPermission: Boolean
    ): Boolean = isParent && optedIn && incidentActive && hasForegroundPermission

    /** The expiresAt a share should carry: now + TTL, never beyond the protocol cap. */
    fun expiresAt(atMillis: Long, now: Long): Long =
        (atMillis + shareTtlMs()).coerceAtMost(now + SosLocationShare.MAX_TTL_MS)
}
