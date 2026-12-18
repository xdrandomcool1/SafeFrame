package com.childsafety.engine.sync

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import androidx.core.content.ContextCompat
import com.childsafety.engine.family.ChildLocation

/**
 * Child phone: SOS (2.6.0). Sends at once with the freshest position the phone already has (no
 * waiting for a new fix: a recent one is better than a late message), then syncs right away.
 */
object SosSender {
    private const val MAX_AGE_MS = 15 * 60_000L

    fun send(context: Context) {
        val app = context.applicationContext
        FamilySync.init(app)
        FamilyActions.sos(lastKnown(app))
        // 3.7.0: push immediately on this background thread instead of waiting for WorkManager
        // scheduling latency, then enqueue syncNow() as the offline/retry fallback.
        runCatching { FamilySync.flushOnly() }
        FamilySync.syncNow()
    }

    @SuppressLint("MissingPermission") // checked below
    private fun lastKnown(context: Context): ChildLocation? {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) return null
        val lm = context.getSystemService(LocationManager::class.java) ?: return null
        val now = System.currentTimeMillis()
        val best = lm.allProviders.mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }
            .filter { now - it.time < MAX_AGE_MS && it.hasAccuracy() }
            .minByOrNull { it.accuracy } ?: return null
        return ChildLocation(best.latitude, best.longitude, best.accuracy.toDouble(), if (best.hasSpeed()) best.speed.toDouble() else -1.0, best.time)
            .takeIf { it.isValid }
    }
}
