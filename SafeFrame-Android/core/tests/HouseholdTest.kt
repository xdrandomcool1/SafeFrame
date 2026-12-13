package com.childsafety.engine

import com.childsafety.engine.core.crypto.FamilyBackup
import com.childsafety.engine.core.crypto.WireCrypto
import com.childsafety.engine.core.sync.FamilySecrets
import com.childsafety.engine.core.sync.Household
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2.18.0: several children on one parent phone, one family each (docs/PAIRING_PROTOCOL.md §3). */
class HouseholdTest {

    @Test
    fun anExistingSingleFamilyPhoneKeepsItsStorage() {
        val h = Household(listOf("f_anna"))
        assertEquals("f_anna", h.active)
        assertEquals(Household.PRIMARY_SLOT, h.slotOf("f_anna")) // the 2.17 files, untouched
    }

    @Test
    fun addingSelectsTheNewChildAndNamesItsOwnStorage() {
        val h = Household(listOf("f_anna")).add("f_bence")
        assertEquals(listOf("f_anna", "f_bence"), h.familyIds)
        assertEquals("f_bence", h.active)
        assertEquals("f_bence", h.slotOf("f_bence"))
        assertEquals(h, h.add("f_bence")) // idempotent (the same child paired again)
        assertEquals("f_anna", h.select("f_anna").active)
        assertEquals("f_anna", h.select("f_unknown").select("f_anna").active)
        assertEquals(h, h.select("f_unknown"))
    }

    @Test
    fun removingThePrimaryPromotesTheNextOne() {
        val h = Household(listOf("f_anna", "f_bence", "f_cili"), "f_cili")
        assertEquals("f_bence", h.promotedBy("f_anna"))
        assertNull(h.promotedBy("f_bence"))
        val rest = h.remove("f_anna")
        assertEquals("f_bence", rest.primary)
        assertEquals(Household.PRIMARY_SLOT, rest.slotOf("f_bence"))
        assertEquals("f_cili", rest.active) // the selection survives
        assertEquals("f_anna", h.remove("f_cili").active) // the selected one went: back to the primary
        assertNull(Household(listOf("f_anna")).remove("f_anna").active)
    }

    @Test
    fun isCappedLikeTheRelay() {
        var h = Household()
        repeat(Household.MAX_CHILDREN) { h = h.add("f_$it") }
        assertTrue(h.isFull)
        assertThrows(IllegalStateException::class.java) { h.add("f_more") }
        assertEquals(h, h.add("f_3").select(h.active!!)) // an existing one is still fine
    }

    @Test
    fun oneCodeSealsEveryChildAndANewChildNeedsNoCode() {
        val code = FamilyBackup.newCode()
        val key = FamilyBackup.sealingKey(code, iterations = 1000)
        val anna = FamilySecrets("f_anna", WireCrypto.randomBytes(32))
        val bence = FamilySecrets("f_bence", WireCrypto.randomBytes(32))
        val blobs = mapOf("f_anna" to FamilyBackup.seal(key, anna), "f_bence" to FamilyBackup.seal(key, bence))
        // A key kept in the secure store survives a round trip through JSON.
        val kept = FamilyBackup.SealingKey.fromJson(key.toJson())
        val cili = FamilySecrets("f_cili", WireCrypto.randomBytes(32))
        val all = blobs + ("f_cili" to FamilyBackup.seal(kept, cili))

        val opened = FamilyBackup.openAll(code, all).associateBy { it.secrets.familyId }
        assertEquals(setOf("f_anna", "f_bence", "f_cili"), opened.keys)
        assertArrayEquals(cili.familyKey, opened.getValue("f_cili").secrets.familyKey)
        assertArrayEquals(key.key, opened.getValue("f_anna").key.key) // reusable for the next child
        // The single-blob opener reads the same format.
        assertArrayEquals(bence.familyKey, FamilyBackup.open(code, "f_bence", all.getValue("f_bence")).familyKey)
    }

    @Test
    fun openAllSkipsOtherCodesAndRefusesAWrongOne() {
        val code = FamilyBackup.newCode()
        val other = FamilyBackup.newCode()
        val anna = FamilySecrets("f_anna", WireCrypto.randomBytes(32))
        val bence = FamilySecrets("f_bence", WireCrypto.randomBytes(32))
        val blobs = mapOf(
            "f_anna" to FamilyBackup.seal(code, anna, iterations = 1000),
            "f_bence" to FamilyBackup.seal(other, bence, iterations = 1000)
        )
        assertEquals(listOf("f_anna"), FamilyBackup.openAll(code, blobs).map { it.secrets.familyId })
        assertThrows(FamilyBackup.WrongCode::class.java) { FamilyBackup.openAll(FamilyBackup.newCode(), blobs) }
        assertThrows(FamilyBackup.WrongCode::class.java) { FamilyBackup.openAll("not a code", blobs) }
    }
}
