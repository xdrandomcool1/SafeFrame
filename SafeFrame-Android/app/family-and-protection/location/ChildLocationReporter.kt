package com.childsafety.engine.location

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Build
import androidx.core.content.ContextCompat
import com.childsafety.engine.family.ChildLocation
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.sync.FamilyActions
import com.childsafety.engine.sync.FamilySync

/**
 * Child phone only: shares the position and speed with the parent phones, end-to-end encrypted
 * (same rules as the iOS LocationReporter). Updates come to [LocationReceiver] through a
 * PendingIntent, so they keep arriving with the app closed when "Allow all the time" is granted;
 * Android then delivers them a few times an hour. Nothing is stored on this phone.
 */
object LocationReporter {

    fun hasForeground(context: Context): Boolean =
        granted(context, Manifest.permission.ACCESS_FINE_LOCATION) || granted(context, Manifest.permission.ACCESS_COARSE_LOCATION)

    fun hasBackground(context: Context): Boolean =
        hasForeground(context) && granted(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION)

    /** Called on launch, on resume, after boot and after pairing; harmless when repeated. */
    @SuppressLint("MissingPermission") // checked by hasForeground
    fun start(context: Context) {
        val app = context.applicationContext
        FamilyStore.init(app)
        val s = FamilyStore.state.value
        if (!s.onboarded || s.role != DeviceRole.CHILD || !FamilySync.isPaired || !hasForeground(app)) return
        val lm = app.getSystemService(LocationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 31 && LocationManager.FUSED_PROVIDER in lm.allProviders) {
            // High accuracy: speed comes from GPS. The 60 s interval and 30 m filter keep it light,
            // and Android throttles background delivery to a few fixes an hour anyway.
            val request = LocationRequest.Builder(MIN_TIME_MS)
                .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
                .setMinUpdateDistanceMeters(MIN_DISTANCE_M)
                .build()
            runCatching { lm.requestLocationUpdates(LocationManager.FUSED_PROVIDER, request, pendingIntent(app)) }
        } else {
            listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER).filter { it in lm.allProviders }.forEach { p ->
                runCatching { lm.requestLocationUpdates(p, MIN_TIME_MS, MIN_DISTANCE_M, pendingIntent(app)) }
            }
        }
    }

    fun stop(context: Context) {
        val app = context.applicationContext
        runCatching { app.getSystemService(LocationManager::class.java)?.removeUpdates(pendingIntent(app)) }
    }

    /**
     * 4.3.0: asks for the position now, because of an SOS; it goes out as soon as Android has one.
     * The last known point may be 15 minutes old, or there may be none. Nothing happens without the
     * permission, or when Android gives a closed app no position.
     */
    @SuppressLint("MissingPermission") // checked by hasForeground
    fun requestForSos(context: Context) {
        val app = context.applicationContext
        if (!hasForeground(app)) return
        val lm = app.getSystemService(LocationManager::class.java) ?: return
        val deliver = java.util.function.Consumer<Location?> { fix ->
            if (fix == null || !fix.hasAccuracy()) return@Consumer
            // The Keystore and the relay are not for the main thread, where some versions answer.
            Thread({
                FamilyActions.shareLocation(
                    ChildLocation(fix.latitude, fix.longitude, fix.accuracy.toDouble(), if (fix.hasSpeed()) fix.speed.toDouble() else -1.0, fix.time)
                )
                runCatching { FamilySync.flushOnly() }
            }, "SafeFrame-SosFix").start()
        }
        val provider = listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .firstOrNull { it in lm.allProviders && (it != LocationManager.FUSED_PROVIDER || Build.VERSION.SDK_INT >= 31) && lm.isProviderEnabled(it) } ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= 30) lm.getCurrentLocation(provider, null, app.mainExecutor, deliver)
            else @Suppress("DEPRECATION") lm.requestSingleUpdate(provider, { deliver.accept(it) }, app.mainLooper)
        }
    }

    /** Once a minute while moving slowly, every 20 s in a vehicle, or after 150 m. */
    internal fun onLocation(context: Context, fix: Location) {
        if (!fix.hasAccuracy() || fix.accuracy > MAX_ACCURACY_M) return
        val l = ChildLocation(
            fix.latitude, fix.longitude, fix.accuracy.toDouble(),
            if (fix.hasSpeed()) fix.speed.toDouble() else -1.0, fix.time
        )
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lastAt = prefs.getLong("at", 0L)
        if (lastAt > 0) {
            val moved = FloatArray(1).also {
                Location.distanceBetween(prefs.getFloat("lat", 0f).toDouble(), prefs.getFloat("lon", 0f).toDouble(), l.latitude, l.longitude, it)
            }[0]
            val interval = if (l.motion == ChildLocation.Motion.VEHICLE) 20_000L else 60_000L
            if (l.atMillis - lastAt < interval && moved < 150f) return
        }
        // Only the last send time and point are kept, to throttle; never a history.
        prefs.edit().putLong("at", l.atMillis).putFloat("lat", l.latitude.toFloat()).putFloat("lon", l.longitude.toFloat()).apply()
        FamilyActions.shareLocation(l)
    }

    private fun pendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, LocationReceiver::class.java),
        // Mutable: the platform adds the Location extra.
        PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
    )

    private fun granted(context: Context, permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private const val PREFS = "safeframe_location_throttle"
    private const val MIN_TIME_MS = 60_000L
    private const val MIN_DISTANCE_M = 30f
    private const val MAX_ACCURACY_M = 200f
}

class LocationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        @Suppress("DEPRECATION")
        val fix = intent.getParcelableExtra<Location>(LocationManager.KEY_LOCATION_CHANGED) ?: return
        val app = context.applicationContext
        // Keystore init and outbox disk writes must never block the main thread (ANR risk).
        val pending = goAsync()
        Thread({
            try {
                FamilyStore.init(app)
                FamilySync.init(app)
                if (FamilyStore.state.value.role != DeviceRole.CHILD) return@Thread
                LocationReporter.onLocation(app, fix)
            } finally {
                pending.finish()
            }
        }, "SafeFrame-LocationRx").start()
    }
}
