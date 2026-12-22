package com.childsafety.engine.sync

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import androidx.core.content.ContextCompat
import com.childsafety.engine.family.ChildLocation

/**
 * Child phone: SOS (2.6.0, SOS 2.0 dual-send since 4.0). Sends at once with the freshest position
 * the phone already has (no waiting for a new fix: a recent one is better than a late message),
 * then syncs right away.
 *
 * 4.0: the send goes through [FamilyActions.sosCreateIncident], the single child entry point.
 * It dual-sends — the legacy `location` (when a fresh fix exists) + `signal` (SOS/HIGH) go out
 * first, exactly as [FamilyActions.sos] always did, then the new shared `sos_incident`. Older
 * parent apps see precisely what they always saw; SOS 2.0-aware parents additionally get the
 * shared incident the child's status surface ([com.childsafety.engine.ui.child.Sos2ChildIncidentSection])
 * follows. Every child SOS entry point (the "Ma" row's confirmation, the Quick Settings tile, the
 * home-screen widget) calls this one function, so they all open a shared incident now.
 */
object SosSender {
    private const val MAX_AGE_MS = 15 * 60_000L

    fun send(context: Context) {
        val app = context.applicationContext
        FamilySync.init(app)
        FamilyActions.sosCreateIncident(lastKnown(app))
        // 3.7.0: push immediately on this background thread instead of waiting for WorkManager
        // scheduling latency, then enqueue syncNow() as the offline/retry fallback.
        runCatching { FamilySync.flushOnly() }
        FamilySync.syncNow()
        // 4.3.0: the message above never waits for a position; a fresh one follows it.
        runCatching { com.childsafety.engine.location.LocationReporter.requestForSos(app) }
    }

    @SuppressLint("MissingPermission") // checked below
    internal fun lastKnown(context: Context): ChildLocation? {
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
