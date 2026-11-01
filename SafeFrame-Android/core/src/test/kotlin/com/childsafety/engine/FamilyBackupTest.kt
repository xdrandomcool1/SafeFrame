package com.childsafety.engine

import com.childsafety.engine.core.crypto.FamilyBackup
import com.childsafety.engine.core.crypto.WireCrypto.b64u
import com.childsafety.engine.core.crypto.WireCrypto.unb64u
import com.childsafety.engine.core.sync.FamilySecrets
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File

/** docs/test-vectors/backup.json: SafeFrameKit checks the same bytes. */
class FamilyBackupTest {

    private val v: JSONObject by lazy {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "docs/test-vectors/backup.json") }
            .first { it.exists() }
        JSONObject(file.readText(Charsets.UTF_8))
    }

    @Test
    fun codeNormalisation() {
        assertEquals(v.getString("codeNormalized"), FamilyBackup.normalize(v.getString("codeAsTyped")))
        assertEquals(v.getString("codeDisplay"), FamilyBackup.display(v.getString("codeNormalized")))
        assertEquals("0011ABCDEFGH", FamilyBackup.normalize("oOiL-abcd-efgh"))
        assertNull(FamilyBackup.normalize("K7QM-2XRA-9DP")) // too short
        assertNull(FamilyBackup.normalize("K7QM-2XRA-9DPU")) // U is not in the alphabet
        repeat(20) {
            val code = FamilyBackup.newCode()
            assertEquals(code, FamilyBackup.normalize(code)) // every generated code survives normalisation
        }
    }

    @Test
    fun sealMatchesTheVectorAndOpens() {
        val family = FamilySecrets(v.getString("familyId"), unb64u(v.getString("familyKey")))
        val blob = FamilyBackup.seal(
            v.getString("codeDisplay"), family, v.getInt("iterations"), unb64u(v.getString("salt")), unb64u(v.getString("nonce"))
        )
        val inner = JSONObject(String(unb64u(blob)))
        assertEquals(v.getString("ct"), inner.getString("ct"))
        // The vector's blob (written by another implementation) opens here too.
        val opened = FamilyBackup.open(v.getString("codeAsTyped"), v.getString("familyId"), v.getString("blob"))
        assertArrayEquals(family.familyKey, opened.familyKey)
    }

    @Test
    fun wrongCodeAndWrongFamilyAreRejected() {
        assertThrows(FamilyBackup.WrongCode::class.java) { FamilyBackup.open("K7QM-2XRA-9DPW", v.getString("familyId"), v.getString("blob")) }
        assertThrows(FamilyBackup.WrongCode::class.java) { FamilyBackup.open(v.getString("codeDisplay"), "f_other", v.getString("blob")) }
    }

    @Test
    fun proofAndVerifier() {
        val key = unb64u(v.getString("familyKey"))
        assertEquals(v.getString("proof"), b64u(FamilyBackup.proof(key)))
        assertEquals(v.getString("verifier"), FamilyBackup.verifier(key))
    }
}
