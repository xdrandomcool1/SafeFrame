package com.childsafety.engine

import com.childsafety.engine.core.sync.Household
import com.childsafety.engine.core.sync.Incoming
import com.childsafety.engine.core.sync.WireMessage
import com.childsafety.engine.family.DeviceRole
import com.childsafety.engine.family.FamilyStore
import com.childsafety.engine.family.HouseholdScope
import com.childsafety.engine.family.Place
import com.childsafety.engine.sync.FamilyActions
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 2.18.0, several children on a parent phone: one FamilyStore document per child. What a sync
 * round applies inside a child's [HouseholdScope] must land in that child's document, never in the
 * one the parent is looking at.
 */
class HouseholdStoreTest {

    private val now = 1_800_000_000_000L
    private val bence = "f_bence"

    @Before fun reset() {
        FamilyStore.wipe()
        FamilyStore.update {
            it.copy(
                onboarded = true, role = DeviceRole.PARENT, childName = "Anna",
                places = listOf(Place("home", "Otthon", 47.5, 19.0, 150.0))
            )
        }
    }

    @After fun clear() = FamilyStore.wipe()

    private fun location(lat: Double) = Incoming(
        "m$lat", "peer",
        WireMessage(WireMessage.LOCATION, JSONObject().put("lat", lat).put("lon", 19.1).put("accuracy", 10.0).put("speed", 0.0).put("at", now), 0)
    )

    @Test
    fun aNewChildStartsFromTheParentsSettingsOnly() {
        FamilyStore.update { it.copy(location = null, signalsSeenAt = 5) }
        FamilyStore.createSlot(bence, FamilyStore.state.value)
        val b = FamilyStore.stateOf(bence)
        assertEquals(DeviceRole.PARENT, b.role)
        assertTrue(b.onboarded)
        assertEquals("", b.childName)
        assertEquals(listOf("home"), b.places.map { it.id }) // the parent's saved places come along
        assertEquals(0L, b.signalsSeenAt)
        assertEquals("Anna", FamilyStore.state.value.childName) // nothing selected yet
    }

    @Test
    fun selectingShowsThatChildAndUpdatesGoThere() {
        FamilyStore.createSlot(bence, FamilyStore.state.value)
        val view = FamilyStore.state
        FamilyStore.select(bence)
        assertSame(view, FamilyStore.state) // the screens keep collecting the same flow
        assertEquals(bence, FamilyStore.selectedSlot)
        FamilyStore.update { it.copy(childName = "Bence") }
        assertEquals("Bence", FamilyStore.state.value.childName)
        assertEquals("Anna", FamilyStore.stateOf(Household.PRIMARY_SLOT).childName)
        FamilyStore.select(Household.PRIMARY_SLOT)
        assertEquals("Anna", FamilyStore.state.value.childName)
    }

    @Test
    fun aSyncRoundForAnotherChildNeverTouchesTheSelectedOne() {
        FamilyStore.createSlot(bence, FamilyStore.state.value)
        // The parent looks at Anna; Bence's phone sends its position.
        HouseholdScope.run(HouseholdScope.Scope(bence, bence)) {
            FamilyActions.handle(location(47.6), now)
            assertEquals(47.6, FamilyStore.state.value.location!!.latitude, 1e-9) // scoped read
        }
        assertNull(FamilyStore.state.value.location) // Anna's screen: nothing changed
        assertEquals(47.6, FamilyStore.stateOf(bence).location!!.latitude, 1e-9)
        // And the other way round.
        FamilyStore.select(bence)
        HouseholdScope.run(HouseholdScope.Scope("f_anna", Household.PRIMARY_SLOT)) { FamilyActions.handle(location(47.1), now) }
        assertEquals(47.6, FamilyStore.state.value.location!!.latitude, 1e-9)
        assertEquals(47.1, FamilyStore.stateOf(Household.PRIMARY_SLOT).location!!.latitude, 1e-9)
    }

    @Test
    fun removingTheFirstChildPromotesTheNextOne() {
        FamilyStore.createSlot(bence, FamilyStore.state.value)
        FamilyStore.select(bence)
        FamilyStore.update { it.copy(childName = "Bence") }
        FamilyStore.promoteToPrimary(bence)
        assertEquals(Household.PRIMARY_SLOT, FamilyStore.selectedSlot)
        assertEquals("Bence", FamilyStore.state.value.childName)
        assertEquals("", FamilyStore.stateOf(bence).childName) // the old name is gone
    }

    @Test
    fun deletingTheSelectedChildFallsBackToTheFirst() {
        FamilyStore.createSlot(bence, FamilyStore.state.value)
        FamilyStore.select(bence)
        FamilyStore.deleteSlot(bence)
        assertEquals(Household.PRIMARY_SLOT, FamilyStore.selectedSlot)
        assertEquals("Anna", FamilyStore.state.value.childName)
        FamilyStore.deleteSlot(Household.PRIMARY_SLOT) // the primary document is never deleted this way
        assertEquals("Anna", FamilyStore.state.value.childName)
    }
}
