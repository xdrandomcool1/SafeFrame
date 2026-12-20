package com.childsafety.engine.ui.parent

import com.childsafety.engine.family.ChildLocation
import com.childsafety.engine.family.FamilyState
import com.childsafety.engine.family.Place
import com.childsafety.engine.family.SafetySignal
import com.childsafety.engine.family.Severity
import com.childsafety.engine.family.SignalCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 4.0.2: the map-centric "Térkép" screen – freshness, the active-SOS window, the SOS map focus
 * (the signal's own persisted fix wins; a newer current fix never silently replaces it) and the
 * current saved-place state.
 */
class LocationFocusLogicTest {

    @Before fun resetFocus() {
        SosMapFocus.clear()
    }

    private fun loc(atMillis: Long, lat: Double = 47.5, lon: Double = 19.0) =
        ChildLocation(lat, lon, accuracy = 12.0, speed = 0.0, atMillis = atMillis)

    private fun sos(atMillis: Long, location: ChildLocation? = null) =
        SafetySignal(SignalCategory.SOS, Severity.HIGH, atMillis, location)

    @Test fun staleThresholdIsFifteenMinutes() {
        val now = 1_000_000L
        assertTrue(LocationFocusLogic.isStale(loc(now - 16 * 60_000L), now))
        assertTrue(!LocationFocusLogic.isStale(loc(now - 14 * 60_000L), now))
        assertTrue(!LocationFocusLogic.isStale(loc(now), now))
    }

    @Test fun activeSosIsTheNewestSosInsideTheWindow() {
        val now = 10_000_000L
        val old = sos(now - 31 * 60_000L)
        val recent = sos(now - 5 * 60_000L)
        val other = SafetySignal(SignalCategory.BULLYING, Severity.HIGH, now - 1_000L)
        // Newest-first list, as the store keeps it.
        assertEquals(recent, LocationFocusLogic.activeSosSignal(listOf(other, recent, old), now))
        assertNull(LocationFocusLogic.activeSosSignal(listOf(other, old), now))
        assertNull(LocationFocusLogic.activeSosSignal(emptyList(), now))
        // A future timestamp (clock skew) is not "active".
        assertNull(LocationFocusLogic.activeSosSignal(listOf(sos(now + 60_000L)), now))
    }

    @Test fun theSignalsOwnFixWinsOverANewerCurrentLocation() {
        val now = 10_000_000L
        val sosAt = now - 60_000L
        val signalFix = loc(sosAt, lat = 47.1, lon = 19.1)
        val newerCurrent = loc(now, lat = 47.9, lon = 19.9)
        // 4.0.2: the signal carries its own persisted fix — it wins over the newer current location.
        val shown = LocationFocusLogic.mapFocusLocation(newerCurrent, sos(sosAt, signalFix), null)
        assertEquals(signalFix, shown)
    }

    @Test fun capturedFocusIsTheFallbackForSignalsWithoutTheirOwnFix() {
        val now = 10_000_000L
        val sosAt = now - 60_000L
        val captured = loc(sosAt, lat = 47.1, lon = 19.1)
        val newerCurrent = loc(now, lat = 47.9, lon = 19.9)
        SosMapFocus.captureIfNew(sosAt, captured)
        // Old signal (no location on it): the observation-time capture still wins over newer fixes.
        val shown = LocationFocusLogic.mapFocusLocation(newerCurrent, sos(sosAt), SosMapFocus.focus)
        assertEquals(captured, shown)
    }

    @Test fun focusDoesNotApplyToADifferentSos() {
        val now = 10_000_000L
        val firstSos = now - 120_000L
        val secondSos = now - 60_000L
        SosMapFocus.captureIfNew(firstSos, loc(firstSos, lat = 47.1))
        // The capture belongs to the first SOS; a different active SOS (without its own fix)
        // falls back to the current location.
        val current = loc(now, lat = 47.9)
        assertEquals(current, LocationFocusLogic.mapFocusLocation(current, sos(secondSos), SosMapFocus.focus))
    }

    @Test fun withoutSosTheCurrentPositionIsUsed() {
        val now = 10_000_000L
        val current = loc(now)
        assertEquals(current, LocationFocusLogic.mapFocusLocation(current, null, null))
        // An active SOS with no fix of its own and no matching capture: current location fallback.
        assertEquals(current, LocationFocusLogic.mapFocusLocation(current, sos(now - 1000L), null))
        assertNull(LocationFocusLogic.mapFocusLocation(null, null, null))
    }

    @Test fun anOldSosFixNeverOverwritesTheCurrentLocationState() {
        // The signal fix lives on the signal object only; mapFocusLocation never mutates state.
        // This test pins the UI-side rule: while the SOS is active the map shows the signal fix,
        // and the current location object passed in is returned untouched for non-SOS rendering.
        val now = 10_000_000L
        val oldFix = loc(now - 20 * 60_000L, lat = 47.1)
        val current = loc(now, lat = 47.9)
        val activeSos = sos(now - 60_000L, oldFix)
        assertEquals(oldFix, LocationFocusLogic.mapFocusLocation(current, activeSos, null))
        // Outside the attention window the same signal is not active any more → current location.
        assertNull(LocationFocusLogic.activeSosSignal(listOf(activeSos), now + 31 * 60_000L))
        assertEquals(current, LocationFocusLogic.mapFocusLocation(current, null, null))
    }

    @Test fun captureKeepsTheFirstObservationOfTheSameSos() {
        val sosAt = 5_000L
        val first = loc(sosAt, lat = 47.1)
        val later = loc(sosAt + 30_000L, lat = 47.9)
        SosMapFocus.captureIfNew(sosAt, first)
        SosMapFocus.captureIfNew(sosAt, later)
        assertEquals(first, SosMapFocus.focus?.location)
        // A new SOS signal replaces the focus.
        SosMapFocus.captureIfNew(sosAt + 60_000L, later)
        assertEquals(later, SosMapFocus.focus?.location)
        assertEquals(sosAt + 60_000L, SosMapFocus.focus?.signalAtMillis)
    }

    @Test fun currentPlaceNameComesFromInsidePlaces() {
        val home = Place(id = "p1", name = "Otthon", latitude = 47.5, longitude = 19.0)
        val school = Place(id = "p2", name = "Iskola", latitude = 47.6, longitude = 19.1)
        val inside = FamilyState(places = listOf(home, school), insidePlaces = setOf("p2"))
        assertEquals("Iskola", LocationFocusLogic.currentPlaceName(inside))
        val outside = FamilyState(places = listOf(home, school), insidePlaces = emptySet())
        assertNull(LocationFocusLogic.currentPlaceName(outside))
        assertNull(LocationFocusLogic.currentPlaceName(FamilyState()))
    }
}
